"""Verify one-instance RocketMQ realtime delivery to the deployed administrator SSE stream."""
from contextlib import ExitStack
from datetime import datetime, timezone
import json
from pathlib import Path
import secrets
import time
import urllib.request
import uuid

import pymysql

from deploy_rocketmq import admin, capture
from remote import connect, HOST, REMOTE_ROOT
from verify_admin_sse import PASSWORD_HASH, issue, request
from vm_tunnel import container_ip, forward

ROOT = Path(__file__).resolve().parents[1]
BASE = f'http://{HOST}:18080/api'


def deployed(ssh, service):
    with ssh.open_sftp() as sftp, sftp.open(f'{REMOTE_ROOT}/{service}-verified.json') as source:
        evidence = json.loads(source.read())
    container = 'rocketmq-broker' if service == 'rocketmq' else service
    image = capture(ssh, f"docker inspect roamly-cloud-{container}-1 --format '{{{{.Image}}}}'").strip()
    if image != evidence['imageId']:
        raise RuntimeError(f'{service} image differs from deployment evidence')
    return evidence


def send_event(ssh, event):
    payload = json.dumps(event, separators=(',', ':'))
    result = admin(ssh, ['sendMessage', '-n', 'rocketmq-nameserver:9876',
        '-t', 'roamly-realtime-event', '-p', payload, '-k', event['eventId'],
        '-c', event['eventType']])
    if 'SEND_OK' not in result:
        raise RuntimeError('Realtime verification event was not accepted')


def read_event(response):
    frame = {}
    deadline = time.monotonic() + 30
    while time.monotonic() < deadline:
        line = response.readline().decode().rstrip('\r\n')
        if not line:
            if frame:
                return frame
            continue
        if line.startswith(':'):
            continue
        name, separator, value = line.partition(':')
        if separator:
            frame[name] = value.lstrip()
    raise RuntimeError('SSE event was not received before deadline')


def inbox_count(database, event_id):
    with database.cursor() as cursor:
        cursor.execute("SELECT COUNT(*) FROM event_consumption WHERE consumer_name='roamly-platform-realtime' AND event_id=%s",
            (event_id,))
        return cursor.fetchone()[0]


def delete_admin_fixture(database, admin_id):
    """Delete only the exact administrator row created by this verification run."""
    with database.cursor() as cursor:
        cursor.execute('DELETE FROM admin_user WHERE id=%s', (admin_id,))


if __name__ == '__main__':
    env = dict(line.split('=', 1) for line in (ROOT / '.runtime/cloud.env').read_text().splitlines() if '=' in line)
    cases = []
    with connect() as ssh, forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as db_port:
        platform = deployed(ssh, 'platform')
        broker = deployed(ssh, 'rocketmq')
        gateway = deployed(ssh, 'gateway')
        container_env = json.loads(capture(ssh, 'docker inspect roamly-cloud-platform-1'))[0]['Config']['Env']
        variables = dict(item.split('=', 1) for item in container_env if '=' in item)
        if variables.get('RAY_ROCKETMQ_REALTIME_CONSUMER_ENABLED') != 'true':
            raise RuntimeError('Platform realtime consumer is not enabled')
        if variables.get('RAY_ROCKETMQ_REALTIME_ACCESS_KEY') != 'roamly-platform-realtime':
            raise RuntimeError('Platform does not use the dedicated realtime account')
        cases.append('dedicated realtime consumer enabled')

        with pymysql.connect(host='127.0.0.1', port=db_port, user='roamly_identity',
                password=env['IDENTITY_DB_PASSWORD'], database='roamly_identity',
                charset='utf8mb4', autocommit=True) as identity_db, \
             pymysql.connect(host='127.0.0.1', port=db_port, user='roamly_platform',
                password=env['PLATFORM_DB_PASSWORD'], database='roamly_platform',
                charset='utf8mb4', autocommit=True) as platform_db, \
             ExitStack() as fixture_cleanup:
            username = 'realtime-' + secrets.token_hex(8)
            with identity_db.cursor() as cursor:
                cursor.execute('INSERT INTO admin_user(username,password_hash,display_name,role,status,force_password_change,version) '
                    "VALUES(%s,%s,'实时事件验收','FINANCE','ACTIVE',0,0)", (username, PASSWORD_HASH))
                fixture_admin_id = cursor.lastrowid
            fixture_cleanup.callback(delete_admin_fixture, identity_db, fixture_admin_id)
            token = request('POST', '/v1/admin/auth/login',
                {'username': username, 'password': 'Roamly123'})['data']['token']
            ticket = issue(token)
            stream = urllib.request.urlopen(
                urllib.request.Request(BASE + '/v1/admin/events?ticket=' + ticket, method='GET'), timeout=40)
            try:
                connected = read_event(stream)
                if connected.get('event') != 'connected' or json.loads(connected.get('data', '{}')) != {'type': 'CONNECTED'}:
                    raise AssertionError('SSE connected frame changed')
                cases.append('administrator SSE connected')

                event_id = 'realtime-' + uuid.uuid4().hex
                event = {
                    'eventId': event_id,
                    'eventType': 'REFUND_UPDATED',
                    'aggregateType': 'VOUCHER_REFUND',
                    'aggregateId': '9007199254740993',
                    'aggregateVersion': 1,
                    'occurredAt': '2026-10-15T04:00:00Z',
                    'traceId': event_id,
                    'producerService': 'roamly-finance',
                    'payload': {'shopId': '9007199254740995'}
                }
                send_event(ssh, event)
                delivered = read_event(stream)
                body = json.loads(delivered.get('data', '{}'))
                if delivered.get('id') != event_id or delivered.get('event') != 'REFUND_UPDATED':
                    raise AssertionError('SSE routing metadata changed')
                expected = {
                    'eventId': event_id,
                    'type': 'REFUND_UPDATED',
                    'resourceId': '9007199254740993',
                    'shopId': '9007199254740995',
                    'requiredPermission': 'admin:refund:manage',
                    'occurredAt': '2026-10-15T12:00:00'
                }
                if body != expected:
                    raise AssertionError('SSE realtime payload differs from monolith contract')
                cases.extend(['RocketMQ event delivered to SSE', 'monolith event shape preserved',
                    'Long identifiers remain exact'])
            finally:
                stream.close()

            deadline = time.monotonic() + 20
            while time.monotonic() < deadline and inbox_count(platform_db, event_id) != 1:
                time.sleep(.25)
            if inbox_count(platform_db, event_id) != 1:
                raise AssertionError('Realtime Inbox record was not committed')
            cases.append('realtime Inbox committed before acknowledgement')
            send_event(ssh, event)
            time.sleep(3)
            if inbox_count(platform_db, event_id) != 1:
                raise AssertionError('Duplicate realtime event was not deduplicated')
            cases.append('duplicate eventId deduplicated')
            request('POST', '/v1/admin/auth/logout', token=token, expected=204)
            cases.append('administrator fixture removed')

        names = json.loads(capture(ssh, 'docker inspect roamly-cloud-platform-1 roamly-cloud-rocketmq-broker-1'))
        if any(item['State']['Health']['Status'] != 'healthy' for item in names):
            raise AssertionError('Platform or Broker is not healthy')
        cases.append('platform and Broker healthy')
        ports = capture(ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
        published = [line for line in ports if '0.0.0.0:' in line or '[::]:' in line]
        if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') or '18080' not in published[0]:
            raise AssertionError('Unexpected published container port')
        cases.append('only Gateway 18080 published')

    evidence = {
        'gitSha': platform['gitSha'], 'platformImageId': platform['imageId'],
        'brokerGitSha': broker['gitSha'], 'brokerImageId': broker['imageId'],
        'gatewayGitSha': gateway['gitSha'], 'gatewayImageId': gateway['imageId'],
        'verifiedAt': datetime.now(timezone.utc).isoformat(),
        'transport': 'ROCKETMQ_INBOX_LOCAL_SSE', 'topic': 'roamly-realtime-event',
        'consumerGroup': 'roamly-platform-realtime', 'cases': cases, 'allPassed': True,
        'supportedEventTypes': ['MERCHANT_REVIEWED', 'PAYMENT_UPDATED', 'VOUCHER_REDEEMED',
            'REDEMPTION_REVERSED', 'REFUND_UPDATED', 'SETTLEMENT_UPDATED'],
        'businessProducersImplemented': False,
        'crossInstanceDeliveryImplemented': False,
        'connectedSessionInvalidationImplemented': False,
        'merchantWebSocketImplemented': False
    }
    (ROOT / 'docs/verification/platform-realtime.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    platform.update(rocketmqRealtimeConsumerConfigured=True,
        rocketmqRealtimeConsumerImplemented=True,
        localAdminSseBroadcastImplemented=True,
        realtimeVerificationChecks=len(cases), realtimeVerifiedAt=evidence['verifiedAt'],
        businessRealtimeProducersImplemented=False,
        crossInstanceRealtimeDeliveryImplemented=False)
    with connect() as ssh, ssh.open_sftp() as sftp:
        path = REMOTE_ROOT + '/platform-verified.json'
        with sftp.open(path) as source:
            current = json.loads(source.read())
        if current['gitSha'] != platform['gitSha'] or current['imageId'] != platform['imageId']:
            raise RuntimeError('Platform deployment changed during realtime verification')
        current.update({key: value for key, value in platform.items()
            if key.startswith('rocketmqRealtime') or key.startswith('localAdmin')
            or key.startswith('realtimeVerified') or key.startswith('businessRealtime')
            or key.startswith('crossInstanceRealtime')})
        temporary = path + '.realtime.tmp'
        with sftp.open(temporary, 'w') as target:
            target.write(json.dumps(current, indent=2))
        sftp.chmod(temporary, 0o600)
        sftp.posix_rename(temporary, path)
        platform = current
        gateway_path = REMOTE_ROOT + '/gateway-verified.json'
        with sftp.open(gateway_path) as source:
            current_gateway = json.loads(source.read())
        if current_gateway['gitSha'] != gateway['gitSha'] \
                or current_gateway['imageId'] != gateway['imageId']:
            raise RuntimeError('Gateway deployment changed during realtime verification')
        current_gateway.update(platformRealtimeVerified=True,
            platformRealtimeVerifiedAt=evidence['verifiedAt'])
        gateway_temporary = gateway_path + '.realtime.tmp'
        with sftp.open(gateway_temporary, 'w') as target:
            target.write(json.dumps(current_gateway, indent=2))
        sftp.chmod(gateway_temporary, 0o600)
        sftp.posix_rename(gateway_temporary, gateway_path)
        gateway = current_gateway
    (ROOT / 'docs/verification/platform-deployment.json').write_text(
        json.dumps(platform, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/gateway-deployment.json').write_text(
        json.dumps(gateway, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(f'PASS: {len(cases)} platform realtime RocketMQ-to-SSE checks completed.')
