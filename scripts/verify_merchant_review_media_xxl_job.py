"""Verify automatic review-media recovery through the merchant XXL-JOB executor."""
import base64
from datetime import datetime, timedelta, timezone
import hashlib
import json
from pathlib import Path
import secrets
import subprocess
import time
import uuid

from cryptography.hazmat.primitives import serialization
import pymysql

from merchant_review_media_env import ensure_merchant_review_media_env
from merchant_xxl_job import REVIEW_MEDIA_RECOVERY_SCHEDULE
from remote import connect, HOST, REMOTE_ROOT
from merchant_avatar_scenarios import _png
from verify_platform_review_media import PREPARE, _internal, _register, _request, _upload
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
GATEWAY = f'http://{HOST}:18080/api'


def register():
    token, user_id = _register(GATEWAY)
    return token, int(user_id)


def request(method, path, expected=200, token=None, body=None):
    headers = {'Content-Type': 'application/json'} if body is not None else {}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    raw = None if body is None else json.dumps(body).encode()
    return _request(method, GATEWAY + path, expected, raw, headers)[0]


def upload(token, name, color):
    del name
    result = _upload(GATEWAY, token, content=_png(2, 1, color=color))
    return int(result['data']['id'])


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


def parse_env(path):
    return dict(line.split('=', 1) for line in path.read_text(encoding='utf-8').splitlines()
                if line and not line.startswith('#'))


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=300)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-2000:] or 'Remote verification command failed')
    return value


def operation_id(review_id, media_ids):
    digest = hashlib.sha256(','.join(str(value) for value in media_ids).encode()).hexdigest()[:32]
    return f'review:{review_id}:{digest}'


def set_job(database, job_id, enabled):
    with database.cursor() as cursor:
        cursor.execute("""
            UPDATE xxl_job_info SET trigger_status=%s,trigger_next_time=%s,update_time=NOW()
            WHERE id=%s
            """, (1 if enabled else 0, int(time.time() * 1000) + 1000 if enabled else 0, job_id))


def last_job_log(database, job_id):
    with database.cursor() as cursor:
        cursor.execute('SELECT COALESCE(MAX(id),0) FROM xxl_job_log WHERE job_id=%s', (job_id,))
        return cursor.fetchone()[0]


def wait_job_log(database, job_id, after, handle_code, timeout=180):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        with database.cursor() as cursor:
            cursor.execute("""
                SELECT id,trigger_code,handle_code,executor_address,handle_msg
                FROM xxl_job_log WHERE job_id=%s AND id>%s AND handle_code=%s
                ORDER BY id LIMIT 1
                """, (job_id, after, handle_code))
            row = cursor.fetchone()
        if row:
            if row[1] != 200 or row[3] != 'http://merchant:9997':
                raise AssertionError('Review recovery used an unexpected trigger or executor address')
            return row
        time.sleep(1)
    raise AssertionError(f'Timed out waiting for review recovery handle code {handle_code}')


def receipt_count(database, event_id, operation):
    with database.cursor() as cursor:
        cursor.execute("""
            SELECT COUNT(*) FROM command_deduplication
            WHERE caller_service='roamly-merchant' AND command_type='ReviewMediaCommit'
              AND idempotency_key=%s AND request_fingerprint=%s AND response_json IS NOT NULL
            """, (event_id, operation))
        return cursor.fetchone()[0]


def wait_receipt(database, event_id, operation, timeout=180):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if receipt_count(database, event_id, operation) == 1:
            return
        time.sleep(.5)
    raise AssertionError('Review recovery did not record the original event receipt')


def binding_state(database, review_id, operation):
    with database.cursor() as cursor:
        cursor.execute("""
            SELECT state,target_media_ids FROM media_review_binding_state
            WHERE review_id=%s AND operation_id=%s
            """, (review_id, operation))
        return cursor.fetchone()


def wait_binding(database, review_id, operation, state, timeout=90):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        row = binding_state(database, review_id, operation)
        if row and row[0] == state:
            return row
        time.sleep(.5)
    raise AssertionError(f'Review media binding did not reach {state}')


def inject_local_commit(database, review_id, shop_id, user_id, media_id, operation, content):
    event_id = str(uuid.uuid4())
    payload = json.dumps({
        'action': 'UPDATED', 'shopId': str(shop_id), 'userId': str(user_id),
        'operationId': operation, 'mediaIds': [str(media_id)]
    }, separators=(',', ':'))
    database.begin()
    try:
        with database.cursor() as cursor:
            cursor.execute("""
                UPDATE event_outbox SET created_at=created_at-INTERVAL 2 MINUTE
                WHERE event_type='ShopReviewChanged' AND aggregate_type='ShopReview'
                  AND aggregate_id=%s
                """, (str(review_id),))
            cursor.execute("""
                UPDATE shop_review SET score=4,content=%s,update_time=CURRENT_TIMESTAMP
                WHERE id=%s AND shop_id=%s AND user_id=%s AND status=0
                """, (content, review_id, shop_id, user_id))
            if cursor.rowcount != 1:
                raise AssertionError('Could not inject committed review state')
            cursor.execute('DELETE FROM shop_review_media WHERE review_id=%s', (review_id,))
            cursor.execute("""
                INSERT INTO shop_review_media(review_id,media_asset_id,sort) VALUES(%s,%s,0)
                """, (review_id, media_id))
            cursor.execute("""
                UPDATE shop SET comments=(SELECT COUNT(*) FROM shop_review WHERE shop_id=%s AND status=0),
                  score=COALESCE((SELECT ROUND(AVG(score)*10) FROM shop_review
                                  WHERE shop_id=%s AND status=0),0) WHERE id=%s
                """, (shop_id, shop_id, shop_id))
            cursor.execute("""
                INSERT INTO event_outbox(event_id,event_type,aggregate_type,aggregate_id,
                  aggregate_version,occurred_at,trace_id,producer_service,topic,payload,
                  global_xid,global_outcome,created_at)
                VALUES(%s,'ShopReviewChanged','ShopReview',%s,%s,%s,
                  'review-media-xxl-verification','roamly-merchant','roamly.domain-event',
                  %s,NULL,'COMMITTED',%s)
                """, (event_id, str(review_id), int(time.time() * 1000),
                      datetime.now() - timedelta(seconds=31), payload,
                      datetime.now() - timedelta(seconds=31)))
        database.commit()
    except Exception:
        database.rollback()
        raise
    return event_id


def update_remote_json(ssh, name, updater):
    path = REMOTE_ROOT + '/' + name
    with ssh.open_sftp() as sftp, sftp.open(path) as stream:
        value = json.loads(stream.read())
    updater(value)
    temporary = path + '.review-media-xxl.tmp'
    with ssh.open_sftp() as sftp, sftp.open(temporary, 'w') as stream:
        stream.write(json.dumps(value, ensure_ascii=False, indent=2))
    with ssh.open_sftp() as sftp:
        sftp.chmod(temporary, 0o600)
        sftp.posix_rename(temporary, path)
    return value


def run():
    verification_sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    pending = subprocess.check_output(['git', 'status', '--porcelain', '--',
        'scripts/verify_merchant_review_media_xxl_job.py', 'scripts/merchant_xxl_job.py',
        'roamly-merchant/src/main'], cwd=ROOT, text=True)
    if pending.strip():
        raise RuntimeError('Commit review-media XXL-JOB verification sources before VM execution')
    cloud = parse_env(ROOT / '.runtime/cloud.env')
    xxl = parse_env(ROOT / '.runtime/xxl-job.env')
    token, user_id = register()
    with connect() as ssh:
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + '/merchant-verified.json') as stream:
                merchant = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + '/xxl-job-verified.json') as stream:
                xxl_evidence = json.loads(stream.read())
        ancestor = subprocess.run(['git', 'merge-base', '--is-ancestor', merchant['gitSha'], verification_sha],
                                  cwd=ROOT, check=False)
        if ancestor.returncode != 0:
            raise RuntimeError('VM merchant image is not an ancestor of the verification commit')
        _, _, credentials_path = ensure_merchant_review_media_env(ssh)
        with ssh.open_sftp() as sftp, sftp.open(credentials_path) as stream:
            credentials = json.loads(stream.read())
        private_key = serialization.load_der_private_key(
            base64.b64decode(credentials['privateKey']), password=None)
        mysql_ip = container_ip(ssh, 'roamly-cloud-mysql-1')
        platform_ip = container_ip(ssh, 'roamly-cloud-platform-1')
        with forward(ssh, mysql_ip, 3306) as mysql_port, \
                forward(ssh, platform_ip, 8080) as platform_port:
            merchant_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_merchant',
                password=cloud['MERCHANT_DB_PASSWORD'], database='roamly_merchant', autocommit=True)
            trade_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_trade',
                password=cloud['TRADE_DB_PASSWORD'], database='roamly_trade', autocommit=True)
            platform_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_platform',
                password=cloud['PLATFORM_DB_PASSWORD'], database='roamly_platform', autocommit=True)
            xxl_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_xxl_job',
                password=xxl['XXL_JOB_DB_PASSWORD'], database='roamly_xxl_job', autocommit=True)
            try:
                with xxl_db.cursor() as cursor:
                    cursor.execute("""
                        SELECT registry_value FROM xxl_job_registry
                        WHERE registry_group='EXECUTOR' AND registry_key='roamly-merchant'
                        """)
                    if [row[0] for row in cursor.fetchall()] != ['http://merchant:9997']:
                        raise AssertionError('Merchant executor is not registered on the expected address')
                    cursor.execute("""
                        SELECT id,schedule_type,schedule_conf,executor_route_strategy,
                               executor_block_strategy,executor_timeout,executor_fail_retry_count
                        FROM xxl_job_info WHERE executor_handler='merchantReviewMediaRecovery'
                        """)
                    job = cursor.fetchone()
                expected = ('CRON', REVIEW_MEDIA_RECOVERY_SCHEDULE, 'FIRST', 'SERIAL_EXECUTION', 60, 2)
                if job is None or job[1:] != expected:
                    raise AssertionError('Review-media recovery schedule differs from the reviewed contract')
                job_id = job[0]
                set_job(xxl_db, job_id, False)

                suffix = secrets.randbelow(100_000_000)
                with merchant_db.cursor() as cursor:
                    cursor.execute("""
                        INSERT INTO shop(name,type_id,city_code,district_code,images,area,address,x,y,
                          avg_price,sold,comments,score,open_hours,status,source_application_id,
                          business_hours_json,activated_at,version)
                        VALUES(%s,101,'330100','330106','','任务验收','任务验收地址',120.1,30.2,
                          80,0,0,0,'09:00-21:00','ACTIVE',%s,'[]',CURRENT_TIMESTAMP,0)
                        """, ('点评媒体任务-' + str(suffix), 8_500_000_000 + suffix))
                    shop_id = cursor.lastrowid
                with trade_db.cursor() as cursor:
                    cursor.execute("""
                        INSERT INTO user_voucher(user_id,order_id,sequence_no,product_id,shop_id,voucher_code,
                          total_use_count,remaining_use_count,status,use_time)
                        VALUES(%s,%s,1,3001,%s,%s,1,0,'USED',CURRENT_TIMESTAMP)
                        """, (user_id, 8_600_000_000 + suffix, shop_id, f'REVIEW-XXL-{suffix}'))

                first_media = upload(token, 'review-xxl-first.png', b'\x20\x70\xa0')
                created = request('POST', f'/v1/shops/{shop_id}/reviews', 201, token=token,
                    body={'score': 5, 'content': '点评任务初始状态', 'mediaIds': [str(first_media)]})['data']
                review_id = int(created['id'])
                platform_base = f'http://127.0.0.1:{platform_port}'

                second_media = upload(token, 'review-xxl-forward.png', b'\x60\x90\x30')
                second_operation = operation_id(review_id, [second_media])
                prepare(platform_base, private_key, review_id, user_id, [second_media], second_operation)
                first_event = inject_local_commit(merchant_db, review_id, shop_id, user_id,
                                                  second_media, second_operation, '任务自动恢复')
                disabled_log = last_job_log(xxl_db, job_id)
                time.sleep(4)
                if receipt_count(merchant_db, first_event, second_operation) != 0:
                    raise AssertionError('Disabled recovery job unexpectedly wrote a receipt')
                if last_job_log(xxl_db, job_id) != disabled_log:
                    raise AssertionError('Disabled recovery job unexpectedly executed')

                set_job(xxl_db, job_id, True)
                wait_receipt(merchant_db, first_event, second_operation)
                first_binding = wait_binding(platform_db, review_id, second_operation, 'COMMITTED')
                success_log = wait_job_log(xxl_db, job_id, disabled_log, 200)

                set_job(xxl_db, job_id, False)
                third_media = upload(token, 'review-xxl-outage.png', b'\x90\x40\x70')
                third_operation = operation_id(review_id, [third_media])
                prepare(platform_base, private_key, review_id, user_id, [third_media], third_operation)
                outage_event = inject_local_commit(merchant_db, review_id, shop_id, user_id,
                                                    third_media, third_operation, '任务故障恢复')
                before_outage = last_job_log(xxl_db, job_id)
                platform_stopped = False
                try:
                    capture(ssh, 'docker stop --time 20 roamly-cloud-platform-1')
                    platform_stopped = True
                    set_job(xxl_db, job_id, True)
                    failed_log = wait_job_log(xxl_db, job_id, before_outage, 500)
                    if receipt_count(merchant_db, outage_event, third_operation) != 0:
                        raise AssertionError('Platform outage unexpectedly recorded a success receipt')
                    if binding_state(platform_db, review_id, third_operation)[0] != 'PREPARED':
                        raise AssertionError('Platform outage changed the prepared binding state')
                finally:
                    if platform_stopped:
                        capture(ssh, 'docker start roamly-cloud-platform-1')
                        wait_healthy(ssh, 'roamly-cloud-platform-1')
                wait_receipt(merchant_db, outage_event, third_operation)
                recovered_binding = wait_binding(platform_db, review_id, third_operation, 'COMMITTED')
                recovered_log = wait_job_log(xxl_db, job_id, failed_log[0], 200)

                listed = request('GET', f'/v1/shops/{shop_id}/reviews', token=token)['data']['items']
                if len(listed) != 1 or listed[0]['id'] != str(review_id):
                    raise AssertionError('Public review projection differs after background recovery')
                if [int(item['id']) for item in listed[0]['media']] != [third_media]:
                    raise AssertionError('Public review projection did not resolve the recovered media')
                with platform_db.cursor() as cursor:
                    cursor.execute("""
                        SELECT id,status,bound_type,bound_id FROM media_asset WHERE id IN (%s,%s,%s)
                        """, (first_media, second_media, third_media))
                    states = {row[0]: row[1:] for row in cursor.fetchall()}
                if states.get(third_media) != (1, 2, review_id):
                    raise AssertionError('Recovered review media is not bound to the review')
                if states.get(first_media, (None,))[0] != 2 or states.get(second_media, (None,))[0] != 2:
                    raise AssertionError('Replaced review media did not converge to deleted')
                with xxl_db.cursor() as cursor:
                    cursor.execute('SELECT trigger_status,trigger_next_time FROM xxl_job_info WHERE id=%s',
                                   (job_id,))
                    schedule = cursor.fetchone()
                if schedule[0] != 1 or schedule[1] <= int(time.time() * 1000):
                    raise AssertionError('Review recovery schedule is not active after recovery')
            finally:
                merchant_db.close()
                trade_db.close()
                platform_db.close()
                xxl_db.close()

        containers = json.loads(capture(ssh,
            'docker inspect roamly-cloud-merchant-1 roamly-cloud-platform-1 roamly-cloud-xxl-job-admin-1'))
        if any(item['State']['Health']['Status'] != 'healthy' for item in containers):
            raise AssertionError('A review recovery container is not healthy')
        if any(item['HostConfig']['PortBindings'] for item in containers):
            raise AssertionError('Review recovery components unexpectedly publish a host port')
        published = capture(ssh, "docker ps --format '{{.Names}}|{{.Ports}}' | grep -E '0.0.0.0:|\\[::\\]:'")
        if published.splitlines() != ['roamly-cloud-gateway-1|0.0.0.0:18080->8080/tcp, [::]:18080->8080/tcp']:
            raise AssertionError('Unexpected published host port')
        logs = capture(ssh, 'docker logs --since 20m roamly-cloud-merchant-1 2>&1 | tail -n 500')
        logs += capture(ssh, 'docker logs --since 20m roamly-cloud-xxl-job-admin-1 2>&1 | tail -n 500')
        if xxl['XXL_JOB_ACCESS_TOKEN'] in logs or xxl['XXL_JOB_DB_PASSWORD'] in logs:
            raise AssertionError('Restricted logs contain XXL-JOB credentials')

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = [
            'merchant executor registered on internal address', 'reviewed thirty-second serial schedule',
            'disabled job leaves prepared operation untouched', 'enabled job confirms original event',
            'original event receives exactly one local receipt', 'platform binding reaches committed',
            'platform outage reports failed job', 'outage preserves prepared binding and omits receipt',
            'platform recovery confirms the same event', 'replacement media converge to deleted',
            'public review resolves recovered media', 'schedule remains active',
            'participating containers healthy', 'restricted logs exclude credentials',
            'only Gateway 18080 published']
        evidence = {
            'verificationGitSha': verification_sha, 'merchantGitSha': merchant['gitSha'],
            'merchantImageId': merchant['imageId'], 'xxlJobGitSha': xxl_evidence['gitSha'],
            'xxlJobImageId': xxl_evidence['imageId'], 'verifiedAt': verified_at,
            'jobHandler': 'merchantReviewMediaRecovery',
            'schedule': REVIEW_MEDIA_RECOVERY_SCHEDULE, 'checks': checks, 'allPassed': True,
            'firstBindingState': first_binding[0], 'recoveredBindingState': recovered_binding[0],
            'successLogIdPresent': success_log[0] > 0, 'failureLogIdPresent': failed_log[0] > 0,
            'recoveryLogIdPresent': recovered_log[0] > 0, 'secretsExcludedFromEvidence': True,
        }

        def update_merchant(value):
            value.update(merchantReviewMediaRecoveryJobImplemented=True,
                         merchantReviewMediaRecoveryJobVerified=True,
                         merchantReviewMediaAutomaticRecoveryImplemented=True,
                         merchantReviewMediaRecoveryVerifiedAt=verified_at,
                         merchantReviewMediaRecoveryEvidence=
                         'docs/verification/merchant-review-media-xxl-job.json')
            value['notImplemented'] = [item for item in value.get('notImplemented', [])
                                       if item != 'phase 20 review media background automatic recovery']

        merchant = update_remote_json(ssh, 'merchant-verified.json', update_merchant)
        xxl_evidence = update_remote_json(ssh, 'xxl-job-verified.json', lambda value: value.update(
            merchantReviewMediaRecoveryVerified=True,
            merchantReviewMediaRecoveryVerifiedAt=verified_at))
    request('DELETE', '/v1/auth/session', 204, token=token)
    review_path = ROOT / 'docs/verification/merchant-review.json'
    review = json.loads(review_path.read_text(encoding='utf-8'))
    review.update(backgroundAutomaticRecoveryImplemented=True,
                  backgroundAutomaticRecoveryVerifiedAt=verified_at,
                  backgroundAutomaticRecoveryEvidence=
                  'docs/verification/merchant-review-media-xxl-job.json')
    review_path.write_text(json.dumps(review, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/merchant-review-media-xxl-job.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/merchant-reference.json').write_text(
        json.dumps(merchant, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/xxl-job-deployment.json').write_text(
        json.dumps(xxl_evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(f'PASS: {len(checks)} merchant review-media XXL-JOB checks completed.')


if __name__ == '__main__':
    run()
