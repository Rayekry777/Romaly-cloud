"""Verify one committed administrator invalidation closes SSE sessions on two platform instances."""
from contextlib import ExitStack
from datetime import datetime, timezone
import base64
import ipaddress
import json
from pathlib import Path
import re
import secrets
import subprocess
import threading
import time
import urllib.error
import urllib.request

import pymysql

from deploy_rocketmq import capture
from remote import connect, HOST, REMOTE_ROOT
from vm_tunnel import forward

ROOT = Path(__file__).resolve().parents[1]
GATEWAY = f'http://{HOST}:18080/api'
REPLICA = 'roamly-cloud-platform-fanout-verify'
CHANNEL = 'roamly:platform:admin-session-invalidation'
PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'


def request(base, method, path, body=None, token=None, expected=200):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    call = urllib.request.Request(base + path,
        data=None if body is None else json.dumps(body).encode(), headers=headers, method=method)
    try:
        response = urllib.request.urlopen(call, timeout=25)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        if response.status != expected:
            raise AssertionError(f'{method} {path}: expected {expected}, got {response.status}')
        return json.loads(raw) if raw else None


class SseWatch:
    def __init__(self, base, ticket):
        self.response = urllib.request.urlopen(
            urllib.request.Request(base + '/v1/admin/events?ticket=' + ticket, method='GET'), timeout=90)
        first = self.response.readline().decode().strip()
        second = self.response.readline().decode().strip()
        if first != 'event:connected' or json.loads(second.removeprefix('data:')) != {'type': 'CONNECTED'}:
            raise AssertionError('SSE connected frame changed')
        self.closed = threading.Event()
        self.reader = threading.Thread(target=self._read, daemon=True)
        self.reader.start()

    def _read(self):
        try:
            while self.response.readline():
                pass
        except (OSError, ValueError):
            pass
        finally:
            self.closed.set()

    def close(self):
        self.response.close()
        self.closed.wait(2)


def container_ip(ssh, name):
    value = capture(ssh,
        f"docker inspect -f '{{{{range .NetworkSettings.Networks}}}}{{{{.IPAddress}}}}{{{{end}}}}' {name}").strip()
    ipaddress.ip_address(value)
    return value


def wait_healthy(ssh, name, seconds=90):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        state = capture(ssh,
            f"docker inspect -f '{{{{if .State.Health}}}}{{{{.State.Health.Status}}}}{{{{end}}}}' {name}").strip()
        if state == 'healthy':
            return
        if state == 'unhealthy':
            raise RuntimeError(f'{name} became unhealthy')
        time.sleep(2)
    raise TimeoutError(f'{name} did not become healthy')


def wait_until(check, seconds=45):
    deadline = time.monotonic() + seconds
    value = check()
    while not value and time.monotonic() < deadline:
        time.sleep(.25)
        value = check()
    return value


def remote_evidence(ssh, name):
    with ssh.open_sftp() as sftp, sftp.open(f'{REMOTE_ROOT}/{name}-verified.json') as source:
        return json.loads(source.read())


def update_remote_json(ssh, name, updater):
    path = f'{REMOTE_ROOT}/{name}'
    with ssh.open_sftp() as sftp, sftp.open(path) as source:
        value = json.loads(source.read())
    updater(value)
    temporary = path + '.session-fanout.tmp'
    with ssh.open_sftp() as sftp, sftp.open(temporary, 'w') as target:
        target.write(json.dumps(value, ensure_ascii=False, indent=2))
    with ssh.open_sftp() as sftp:
        sftp.chmod(temporary, 0o600)
        sftp.posix_rename(temporary, path)
    return value


def main():
    verification_sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    pending = subprocess.check_output(['git', 'status', '--porcelain', '--',
        'scripts/verify_platform_session_fanout.py', 'roamly-platform/src/main',
        'scripts/deploy_platform.py', 'scripts/platform_session_fanout_env.py'], cwd=ROOT, text=True)
    if pending.strip():
        raise RuntimeError('Commit platform session fanout verification sources before VM execution')
    values = dict(line.split('=', 1) for line in
        (ROOT / '.runtime/cloud.env').read_text().splitlines() if '=' in line)
    cases = []
    watches = []
    with connect() as ssh:
        platform = remote_evidence(ssh, 'platform')
        if not platform.get('adminSessionInvalidationRedisFanoutConfigured'):
            raise RuntimeError('Deploy the Redis fanout-enabled platform before verification')
        revision = capture(ssh,
            "docker inspect roamly-cloud-platform-1 --format '{{index .Config.Labels \"org.opencontainers.image.revision\"}}'").strip()
        if revision != platform['gitSha']:
            raise RuntimeError('Running platform revision differs from deployment evidence')
        if subprocess.run(['git', 'merge-base', '--is-ancestor', revision, verification_sha],
                cwd=ROOT).returncode:
            raise RuntimeError('Verification source does not descend from the deployed platform revision')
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
            cases.append('second platform instance healthy on the private Compose network')

            primary_env = json.loads(capture(ssh, 'docker inspect roamly-cloud-platform-1'))[0]['Config']['Env']
            replica_env = json.loads(capture(ssh, f'docker inspect {REPLICA}'))[0]['Config']['Env']
            primary_values = dict(item.split('=', 1) for item in primary_env if '=' in item)
            replica_values = dict(item.split('=', 1) for item in replica_env if '=' in item)
            primary_secret = primary_values.get('RAY_REALTIME_REDIS_FANOUT_SECRET', '')
            if primary_values.get('RAY_REALTIME_REDIS_FANOUT_ENABLED') != 'true' \
                    or len(primary_secret) < 32 or replica_values.get('RAY_REALTIME_REDIS_FANOUT_SECRET') != primary_secret:
                raise AssertionError('Platform replicas do not share the scoped fanout configuration')
            with ssh.open_sftp() as sftp:
                if sftp.stat(REMOTE_ROOT + '/platform-session-fanout/fanout.env').st_mode & 0o077:
                    raise AssertionError('Fanout credential file permissions are too broad')
            cases.extend(['both instances use the same scoped fanout key',
                'fanout credential file remains private'])

            primary_ip = container_ip(ssh, 'roamly-cloud-platform-1')
            replica_ip = container_ip(ssh, REPLICA)
            mysql_ip = container_ip(ssh, 'roamly-cloud-mysql-1')
            with ExitStack() as stack:
                primary_port = stack.enter_context(forward(ssh, primary_ip, 8080))
                replica_port = stack.enter_context(forward(ssh, replica_ip, 8080))
                mysql_port = stack.enter_context(forward(ssh, mysql_ip, 3306))
                with pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_identity',
                        password=values['IDENTITY_DB_PASSWORD'], database='roamly_identity',
                        charset='utf8mb4', autocommit=True) as identity_db, \
                     pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_platform',
                        password=values['PLATFORM_DB_PASSWORD'], database='roamly_platform',
                        charset='utf8mb4', autocommit=True) as platform_db:
                    username = 'fanout-' + secrets.token_hex(6)
                    with identity_db.cursor() as cursor:
                        cursor.execute("""
                            INSERT INTO admin_user(
                              username,password_hash,display_name,role,status,force_password_change,version)
                            VALUES(%s,%s,'跨实例失效验收','MERCHANT_REVIEWER','ACTIVE',0,0)
                            """, (username, PASSWORD_HASH))
                        admin_id = cursor.lastrowid
                    token = request(GATEWAY, 'POST', '/v1/admin/auth/login',
                        {'username': username, 'password': 'Roamly123'})['data']['token']
                    tickets = [request(GATEWAY, 'POST', '/v1/admin/event-tickets', token=token)['data']['ticket']
                        for _ in range(2)]
                    primary_watch = SseWatch(f'http://127.0.0.1:{primary_port}', tickets[0])
                    replica_watch = SseWatch(f'http://127.0.0.1:{replica_port}', tickets[1])
                    watches.extend([primary_watch, replica_watch])
                    cases.append('same administrator connected to both platform instances')

                    forged = base64.b64encode(json.dumps({
                        'eventId': 'forged-event', 'adminId': str(admin_id),
                        'reason': 'LOGOUT', 'signature': 'forged'}, separators=(',', ':')).encode()).decode()
                    subscribers = capture(ssh,
                        f"docker exec roamly-cloud-redis-1 sh -c 'printf %s {forged} | base64 -d | "
                        f"redis-cli --no-auth-warning -a \"$REDIS_PASSWORD\" -x PUBLISH {CHANNEL}'").strip()
                    if int(subscribers) < 2 or primary_watch.closed.wait(3) or replica_watch.closed.is_set():
                        raise AssertionError('Forged fanout notification changed a live session')
                    cases.extend(['both Redis subscribers were live', 'forged fanout signature was rejected'])

                    request(GATEWAY, 'POST', '/v1/admin/auth/logout', token=token, expected=204)
                    if not primary_watch.closed.wait(45) or not replica_watch.closed.wait(45):
                        raise AssertionError('Committed logout did not close both platform sessions')
                    with identity_db.cursor() as cursor:
                        def event_row():
                            cursor.execute("""
                                SELECT event_id,delivery_state FROM event_outbox
                                WHERE event_type='AdminSessionInvalidated' AND aggregate_id=%s
                                  AND payload->>'$.reason'='LOGOUT'
                                ORDER BY created_at DESC LIMIT 1
                                """, (str(admin_id),))
                            return cursor.fetchone()
                        row = wait_until(lambda: event_row())
                        if not row or not wait_until(lambda: (event_row() or (None, None))[1] == 'CONFIRMED'):
                            raise AssertionError('Logout invalidation was not confirmed')
                    with platform_db.cursor() as cursor:
                        cursor.execute("""
                            SELECT COUNT(*) FROM event_consumption
                            WHERE consumer_name='roamly-platform-audit' AND event_id=%s
                            """, (row[0],))
                        if cursor.fetchone()[0] != 1:
                            raise AssertionError('Cross-instance fanout changed Inbox cardinality')
                    cases.extend(['committed logout event confirmed',
                        'primary platform session closed', 'replica platform session closed',
                        'shared Inbox retained exactly one row'])

            for name in ('roamly-cloud-platform-1', REPLICA):
                logs = capture(ssh, f'docker logs --since 10m {name} 2>&1')
                if primary_secret in logs or re.search(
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
            adminSessionInvalidationCrossInstanceImplemented=True,
            adminSessionInvalidationCrossInstanceVerifiedAt=verified_at,
            adminSessionInvalidationFanoutTransport='SIGNED_REDIS_PUBSUB'))

    evidence = {
        'verificationGitSha': verification_sha,
        'platformGitSha': platform['gitSha'], 'platformImageId': platform['imageId'],
        'verifiedAt': verified_at, 'transport': 'ROCKETMQ_INBOX_SIGNED_REDIS_PUBSUB_TWO_PLATFORM_INSTANCES',
        'channel': CHANNEL, 'cases': cases, 'allPassed': True,
        'twoPlatformInstancesVerified': True, 'forgedSignatureRejected': True,
        'singleInboxRowVerified': True, 'temporaryReplicaRemoved': True,
        'businessRealtimeCrossInstanceImplemented': False,
        'redisFullOutageVerified': False
    }
    (ROOT / 'docs/verification/platform-session-fanout.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/platform-deployment.json').write_text(
        json.dumps(platform, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    admin_path = ROOT / 'docs/verification/admin-sse.json'
    admin = json.loads(admin_path.read_text(encoding='utf-8'))
    admin.update(connectedSessionInvalidationLocalOnly=False,
        connectedSessionInvalidationCrossInstance=True,
        connectedSessionInvalidationCrossInstanceVerifiedAt=verified_at)
    admin_path.write_text(json.dumps(admin, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    realtime_path = ROOT / 'docs/verification/platform-realtime.json'
    realtime = json.loads(realtime_path.read_text(encoding='utf-8'))
    realtime.update(adminSessionInvalidationCrossInstanceImplemented=True,
        adminSessionInvalidationCrossInstanceVerifiedAt=verified_at,
        crossInstanceDeliveryImplemented=False)
    realtime_path.write_text(json.dumps(realtime, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(f'PASS: {len(cases)} signed two-instance session fanout checks completed.')


if __name__ == '__main__':
    main()
