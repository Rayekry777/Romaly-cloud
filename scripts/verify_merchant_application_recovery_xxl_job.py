"""Verify durable merchant application submission recovery on the test VM."""
import base64
from datetime import datetime, timedelta, timezone
import hashlib
import json
from pathlib import Path
import secrets
import subprocess
import time
import urllib.error
import urllib.request
import uuid

from cryptography.hazmat.primitives import serialization
import pymysql

from merchant_application_scenarios import _multipart
from merchant_platform_media_env import ensure_merchant_platform_media_env
from merchant_xxl_job import APPLICATION_SUBMISSION_RECOVERY_SCHEDULE
from remote import connect, HOST, REMOTE_ROOT
from verify_platform_media_commands import BIND, _send
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
GATEWAY = f'http://{HOST}:18080/api'


def parse_env(path):
    return dict(line.split('=', 1) for line in path.read_text(encoding='utf-8').splitlines()
                if line and not line.startswith('#'))


def request(method, path, expected=200, token=None, body=None, upload=None, headers=None):
    actual = dict(headers or {})
    raw = None
    if body is not None:
        raw = json.dumps(body).encode()
        actual['Content-Type'] = 'application/json'
    if upload is not None:
        raw, actual['Content-Type'] = _multipart(*upload)
    if token:
        actual['Authorization'] = 'Bearer ' + token
    try:
        response = urllib.request.urlopen(urllib.request.Request(
            GATEWAY + path, data=raw, headers=actual, method=method), timeout=30)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        value = response.read()
        status = response.status
    if status != expected:
        code = json.loads(value).get('code') if value else None
        raise AssertionError(f'{method} {path}: expected {expected}, got {status}, code={code}')
    return json.loads(value) if value else None


def setup_draft():
    phone = '138' + f'{secrets.randbelow(100_000_000):08d}'
    request('POST', '/v1/merchant/auth/sms-codes', 204,
            body={'phone': phone, 'scene': 'REGISTRATION'})
    session = request('POST', '/v1/merchant/auth/registrations', body={
        'phone': phone, 'code': '123456', 'password': 'Roamly123', 'confirmPassword': 'Roamly123'})
    token = session['data']['accessToken']
    account = request('GET', '/v1/merchant/auth/me', token=token)['data']
    license_id = request('POST', '/v1/merchant/business-media/images', 201, token=token,
                         upload=('LICENSE', 'license.png'))['data']['id']
    gallery_id = request('POST', '/v1/merchant/business-media/images', 201, token=token,
                         upload=('GALLERY', 'gallery.png'))['data']['id']
    hours = [{'dayOfWeek': day, 'closed': False, 'periods': [{'open': '09:00', 'close': '21:00'}]}
             for day in ('MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY', 'SUNDAY')]
    saved = request('PUT', '/v1/merchant/application', token=token, body={
        'version': 0, 'shopName': '恢复验收门店', 'licenseNumber': '91330100' + secrets.token_hex(5).upper(),
        'legalRepresentative': '恢复法人', 'contactName': '恢复联系人', 'contactPhone': phone,
        'shopTypeId': '101', 'cityCode': '330100', 'district': '西湖区', 'address': '恢复路1号',
        'longitude': 120.1551, 'latitude': 30.2741, 'businessHours': hours,
        'licenseMediaId': license_id, 'galleryMediaIds': [gallery_id],
        'settlementAccountName': '恢复户名', 'settlementBankName': '恢复银行',
        'settlementAccountSuffix': '1234'})['data']
    command = {'merchantAccountId': account['id'], 'applicationId': saved['id'],
               'licenseMediaId': license_id, 'galleryMediaIds': [gallery_id]}
    return token, int(account['id']), int(saved['id']), command


def binding_key(application_id, external_key):
    return f'application-bind:{application_id}:' + hashlib.sha256(external_key.encode()).hexdigest()


def inject_intent(database, application_id, account_id, command, external_key):
    event_id = str(uuid.uuid4())
    command_json = json.dumps(command, separators=(',', ':'))
    fingerprint = hashlib.sha256(f'0\n{external_key}\n{command_json}'.encode()).hexdigest()
    payload = json.dumps({
        'merchantAccountId': str(account_id), 'applicationVersion': 0,
        'externalIdempotencyKey': external_key, 'requestFingerprint': fingerprint,
        'licenseMediaId': command['licenseMediaId'], 'galleryMediaIds': command['galleryMediaIds']
    }, separators=(',', ':'))
    with database.cursor() as cursor:
        cursor.execute("""
            UPDATE event_outbox SET created_at=created_at-INTERVAL 2 MINUTE
            WHERE aggregate_type='MerchantApplication' AND aggregate_id=%s
            """, (str(application_id),))
        aged = datetime.now() - timedelta(seconds=31)
        cursor.execute("""
            INSERT INTO event_outbox(event_id,event_type,aggregate_type,aggregate_id,aggregate_version,
              occurred_at,trace_id,producer_service,topic,payload,global_xid,global_outcome,created_at)
            VALUES(%s,'MerchantApplicationSubmissionRequested','MerchantApplication',%s,0,%s,
              'application-recovery-verification','roamly-merchant','roamly.domain-event',
              %s,NULL,'COMMITTED',%s)
            """, (event_id, str(application_id), aged, payload, aged))
    return event_id, fingerprint


def receipt_count(database, event_id, fingerprint):
    with database.cursor() as cursor:
        cursor.execute("""
            SELECT COUNT(*) FROM command_deduplication
            WHERE caller_service='roamly-merchant' AND command_type='ApplicationSubmissionRecovery'
              AND idempotency_key=%s AND request_fingerprint=%s AND response_json IS NOT NULL
            """, (event_id, fingerprint))
        return cursor.fetchone()[0]


def wait_submitted(database, application_id, account_id, event_id, fingerprint, timeout=180):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        with database.cursor() as cursor:
            cursor.execute('SELECT status,submission_idempotency_key,version FROM merchant_application WHERE id=%s',
                           (application_id,))
            application = cursor.fetchone()
            cursor.execute('SELECT status FROM merchant_account WHERE id=%s', (account_id,))
            account = cursor.fetchone()
        if application and application[0] == 'PENDING' and application[2] == 1 \
                and account == ('PENDING',) and receipt_count(database, event_id, fingerprint) == 1:
            return application
        time.sleep(.5)
    raise AssertionError('Application submission did not recover to PENDING')


def set_job(database, job_id, enabled):
    with database.cursor() as cursor:
        cursor.execute("""UPDATE xxl_job_info SET trigger_status=%s,trigger_next_time=%s,update_time=NOW()
                          WHERE id=%s""",
                       (1 if enabled else 0, int(time.time() * 1000) + 1000 if enabled else 0, job_id))


def last_log(database, job_id):
    with database.cursor() as cursor:
        cursor.execute('SELECT COALESCE(MAX(id),0) FROM xxl_job_log WHERE job_id=%s', (job_id,))
        return cursor.fetchone()[0]


def wait_log(database, job_id, after, code, timeout=180):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        with database.cursor() as cursor:
            cursor.execute("""SELECT id,trigger_code,handle_code,executor_address FROM xxl_job_log
                              WHERE job_id=%s AND id>%s AND handle_code=%s ORDER BY id LIMIT 1""",
                           (job_id, after, code))
            row = cursor.fetchone()
        if row:
            if row[1] != 200 or row[3] != 'http://merchant:9997':
                raise AssertionError('Application recovery used an unexpected executor')
            return row
        time.sleep(1)
    raise AssertionError(f'Timed out waiting for application recovery log {code}')


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=300)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1600:] or 'Remote command failed')
    return value


def wait_healthy(ssh, container, timeout=120):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if capture(ssh, f"docker inspect -f '{{{{.State.Health.Status}}}}' {container}") == 'healthy':
            return
        time.sleep(1)
    raise RuntimeError(container + ' did not become healthy')


def update_remote_json(ssh, name, updater):
    path = REMOTE_ROOT + '/' + name
    with ssh.open_sftp() as sftp, sftp.open(path) as stream:
        value = json.loads(stream.read())
    updater(value)
    temporary = path + '.application-recovery.tmp'
    with ssh.open_sftp() as sftp, sftp.open(temporary, 'w') as stream:
        stream.write(json.dumps(value, ensure_ascii=False, indent=2))
    with ssh.open_sftp() as sftp:
        sftp.chmod(temporary, 0o600)
        sftp.posix_rename(temporary, path)
    return value


def run():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    pending = subprocess.check_output(['git', 'status', '--porcelain', '--',
        'scripts/verify_merchant_application_recovery_xxl_job.py', 'scripts/merchant_xxl_job.py',
        'roamly-merchant/src/main'], cwd=ROOT, text=True)
    if pending.strip():
        raise RuntimeError('Commit application recovery verification sources before VM execution')
    cloud = parse_env(ROOT / '.runtime/cloud.env')
    xxl = parse_env(ROOT / '.runtime/xxl-job.env')
    with connect() as ssh:
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + '/merchant-verified.json') as stream:
                merchant = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + '/xxl-job-verified.json') as stream:
                xxl_evidence = json.loads(stream.read())
        if subprocess.run(['git', 'merge-base', '--is-ancestor', merchant['gitSha'], sha],
                          cwd=ROOT, check=False).returncode != 0:
            raise RuntimeError('VM merchant image is not an ancestor of this verifier')
        _, _, credentials_path = ensure_merchant_platform_media_env(ssh)
        with ssh.open_sftp() as sftp, sftp.open(credentials_path) as stream:
            credentials = json.loads(stream.read())
        private_key = serialization.load_der_private_key(base64.b64decode(credentials['privateKey']), None)
        with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
                forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080) as platform_port:
            merchant_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_merchant',
                password=cloud['MERCHANT_DB_PASSWORD'], database='roamly_merchant', autocommit=True)
            xxl_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_xxl_job',
                password=xxl['XXL_JOB_DB_PASSWORD'], database='roamly_xxl_job', autocommit=True)
            try:
                with xxl_db.cursor() as cursor:
                    cursor.execute("""SELECT id,schedule_type,schedule_conf,executor_route_strategy,
                      executor_block_strategy,executor_timeout,executor_fail_retry_count FROM xxl_job_info
                      WHERE executor_handler='merchantApplicationSubmissionRecovery'""")
                    job = cursor.fetchone()
                if job is None or job[1:] != ('CRON', APPLICATION_SUBMISSION_RECOVERY_SCHEDULE,
                                              'FIRST', 'SERIAL_EXECUTION', 60, 2):
                    raise AssertionError('Application recovery schedule differs from contract')
                job_id = job[0]
                set_job(xxl_db, job_id, False)
                time.sleep(2)

                token, account_id, application_id, command = setup_draft()
                external_key = 'application-recovery-' + secrets.token_hex(8)
                event_id, fingerprint = inject_intent(
                    merchant_db, application_id, account_id, command, external_key)
                _send(f'http://127.0.0.1:{platform_port}', private_key, BIND, command, 200,
                      binding_key(application_id, external_key))
                with merchant_db.cursor() as cursor:
                    cursor.execute('SELECT status FROM merchant_application WHERE id=%s', (application_id,))
                    if cursor.fetchone() != ('DRAFT',):
                        raise AssertionError('Injected remote-success window changed merchant state')
                before_success = last_log(xxl_db, job_id)
                set_job(xxl_db, job_id, True)
                recovered = wait_submitted(merchant_db, application_id, account_id, event_id, fingerprint)
                success_log = wait_log(xxl_db, job_id, before_success, 200)
                replay = request('POST', '/v1/merchant/application/submission', token=token,
                                 headers={'Idempotency-Key': external_key})['data']
                if replay['status'] != 'PENDING' or replay['version'] != 1:
                    raise AssertionError('Recovered submission replay differs from public contract')

                set_job(xxl_db, job_id, False)
                token2, account2, application2, command2 = setup_draft()
                external2 = 'application-outage-' + secrets.token_hex(8)
                event2, fingerprint2 = inject_intent(
                    merchant_db, application2, account2, command2, external2)
                before_failure = last_log(xxl_db, job_id)
                platform_stopped = False
                try:
                    capture(ssh, 'docker stop --time 20 roamly-cloud-platform-1')
                    platform_stopped = True
                    set_job(xxl_db, job_id, True)
                    failed_log = wait_log(xxl_db, job_id, before_failure, 500)
                    with merchant_db.cursor() as cursor:
                        cursor.execute('SELECT status FROM merchant_application WHERE id=%s', (application2,))
                        if cursor.fetchone() != ('DRAFT',):
                            raise AssertionError('Platform outage advanced merchant application')
                    if receipt_count(merchant_db, event2, fingerprint2) != 0:
                        raise AssertionError('Platform outage wrote a success receipt')
                finally:
                    if platform_stopped:
                        capture(ssh, 'docker start roamly-cloud-platform-1')
                        wait_healthy(ssh, 'roamly-cloud-platform-1')
                recovered2 = wait_submitted(merchant_db, application2, account2, event2, fingerprint2)
                recovered_log = wait_log(xxl_db, job_id, failed_log[0], 200)
                with xxl_db.cursor() as cursor:
                    cursor.execute('SELECT trigger_status,trigger_next_time FROM xxl_job_info WHERE id=%s',
                                   (job_id,))
                    schedule = cursor.fetchone()
                if schedule[0] != 1 or schedule[1] <= int(time.time() * 1000):
                    raise AssertionError('Application recovery schedule is not active')
                request('POST', '/v1/merchant/auth/logout', 204, token=token)
                request('POST', '/v1/merchant/auth/logout', 204, token=token2)
            finally:
                merchant_db.close()
                xxl_db.close()

        containers = json.loads(capture(ssh,
            'docker inspect roamly-cloud-merchant-1 roamly-cloud-platform-1 roamly-cloud-xxl-job-admin-1'))
        if any(item['State']['Health']['Status'] != 'healthy' for item in containers):
            raise AssertionError('An application recovery container is not healthy')
        published = capture(ssh, "docker ps --format '{{.Names}}|{{.Ports}}' | grep -E '0.0.0.0:|\\[::\\]:'")
        if published.splitlines() != ['roamly-cloud-gateway-1|0.0.0.0:18080->8080/tcp, [::]:18080->8080/tcp']:
            raise AssertionError('Unexpected published host port')
        logs = capture(ssh, 'docker logs --since 20m roamly-cloud-merchant-1 2>&1 | tail -n 600')
        if xxl['XXL_JOB_ACCESS_TOKEN'] in logs or xxl['XXL_JOB_DB_PASSWORD'] in logs:
            raise AssertionError('Restricted logs contain credentials')
        verified_at = datetime.now(timezone.utc).isoformat()
        checks = ['reviewed staggered thirty-second schedule',
                  'remote-success window remains DRAFT before recovery',
                  'remote-success window advances application and account atomically',
                  'original intent receives one success receipt', 'public idempotent replay preserved',
                  'platform outage reports failed job', 'outage keeps application DRAFT',
                  'outage writes no success receipt', 'platform recovery completes same intent',
                  'recovered application and account are PENDING', 'schedule remains active',
                  'participating containers healthy', 'restricted logs exclude credentials',
                  'only Gateway 18080 published']
        evidence = {'verificationGitSha': sha, 'merchantGitSha': merchant['gitSha'],
                    'merchantImageId': merchant['imageId'], 'xxlJobGitSha': xxl_evidence['gitSha'],
                    'xxlJobImageId': xxl_evidence['imageId'], 'verifiedAt': verified_at,
                    'jobHandler': 'merchantApplicationSubmissionRecovery',
                    'schedule': APPLICATION_SUBMISSION_RECOVERY_SCHEDULE,
                    'checks': checks, 'allPassed': True,
                    'remoteSuccessRecovered': recovered[0] == 'PENDING',
                    'platformOutageRecovered': recovered2[0] == 'PENDING',
                    'successLogIdPresent': success_log[0] > 0,
                    'failureLogIdPresent': failed_log[0] > 0,
                    'recoveryLogIdPresent': recovered_log[0] > 0,
                    'secretsExcludedFromEvidence': True}

        def update_merchant(value):
            value.update(merchantApplicationSubmissionRecoveryJobImplemented=True,
                         merchantApplicationSubmissionRecoveryJobVerified=True,
                         merchantApplicationAutomaticCrashRecoveryImplemented=True,
                         merchantApplicationSubmissionRecoveryVerifiedAt=verified_at,
                         merchantApplicationSubmissionRecoveryEvidence=
                         'docs/verification/merchant-application-recovery-xxl-job.json')
            value['notImplemented'] = [item for item in value.get('notImplemented', [])
                                       if item != 'phase 20 application crash-window automatic recovery']

        merchant = update_remote_json(ssh, 'merchant-verified.json', update_merchant)
        xxl_evidence = update_remote_json(ssh, 'xxl-job-verified.json', lambda value: value.update(
            merchantApplicationSubmissionRecoveryVerified=True,
            merchantApplicationSubmissionRecoveryVerifiedAt=verified_at))
    (ROOT / 'docs/verification/merchant-application-recovery-xxl-job.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/merchant-reference.json').write_text(
        json.dumps(merchant, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/xxl-job-deployment.json').write_text(
        json.dumps(xxl_evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(f'PASS: {len(checks)} merchant application recovery checks completed.')


if __name__ == '__main__':
    run()
