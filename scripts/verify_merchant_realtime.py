"""Verify real merchant review/governance Outbox delivery through RocketMQ to administrator SSE."""
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import secrets
import subprocess
import time
import urllib.error
import urllib.request

import pymysql

from deploy_rocketmq import capture, compose_command, wait_registered, SERVICES
from remote import connect, HOST, REMOTE_ROOT
from verify_platform_realtime import read_event
from vm_tunnel import container_ip, forward

ROOT = Path(__file__).resolve().parents[1]
BASE = f'http://{HOST}:18080/api'
PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'


def request(method, path, body=None, token=None, expected=200, headers=None):
    values = {'Content-Type': 'application/json', **(headers or {})}
    if token:
        values['Authorization'] = 'Bearer ' + token
    call = urllib.request.Request(BASE + path,
        data=None if body is None else json.dumps(body).encode(), headers=values, method=method)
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


def event_id(aggregate_type, aggregate_id, key):
    value = f'MERCHANT_REVIEWED\n{aggregate_type}\n{aggregate_id}\n{key}'
    return hashlib.sha256(value.encode()).hexdigest()


def outbox(database, expected_id):
    with database.cursor() as cursor:
        cursor.execute("""
            SELECT event_type,aggregate_type,aggregate_id,aggregate_version,topic,payload,
                   delivery_state,attempts,confirmed_at
            FROM event_outbox WHERE event_id=%s
            """, (expected_id,))
        return cursor.fetchone()


def inbox_count(database, expected_id):
    with database.cursor() as cursor:
        cursor.execute("""
            SELECT COUNT(*) FROM event_consumption
            WHERE consumer_name='roamly-platform-realtime' AND event_id=%s
            """, (expected_id,))
        return cursor.fetchone()[0]


def wait_until(check, seconds=30):
    deadline = time.monotonic() + seconds
    value = check()
    while not value and time.monotonic() < deadline:
        time.sleep(.25)
        value = check()
    return value


def assert_frame(frame, expected_id, resource_id, shop_id):
    body = json.loads(frame.get('data', '{}'))
    if frame.get('id') != expected_id or frame.get('event') != 'MERCHANT_REVIEWED':
        raise AssertionError('Merchant realtime SSE routing metadata changed')
    expected = {
        'eventId': expected_id,
        'type': 'MERCHANT_REVIEWED',
        'resourceId': str(resource_id),
        'shopId': None if shop_id is None else str(shop_id),
        'requiredPermission': 'admin:merchant-application:review'
    }
    if {key: body.get(key) for key in expected} != expected or not body.get('occurredAt'):
        raise AssertionError('Merchant realtime SSE payload differs from monolith contract')


def update_remote_json(ssh, name, updater):
    path = f'{REMOTE_ROOT}/{name}'
    with ssh.open_sftp() as sftp, sftp.open(path) as source:
        value = json.loads(source.read())
    updater(value)
    temporary = path + '.merchant-realtime.tmp'
    with ssh.open_sftp() as sftp, sftp.open(temporary, 'w') as target:
        target.write(json.dumps(value, ensure_ascii=False, indent=2))
    with ssh.open_sftp() as sftp:
        sftp.chmod(temporary, 0o600)
        sftp.posix_rename(temporary, path)
    return value


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    pending = subprocess.check_output(['git', 'status', '--porcelain', '--',
        'scripts/verify_merchant_realtime.py', 'roamly-merchant/src/main',
        'roamly-infrastructure/src/main'], cwd=ROOT, text=True)
    if pending.strip():
        raise RuntimeError('Commit merchant realtime verification sources before VM execution')
    env = dict(line.split('=', 1) for line in
        (ROOT / '.runtime/cloud.env').read_text().splitlines() if '=' in line)
    cases = []
    with connect() as ssh, forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as db_port:
        merchant = deployed(ssh, 'merchant')
        platform = deployed(ssh, 'platform')
        broker = deployed(ssh, 'rocketmq')
        if merchant['gitSha'] != '6888637b8e78b2799ac7adcf5d8908f0004f7770':
            raise RuntimeError('Unexpected merchant deployment; update the expected verified source SHA')
        merchant_env = json.loads(capture(ssh, 'docker inspect roamly-cloud-merchant-1'))[0]['Config']['Env']
        variables = dict(item.split('=', 1) for item in merchant_env if '=' in item)
        if variables.get('RAY_REALTIME_TRANSPORT') != 'rocketmq' \
                or variables.get('RAY_ROCKETMQ_REALTIME_ACCESS_KEY') != 'roamly-merchant-realtime':
            raise RuntimeError('Merchant does not use the dedicated realtime producer account')
        cases.append('dedicated merchant realtime producer enabled')

        with pymysql.connect(host='127.0.0.1', port=db_port, user='roamly_identity',
                password=env['IDENTITY_DB_PASSWORD'], database='roamly_identity',
                charset='utf8mb4', autocommit=True) as identity_db, \
             pymysql.connect(host='127.0.0.1', port=db_port, user='roamly_merchant',
                password=env['MERCHANT_DB_PASSWORD'], database='roamly_merchant',
                charset='utf8mb4', autocommit=True) as merchant_db, \
             pymysql.connect(host='127.0.0.1', port=db_port, user='roamly_platform',
                password=env['PLATFORM_DB_PASSWORD'], database='roamly_platform',
                charset='utf8mb4', autocommit=True) as platform_db:
            suffix = secrets.token_hex(6)
            reviewer_username = 'merchant-realtime-' + suffix
            with identity_db.cursor() as cursor:
                cursor.execute("""
                    INSERT INTO admin_user(
                      username,password_hash,display_name,role,status,force_password_change,version)
                    VALUES(%s,%s,'商户实时验收','MERCHANT_REVIEWER','ACTIVE',0,0)
                    """, (reviewer_username, PASSWORD_HASH))
            with merchant_db.cursor() as cursor:
                cursor.execute("""
                    INSERT INTO merchant_account(phone,password_hash,nickname,role,status,version)
                    VALUES(%s,%s,'实时驳回验收','VISITOR','PENDING',1)
                    """, ('136' + f'{secrets.randbelow(100_000_000):08d}', PASSWORD_HASH))
                account_id = cursor.lastrowid
                cursor.execute("""
                    INSERT INTO merchant_application(
                      merchant_account_id,status,submission_idempotency_key,submitted_at,version)
                    VALUES(%s,'PENDING',%s,CURRENT_TIMESTAMP,1)
                    """, (account_id, 'realtime-submit-' + suffix))
                application_id = cursor.lastrowid
                cursor.execute("""
                    INSERT INTO shop(name,type_id,city_code,district_code,images,area,address,x,y,
                      avg_price,sold,comments,score,open_hours,status,source_application_id,
                      business_hours_json,activated_at,version)
                    VALUES(%s,101,'330100','330106','','实时验收','实时验收地址',120.1,30.2,
                      80,0,0,0,'09:00-21:00','ACTIVE',%s,'[]',CURRENT_TIMESTAMP,0)
                    """, ('实时治理门店' + suffix, 8_000_000_000 + secrets.randbelow(900_000_000)))
                shop_id = cursor.lastrowid

            token = request('POST', '/v1/admin/auth/login',
                {'username': reviewer_username, 'password': 'Roamly123'})['data']['token']
            ticket = request('POST', '/v1/admin/event-tickets', token=token)['data']['ticket']
            stream = urllib.request.urlopen(
                urllib.request.Request(BASE + '/v1/admin/events?ticket=' + ticket, method='GET'), timeout=90)
            try:
                connected = read_event(stream)
                if connected.get('event') != 'connected':
                    raise AssertionError('SSE connected frame changed')
                cases.append('merchant reviewer SSE connected')

                rejection_key = 'merchant-realtime-reject-' + suffix
                rejection_event = event_id('MerchantApplication', application_id, rejection_key)
                rejected = request('POST', f'/v1/admin/merchant-applications/{application_id}/rejection',
                    {'version': 1, 'reason': '实时验收驳回'}, token, headers={'Idempotency-Key': rejection_key})
                if rejected['data']['status'] != 'REJECTED':
                    raise AssertionError('Merchant rejection business result changed')
                assert_frame(read_event(stream), rejection_event, application_id, None)
                if not wait_until(lambda: (outbox(merchant_db, rejection_event) or (None,) * 9)[6] == 'CONFIRMED'):
                    raise AssertionError('Application realtime Outbox was not confirmed')
                if inbox_count(platform_db, rejection_event) != 1:
                    raise AssertionError('Application realtime event was not consumed exactly once')
                row = outbox(merchant_db, rejection_event)
                payload = json.loads(row[5])
                if row[:5] != ('MERCHANT_REVIEWED', 'MerchantApplication', str(application_id), 2,
                        'roamly.realtime-event') or payload.get('shopId') is not None:
                    raise AssertionError('Application realtime Outbox differs from contract')
                replay = request('POST', f'/v1/admin/merchant-applications/{application_id}/rejection',
                    {'version': 1, 'reason': '实时验收驳回'}, token, headers={'Idempotency-Key': rejection_key})
                if replay['data'] != rejected['data']:
                    raise AssertionError('Application rejection replay changed result')
                with merchant_db.cursor() as cursor:
                    cursor.execute("SELECT COUNT(*) FROM event_outbox WHERE event_id=%s", (rejection_event,))
                    if cursor.fetchone()[0] != 1:
                        raise AssertionError('Application replay duplicated realtime event')
                cases.extend(['application rejection delivered to SSE',
                    'application null shop contract preserved', 'application replay did not duplicate event'])

                suspension_key = 'merchant-realtime-suspend-' + suffix
                suspension_event = event_id('Shop', shop_id, suspension_key)
                suspended = request('POST', f'/v1/admin/shops/{shop_id}/suspension',
                    {'version': 0, 'reason': '实时验收停用'}, token,
                    headers={'Idempotency-Key': suspension_key})
                if suspended['data']['status'] != 'SUSPENDED':
                    raise AssertionError('Shop suspension business result changed')
                assert_frame(read_event(stream), suspension_event, shop_id, shop_id)
                if not wait_until(lambda: (outbox(merchant_db, suspension_event) or (None,) * 9)[6] == 'CONFIRMED'):
                    raise AssertionError('Shop suspension realtime Outbox was not confirmed')
                if inbox_count(platform_db, suspension_event) != 1:
                    raise AssertionError('Shop suspension event was not consumed exactly once')
                request('POST', f'/v1/admin/shops/{shop_id}/suspension',
                    {'version': 0, 'reason': '实时验收停用'}, token,
                    headers={'Idempotency-Key': suspension_key})
                if inbox_count(platform_db, suspension_event) != 1:
                    raise AssertionError('Shop suspension replay duplicated Inbox record')
                cases.extend(['shop suspension delivered to SSE',
                    'shop resource and shopId contract preserved', 'shop replay deduplicated'])

                activation_key = 'merchant-realtime-activate-' + suffix
                activation_event = event_id('Shop', shop_id, activation_key)
                restore = compose_command(broker['release'])
                capture(ssh, 'docker stop roamly-cloud-rocketmq-broker-1 roamly-cloud-rocketmq-nameserver-1')
                try:
                    activated = request('POST', f'/v1/admin/shops/{shop_id}/activation',
                        {'version': 1, 'reason': '实时验收恢复'}, token,
                        headers={'Idempotency-Key': activation_key})
                    if activated['data']['status'] != 'ACTIVE':
                        raise AssertionError('Shop activation did not commit while Broker was unavailable')
                    retained = wait_until(lambda: (outbox(merchant_db, activation_event) or (None,) * 8)[7] >= 1,
                        seconds=15)
                    row = outbox(merchant_db, activation_event)
                    if not retained or row[6] == 'CONFIRMED' or inbox_count(platform_db, activation_event) != 0:
                        raise AssertionError('Broker outage did not retain the committed event for retry')
                    cases.append('business commit retained during Broker outage')
                finally:
                    capture(ssh, restore + ' up -d --wait --wait-timeout 180 ' + ' '.join(SERVICES))
                    wait_registered(ssh)

                if not wait_until(lambda: (outbox(merchant_db, activation_event) or (None,) * 9)[6] == 'CONFIRMED', 45):
                    raise AssertionError('Activation Outbox did not recover after Broker restart')
                if not wait_until(lambda: inbox_count(platform_db, activation_event) == 1, 30):
                    raise AssertionError('Recovered activation event did not reach platform Inbox')
                assert_frame(read_event(stream), activation_event, shop_id, shop_id)
                row = outbox(merchant_db, activation_event)
                if row[7] < 2:
                    raise AssertionError('Recovered activation did not reuse the failed Outbox row')
                cases.extend(['same event recovered after Broker restart',
                    'recovered event consumed exactly once', 'recovered event delivered to SSE'])
            finally:
                stream.close()
                request('POST', '/v1/admin/auth/logout', token=token, expected=204)

        inspected = json.loads(capture(ssh,
            'docker inspect roamly-cloud-merchant-1 roamly-cloud-platform-1 '
            'roamly-cloud-rocketmq-nameserver-1 roamly-cloud-rocketmq-broker-1'))
        if any(item['State']['Health']['Status'] != 'healthy' for item in inspected):
            raise AssertionError('Merchant, platform or RocketMQ is not healthy after recovery')
        ports = capture(ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
        published = [line for line in ports if '0.0.0.0:' in line or '[::]:' in line]
        if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
                or '18080' not in published[0]:
            raise AssertionError('Unexpected published container port')
        cases.extend(['all involved containers healthy', 'only Gateway 18080 published'])

        verified_at = datetime.now(timezone.utc).isoformat()
        def merchant_update(value):
            value.update(merchantRealtimeProducerConfigured=True,
                merchantRealtimeProducerImplemented=True,
                applicationReviewRealtimeRefreshImplemented=True,
                shopGovernanceRealtimeRefreshImplemented=True,
                realtimeBrokerRecoveryVerified=True,
                merchantRealtimeVerifiedAt=verified_at)
            value['notImplemented'] = [item for item in value.get('notImplemented', [])
                if item != 'phase 10 shop governance realtime refresh']
            if 'phase 10 other business realtime producers and cross-instance fanout' not in value['notImplemented']:
                value['notImplemented'].append('phase 10 other business realtime producers and cross-instance fanout')
        merchant = update_remote_json(ssh, 'merchant-verified.json', merchant_update)

        def platform_update(value):
            value.update(merchantRealtimeProducerImplemented=True,
                merchantRealtimeProducerVerifiedAt=verified_at,
                businessRealtimeProducersImplemented=False)
        platform = update_remote_json(ssh, 'platform-verified.json', platform_update)

    evidence = {
        'verificationGitSha': sha,
        'merchantGitSha': merchant['gitSha'],
        'merchantImageId': merchant['imageId'],
        'platformGitSha': platform['gitSha'],
        'platformImageId': platform['imageId'],
        'brokerGitSha': broker['gitSha'],
        'brokerImageId': broker['imageId'],
        'verifiedAt': verified_at,
        'transport': 'MERCHANT_OUTBOX_ROCKETMQ_PLATFORM_INBOX_LOCAL_SSE',
        'topic': 'roamly-realtime-event',
        'eventType': 'MERCHANT_REVIEWED',
        'cases': cases,
        'allPassed': True,
        'applicationReviewProducerImplemented': True,
        'shopGovernanceProducerImplemented': True,
        'businessCommitSurvivesBrokerOutage': True,
        'crossInstanceDeliveryImplemented': False,
        'xxlJobImplemented': False
    }
    (ROOT / 'docs/verification/merchant-realtime.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/merchant-reference.json').write_text(
        json.dumps(merchant, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/platform-deployment.json').write_text(
        json.dumps(platform, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    for name, field in [('merchant-application-review.json', 'realtimeRefreshImplemented'),
                        ('merchant-shop-governance.json', 'realtimeRefreshImplemented')]:
        path = ROOT / 'docs/verification' / name
        value = json.loads(path.read_text(encoding='utf-8'))
        value[field] = True
        value['realtimeVerification'] = 'docs/verification/merchant-realtime.json'
        value['realtimeVerifiedAt'] = verified_at
        path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    realtime_path = ROOT / 'docs/verification/platform-realtime.json'
    realtime = json.loads(realtime_path.read_text(encoding='utf-8'))
    realtime.update(merchantBusinessProducerImplemented=True,
        merchantBusinessProducerVerifiedAt=verified_at, businessProducersImplemented=False)
    realtime_path.write_text(json.dumps(realtime, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(f'PASS: {len(cases)} merchant business realtime checks completed.')


if __name__ == '__main__':
    main()
