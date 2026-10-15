"""Verify public review media and both recoverable commit windows on the test VM."""
import base64
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import secrets
import time
import urllib.error
import urllib.request
import uuid

from cryptography.hazmat.primitives import serialization
import pymysql

from merchant_avatar_scenarios import _png
from merchant_review_media_env import ensure_merchant_review_media_env
from remote import connect, HOST, REMOTE_ROOT
from verify_platform_review_media import _internal
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
GATEWAY = f'http://{HOST}:18080/api'
PREPARE = '/internal/v1/review-media/binding-preparations'


def request(method, path, expected=200, token=None, body=None, upload=None):
    headers = {}
    data = None
    if body is not None:
        data = json.dumps(body).encode()
        headers['Content-Type'] = 'application/json'
    if upload is not None:
        boundary = '----roamly' + secrets.token_hex(12)
        purpose, name, content = upload
        chunks = [
            f'--{boundary}\r\nContent-Disposition: form-data; name="purpose"\r\n\r\n{purpose}\r\n'.encode(),
            f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{name}"\r\n'
            'Content-Type: image/png\r\n\r\n'.encode(), content,
            f'\r\n--{boundary}--\r\n'.encode()
        ]
        data = b''.join(chunks)
        headers['Content-Type'] = f'multipart/form-data; boundary={boundary}'
    if token:
        headers['Authorization'] = 'Bearer ' + token
    try:
        response = urllib.request.urlopen(
            urllib.request.Request(GATEWAY + path, data=data, headers=headers, method=method), timeout=30)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        status = response.status
        content_type = response.headers.get('Content-Type', '')
    if status != expected:
        code = None
        if raw and content_type.startswith('application/json'):
            code = json.loads(raw).get('code')
        raise AssertionError(f'{method} {path}: expected {expected}, got {status}, code={code}')
    return json.loads(raw) if raw and content_type.startswith('application/json') else raw


def register():
    phone = '136' + f'{secrets.randbelow(100_000_000):08d}'
    request('POST', '/v1/auth/sms-codes', 204,
            body={'phone': phone, 'scene': 'REGISTRATION'})
    session = request('POST', '/v1/auth/registrations', body={
        'phone': phone, 'code': '123456', 'password': 'Review123',
        'confirmPassword': 'Review123'
    })
    token = session['data']['accessToken']
    profile = request('GET', '/v1/users/me', token=token)
    return token, int(profile['data']['id'])


def upload(token, name, color):
    result = request('POST', '/v1/media/images', 201, token=token,
                     upload=('SHOP_REVIEW', name, _png(2, 1, color=color)))
    return int(result['data']['id'])


def operation_id(review_id, media_ids):
    digest = hashlib.sha256(','.join(str(value) for value in media_ids).encode()).hexdigest()[:32]
    return f'review:{review_id}:{digest}'


def prepare(platform_base, private_key, review_id, user_id, media_ids, operation):
    command = {
        'reviewId': str(review_id), 'ownerUserId': str(user_id),
        'mediaIds': [str(value) for value in media_ids], 'operationId': operation
    }
    result = _internal(platform_base, private_key, PREPARE, command, 200,
                       'review-prepare-' + uuid.uuid4().hex)
    if result['state'] != 'PREPARED' or [int(item['id']) for item in result['media']] != media_ids:
        raise AssertionError('Injected review media preparation returned a different snapshot')


def wait_healthy(ssh, container, timeout=120):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        _, output, _ = ssh.exec_command(f"docker inspect -f '{{{{.State.Health.Status}}}}' {container}")
        if output.read().decode().strip() == 'healthy':
            return
        time.sleep(1)
    raise RuntimeError(f'{container} did not become healthy')


token, user_id = register()
environment = dict(line.split('=', 1) for line in
                   (ROOT / '.runtime/cloud.env').read_text().splitlines() if '=' in line)

with connect() as ssh:
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/merchant-verified.json') as stream:
        deployed = json.loads(stream.read())
    _, _, credentials_path = ensure_merchant_review_media_env(ssh)
    with ssh.open_sftp() as sftp, sftp.open(credentials_path) as stream:
        credentials = json.loads(stream.read())
    private_key = serialization.load_der_private_key(
        base64.b64decode(credentials['privateKey']), password=None)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080) as platform_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_merchant',
                password=environment['MERCHANT_DB_PASSWORD'], database='roamly_merchant',
                charset='utf8mb4', autocommit=True) as merchant_db, \
            pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_trade',
                password=environment['TRADE_DB_PASSWORD'], database='roamly_trade',
                charset='utf8mb4', autocommit=True) as trade_db, \
            pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_platform',
                password=environment['PLATFORM_DB_PASSWORD'], database='roamly_platform',
                charset='utf8mb4', autocommit=True) as platform_db:
        suffix = secrets.randbelow(100_000_000)
        source_application_id = 9_000_000_000 + suffix
        with merchant_db.cursor() as cursor:
            cursor.execute("""
                INSERT INTO shop(name,type_id,city_code,district_code,images,area,address,x,y,
                                 avg_price,sold,comments,score,open_hours,status,source_application_id,
                                 business_hours_json,activated_at,version)
                VALUES(%s,101,'330100','330106','','恢复商圈','恢复测试地址',120.100000,30.200000,
                       80,0,0,0,'09:00-21:00','ACTIVE',%s,'[]',CURRENT_TIMESTAMP,0)
                """, ('点评媒体恢复' + str(suffix), source_application_id))
            shop_id = cursor.lastrowid
        with trade_db.cursor() as cursor:
            cursor.execute("""
                INSERT INTO user_voucher(user_id,order_id,sequence_no,product_id,shop_id,voucher_code,
                                         total_use_count,remaining_use_count,status,use_time)
                VALUES(%s,%s,1,3001,%s,%s,1,0,'USED',CURRENT_TIMESTAMP)
                """, (user_id, 9_100_000_000 + suffix, shop_id, f'REVIEW-RECOVERY-{suffix}'))

        first_media = upload(token, 'review-first.png', b'\x20\x70\xa0')
        created = request('POST', f'/v1/shops/{shop_id}/reviews', 201, token=token,
                          body={'score': 5, 'content': '带图点评',
                                'mediaIds': [str(first_media)]})['data']
        review_id = int(created['id'])
        if [int(item['id']) for item in created['media']] != [first_media]:
            raise AssertionError('Public review create did not preserve media order')

        platform_base = f'http://127.0.0.1:{platform_port}'
        second_media = upload(token, 'review-prepared-window.png', b'\x60\x90\x30')
        second_operation = operation_id(review_id, [second_media])
        prepare(platform_base, private_key, review_id, user_id, [second_media], second_operation)
        prepared_recovery = request('PUT', f'/v1/shops/{shop_id}/reviews/me', token=token,
                                    body={'score': 4, 'content': '准备窗口恢复',
                                          'mediaIds': [str(second_media)]})['data']
        if [int(item['id']) for item in prepared_recovery['media']] != [second_media]:
            raise AssertionError('Prepare-only recovery returned a different media set')

        third_media = upload(token, 'review-local-commit-window.png', b'\x90\x40\x70')
        third_operation = operation_id(review_id, [third_media])
        prepare(platform_base, private_key, review_id, user_id, [third_media], third_operation)
        pending_event = str(uuid.uuid4())
        payload = json.dumps({
            'action': 'UPDATED', 'shopId': str(shop_id), 'userId': str(user_id),
            'operationId': third_operation, 'mediaIds': [str(third_media)]
        }, separators=(',', ':'))
        merchant_db.begin()
        try:
            with merchant_db.cursor() as cursor:
                cursor.execute("""
                    UPDATE shop_review SET score=3,content='本地提交窗口恢复',update_time=CURRENT_TIMESTAMP
                    WHERE id=%s AND shop_id=%s AND user_id=%s AND status=0
                    """, (review_id, shop_id, user_id))
                if cursor.rowcount != 1:
                    raise AssertionError('Could not inject committed review state')
                cursor.execute('DELETE FROM shop_review_media WHERE review_id=%s', (review_id,))
                cursor.execute('INSERT INTO shop_review_media(review_id,media_asset_id,sort) VALUES(%s,%s,0)',
                               (review_id, third_media))
                cursor.execute("""
                    UPDATE shop SET comments=(SELECT COUNT(*) FROM shop_review WHERE shop_id=%s AND status=0),
                      score=COALESCE((SELECT ROUND(AVG(score)*10) FROM shop_review
                                      WHERE shop_id=%s AND status=0),0) WHERE id=%s
                    """, (shop_id, shop_id, shop_id))
                cursor.execute("""
                    INSERT INTO event_outbox(event_id,event_type,aggregate_type,aggregate_id,
                      aggregate_version,occurred_at,trace_id,producer_service,topic,payload,
                      global_xid,global_outcome)
                    VALUES(%s,'ShopReviewChanged','ShopReview',%s,%s,NOW(6),
                      'review-recovery-verification','roamly-merchant','roamly.domain-event',
                      %s,NULL,'COMMITTED')
                    """, (pending_event, str(review_id), int(time.time() * 1000), payload))
            merchant_db.commit()
        except Exception:
            merchant_db.rollback()
            raise

        committed_recovery = request('PUT', f'/v1/shops/{shop_id}/reviews/me', token=token,
                                     body={'score': 3, 'content': '本地提交窗口恢复',
                                           'mediaIds': [str(third_media)]})['data']
        if [int(item['id']) for item in committed_recovery['media']] != [third_media]:
            raise AssertionError('Committed-window recovery returned a different media set')
        with merchant_db.cursor() as cursor:
            cursor.execute("""
                SELECT COUNT(*) FROM command_deduplication
                WHERE caller_service='roamly-merchant' AND command_type='ReviewMediaCommit'
                  AND idempotency_key=%s AND request_fingerprint=%s AND response_json IS NOT NULL
                """, (pending_event, third_operation))
            if cursor.fetchone()[0] != 1:
                raise AssertionError('Committed-window recovery receipt is missing')

        unavailable_media = upload(token, 'review-platform-unavailable.png', b'\x50\x80\xb0')
        platform_stopped = False
        try:
            _, output, error = ssh.exec_command('docker stop --time 20 roamly-cloud-platform-1', timeout=30)
            if output.channel.recv_exit_status():
                raise RuntimeError(error.read().decode().strip() or 'Could not stop platform')
            platform_stopped = True
            unavailable = request('PUT', f'/v1/shops/{shop_id}/reviews/me', 503, token=token,
                                  body={'score': 2, 'content': '依赖恢复后完成',
                                        'mediaIds': [str(unavailable_media)]})
            if unavailable.get('code') != 'PLATFORM_MEDIA_SERVICE_UNAVAILABLE':
                raise AssertionError('Platform outage did not fail closed')
            with merchant_db.cursor() as cursor:
                cursor.execute('SELECT score,content FROM shop_review WHERE id=%s', (review_id,))
                if cursor.fetchone() != (3, '本地提交窗口恢复'):
                    raise AssertionError('Platform outage changed merchant review state')
        finally:
            if platform_stopped:
                _, output, error = ssh.exec_command('docker start roamly-cloud-platform-1', timeout=30)
                if output.channel.recv_exit_status():
                    raise RuntimeError(error.read().decode().strip() or 'Could not restart platform')
                wait_healthy(ssh, 'roamly-cloud-platform-1')

        resumed = request('PUT', f'/v1/shops/{shop_id}/reviews/me', token=token,
                          body={'score': 2, 'content': '依赖恢复后完成',
                                'mediaIds': [str(unavailable_media)]})['data']
        if [int(item['id']) for item in resumed['media']] != [unavailable_media]:
            raise AssertionError('Recovered platform request returned a different media set')
        listed = request('GET', f'/v1/shops/{shop_id}/reviews', token=token)['data']['items']
        if len(listed) != 1 or listed[0]['id'] != str(review_id) or not listed[0]['editable']:
            raise AssertionError('Public review projection differs after media recovery')

        with platform_db.cursor() as cursor:
            cursor.execute('SELECT id,status,bound_type,bound_id FROM media_asset WHERE id IN (%s,%s,%s,%s)',
                           (first_media, second_media, third_media, unavailable_media))
            states = {row[0]: row[1:] for row in cursor.fetchall()}
        if states.get(unavailable_media) != (1, 2, review_id):
            raise AssertionError('Final review media is not bound to the review')
        if any(states.get(media_id, (None,))[0] != 2
               for media_id in (first_media, second_media, third_media)):
            raise AssertionError('Replaced review media did not converge to deleted')

        request('DELETE', f'/v1/shops/{shop_id}/reviews/me', 204, token=token)
        with platform_db.cursor() as cursor:
            cursor.execute('SELECT status FROM media_asset WHERE id=%s', (unavailable_media,))
            if cursor.fetchone() != (2,):
                raise AssertionError('Review delete did not retire the final media')
        with merchant_db.cursor() as cursor:
            cursor.execute('SELECT status,content FROM shop_review WHERE id=%s', (review_id,))
            if cursor.fetchone() != (2, None):
                raise AssertionError('Review delete did not preserve cleanup semantics')

    _, output, _ = ssh.exec_command("docker ps --format '{{.Names}}|{{.Ports}}'")
    published = [line for line in output.read().decode().splitlines()
                 if '0.0.0.0:' in line or '[::]:' in line]
    if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') or '18080' not in published[0]:
        raise AssertionError('Published port isolation changed')
    verified_at = datetime.now(timezone.utc).isoformat()
    deployed['merchantReviewMediaPublicFlowVerified'] = True
    deployed['merchantReviewMediaSameRequestRecoveryVerified'] = True
    deployed['merchantReviewMediaPlatformOutageVerified'] = True
    deployed['merchantReviewMediaRecoveryVerifiedAt'] = verified_at
    deployed['merchantReviewMediaRecoveryEvidence'] = 'docs/verification/merchant-review-recovery.json'
    deployed['stage9Implemented'] = True
    deployed['fullMerchantDomainImplemented'] = True
    deployed['notImplemented'] = [
        'phase 20 application crash-window automatic recovery',
        'phase 10 shop governance realtime refresh',
        'phase 20 review media background automatic recovery'
    ]
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/merchant-verified.json', 'w') as stream:
        stream.write(json.dumps(deployed, ensure_ascii=False, indent=2))

(ROOT / 'docs/verification/merchant-reference.json').write_text(
    json.dumps(deployed, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
review_evidence_path = ROOT / 'docs/verification/merchant-review.json'
review_evidence = json.loads(review_evidence_path.read_text(encoding='utf-8'))
review_evidence.update({
    'mediaPublicFlowVerified': True,
    'sameRequestRecoveryVerified': True,
    'platformOutageVerified': True,
    'recoveryVerifiedAt': verified_at,
    'recoveryEvidence': 'docs/verification/merchant-review-recovery.json'
})
review_evidence_path.write_text(
    json.dumps(review_evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
evidence = {
    'gitSha': deployed['gitSha'],
    'verifiedAt': verified_at,
    'transport': 'VM_GATEWAY_NACOS_OPENFEIGN',
    'checks': [
        'public create preserves one nonempty ordered media set',
        'platform prepare before merchant commit converges through the same public update',
        'merchant fact and Outbox commit before platform confirmation converges through the same public update',
        'the original eventId receives one local ReviewMediaCommit receipt',
        'platform outage fails closed with 503 and does not change merchant facts',
        'the same target succeeds after platform health recovery',
        'replaced media converge to DELETED and final media remains BOUND',
        'public list resolves committed media and owner editable state',
        'public delete retires final media and clears review content',
        'only Gateway publishes host port 18080'
    ],
    'nonemptyMediaPublicFlowVerified': True,
    'sameRequestForwardRecoveryVerified': True,
    'backgroundRecoveryImplemented': False,
    'secretsStored': False
}
(ROOT / 'docs/verification/merchant-review-recovery.json').write_text(
    json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
request('DELETE', '/v1/auth/session', 204, token=token)
print('PASS: merchant review media and recoverable commit windows converged through Gateway.')
