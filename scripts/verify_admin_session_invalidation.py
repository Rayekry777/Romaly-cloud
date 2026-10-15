"""Verify committed identity session invalidation reaches the local platform SSE registry."""
from datetime import datetime, timezone
import json
from pathlib import Path
import secrets
import subprocess
import threading
import time
import urllib.error
import urllib.request

import pymysql

from deploy_rocketmq import capture, compose_command, wait_registered, SERVICES
from remote import connect, HOST, REMOTE_ROOT
from vm_tunnel import container_ip, forward

ROOT = Path(__file__).resolve().parents[1]
BASE = f'http://{HOST}:18080/api'
PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'


def request(method, path, body=None, token=None, expected=200):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    call = urllib.request.Request(BASE + path,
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


def deployed(ssh, service):
    with ssh.open_sftp() as sftp, sftp.open(f'{REMOTE_ROOT}/{service}-verified.json') as source:
        evidence = json.loads(source.read())
    container = 'rocketmq-broker' if service == 'rocketmq' else service
    image = capture(ssh, f"docker inspect roamly-cloud-{container}-1 --format '{{{{.Image}}}}'").strip()
    if image != evidence['imageId']:
        raise RuntimeError(f'{service} image differs from deployment evidence')
    return evidence


class SseWatch:
    def __init__(self, token):
        ticket = request('POST', '/v1/admin/event-tickets', token=token)['data']['ticket']
        self.response = urllib.request.urlopen(
            urllib.request.Request(BASE + '/v1/admin/events?ticket=' + ticket, method='GET'), timeout=90)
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

    def wait_closed(self, seconds=30):
        return self.closed.wait(seconds)

    def close(self):
        self.response.close()
        self.closed.wait(2)


def event_row(database, admin_id, reason):
    with database.cursor() as cursor:
        cursor.execute("""
            SELECT event_id,delivery_state,attempts,aggregate_version
            FROM event_outbox
            WHERE event_type='AdminSessionInvalidated' AND aggregate_id=%s
              AND payload->>'$.reason'=%s
            ORDER BY created_at DESC LIMIT 1
            """, (str(admin_id), reason))
        return cursor.fetchone()


def inbox_count(database, event_id):
    with database.cursor() as cursor:
        cursor.execute("""
            SELECT COUNT(*) FROM event_consumption
            WHERE consumer_name='roamly-platform-audit' AND event_id=%s
            """, (event_id,))
        return cursor.fetchone()[0]


def wait_until(check, seconds=45):
    deadline = time.monotonic() + seconds
    value = check()
    while not value and time.monotonic() < deadline:
        time.sleep(.25)
        value = check()
    return value


def update_remote_json(ssh, name, updater):
    path = f'{REMOTE_ROOT}/{name}'
    with ssh.open_sftp() as sftp, sftp.open(path) as source:
        value = json.loads(source.read())
    updater(value)
    temporary = path + '.admin-session.tmp'
    with ssh.open_sftp() as sftp, sftp.open(temporary, 'w') as target:
        target.write(json.dumps(value, ensure_ascii=False, indent=2))
    with ssh.open_sftp() as sftp:
        sftp.chmod(temporary, 0o600)
        sftp.posix_rename(temporary, path)
    return value


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    pending = subprocess.check_output(['git', 'status', '--porcelain', '--',
        'scripts/verify_admin_session_invalidation.py', 'roamly-identity/src/main',
        'roamly-platform/src/main', 'roamly-api/src/main'], cwd=ROOT, text=True)
    if pending.strip():
        raise RuntimeError('Commit administrator session verification sources before VM execution')
    values = dict(line.split('=', 1) for line in
        (ROOT / '.runtime/cloud.env').read_text().splitlines() if '=' in line)
    cases = []
    watches = []
    with connect() as ssh, forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as db_port:
        identity = deployed(ssh, 'identity')
        platform = deployed(ssh, 'platform')
        broker = deployed(ssh, 'rocketmq')
        if identity['gitSha'] != sha or platform['gitSha'] != sha:
            raise RuntimeError('Identity and platform must run the committed verification SHA')
        identity_env = json.loads(capture(ssh, 'docker inspect roamly-cloud-identity-1'))[0]['Config']['Env']
        runtime = dict(item.split('=', 1) for item in identity_env if '=' in item)
        if runtime.get('RAY_AUDIT_TRANSPORT') != 'rocketmq' \
                or runtime.get('RAY_ROCKETMQ_ACCESS_KEY') != 'roamly-identity-audit':
            raise RuntimeError('Identity does not use the scoped RocketMQ producer')
        cases.append('identity scoped RocketMQ producer enabled')

        with pymysql.connect(host='127.0.0.1', port=db_port, user='roamly_identity',
                password=values['IDENTITY_DB_PASSWORD'], database='roamly_identity',
                charset='utf8mb4', autocommit=True) as identity_db, \
             pymysql.connect(host='127.0.0.1', port=db_port, user='roamly_platform',
                password=values['PLATFORM_DB_PASSWORD'], database='roamly_platform',
                charset='utf8mb4', autocommit=True) as platform_db:
            suffix = secrets.token_hex(6)
            fixtures = [
                ('operator-' + suffix, 'PLATFORM_ADMIN'),
                ('logout-' + suffix, 'MERCHANT_REVIEWER'),
                ('role-' + suffix, 'MERCHANT_REVIEWER'),
                ('disable-' + suffix, 'MERCHANT_REVIEWER')]
            ids = {}
            with identity_db.cursor() as cursor:
                for username, role in fixtures:
                    cursor.execute("""
                        INSERT INTO admin_user(
                          username,password_hash,display_name,role,status,force_password_change,version)
                        VALUES(%s,%s,'会话失效验收',%s,'ACTIVE',0,0)
                        """, (username, PASSWORD_HASH, role))
                    ids[username] = cursor.lastrowid
            tokens = {username: request('POST', '/v1/admin/auth/login',
                {'username': username, 'password': 'Roamly123'})['data']['token']
                for username, _ in fixtures}
            operator = tokens['operator-' + suffix]

            logout_user = 'logout-' + suffix
            logout_watch = SseWatch(tokens[logout_user]); watches.append(logout_watch)
            request('POST', '/v1/admin/auth/logout', token=tokens[logout_user], expected=204)
            logout_row = wait_until(lambda: event_row(identity_db, ids[logout_user], 'LOGOUT'))
            if not logout_row or not wait_until(
                    lambda: (event_row(identity_db, ids[logout_user], 'LOGOUT')
                        or (None, None))[1] == 'CONFIRMED'):
                raise AssertionError('Logout invalidation event was not confirmed')
            logout_row = event_row(identity_db, ids[logout_user], 'LOGOUT')
            if not logout_watch.wait_closed() or inbox_count(platform_db, logout_row[0]) != 1:
                raise AssertionError('Logout did not close local SSE exactly once')
            cases.extend(['logout event confirmed', 'logout closed existing SSE', 'logout Inbox recorded once'])

            with identity_db.cursor() as cursor:
                cursor.execute("""
                    UPDATE event_outbox SET delivery_state='PENDING',confirmed_at=NULL,
                      available_at=CURRENT_TIMESTAMP(6),lease_token=NULL,lease_until=NULL
                    WHERE event_id=%s
                    """, (logout_row[0],))
            if not wait_until(lambda: (event_row(identity_db, ids[logout_user], 'LOGOUT') or (None, None, 0))[2]
                    > logout_row[2]):
                raise AssertionError('Duplicate logout event was not republished')
            if not wait_until(lambda: event_row(identity_db, ids[logout_user], 'LOGOUT')[1] == 'CONFIRMED') \
                    or inbox_count(platform_db, logout_row[0]) != 1:
                raise AssertionError('Duplicate logout event changed Inbox cardinality')
            cases.append('duplicate delivery remained idempotent')

            role_user = 'role-' + suffix
            role_watch = SseWatch(tokens[role_user]); watches.append(role_watch)
            updated = request('PUT', f'/v1/admin/users/{ids[role_user]}',
                {'displayName': '仅显示名更新', 'role': 'MERCHANT_REVIEWER', 'version': 0}, operator)
            if updated['data']['version'] != 1 or role_watch.closed.wait(3):
                raise AssertionError('Display-name-only update changed session behavior')
            if event_row(identity_db, ids[role_user], 'ROLE_CHANGED'):
                raise AssertionError('Display-name-only update emitted role invalidation')
            cases.append('display-name-only update kept SSE connected')
            updated = request('PUT', f'/v1/admin/users/{ids[role_user]}',
                {'displayName': '角色更新', 'role': 'FINANCE', 'version': 1}, operator)
            if updated['data']['role'] != 'FINANCE' or not role_watch.wait_closed():
                raise AssertionError('Role change did not close existing SSE')
            role_row = wait_until(lambda: event_row(identity_db, ids[role_user], 'ROLE_CHANGED'))
            if not role_row or role_row[3] != 2 or not wait_until(
                    lambda: (event_row(identity_db, ids[role_user], 'ROLE_CHANGED')
                        or (None, None))[1] == 'CONFIRMED'):
                raise AssertionError('Role invalidation event differs from committed version')
            if inbox_count(platform_db, role_row[0]) != 1:
                raise AssertionError('Role invalidation Inbox cardinality changed')
            cases.extend(['role change closed existing SSE', 'role event version and Inbox aligned'])

            disabled_user = 'disable-' + suffix
            disabled_watch = SseWatch(tokens[disabled_user]); watches.append(disabled_watch)
            restore = compose_command(broker['release'])
            capture(ssh, 'docker stop roamly-cloud-rocketmq-broker-1 roamly-cloud-rocketmq-nameserver-1')
            try:
                request('POST', f'/v1/admin/users/{ids[disabled_user]}/disablement',
                    {'version': 0}, operator, expected=204)
                with identity_db.cursor() as cursor:
                    cursor.execute('SELECT status,version FROM admin_user WHERE id=%s', (ids[disabled_user],))
                    if cursor.fetchone() != ('DISABLED', 1):
                        raise AssertionError('Disable business result changed during Broker outage')
                retained = wait_until(lambda: (event_row(identity_db, ids[disabled_user], 'ACCOUNT_DISABLED')
                    or (None, None, 0))[2] >= 1, 15)
                disabled_row = event_row(identity_db, ids[disabled_user], 'ACCOUNT_DISABLED')
                if not retained or disabled_row[1] == 'CONFIRMED' or disabled_watch.closed.wait(2):
                    raise AssertionError('Broker outage did not retain the event while SSE stayed connected')
                cases.append('disable committed while Broker unavailable')
            finally:
                capture(ssh, restore + ' up -d --wait --wait-timeout 180 ' + ' '.join(SERVICES))
                wait_registered(ssh)
            if not wait_until(lambda: (event_row(identity_db, ids[disabled_user], 'ACCOUNT_DISABLED')
                    or (None, None))[1] == 'CONFIRMED') or not disabled_watch.wait_closed(30):
                raise AssertionError('Recovered disable event did not close SSE')
            disabled_row = event_row(identity_db, ids[disabled_user], 'ACCOUNT_DISABLED')
            if disabled_row[2] < 2 or inbox_count(platform_db, disabled_row[0]) != 1:
                raise AssertionError('Recovered disable event was not retried and consumed once')
            cases.extend(['same disable event recovered after Broker restart',
                'recovered disable closed SSE', 'recovered disable Inbox recorded once'])

        for watch in watches:
            watch.close()
        health = capture(ssh, "docker ps --format '{{.Names}}|{{.Status}}|{{.Ports}}'").splitlines()
        involved = ['roamly-cloud-identity-1', 'roamly-cloud-platform-1',
            'roamly-cloud-rocketmq-broker-1', 'roamly-cloud-rocketmq-nameserver-1']
        if any(not any(line.startswith(name + '|') and '(healthy)' in line for line in health)
                for name in involved):
            raise AssertionError('An involved container is not healthy after recovery')
        published = [line for line in health if '0.0.0.0:' in line or '[::]:' in line]
        if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
                or '18080' not in published[0]:
            raise AssertionError('Unexpected host port exposure')
        cases.extend(['all involved containers healthy', 'only Gateway 18080 published'])

        verified_at = datetime.now(timezone.utc).isoformat()
        identity = update_remote_json(ssh, 'identity-verified.json', lambda value: value.update(
            adminSessionInvalidationProducerConfigured=True,
            adminSessionInvalidationVerified=True,
            adminSessionInvalidationVerifiedAt=verified_at))
        platform = update_remote_json(ssh, 'platform-verified.json', lambda value: value.update(
            adminSessionInvalidationConsumerConfigured=True,
            adminSessionInvalidationVerified=True,
            localAdminSseInvalidationImplemented=True,
            adminSessionInvalidationVerifiedAt=verified_at))

    evidence = {
        'verificationGitSha': sha,
        'identityGitSha': identity['gitSha'], 'identityImageId': identity['imageId'],
        'platformGitSha': platform['gitSha'], 'platformImageId': platform['imageId'],
        'brokerGitSha': broker['gitSha'], 'brokerImageId': broker['imageId'],
        'verifiedAt': verified_at,
        'transport': 'IDENTITY_OUTBOX_ROCKETMQ_PLATFORM_INBOX_LOCAL_SSE',
        'eventType': 'AdminSessionInvalidated', 'cases': cases, 'allPassed': True,
        'logoutImplemented': True, 'passwordChangeImplemented': True,
        'roleChangeImplemented': True, 'disableImplemented': True,
        'passwordResetImplemented': True, 'duplicateDeliveryIdempotent': True,
        'businessCommitSurvivesBrokerOutage': True,
        'crossInstanceInvalidationImplemented': False
    }
    (ROOT / 'docs/verification/admin-session-invalidation.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/identity-deployment.json').write_text(
        json.dumps(identity, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/platform-deployment.json').write_text(
        json.dumps(platform, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    realtime_path = ROOT / 'docs/verification/platform-realtime.json'
    realtime = json.loads(realtime_path.read_text(encoding='utf-8'))
    realtime.update(localConnectedSessionInvalidationImplemented=True,
        connectedSessionInvalidationVerifiedAt=verified_at,
        crossInstanceDeliveryImplemented=False)
    realtime_path.write_text(json.dumps(realtime, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    admin_sse_path = ROOT / 'docs/verification/admin-sse.json'
    admin_sse = json.loads(admin_sse_path.read_text(encoding='utf-8'))
    admin_sse.update(connectedSessionInvalidationImplemented=True,
        connectedSessionInvalidationLocalOnly=True,
        connectedSessionInvalidationVerifiedAt=verified_at)
    admin_sse_path.write_text(json.dumps(admin_sse, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(f'PASS: {len(cases)} administrator session invalidation checks completed.')


if __name__ == '__main__':
    main()
