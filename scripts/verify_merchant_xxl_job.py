"""Verify merchant XXL-JOB is the sole realtime Outbox wakeup and recovers from Broker outage."""
from datetime import datetime, timezone
import json
from pathlib import Path
import secrets
import subprocess
import time

import pymysql

from deploy_rocketmq import admin, compose_command, wait_registered
from merchant_xxl_job import SCHEDULE
from remote import connect, execute, REMOTE_ROOT
from verify_merchant_realtime import event_id, request
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'


def parse_env(path):
    return dict(line.split('=', 1) for line in path.read_text(encoding='utf-8').splitlines()
                if line and not line.startswith('#'))


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=300)
    value = out.read().decode().strip()
    failure = out.channel.recv_exit_status()
    if failure:
        raise RuntimeError(err.read().decode().strip()[-2000:] or 'Remote verification command failed')
    return value


def wait_event(database, expected_id, predicate, label, timeout=180):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        with database.cursor() as cursor:
            cursor.execute("""
                SELECT event_id,delivery_state,attempts FROM event_outbox WHERE event_id=%s
                """, (expected_id,))
            row = cursor.fetchone()
        if row and predicate(row):
            return row
        time.sleep(.5)
    raise AssertionError(label)


def inbox_count(database, expected_id):
    with database.cursor() as cursor:
        cursor.execute("""
            SELECT COUNT(*) FROM event_consumption
            WHERE consumer_name='roamly-platform-realtime' AND event_id=%s
            """, (expected_id,))
        return cursor.fetchone()[0]


def wait_inbox(database, expected_id, timeout=90):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if inbox_count(database, expected_id) == 1:
            return
        time.sleep(.5)
    raise AssertionError('Merchant realtime event did not reach platform Inbox exactly once')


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
                raise AssertionError('Merchant job used an unexpected trigger or executor address')
            return row
        time.sleep(1)
    raise AssertionError(f'Timed out waiting for merchant XXL-JOB handle code {handle_code}')


def create_reviewer(identity_database, label):
    username = label + '-' + secrets.token_hex(8)
    with identity_database.cursor() as cursor:
        cursor.execute("""
            INSERT INTO admin_user(username,password_hash,display_name,role,status,force_password_change,version)
            VALUES(%s,%s,'商户任务验收','MERCHANT_REVIEWER','ACTIVE',0,0)
            """, (username, PASSWORD_HASH))
    return username


def create_shop(merchant_database, label):
    with merchant_database.cursor() as cursor:
        cursor.execute("""
            INSERT INTO shop(name,type_id,city_code,district_code,images,area,address,x,y,
              avg_price,sold,comments,score,open_hours,status,source_application_id,
              business_hours_json,activated_at,version)
            VALUES(%s,101,'330100','330106','','任务验收','任务验收地址',120.1,30.2,
              80,0,0,0,'09:00-21:00','ACTIVE',%s,'[]',CURRENT_TIMESTAMP,0)
            """, (label, 8_000_000_000 + secrets.randbelow(900_000_000)))
        return cursor.lastrowid


def set_job(database, job_id, enabled):
    with database.cursor() as cursor:
        cursor.execute("""
            UPDATE xxl_job_info SET trigger_status=%s,trigger_next_time=%s,update_time=NOW()
            WHERE id=%s
            """, (1 if enabled else 0, int(time.time() * 1000) + 1000 if enabled else 0, job_id))


def update_remote_json(ssh, name, updater):
    path = REMOTE_ROOT + '/' + name
    with ssh.open_sftp() as sftp, sftp.open(path) as stream:
        value = json.loads(stream.read())
    updater(value)
    temporary = path + '.merchant-xxl-job.tmp'
    with ssh.open_sftp() as sftp, sftp.open(temporary, 'w') as stream:
        stream.write(json.dumps(value, ensure_ascii=False, indent=2))
    with ssh.open_sftp() as sftp:
        sftp.chmod(temporary, 0o600)
        sftp.posix_rename(temporary, path)
    return value


def run():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    pending = subprocess.check_output(['git', 'status', '--porcelain', '--',
        'scripts/verify_merchant_xxl_job.py', 'scripts/merchant_xxl_job.py',
        'roamly-merchant/src/main'], cwd=ROOT, text=True)
    if pending.strip():
        raise RuntimeError('Commit merchant XXL-JOB verification sources before VM execution')
    cloud = parse_env(ROOT / '.runtime/cloud.env')
    xxl = parse_env(ROOT / '.runtime/xxl-job.env')
    with connect() as ssh:
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + '/merchant-verified.json') as stream:
                merchant = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + '/xxl-job-verified.json') as stream:
                xxl_evidence = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + '/rocketmq-verified.json') as stream:
                broker = json.loads(stream.read())
        ancestor = subprocess.run(['git', 'merge-base', '--is-ancestor', merchant['gitSha'], sha],
                                  cwd=ROOT, check=False)
        if ancestor.returncode != 0:
            raise RuntimeError('VM merchant image is not an ancestor of the verification commit')
        mysql_ip = container_ip(ssh, 'roamly-cloud-mysql-1')
        with forward(ssh, mysql_ip, 3306) as port:
            identity_db = pymysql.connect(host='127.0.0.1', port=port, user='roamly_identity',
                password=cloud['IDENTITY_DB_PASSWORD'], database='roamly_identity', autocommit=True)
            merchant_db = pymysql.connect(host='127.0.0.1', port=port, user='roamly_merchant',
                password=cloud['MERCHANT_DB_PASSWORD'], database='roamly_merchant', autocommit=True)
            platform_db = pymysql.connect(host='127.0.0.1', port=port, user='roamly_platform',
                password=cloud['PLATFORM_DB_PASSWORD'], database='roamly_platform', autocommit=True)
            xxl_db = pymysql.connect(host='127.0.0.1', port=port, user='roamly_xxl_job',
                password=xxl['XXL_JOB_DB_PASSWORD'], database='roamly_xxl_job', autocommit=True)
            try:
                with xxl_db.cursor() as cursor:
                    cursor.execute("""
                        SELECT registry_value FROM xxl_job_registry
                        WHERE registry_group='EXECUTOR' AND registry_key='roamly-merchant'
                        """)
                    registry = [row[0] for row in cursor.fetchall()]
                    if registry != ['http://merchant:9997']:
                        raise AssertionError('Merchant executor is not registered on the expected internal address')
                    cursor.execute("""
                        SELECT id,schedule_type,schedule_conf,executor_route_strategy,executor_block_strategy,
                               executor_timeout,executor_fail_retry_count FROM xxl_job_info
                        WHERE executor_handler='merchantRealtimeDelivery'
                        """)
                    job = cursor.fetchone()
                    if job is None or job[1:] != ('CRON', SCHEDULE, 'FIRST', 'SERIAL_EXECUTION', 60, 2):
                        raise AssertionError('Merchant delivery schedule differs from the reviewed contract')
                    job_id = job[0]
                set_job(xxl_db, job_id, False)
                time.sleep(2)
                with xxl_db.cursor() as cursor:
                    cursor.execute('SELECT COALESCE(MAX(id),0) FROM xxl_job_log WHERE job_id=%s', (job_id,))
                    disabled_log = cursor.fetchone()[0]

                username = create_reviewer(identity_db, 'merchant-xxl')
                shop_id = create_shop(merchant_db, '调度停用验收-' + secrets.token_hex(4))
                token = request('POST', '/v1/admin/auth/login',
                    {'username': username, 'password': 'Roamly123'})['data']['token']
                disabled_key = 'merchant-xxl-disabled-' + secrets.token_hex(8)
                disabled_event = event_id('Shop', shop_id, disabled_key)
                suspended = request('POST', f'/v1/admin/shops/{shop_id}/suspension',
                    {'version': 0, 'reason': '调度停用验收'}, token,
                    headers={'Idempotency-Key': disabled_key})
                if suspended['data']['status'] != 'SUSPENDED':
                    raise AssertionError('Shop suspension business result changed')
                pending_event = wait_event(merchant_db, disabled_event, lambda row: True,
                    'Disabled job did not persist merchant realtime event')
                time.sleep(4)
                with merchant_db.cursor() as cursor:
                    cursor.execute('SELECT delivery_state,attempts FROM event_outbox WHERE event_id=%s',
                        (pending_event[0],))
                    disabled_state = cursor.fetchone()
                if disabled_state != ('PENDING', 0):
                    raise AssertionError('Legacy merchant local schedule still dispatched while XXL-JOB was disabled')
                with xxl_db.cursor() as cursor:
                    cursor.execute('SELECT COALESCE(MAX(id),0) FROM xxl_job_log WHERE job_id=%s', (job_id,))
                    if cursor.fetchone()[0] != disabled_log:
                        raise AssertionError('Disabled merchant XXL-JOB unexpectedly executed')
                set_job(xxl_db, job_id, True)
                first = wait_event(merchant_db, disabled_event,
                    lambda row: row[1] == 'CONFIRMED' and row[2] >= 1,
                    'Merchant XXL-JOB did not confirm the pending event')
                wait_inbox(platform_db, disabled_event)
                success_log = wait_job_log(xxl_db, job_id, disabled_log, 200)

                outage_key = 'merchant-xxl-outage-' + secrets.token_hex(8)
                outage_event = event_id('Shop', shop_id, outage_key)
                with xxl_db.cursor() as cursor:
                    cursor.execute('SELECT COALESCE(MAX(id),0) FROM xxl_job_log WHERE job_id=%s', (job_id,))
                    before_outage = cursor.fetchone()[0]
                release = compose_command(broker['release'])
                if execute(ssh, release + ' stop rocketmq-broker rocketmq-nameserver'):
                    raise RuntimeError('Failed to stop RocketMQ for merchant job verification')
                try:
                    activated = request('POST', f'/v1/admin/shops/{shop_id}/activation',
                        {'version': 1, 'reason': '消息中断恢复验收'}, token,
                        headers={'Idempotency-Key': outage_key})
                    if activated['data']['status'] != 'ACTIVE':
                        raise AssertionError('Shop activation did not commit while Broker was unavailable')
                    retained = wait_event(merchant_db, outage_event,
                        lambda row: row[1] != 'CONFIRMED' and row[2] >= 1,
                        'Broker outage did not retain the merchant event')
                    failed_log = wait_job_log(xxl_db, job_id, before_outage, 500)
                    if inbox_count(platform_db, outage_event) != 0:
                        raise AssertionError('Unconfirmed merchant event unexpectedly reached platform Inbox')
                finally:
                    if execute(ssh, release + ' up -d --wait --wait-timeout 180 rocketmq-nameserver rocketmq-broker'):
                        raise RuntimeError('Failed to restore RocketMQ after merchant job verification')
                wait_registered(ssh)
                recovered = wait_event(merchant_db, outage_event,
                    lambda row: row[1] == 'CONFIRMED' and row[2] > retained[2],
                    'Merchant job did not recover the retained event')
                wait_inbox(platform_db, outage_event)
                recovered_log = wait_job_log(xxl_db, job_id, failed_log[0], 200)
                queried = admin(ssh, ['queryMsgByKey', '-n', 'rocketmq-nameserver:9876',
                    '-t', 'roamly-realtime-event', '-k', recovered[0]])
                if '#Message ID' not in queried or '#Offset' not in queried:
                    raise AssertionError('Recovered merchant event is not queryable by its original eventId')
                if inbox_count(platform_db, outage_event) != 1:
                    raise AssertionError('Recovered merchant event was not consumed exactly once')
                with xxl_db.cursor() as cursor:
                    cursor.execute('SELECT trigger_status,trigger_next_time FROM xxl_job_info WHERE id=%s',
                        (job_id,))
                    schedule = cursor.fetchone()
                if schedule[0] != 1 or schedule[1] <= int(time.time() * 1000):
                    raise AssertionError('Merchant delivery schedule is not active after recovery')
            finally:
                identity_db.close()
                merchant_db.close()
                platform_db.close()
                xxl_db.close()

        containers = json.loads(capture(ssh,
            'docker inspect roamly-cloud-merchant-1 roamly-cloud-platform-1 '
            'roamly-cloud-xxl-job-admin-1 roamly-cloud-rocketmq-broker-1 '
            'roamly-cloud-rocketmq-nameserver-1'))
        if any(item['State']['Health']['Status'] != 'healthy' for item in containers):
            raise AssertionError('A merchant delivery container is not healthy after recovery')
        if any(item['HostConfig']['PortBindings'] for item in containers):
            raise AssertionError('Merchant delivery components unexpectedly publish a host port')
        published = capture(ssh, "docker ps --format '{{.Names}}|{{.Ports}}' | grep -E '0.0.0.0:|\\[::\\]:'")
        if published.splitlines() != ['roamly-cloud-gateway-1|0.0.0.0:18080->8080/tcp, [::]:18080->8080/tcp']:
            raise AssertionError('Unexpected published host port')
        logs = capture(ssh, 'docker logs --since 20m roamly-cloud-merchant-1 2>&1 | tail -n 500')
        logs += capture(ssh, 'docker logs --since 20m roamly-cloud-xxl-job-admin-1 2>&1 | tail -n 500')
        if xxl['XXL_JOB_ACCESS_TOKEN'] in logs or xxl['XXL_JOB_DB_PASSWORD'] in logs:
            raise AssertionError('Restricted logs contain XXL-JOB credentials')

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = [
            'merchant executor registered on internal address', 'reviewed five-second serial schedule',
            'disabled job leaves event pending', 'legacy local schedule disabled',
            'enabled job confirms original event', 'confirmed event consumed exactly once',
            'Broker outage reports failed job', 'Broker outage retains original event',
            'Broker recovery confirms same eventId', 'recovered event queryable in RocketMQ',
            'recovered event consumed exactly once', 'schedule remains active',
            'participating containers healthy', 'restricted logs exclude credentials',
            'only Gateway 18080 published']
        evidence = {
            'verificationGitSha': sha, 'merchantGitSha': merchant['gitSha'],
            'merchantImageId': merchant['imageId'], 'xxlJobGitSha': xxl_evidence['gitSha'],
            'xxlJobImageId': xxl_evidence['imageId'], 'verifiedAt': verified_at,
            'jobHandler': 'merchantRealtimeDelivery', 'schedule': SCHEDULE,
            'checks': checks, 'allPassed': True, 'legacyScheduledDeliveryDisabled': True,
            'firstEventConfirmed': first[1] == 'CONFIRMED',
            'outageAttemptsBeforeRecovery': retained[2],
            'outageAttemptsAfterRecovery': recovered[2],
            'successLogIdPresent': success_log[0] > 0,
            'failureLogIdPresent': failed_log[0] > 0,
            'recoveryLogIdPresent': recovered_log[0] > 0,
            'secretsExcludedFromEvidence': True,
        }
        merchant = update_remote_json(ssh, 'merchant-verified.json', lambda value: value.update(
            xxlJobExecutorConfigured=True, xxlJobExecutorRegistered=True,
            merchantRealtimeDeliveryJobImplemented=True, merchantRealtimeDeliveryJobVerified=True,
            legacyScheduledDeliveryDisabled=True, merchantRealtimeDeliveryVerifiedAt=verified_at))
        xxl_evidence = update_remote_json(ssh, 'xxl-job-verified.json', lambda value: value.update(
            merchantExecutorRegistered=True, merchantRealtimeDeliveryVerified=True,
            merchantRealtimeDeliveryVerifiedAt=verified_at))
    (ROOT / 'docs/verification/merchant-xxl-job.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/merchant-reference.json').write_text(
        json.dumps(merchant, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/xxl-job-deployment.json').write_text(
        json.dumps(xxl_evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(f'PASS: {len(checks)} merchant XXL-JOB delivery checks completed.')


if __name__ == '__main__':
    run()
