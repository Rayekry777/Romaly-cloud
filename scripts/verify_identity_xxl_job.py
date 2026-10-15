"""Verify identity XXL-JOB is the sole Outbox wakeup and preserves Broker outage recovery."""
from datetime import datetime, timezone
import json
from pathlib import Path
import secrets
import time

import pymysql

from deploy_rocketmq import admin, compose_command, wait_registered
from identity_xxl_job import SCHEDULE
from remote import connect, execute, REMOTE_ROOT
from verify_identity_profile_runtime import request
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]


def parse_env(path):
    return dict(line.split('=', 1) for line in path.read_text(encoding='utf-8').splitlines()
                if line and not line.startswith('#'))


def wait_event(database, admin_id, predicate, label, timeout=120):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        with database.cursor() as cursor:
            cursor.execute("""
                SELECT event_id,delivery_state,attempts FROM event_outbox
                WHERE producer_service='roamly-identity' AND event_type='AdminAuditRecorded'
                  AND payload->>'$.objectId'=%s ORDER BY created_at DESC LIMIT 1
                """, (admin_id,))
            row = cursor.fetchone()
        if row and predicate(row):
            return row
        time.sleep(.5)
    raise AssertionError(label)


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
            if row[1] != 200 or row[3] != 'http://identity:9998':
                raise AssertionError('Identity job used an unexpected trigger or executor address')
            return row
        time.sleep(1)
    raise AssertionError(f'Timed out waiting for identity XXL-JOB handle code {handle_code}')


def create_admin(database, label):
    username = label + '-' + secrets.token_hex(8)
    with database.cursor() as cursor:
        cursor.execute("""
            INSERT INTO admin_user(username,password_hash,display_name,role,status,force_password_change,version)
            VALUES (%s,%s,%s,'PLATFORM_ADMIN','ACTIVE',0,0)
            """, (username, '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO', 'XXL任务验收'))
        admin_id = str(cursor.lastrowid)
    return username, admin_id


def run():
    cloud = parse_env(ROOT / '.runtime/cloud.env')
    xxl = parse_env(ROOT / '.runtime/xxl-job.env')
    with connect() as ssh:
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + '/identity-verified.json') as stream:
                identity = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + '/xxl-job-verified.json') as stream:
                xxl_evidence = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + '/rocketmq-verified.json') as stream:
                broker = json.loads(stream.read())
        mysql_ip = container_ip(ssh, 'roamly-cloud-mysql-1')
        with forward(ssh, mysql_ip, 3306) as port:
            identity_db = pymysql.connect(host='127.0.0.1', port=port, user='roamly_identity',
                password=cloud['IDENTITY_DB_PASSWORD'], database='roamly_identity', autocommit=True)
            xxl_db = pymysql.connect(host='127.0.0.1', port=port, user='roamly_xxl_job',
                password=xxl['XXL_JOB_DB_PASSWORD'], database='roamly_xxl_job', autocommit=True)
            try:
                with xxl_db.cursor() as cursor:
                    cursor.execute("""
                        SELECT registry_value FROM xxl_job_registry
                        WHERE registry_group='EXECUTOR' AND registry_key='roamly-identity'
                        """)
                    registry = [row[0] for row in cursor.fetchall()]
                    if registry != ['http://identity:9998']:
                        raise AssertionError('Identity executor is not registered on the expected internal address')
                    cursor.execute("""
                        SELECT id,schedule_type,schedule_conf,executor_route_strategy,executor_block_strategy,
                               executor_timeout,executor_fail_retry_count FROM xxl_job_info
                        WHERE executor_handler='identityAuditDelivery'
                        """)
                    job = cursor.fetchone()
                    if job is None or job[1:] != ('CRON', SCHEDULE, 'FIRST', 'SERIAL_EXECUTION', 60, 2):
                        raise AssertionError('Identity delivery schedule differs from the reviewed contract')
                    job_id = job[0]
                    cursor.execute('UPDATE xxl_job_info SET trigger_status=0,trigger_next_time=0 WHERE id=%s', (job_id,))
                    cursor.execute('SELECT COALESCE(MAX(id),0) FROM xxl_job_log WHERE job_id=%s', (job_id,))
                    disabled_log = cursor.fetchone()[0]

                username, admin_id = create_admin(identity_db, 'xxl-only')
                request('POST', '/v1/admin/auth/login', {'username': username, 'password': 'Roamly123'})
                pending = wait_event(identity_db, admin_id, lambda row: True, 'Disabled job did not persist audit event')
                time.sleep(4)
                with identity_db.cursor() as cursor:
                    cursor.execute('SELECT delivery_state,attempts FROM event_outbox WHERE event_id=%s', (pending[0],))
                    disabled_state = cursor.fetchone()
                if disabled_state != ('PENDING', 0):
                    raise AssertionError('Legacy local schedule still dispatched while XXL-JOB was disabled')
                with xxl_db.cursor() as cursor:
                    cursor.execute('SELECT COALESCE(MAX(id),0) FROM xxl_job_log WHERE job_id=%s', (job_id,))
                    if cursor.fetchone()[0] != disabled_log:
                        raise AssertionError('Disabled XXL-JOB unexpectedly executed')
                    cursor.execute("""
                        UPDATE xxl_job_info SET trigger_status=1,trigger_next_time=%s,update_time=NOW()
                        WHERE id=%s
                        """, (int(time.time() * 1000) + 1000, job_id))
                first = wait_event(identity_db, admin_id,
                    lambda row: row[1] == 'CONFIRMED' and row[2] >= 1,
                    'Identity XXL-JOB did not confirm the pending event')
                success_log = wait_job_log(xxl_db, job_id, disabled_log, 200)

                outage_username, outage_admin_id = create_admin(identity_db, 'xxl-outage')
                with xxl_db.cursor() as cursor:
                    cursor.execute('SELECT COALESCE(MAX(id),0) FROM xxl_job_log WHERE job_id=%s', (job_id,))
                    before_outage = cursor.fetchone()[0]
                release = compose_command(broker['release'])
                if execute(ssh, release + ' stop rocketmq-broker rocketmq-nameserver'):
                    raise RuntimeError('Failed to stop RocketMQ for identity job verification')
                try:
                    request('POST', '/v1/admin/auth/login',
                        {'username': outage_username, 'password': 'Roamly123'})
                    failed_log = wait_job_log(xxl_db, job_id, before_outage, 500)
                    retained = wait_event(identity_db, outage_admin_id,
                        lambda row: row[1] != 'CONFIRMED' and row[2] >= 1,
                        'Broker outage did not retain the identity event')
                finally:
                    if execute(ssh, release + ' up -d --wait --wait-timeout 180 rocketmq-nameserver rocketmq-broker'):
                        raise RuntimeError('Failed to restore RocketMQ after identity job verification')
                wait_registered(ssh)
                recovered = wait_event(identity_db, outage_admin_id,
                    lambda row: row[1] == 'CONFIRMED' and row[2] > retained[2],
                    'Identity job did not recover the retained event', timeout=180)
                recovered_log = wait_job_log(xxl_db, job_id, failed_log[0], 200)
                queried = admin(ssh, ['queryMsgByKey', '-n', 'rocketmq-nameserver:9876',
                    '-t', 'roamly-domain-event', '-k', recovered[0]])
                if '#Message ID' not in queried or '#Offset' not in queried:
                    raise AssertionError('Recovered event is not queryable by its original eventId')
                with xxl_db.cursor() as cursor:
                    cursor.execute('SELECT trigger_status,trigger_next_time FROM xxl_job_info WHERE id=%s', (job_id,))
                    schedule = cursor.fetchone()
                if schedule[0] != 1 or schedule[1] <= int(time.time() * 1000):
                    raise AssertionError('Identity delivery schedule is not active after recovery')
            finally:
                identity_db.close()
                xxl_db.close()

        containers = json.loads(capture(ssh,
            'docker inspect roamly-cloud-identity-1 roamly-cloud-xxl-job-admin-1 '
            'roamly-cloud-rocketmq-broker-1 roamly-cloud-rocketmq-nameserver-1'))
        if any(item['State']['Health']['Status'] != 'healthy' for item in containers):
            raise AssertionError('An identity delivery container is not healthy after recovery')
        if any(item['HostConfig']['PortBindings'] for item in containers):
            raise AssertionError('Identity delivery components unexpectedly publish a host port')
        published = capture(ssh, "docker ps --format '{{.Names}}|{{.Ports}}' | grep -E '0.0.0.0:|\\[::\\]:'")
        if published.splitlines() != ['roamly-cloud-gateway-1|0.0.0.0:18080->8080/tcp, [::]:18080->8080/tcp']:
            raise AssertionError('Unexpected published host port')
        logs = capture(ssh, 'docker logs --since 20m roamly-cloud-identity-1 2>&1 | tail -n 500')
        logs += capture(ssh, 'docker logs --since 20m roamly-cloud-xxl-job-admin-1 2>&1 | tail -n 500')
        if xxl['XXL_JOB_ACCESS_TOKEN'] in logs or xxl['XXL_JOB_DB_PASSWORD'] in logs:
            raise AssertionError('Restricted logs contain XXL-JOB credentials')

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = [
            'identity executor registered on internal address', 'reviewed five-second serial schedule',
            'disabled job leaves event pending', 'legacy local schedule disabled',
            'enabled job confirms original event', 'Broker outage reports failed job',
            'Broker outage retains original event', 'Broker recovery confirms same eventId',
            'recovered event queryable in RocketMQ', 'schedule remains active',
            'participating containers healthy', 'restricted logs exclude credentials',
            'only Gateway 18080 published']
        evidence = {
            'identityGitSha': identity['gitSha'], 'identityImageId': identity['imageId'],
            'xxlJobGitSha': xxl_evidence['gitSha'], 'xxlJobImageId': xxl_evidence['imageId'],
            'verifiedAt': verified_at, 'jobHandler': 'identityAuditDelivery',
            'schedule': SCHEDULE, 'checks': checks, 'allPassed': True,
            'legacyScheduledDeliveryDisabled': True, 'storageFailureRetryVerified': True,
            'firstEventConfirmed': first[1] == 'CONFIRMED',
            'outageAttemptsBeforeRecovery': retained[2],
            'outageAttemptsAfterRecovery': recovered[2],
            'successLogIdPresent': success_log[0] > 0,
            'failureLogIdPresent': failed_log[0] > 0,
            'recoveryLogIdPresent': recovered_log[0] > 0,
            'secretsExcludedFromEvidence': True,
        }
        identity.update(xxlJobExecutorConfigured=True, xxlJobExecutorRegistered=True,
            identityAuditDeliveryJobImplemented=True, identityAuditDeliveryJobVerified=True,
            legacyScheduledDeliveryDisabled=True, identityAuditDeliveryVerifiedAt=verified_at)
        xxl_evidence.update(identityExecutorRegistered=True, identityAuditDeliveryVerified=True,
            identityAuditDeliveryVerifiedAt=verified_at)
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + '/identity-verified.json', 'w') as stream:
                stream.write(json.dumps(identity, indent=2) + '\n')
            with sftp.open(REMOTE_ROOT + '/xxl-job-verified.json', 'w') as stream:
                stream.write(json.dumps(xxl_evidence, indent=2) + '\n')
        (ROOT / 'docs/verification/identity-xxl-job.json').write_text(
            json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/verification/identity-deployment.json').write_text(
            json.dumps(identity, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/verification/xxl-job-deployment.json').write_text(
            json.dumps(xxl_evidence, indent=2) + '\n', encoding='utf-8')
        print(f'PASS: {len(checks)} identity XXL-JOB delivery checks completed.')


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=300)
    value = out.read().decode().strip()
    failure = out.channel.recv_exit_status()
    if failure:
        raise RuntimeError(err.read().decode().strip()[-2000:] or 'Remote verification command failed')
    return value


if __name__ == '__main__':
    run()
