"""Verify the deployed administrator one-time ticket and SSE handshake without recording credentials."""
from datetime import datetime, timezone
import json
from pathlib import Path
import secrets
import shlex
import time
import urllib.error
import urllib.request

import pymysql

from remote import connect, HOST, REMOTE_ROOT
from vm_tunnel import container_ip, forward

ROOT = Path(__file__).resolve().parents[1]
BASE = f'http://{HOST}:18080/api'
PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'


def request(method, path, body=None, token=None, expected=200):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    req = urllib.request.Request(BASE + path,
        data=None if body is None else json.dumps(body).encode(), headers=headers, method=method)
    try:
        response = urllib.request.urlopen(req, timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        if response.status != expected:
            raise AssertionError(f'{method} {path}: expected {expected}, got {response.status}')
        return json.loads(raw) if raw else None


def issue(token):
    value = request('POST', '/v1/admin/event-tickets', token=token)['data']
    assert set(value) == {'ticket', 'expiresAt'}
    assert len(value['ticket']) == 32 and all(c in '0123456789abcdef' for c in value['ticket'])
    expires = datetime.fromisoformat(value['expiresAt'])
    remaining = (expires - datetime.now().astimezone().replace(tzinfo=None)).total_seconds()
    assert 20 <= remaining <= 35
    return value['ticket']


def redis_value_and_ttl(ssh, ticket, database=2):
    assert len(ticket) == 32 and all(c in '0123456789abcdef' for c in ticket)
    key = 'roamly:platform:event-ticket:' + ticket
    command = ("docker exec roamly-cloud-redis-1 sh -c "
        + shlex.quote(f'REDISCLI_AUTH="$REDIS_PASSWORD" redis-cli -n {database} --raw GET {key}; '
                      f'REDISCLI_AUTH="$REDIS_PASSWORD" redis-cli -n {database} --raw TTL {key}'))
    _, out, _ = ssh.exec_command(command)
    lines = out.read().decode().splitlines()
    if out.channel.recv_exit_status() != 0 or len(lines) != 2:
        raise RuntimeError('Unable to inspect isolated realtime ticket storage')
    return lines[0], int(lines[1])


def connect_sse(ticket):
    req = urllib.request.Request(BASE + '/v1/admin/events?ticket=' + ticket, method='GET')
    response = urllib.request.urlopen(req, timeout=20)
    try:
        assert response.status == 200
        assert response.headers.get_content_type() == 'text/event-stream'
        first = response.readline().decode().strip()
        second = response.readline().decode().strip()
        assert first == 'event:connected'
        assert json.loads(second.removeprefix('data:')) == {'type': 'CONNECTED'}
    finally:
        response.close()


def deployed(ssh, service):
    with ssh.open_sftp() as sftp, sftp.open(f'{REMOTE_ROOT}/{service}-verified.json') as source:
        evidence = json.loads(source.read())
    _, out, _ = ssh.exec_command(f"docker inspect roamly-cloud-{service}-1 --format '{{{{.Image}}}}'")
    image = out.read().decode().strip()
    assert out.channel.recv_exit_status() == 0 and image == evidence['imageId']
    return evidence


if __name__ == '__main__':
    env = dict(line.split('=', 1) for line in (ROOT / '.runtime/cloud.env').read_text().splitlines() if '=' in line)
    cases = []
    with connect() as ssh, forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as db_port:
        identity = deployed(ssh, 'identity')
        platform = deployed(ssh, 'platform')
        with pymysql.connect(host='127.0.0.1', port=db_port, user='roamly_identity',
                password=env['IDENTITY_DB_PASSWORD'], database='roamly_identity',
                charset='utf8mb4', autocommit=True) as db:
            suffix = secrets.token_hex(8)
            active = 'sse-active-' + suffix
            forced = 'sse-forced-' + suffix
            expiring = 'sse-expiring-' + suffix
            with db.cursor() as cursor:
                for username, force in [(active, 0), (forced, 1), (expiring, 0)]:
                    cursor.execute('INSERT INTO admin_user(username,password_hash,display_name,role,status,force_password_change,version) '
                        "VALUES(%s,%s,'SSE验收','PLATFORM_ADMIN','ACTIVE',%s,0)",
                        (username, PASSWORD_HASH, force))
                cursor.execute('SELECT id FROM admin_user WHERE username=%s', (active,))
                active_id = str(cursor.fetchone()[0])

            active_token = request('POST', '/v1/admin/auth/login',
                {'username': active, 'password': 'Roamly123'})['data']['token']
            forced_token = request('POST', '/v1/admin/auth/login',
                {'username': forced, 'password': 'Roamly123'})['data']['token']
            expiring_token = request('POST', '/v1/admin/auth/login',
                {'username': expiring, 'password': 'Roamly123'})['data']['token']

            assert request('POST', '/v1/admin/event-tickets', expected=401)['code'] == 'UNAUTHORIZED'
            cases.append('anonymous ticket issuance rejected')
            assert request('POST', '/v1/admin/event-tickets', token=forced_token,
                           expected=403)['code'] == 'PASSWORD_CHANGE_REQUIRED'
            cases.append('forced-password administrator rejected')

            ticket = issue(active_token)
            stored, ttl = redis_value_and_ttl(ssh, ticket)
            assert stored == active_id and 0 < ttl <= 30
            assert redis_value_and_ttl(ssh, ticket, 0) == ('', -2)
            cases.extend(['ticket shape and expiry aligned', 'Redis DB2 isolated',
                          'ticket stores only administrator identifier'])
            connect_sse(ticket)
            cases.append('connected SSE frame received')
            assert request('GET', '/v1/admin/events?ticket=' + ticket,
                           expected=403)['code'] == 'EVENT_TICKET_INVALID'
            cases.append('ticket atomically consumed once')
            assert request('GET', '/v1/admin/events?ticket=bad', expected=400)['code'] == 'VALIDATION_FAILED'
            cases.append('malformed ticket rejected')

            disabled_ticket = issue(active_token)
            with db.cursor() as cursor:
                cursor.execute("UPDATE admin_user SET status='DISABLED' WHERE username=%s", (active,))
            assert request('GET', '/v1/admin/events?ticket=' + disabled_ticket,
                           expected=401)['code'] == 'UNAUTHORIZED'
            assert redis_value_and_ttl(ssh, disabled_ticket) == ('', -2)
            cases.append('disabled administrator rechecked after consume')

            expiring_ticket = issue(expiring_token)
            time.sleep(31)
            assert request('GET', '/v1/admin/events?ticket=' + expiring_ticket,
                           expected=403)['code'] == 'EVENT_TICKET_INVALID'
            cases.append('expired ticket rejected')

        try:
            response = urllib.request.urlopen(f'http://{HOST}:18080/internal/v1/admins/1/authority', timeout=10)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            assert response.status == 404
        cases.append('internal authority path blocked by Gateway')

        with forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080) as platform_port:
            with urllib.request.urlopen(f'http://127.0.0.1:{platform_port}/v3/api-docs', timeout=20) as response:
                document = json.load(response)
        ticket_op = document['paths']['/v1/admin/event-tickets']['post']
        event_op = document['paths']['/v1/admin/events']['get']
        assert ticket_op['operationId'] == 'RealtimeEventController_ticket'
        assert ticket_op.get('security') == [{'BearerAuth': []}]
        assert event_op['operationId'] == 'RealtimeEventController_events'
        assert event_op.get('security') == []
        assert set(ticket_op['responses']) == {'200', '401', '403', '500', '503'}
        assert set(event_op['responses']) == {'200', '400', '401', '403', '500', '503'}
        cases.append('deployed OpenAPI and security aligned')

        _, out, _ = ssh.exec_command("docker ps --format '{{.Names}}|{{.Ports}}'")
        ports = out.read().decode().splitlines()
        assert out.channel.recv_exit_status() == 0
        published = [line for line in ports if '0.0.0.0:' in line or '[::]:' in line]
        assert len(published) == 1 and published[0].startswith('roamly-cloud-gateway-1|') and '18080' in published[0]
        cases.append('only Gateway 18080 published')

    evidence = {
        'gitSha': platform['gitSha'], 'platformImageId': platform['imageId'],
        'identityGitSha': identity['gitSha'], 'identityImageId': identity['imageId'],
        'verifiedAt': datetime.now(timezone.utc).isoformat(),
        'transport': 'VM_GATEWAY_NACOS_FEIGN_REDIS_SSE', 'cases': cases,
        'allPassed': True, 'ticketTtlSeconds': 30, 'redisDatabase': 2,
        'ticketValueContainsOnlyAdminId': True, 'sensitiveDataStored': False,
        'businessEventBroadcastImplemented': False,
        'rocketMqRealtimeConsumerImplemented': False,
        'crossInstanceDeliveryImplemented': False,
        'connectedSessionInvalidationImplemented': False,
        'merchantWebSocketImplemented': False
    }
    (ROOT / 'docs/verification/admin-sse.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    deployment_updates = {
        'adminEventTicketImplemented': True,
        'adminSseHandshakeImplemented': True,
        'adminSseVerificationChecks': len(cases),
        'adminSseVerifiedAt': evidence['verifiedAt'],
        'businessRealtimeBroadcastImplemented': False,
        'merchantWebSocketImplemented': False
    }
    identity_updates = {
        'adminAuthorityByIdImplemented': True,
        'adminAuthorityByIdVerified': True,
        'adminAuthorityByIdVerifiedAt': evidence['verifiedAt']
    }
    with connect() as ssh, ssh.open_sftp() as sftp:
        for service, expected, updates in [
                ('platform', platform, deployment_updates),
                ('identity', identity, identity_updates)]:
            path = f'{REMOTE_ROOT}/{service}-verified.json'
            with sftp.open(path) as source:
                current = json.loads(source.read())
            assert current['gitSha'] == expected['gitSha'] and current['imageId'] == expected['imageId']
            current.update(updates)
            temporary = path + '.admin-sse.tmp'
            with sftp.open(temporary, 'w') as target:
                target.write(json.dumps(current, indent=2))
            sftp.chmod(temporary, 0o600)
            sftp.posix_rename(temporary, path)
            local_path = ROOT / 'docs/verification' / f'{service}-deployment.json'
            local_path.write_text(json.dumps(current, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(f'PASS: {len(cases)} deployed administrator ticket/SSE checks completed.')
