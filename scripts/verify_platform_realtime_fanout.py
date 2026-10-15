"""Verify a committed realtime refresh reaches eligible SSE sessions on two platform instances."""
from contextlib import ExitStack
from datetime import datetime, timezone
import base64
import json
from pathlib import Path
import queue
import re
import secrets
import subprocess
import threading
import time
import urllib.request
import uuid

import pymysql

from deploy_rocketmq import admin, capture
from remote import connect, HOST, REMOTE_ROOT
from verify_admin_sse import PASSWORD_HASH
from verify_platform_session_fanout import (
    REPLICA, container_ip, remote_evidence, request, update_remote_json, wait_healthy)
from vm_tunnel import forward

ROOT = Path(__file__).resolve().parents[1]
GATEWAY = f'http://{HOST}:18080/api'
CHANNEL = 'roamly:platform:realtime-refresh'


class SseEvents:
    def __init__(self, base, ticket):
        self.response = urllib.request.urlopen(
            urllib.request.Request(base + '/v1/admin/events?ticket=' + ticket, method='GET'), timeout=90)
        connected = self._read_frame()
        if connected.get('event') != 'connected' \
                or json.loads(connected.get('data', '{}')) != {'type': 'CONNECTED'}:
            raise AssertionError('SSE connected frame changed')
        self.events = queue.Queue()
        self.closed = threading.Event()
        self.reader = threading.Thread(target=self._run, daemon=True)
        self.reader.start()

    def _read_frame(self):
        frame = {}
        while True:
            raw = self.response.readline()
            if not raw:
                raise EOFError('SSE stream closed')
            line = raw.decode().rstrip('\r\n')
            if not line:
                if frame:
                    return frame
                continue
            if line.startswith(':'):
                continue
            name, separator, value = line.partition(':')
            if separator:
                frame[name] = value.lstrip()

    def _run(self):
        try:
            while True:
                frame = self._read_frame()
                if frame:
                    self.events.put(frame)
        except (OSError, ValueError, EOFError, AttributeError):
            pass
        finally:
            self.closed.set()

    def take(self, seconds=30):
        try:
            return self.events.get(timeout=seconds)
        except queue.Empty as exception:
            raise AssertionError('Expected SSE refresh was not received') from exception

    def assert_none(self, seconds=3):
        try:
            unexpected = self.events.get(timeout=seconds)
        except queue.Empty:
            return
        raise AssertionError(f'Unexpected SSE event type: {unexpected.get("event")}')

    def close(self):
        self.response.close()
        self.closed.wait(2)


def send_event(ssh, event):
    payload = json.dumps(event, separators=(',', ':'))
    result = admin(ssh, ['sendMessage', '-n', 'rocketmq-nameserver:9876',
        '-t', 'roamly-realtime-event', '-p', payload, '-k', event['eventId'],
        '-c', event['eventType']])
    if 'SEND_OK' not in result:
        raise RuntimeError('Realtime verification event was not accepted')


def inbox_count(database, event_id):
    with database.cursor() as cursor:
        cursor.execute("""
            SELECT COUNT(*) FROM event_consumption
            WHERE consumer_name='roamly-platform-realtime' AND event_id=%s
            """, (event_id,))
        return cursor.fetchone()[0]


def wait_until(check, seconds=30):
    deadline = time.monotonic() + seconds
    value = check()
    while not value and time.monotonic() < deadline:
        time.sleep(.25)
        value = check()
    return value


def assert_refresh(frame, event_id):
    if frame.get('id') != event_id or frame.get('event') != 'MERCHANT_REVIEWED':
        raise AssertionError('SSE routing metadata changed')
    body = json.loads(frame.get('data', '{}'))
    expected = {
        'eventId': event_id,
        'type': 'MERCHANT_REVIEWED',
        'resourceId': '9007199254740993',
        'shopId': '9007199254740995',
        'requiredPermission': 'admin:merchant-application:review',
        'occurredAt': '2026-10-15T12:00:00'
    }
    if body != expected:
        raise AssertionError('Cross-instance realtime payload differs from the public contract')


def main():
    verification_sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    pending = subprocess.check_output(['git', 'status', '--porcelain', '--',
        'scripts/verify_platform_realtime_fanout.py', 'roamly-platform/src/main'], cwd=ROOT, text=True)
    if pending.strip():
        raise RuntimeError('Commit realtime fanout verification sources before VM execution')
    env = dict(line.split('=', 1) for line in
        (ROOT / '.runtime/cloud.env').read_text().splitlines() if '=' in line)
    cases = []
    watches = []
    with connect() as ssh:
        platform = remote_evidence(ssh, 'platform')
        revision = capture(ssh,
            "docker inspect roamly-cloud-platform-1 --format '{{index .Config.Labels \"org.opencontainers.image.revision\"}}'").strip()
        if revision != platform['gitSha'] or subprocess.run(
                ['git', 'merge-base', '--is-ancestor', revision, verification_sha], cwd=ROOT).returncode:
            raise RuntimeError('Deployed platform is not an ancestor of the verification source')
        release = platform['release']
        if not re.fullmatch(REMOTE_ROOT + r'/releases/[a-f0-9]{40}/platform', release):
            raise RuntimeError('Unexpected platform release path')
        compose = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
        capture(ssh, f'docker rm -f {REPLICA} >/dev/null 2>&1 || true')
        try:
            replica_id = capture(ssh,
                compose + f' run -d --no-deps --name {REPLICA} platform').strip()
            if not re.fullmatch(r'[a-f0-9]{64}', replica_id):
                raise RuntimeError('Temporary platform replica did not start')
            wait_healthy(ssh, REPLICA)
            cases.append('second platform instance healthy')

            primary_env = json.loads(capture(ssh, 'docker inspect roamly-cloud-platform-1'))[0]['Config']['Env']
            replica_env = json.loads(capture(ssh, f'docker inspect {REPLICA}'))[0]['Config']['Env']
            primary_values = dict(item.split('=', 1) for item in primary_env if '=' in item)
            replica_values = dict(item.split('=', 1) for item in replica_env if '=' in item)
            secret = primary_values.get('RAY_REALTIME_REDIS_FANOUT_SECRET', '')
            if len(secret) < 32 or replica_values.get('RAY_REALTIME_REDIS_FANOUT_SECRET') != secret:
                raise AssertionError('Realtime fanout key differs between platform instances')
            cases.append('both instances share the scoped fanout key')

            primary_ip = container_ip(ssh, 'roamly-cloud-platform-1')
            replica_ip = container_ip(ssh, REPLICA)
            mysql_ip = container_ip(ssh, 'roamly-cloud-mysql-1')
            with ExitStack() as stack:
                primary_port = stack.enter_context(forward(ssh, primary_ip, 8080))
                replica_port = stack.enter_context(forward(ssh, replica_ip, 8080))
                mysql_port = stack.enter_context(forward(ssh, mysql_ip, 3306))
                with pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_identity',
                        password=env['IDENTITY_DB_PASSWORD'], database='roamly_identity',
                        charset='utf8mb4', autocommit=True) as identity_db, \
                     pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_platform',
                        password=env['PLATFORM_DB_PASSWORD'], database='roamly_platform',
                        charset='utf8mb4', autocommit=True) as platform_db:
                    suffix = secrets.token_hex(6)
                    users = [('fanout-allowed-' + suffix, 'MERCHANT_REVIEWER'),
                        ('fanout-denied-' + suffix, 'FINANCE')]
                    with identity_db.cursor() as cursor:
                        for username, role in users:
                            cursor.execute("""
                                INSERT INTO admin_user(
                                  username,password_hash,display_name,role,status,force_password_change,version)
                                VALUES(%s,%s,'刷新扇出验收',%s,'ACTIVE',0,0)
                                """, (username, PASSWORD_HASH, role))
                    tokens = {username: request(GATEWAY, 'POST', '/v1/admin/auth/login',
                        {'username': username, 'password': 'Roamly123'})['data']['token']
                        for username, _ in users}
                    allowed_token = tokens[users[0][0]]
                    denied_token = tokens[users[1][0]]
                    tickets = [request(GATEWAY, 'POST', '/v1/admin/event-tickets', token=allowed_token)
                        ['data']['ticket'] for _ in range(2)]
                    denied_ticket = request(GATEWAY, 'POST', '/v1/admin/event-tickets',
                        token=denied_token)['data']['ticket']
                    primary = SseEvents(f'http://127.0.0.1:{primary_port}', tickets[0])
                    replica = SseEvents(f'http://127.0.0.1:{replica_port}', tickets[1])
                    denied = SseEvents(f'http://127.0.0.1:{primary_port}', denied_ticket)
                    watches.extend([primary, replica, denied])
                    cases.append('eligible administrator connected to both instances')

                    forged = base64.b64encode(json.dumps({
                        'eventId': 'forged-refresh', 'type': 'MERCHANT_REVIEWED',
                        'resourceId': '9007199254740993', 'shopId': '9007199254740995',
                        'occurredAt': '2026-10-15T12:00:00', 'signature': 'forged'
                    }, separators=(',', ':')).encode()).decode()
                    subscribers = capture(ssh,
                        f"docker exec roamly-cloud-redis-1 sh -c 'printf %s {forged} | base64 -d | "
                        f"redis-cli --no-auth-warning -a \"$REDIS_PASSWORD\" -x PUBLISH {CHANNEL}'").strip()
                    if int(subscribers) < 2:
                        raise AssertionError('Both realtime Redis subscribers were not live')
                    primary.assert_none(2); replica.assert_none(2); denied.assert_none(2)
                    cases.extend(['both realtime Redis subscribers live', 'forged refresh rejected'])

                    event_id = 'fanout-' + uuid.uuid4().hex
                    event = {
                        'eventId': event_id,
                        'eventType': 'MERCHANT_REVIEWED',
                        'aggregateType': 'MerchantApplication',
                        'aggregateId': '9007199254740993',
                        'aggregateVersion': 1,
                        'occurredAt': '2026-10-15T04:00:00Z',
                        'traceId': event_id,
                        'producerService': 'roamly-merchant',
                        'payload': {'shopId': '9007199254740995'}
                    }
                    send_event(ssh, event)
                    assert_refresh(primary.take(), event_id)
                    assert_refresh(replica.take(), event_id)
                    denied.assert_none(3)
                    if not wait_until(lambda: inbox_count(platform_db, event_id) == 1):
                        raise AssertionError('Realtime Inbox row was not committed')
                    cases.extend(['primary received exact refresh shape',
                        'replica received exact refresh shape', 'permission filter denied unrelated role',
                        'shared realtime Inbox contains one row'])

                    send_event(ssh, event)
                    primary.assert_none(4); replica.assert_none(4); denied.assert_none(2)
                    if inbox_count(platform_db, event_id) != 1:
                        raise AssertionError('Duplicate event changed Inbox cardinality')
                    cases.append('duplicate eventId suppressed on both live instances')

            for name in ('roamly-cloud-platform-1', REPLICA):
                logs = capture(ssh, f'docker logs --since 10m {name} 2>&1')
                if secret in logs or re.search(
                        r'(?i)(authorization\s*[:=]\s*bearer|RAY_REALTIME_REDIS_FANOUT_SECRET=)', logs):
                    raise AssertionError('Bounded platform logs contain a sensitive marker')
            cases.append('bounded logs contain no token or fanout secret')
        finally:
            for watch in watches:
                watch.close()
            capture(ssh, f'docker rm -f {REPLICA} >/dev/null 2>&1 || true')

        wait_healthy(ssh, 'roamly-cloud-platform-1')
        health = capture(ssh, "docker ps --format '{{.Names}}|{{.Status}}|{{.Ports}}'").splitlines()
        published = [line for line in health if '0.0.0.0:' in line or '[::]:' in line]
        if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
                or '18080' not in published[0]:
            raise AssertionError('Unexpected host port exposure after replica cleanup')
        cases.extend(['temporary replica removed', 'primary platform healthy', 'only Gateway 18080 published'])

        verified_at = datetime.now(timezone.utc).isoformat()
        platform = update_remote_json(ssh, 'platform-verified.json', lambda value: value.update(
            crossInstanceRealtimeDeliveryImplemented=True,
            crossInstanceRealtimeDeliveryVerifiedAt=verified_at,
            realtimeFanoutTransport='SIGNED_REDIS_PUBSUB'))

    evidence = {
        'verificationGitSha': verification_sha,
        'platformGitSha': platform['gitSha'], 'platformImageId': platform['imageId'],
        'verifiedAt': verified_at,
        'transport': 'ROCKETMQ_SHARED_INBOX_SIGNED_REDIS_PUBSUB_TWO_PLATFORM_INSTANCES',
        'channel': CHANNEL, 'cases': cases, 'allPassed': True,
        'twoPlatformInstancesVerified': True, 'forgedSignatureRejected': True,
        'permissionFilteringVerified': True, 'duplicateLocalDeliverySuppressed': True,
        'singleInboxRowVerified': True, 'temporaryReplicaRemoved': True,
        'redisFullOutageVerified': False
    }
    (ROOT / 'docs/verification/platform-realtime-fanout.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/platform-deployment.json').write_text(
        json.dumps(platform, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    realtime_path = ROOT / 'docs/verification/platform-realtime.json'
    realtime = json.loads(realtime_path.read_text(encoding='utf-8'))
    realtime.update(crossInstanceDeliveryImplemented=True,
        crossInstanceDeliveryVerifiedAt=verified_at,
        crossInstanceDeliveryTransport='SIGNED_REDIS_PUBSUB')
    realtime_path.write_text(json.dumps(realtime, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(f'PASS: {len(cases)} signed two-instance realtime fanout checks completed.')


if __name__ == '__main__':
    main()
