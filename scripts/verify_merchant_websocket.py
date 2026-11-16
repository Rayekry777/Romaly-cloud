"""Verify the merchant WebSocket contract through Gateway and two platform instances."""
from contextlib import ExitStack, suppress
from datetime import datetime, timezone
import base64
import hashlib
import json
from pathlib import Path
import os
import re
import secrets
import socket
import struct
import subprocess
import time
import urllib.error
import urllib.request
import uuid

import pymysql

from deploy_rocketmq import admin, capture
from remote import connect, HOST, REMOTE_ROOT
from verify_platform_session_fanout import container_ip, remote_evidence, update_remote_json, wait_healthy
from vm_tunnel import forward

ROOT = Path(__file__).resolve().parents[1]
GATEWAY_HTTP = f'http://{HOST}:18080'
REPLICA = 'roamly-cloud-platform-websocket-verify'
PASSWORD = 'Roamly123'
PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'


def request(method, path, body=None, token=None, expected=200):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    call = urllib.request.Request(GATEWAY_HTTP + path,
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


class WebSocket:
    def __init__(self, host, port, path, token=None, expected=101):
        self.socket = socket.create_connection((host, port), timeout=15)
        self.socket.settimeout(15)
        self.buffer = bytearray()
        key = base64.b64encode(os.urandom(16)).decode()
        lines = [
            f'GET {path} HTTP/1.1', f'Host: {host}:{port}', 'Upgrade: websocket',
            'Connection: Upgrade', f'Sec-WebSocket-Key: {key}', 'Sec-WebSocket-Version: 13',
            'X-Roamly-Request-Id: websocket-' + uuid.uuid4().hex,
            'traceparent: 00-' + uuid.uuid4().hex + '-' + uuid.uuid4().hex[:16] + '-01'
        ]
        if token:
            lines.append('Authorization: Bearer ' + token)
        self.socket.sendall(('\r\n'.join(lines) + '\r\n\r\n').encode())
        response = self._read_headers()
        status = int(response.split('\r\n', 1)[0].split()[1])
        if status != expected:
            self.socket.close()
            raise AssertionError(f'WebSocket {path}: expected {expected}, got {status}')
        if expected == 101:
            expected_accept = base64.b64encode(hashlib.sha1(
                (key + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11').encode()).digest()).decode()
            headers = {line.split(':', 1)[0].lower(): line.split(':', 1)[1].strip()
                       for line in response.split('\r\n')[1:] if ':' in line}
            if headers.get('sec-websocket-accept') != expected_accept:
                raise AssertionError('WebSocket accept proof changed')

    def _read_headers(self):
        value = bytearray()
        while b'\r\n\r\n' not in value:
            chunk = self.socket.recv(4096)
            if not chunk:
                raise EOFError('WebSocket handshake closed')
            value.extend(chunk)
            if len(value) > 16384:
                raise AssertionError('WebSocket handshake headers too large')
        headers, remaining = bytes(value).split(b'\r\n\r\n', 1)
        self.buffer.extend(remaining)
        return (headers + b'\r\n\r\n').decode('iso-8859-1')

    def send_json(self, value):
        payload = json.dumps(value, separators=(',', ':')).encode()
        mask = os.urandom(4)
        header = bytearray([0x81])
        length = len(payload)
        if length < 126:
            header.append(0x80 | length)
        elif length < 65536:
            header.extend([0x80 | 126]); header.extend(struct.pack('!H', length))
        else:
            header.extend([0x80 | 127]); header.extend(struct.pack('!Q', length))
        masked = bytes(value ^ mask[index % 4] for index, value in enumerate(payload))
        self.socket.sendall(bytes(header) + mask + masked)

    def receive_json(self, seconds=20):
        deadline = time.monotonic() + seconds
        while time.monotonic() < deadline:
            self.socket.settimeout(max(.1, deadline - time.monotonic()))
            opcode, payload = self._receive_frame()
            if opcode == 1:
                return json.loads(payload.decode())
            if opcode == 8:
                raise EOFError('WebSocket closed before the expected message')
            if opcode == 9:
                self._send_control(10, payload)
        raise TimeoutError('Expected WebSocket message was not received')

    def assert_none(self, seconds=3):
        deadline = time.monotonic() + seconds
        while time.monotonic() < deadline:
            self.socket.settimeout(max(.1, deadline - time.monotonic()))
            try:
                opcode, payload = self._receive_frame()
            except socket.timeout:
                return
            if opcode == 1:
                raise AssertionError('Unexpected WebSocket text message: ' + payload[:80].decode(errors='replace'))
            if opcode == 9:
                self._send_control(10, payload)

    def _receive_frame(self):
        first, second = self._read_exact(2)
        opcode = first & 0x0f
        length = second & 0x7f
        if length == 126:
            length = struct.unpack('!H', self._read_exact(2))[0]
        elif length == 127:
            length = struct.unpack('!Q', self._read_exact(8))[0]
        masked = bool(second & 0x80)
        mask = self._read_exact(4) if masked else None
        payload = self._read_exact(length)
        if mask:
            payload = bytes(value ^ mask[index % 4] for index, value in enumerate(payload))
        return opcode, payload

    def _read_exact(self, length):
        value = bytearray()
        if self.buffer:
            take = min(length, len(self.buffer))
            value.extend(self.buffer[:take])
            del self.buffer[:take]
        while len(value) < length:
            chunk = self.socket.recv(length - len(value))
            if not chunk:
                raise EOFError('WebSocket frame closed')
            value.extend(chunk)
        return bytes(value)

    def _send_control(self, opcode, payload=b''):
        mask = os.urandom(4)
        masked = bytes(value ^ mask[index % 4] for index, value in enumerate(payload))
        self.socket.sendall(bytes([0x80 | opcode, 0x80 | len(payload)]) + mask + masked)

    def close(self):
        try:
            self._send_control(8)
        except OSError:
            pass
        self.socket.close()


def rejected_handshake(host, port, path, token=None):
    connection = WebSocket.__new__(WebSocket)
    connection.socket = socket.create_connection((host, port), timeout=15)
    connection.socket.settimeout(15)
    connection.buffer = bytearray()
    key = base64.b64encode(os.urandom(16)).decode()
    lines = [f'GET {path} HTTP/1.1', f'Host: {host}:{port}', 'Upgrade: websocket',
        'Connection: Upgrade', f'Sec-WebSocket-Key: {key}', 'Sec-WebSocket-Version: 13',
        'X-Roamly-Request-Id: websocket-' + uuid.uuid4().hex,
        'traceparent: 00-' + uuid.uuid4().hex + '-' + uuid.uuid4().hex[:16] + '-01']
    if token:
        lines.append('Authorization: Bearer ' + token)
    connection.socket.sendall(('\r\n'.join(lines) + '\r\n\r\n').encode())
    response = connection._read_headers()
    status = int(response.split('\r\n', 1)[0].split()[1])
    if status == 101:
        try:
            message = connection.receive_json(3)
        except EOFError:
            connection.socket.close()
            return status
        except (socket.timeout, TimeoutError) as exception:
            connection.socket.close()
            raise AssertionError('Unauthorized WebSocket remained open') from exception
        connection.socket.close()
        raise AssertionError('Unauthorized WebSocket received a message: ' + str(message)[:80])
    connection.socket.close()
    if status < 400:
        raise AssertionError(f'Unauthorized WebSocket unexpectedly returned {status}')
    return status


def send_event(ssh, event):
    payload = json.dumps(event, separators=(',', ':'))
    result = admin(ssh, ['sendMessage', '-n', 'rocketmq-nameserver:9876',
        '-t', 'roamly-realtime-event', '-p', payload, '-k', event['eventId'],
        '-c', event['eventType']])
    if 'SEND_OK' not in result:
        raise RuntimeError('Realtime verification event was not accepted')


def wait_until(check, seconds=30):
    deadline = time.monotonic() + seconds
    value = check()
    while not value and time.monotonic() < deadline:
        time.sleep(.25)
        value = check()
    return value


def main():
    verification_sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    pending = subprocess.check_output(['git', 'status', '--porcelain', '--',
        'scripts/verify_merchant_websocket.py', 'scripts/deploy_platform.py', 'scripts/deploy_gateway.py',
        'roamly-platform/src/main', 'roamly-gateway/src/main'], cwd=ROOT, text=True)
    if pending.strip():
        raise RuntimeError('Commit WebSocket verification and deployment sources before VM execution')
    env = dict(line.split('=', 1) for line in
        (ROOT / '.runtime/cloud.env').read_text().splitlines() if '=' in line)
    cases = []
    sockets = []
    with connect() as ssh:
        platform = remote_evidence(ssh, 'platform')
        gateway = remote_evidence(ssh, 'gateway')
        if not platform.get('merchantWebSocketImplemented') or not gateway.get('merchantWebSocketRouteImplemented'):
            raise RuntimeError('Deploy the WebSocket-enabled platform and Gateway before verification')
        for container, evidence in [('roamly-cloud-platform-1', platform), ('roamly-cloud-gateway-1', gateway)]:
            revision = capture(ssh,
                f"docker inspect {container} --format '{{{{index .Config.Labels \"org.opencontainers.image.revision\"}}}}'").strip()
            if revision != evidence['gitSha'] or subprocess.run(
                    ['git', 'merge-base', '--is-ancestor', revision, verification_sha], cwd=ROOT).returncode:
                raise RuntimeError(f'{container} revision differs from committed verification ancestry')
        release = platform['release']
        expected_prefix = REMOTE_ROOT + '/releases/' + platform['gitSha'] + '/'
        if not release.startswith(expected_prefix) or not re.fullmatch(
                re.escape(expected_prefix) + r'[a-z0-9-]+', release):
            raise RuntimeError('Unexpected platform release path')
        with ssh.open_sftp() as sftp:
            sftp.stat(release + '/compose.yaml')
        compose = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
        capture(ssh, f'docker rm -f {REPLICA} >/dev/null 2>&1 || true')
        fixture_shop_ids = []
        fixture_account_ids = []
        tokens = []
        try:
            replica_id = capture(ssh, compose + f' run -d --no-deps --name {REPLICA} platform').strip()
            if not re.fullmatch(r'[a-f0-9]{64}', replica_id):
                raise RuntimeError('Temporary platform replica did not start')
            wait_healthy(ssh, REPLICA)
            cases.append('second platform instance healthy')

            primary_ip = container_ip(ssh, 'roamly-cloud-platform-1')
            replica_ip = container_ip(ssh, REPLICA)
            mysql_ip = container_ip(ssh, 'roamly-cloud-mysql-1')
            with ExitStack() as stack:
                primary_port = stack.enter_context(forward(ssh, primary_ip, 8080))
                replica_port = stack.enter_context(forward(ssh, replica_ip, 8080))
                mysql_port = stack.enter_context(forward(ssh, mysql_ip, 3306))
                with pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_merchant',
                        password=env['MERCHANT_DB_PASSWORD'], database='roamly_merchant',
                        charset='utf8mb4', autocommit=True) as merchant_db, \
                     pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_platform',
                        password=env['PLATFORM_DB_PASSWORD'], database='roamly_platform',
                        charset='utf8mb4', autocommit=True) as platform_db:
                    suffix = f'{secrets.randbelow(100_000_000):08d}'
                    hours = json.dumps([{'dayOfWeek': day, 'closed': False,
                        'periods': [{'open': '09:00', 'close': '21:00'}]} for day in
                        ('MONDAY','TUESDAY','WEDNESDAY','THURSDAY','FRIDAY','SATURDAY','SUNDAY')],
                        separators=(',', ':'))
                    shops = fixture_shop_ids
                    with merchant_db.cursor() as cursor:
                        for index in range(2):
                            source = 9_500_000_000 + secrets.randbelow(400_000_000)
                            cursor.execute("""
                                INSERT INTO shop(name,type_id,city_code,district_code,images,area,address,x,y,
                                  avg_price,sold,comments,score,open_hours,status,source_application_id,
                                  business_hours_json,activated_at,version)
                                VALUES(%s,101,'330100','330106','','实时验收','实时验收地址',120.1,30.2,
                                  80,0,0,50,'09:00-21:00','ACTIVE',%s,%s,CURRENT_TIMESTAMP,0)
                                """, (f'实时验收门店{index}-{suffix}', source, hours))
                            shops.append(cursor.lastrowid)
                        phones = ['130' + suffix, '131' + suffix, '132' + suffix]
                        rows = [(phones[0], '同店主实例', shops[0], 'ACTIVE'),
                            (phones[1], '异店隔离', shops[1], 'ACTIVE'),
                            (phones[2], '停用握手', shops[0], 'ACTIVE')]
                        account_ids = fixture_account_ids
                        for phone, nickname, shop_id, status in rows:
                            cursor.execute("""
                                INSERT INTO merchant_account(phone,password_hash,nickname,role,status,shop_id,version)
                                VALUES(%s,%s,%s,'MANAGER',%s,%s,0)
                                """, (phone, PASSWORD_HASH, nickname + suffix, status, shop_id))
                            account_ids.append(cursor.lastrowid)

                    tokens = [request('POST', '/api/v1/merchant/auth/password-sessions',
                        {'phone': phone, 'password': PASSWORD})['data']['accessToken'] for phone in phones]
                    rejected_handshake(HOST, 18080, '/api/v1/merchant/ws')
                    cases.append('missing merchant bearer rejected')

                    compat = WebSocket(HOST, 18080, '/api/v1/merchant/ws', tokens[0])
                    sockets.append(compat)
                    connected = compat.receive_json()
                    if connected.get('type') != 'CONNECTED' or connected.get('shopId') != str(shops[0]) \
                            or not connected.get('occurredAt'):
                        raise AssertionError('Gateway CONNECTED payload differs from monolith')
                    compat.send_json({'type': 'PING'})
                    if compat.receive_json().get('type') != 'PONG':
                        raise AssertionError('Gateway PING/PONG protocol changed')
                    compat.close(); sockets.remove(compat)
                    direct = WebSocket(HOST, 18080, '/v1/merchant/ws', tokens[0])
                    sockets.append(direct)
                    if direct.receive_json().get('shopId') != str(shops[0]):
                        raise AssertionError('Direct-compatible WebSocket path changed')
                    direct.close(); sockets.remove(direct)
                    cases.extend(['api-compatible Gateway upgrade and CONNECTED passed',
                        'PING/PONG passed', 'direct-compatible Gateway path passed'])

                    with merchant_db.cursor() as cursor:
                        cursor.execute("""
                            UPDATE merchant_account SET status='DISABLED',disabled_source='ACCOUNT_GOVERNANCE',
                              disabled_reason='实时验收停用',disabled_at=CURRENT_TIMESTAMP
                            WHERE id=%s
                            """, (account_ids[2],))
                    rejected_handshake(HOST, 18080, '/api/v1/merchant/ws', tokens[2])
                    cases.append('disabled merchant session rejected at handshake')

                    primary = WebSocket('127.0.0.1', primary_port, '/v1/merchant/ws', tokens[0])
                    replica = WebSocket('127.0.0.1', replica_port, '/v1/merchant/ws', tokens[0])
                    other = WebSocket('127.0.0.1', primary_port, '/v1/merchant/ws', tokens[1])
                    sockets.extend([primary, replica, other])
                    for connection, shop_id in [(primary, shops[0]), (replica, shops[0]), (other, shops[1])]:
                        if connection.receive_json().get('shopId') != str(shop_id):
                            raise AssertionError('Platform instance registered an incorrect shop')
                    cases.append('same shop connected to two instances and other shop isolated')

                    event_id = 'merchant-ws-' + uuid.uuid4().hex
                    event = {'eventId': event_id, 'eventType': 'MERCHANT_REVIEWED',
                        'aggregateType': 'Shop', 'aggregateId': str(shops[0]), 'aggregateVersion': 1,
                        'occurredAt': '2026-10-15T04:00:00Z', 'traceId': event_id,
                        'producerService': 'roamly-merchant', 'payload': {'shopId': str(shops[0])}}
                    send_event(ssh, event)
                    expected = {'eventId': event_id, 'type': 'MERCHANT_REVIEWED',
                        'resourceId': str(shops[0]), 'shopId': str(shops[0]),
                        'requiredPermission': 'admin:merchant-application:review',
                        'occurredAt': '2026-10-15T12:00:00'}
                    if primary.receive_json() != expected or replica.receive_json() != expected:
                        raise AssertionError('Cross-instance merchant refresh payload changed')
                    other.assert_none(3)
                    def inbox_count():
                        with platform_db.cursor() as cursor:
                            cursor.execute("""
                                SELECT COUNT(*) FROM event_consumption
                                WHERE consumer_name='roamly-platform-realtime' AND event_id=%s
                                """, (event_id,))
                            return cursor.fetchone()[0]
                    if not wait_until(lambda: inbox_count() == 1):
                        raise AssertionError('Realtime Inbox row was not committed')
                    cases.extend(['primary received exact merchant refresh',
                        'replica received exact merchant refresh', 'other shop received no refresh',
                        'shared realtime Inbox contains one row'])

                    send_event(ssh, event)
                    primary.assert_none(4); replica.assert_none(4); other.assert_none(2)
                    if inbox_count() != 1:
                        raise AssertionError('Duplicate event changed Inbox cardinality')
                    cases.append('duplicate eventId suppressed on both merchant connections')

            request('GET', '/api/v1/merchant/ws', expected=404)
            request('GET', '/api/v1/merchant/ws/extra', expected=404)
            cases.append('non-upgrade and extra paths rejected')
            for name in ('roamly-cloud-platform-1', REPLICA, 'roamly-cloud-gateway-1'):
                logs = capture(ssh, f'docker logs --since 10m {name} 2>&1')
                if any(token in logs for token in tokens) or re.search(r'(?i)authorization\s*[:=]\s*bearer', logs):
                    raise AssertionError('Bounded logs contain a merchant token marker')
            cases.append('bounded logs contain no merchant token')
        finally:
            for connection in sockets:
                connection.close()
            for token in tokens:
                with suppress(Exception):
                    request('POST', '/api/v1/merchant/auth/logout', token=token, expected=204)
            if fixture_account_ids or fixture_shop_ids:
                mysql_ip = container_ip(ssh, 'roamly-cloud-mysql-1')
                with forward(ssh, mysql_ip, 3306) as cleanup_port, pymysql.connect(
                        host='127.0.0.1', port=cleanup_port, user='roamly_merchant',
                        password=env['MERCHANT_DB_PASSWORD'], database='roamly_merchant',
                        charset='utf8mb4', autocommit=False) as cleanup_db:
                    with cleanup_db.cursor() as cursor:
                        if fixture_account_ids:
                            placeholders = ','.join(['%s'] * len(fixture_account_ids))
                            cursor.execute('DELETE FROM merchant_account WHERE id IN ('
                                + placeholders + ')', fixture_account_ids)
                        if fixture_shop_ids:
                            placeholders = ','.join(['%s'] * len(fixture_shop_ids))
                            cursor.execute('DELETE FROM shop WHERE id IN (' + placeholders + ')',
                                fixture_shop_ids)
                    cleanup_db.commit()
            capture(ssh, f'docker rm -f {REPLICA} >/dev/null 2>&1 || true')

        wait_healthy(ssh, 'roamly-cloud-platform-1')
        wait_healthy(ssh, 'roamly-cloud-gateway-1')
        published = [line for line in capture(ssh,
            "docker ps --format '{{.Names}}|{{.Status}}|{{.Ports}}'").splitlines()
            if '0.0.0.0:' in line or '[::]:' in line]
        if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
                or '18080' not in published[0]:
            raise AssertionError('Unexpected host port exposure after WebSocket verification')
        cases.extend(['temporary replica removed', 'platform and Gateway healthy',
            'only Gateway 18080 published'])

        verified_at = datetime.now(timezone.utc).isoformat()
        platform = update_remote_json(ssh, 'platform-verified.json', lambda value: value.update(
            merchantWebSocketImplemented=True, merchantWebSocketVerified=True,
            merchantWebSocketVerifiedAt=verified_at,
            merchantWebSocketTransport='SIGNED_FEIGN_SIGNED_REDIS_PUBSUB',
            gatewayGitSha=gateway['gitSha']))
        gateway = update_remote_json(ssh, 'gateway-verified.json', lambda value: value.update(
            merchantWebSocketRouteImplemented=True, merchantWebSocketRouteVerified=True,
            merchantWebSocketRouteVerifiedAt=verified_at))

    evidence = {'verificationGitSha': verification_sha,
        'platformGitSha': platform['gitSha'], 'platformImageId': platform['imageId'],
        'gatewayGitSha': gateway['gitSha'], 'gatewayImageId': gateway['imageId'],
        'verifiedAt': verified_at,
        'transport': 'GATEWAY_WEBSOCKET_SIGNED_FEIGN_SIGNED_REDIS_PUBSUB_TWO_PLATFORM_INSTANCES',
        'cases': cases, 'allPassed': True, 'shopScoped': True,
        'twoPlatformInstancesVerified': True, 'duplicateLocalDeliverySuppressed': True,
        'singleInboxRowVerified': True, 'temporaryReplicaRemoved': True,
        'liveSessionInvalidationImplemented': False}
    (ROOT / 'docs/verification/merchant-websocket.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/platform-deployment.json').write_text(
        json.dumps(platform, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/gateway-deployment.json').write_text(
        json.dumps(gateway, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    realtime_path = ROOT / 'docs/verification/platform-realtime.json'
    realtime = json.loads(realtime_path.read_text(encoding='utf-8'))
    realtime.update(merchantWebSocketImplemented=True, merchantWebSocketVerifiedAt=verified_at,
        merchantWebSocketTransport='SIGNED_FEIGN_SIGNED_REDIS_PUBSUB')
    realtime_path.write_text(json.dumps(realtime, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(f'PASS: {len(cases)} merchant WebSocket checks completed.')


if __name__ == '__main__':
    main()
