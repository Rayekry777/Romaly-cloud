"""Verify support audit Outbox delivery through the real XXL-JOB executor."""
import secrets
import time

import pymysql

from remote import REMOTE_ROOT
from support_xxl_job import AUDIT_DELIVERY_SCHEDULE
from verify_support_consumer_read import (PASSWORD_HASH, post, request,
                                          request_status)
from verify_support_sla import (capture, max_log, set_active, wait_healthy,
                                wait_registration)
from vm_tunnel import container_ip, forward


HANDLER = 'supportAuditDelivery'


def _job(database):
    with database.cursor() as cursor:
        cursor.execute("""SELECT id,schedule_type,schedule_conf,misfire_strategy,
            executor_route_strategy,executor_block_strategy,executor_timeout,
            executor_fail_retry_count FROM xxl_job_info WHERE executor_handler=%s""",
            (HANDLER,))
        return cursor.fetchone()


def _wait_job_log(database, job_id, after, success, timeout=150):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        with database.cursor() as cursor:
            cursor.execute("""SELECT id,trigger_code,handle_code,executor_address
                FROM xxl_job_log WHERE job_id=%s AND id>%s ORDER BY id LIMIT 1""",
                (job_id, after))
            row = cursor.fetchone()
        if row:
            completed = row[1] != 200 or row[2] not in (0, None)
            passed = row[1] == 200 and row[2] == 200
            failed = completed and not passed
            if (success and passed) or (not success and failed):
                if row[3] not in (None, 'http://support:9994'):
                    raise AssertionError('Audit job used an unexpected executor address')
                return row
        time.sleep(1)
    raise AssertionError('Timed out waiting for audit job '
                         + ('success' if success else 'failure'))


def _wait_delivery(support, platform, aggregate_id, event_id=None, timeout=100):
    deadline = time.monotonic() + timeout
    last = None
    count = 0
    while time.monotonic() < deadline:
        with support.cursor() as cursor:
            cursor.execute("""SELECT event_id,delivery_state,attempts
                FROM event_outbox WHERE producer_service='roamly-support'
                  AND aggregate_id=%s AND event_type='OperationAuditRecorded'
                ORDER BY created_at DESC LIMIT 1""", (str(aggregate_id),))
            last = cursor.fetchone()
        if last:
            with platform.cursor() as cursor:
                cursor.execute("""SELECT COUNT(*) FROM operation_audit_log
                    WHERE object_type='CUSTOMER_SERVICE_TICKET' AND object_id=%s
                      AND action='CUSTOMER_SERVICE_TICKET_CLAIMED'""",
                    (str(aggregate_id),))
                count = cursor.fetchone()[0]
            if last[1] == 'CONFIRMED' and count == 1 \
                    and (event_id is None or last[0] == event_id):
                return last
        time.sleep(1)
    raise AssertionError(f'Audit event did not converge: event={last}; count={count}')


def _claim(ticket_id, token):
    status, body = request_status(
        'POST', f'/v1/admin/customer-service/tickets/{ticket_id}/claim', token)
    if status != 200 or body.get('code') != 'OK':
        raise AssertionError('Support claim did not succeed through Gateway')


def verify(ssh):
    suffix = secrets.token_hex(5)
    base = 9_985_000_000 + secrets.randbelow(100_000) * 10
    ticket_ids = (base + 1, base + 2)
    username = 'support-audit-job-' + suffix
    checks = []
    token = None
    event_ids = []
    platform_stopped = False

    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
            core = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                        if '=' in line)
        with sftp.open(REMOTE_ROOT + '/xxl-job/secrets.env') as stream:
            xxl = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                       if '=' in line)
    tunnel = forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306)
    port = tunnel.__enter__()
    args = dict(host='127.0.0.1', port=port, autocommit=True,
                charset='utf8mb4')
    identity = pymysql.connect(**args, user='roamly_identity',
        password=core['IDENTITY_DB_PASSWORD'], database='roamly_identity')
    support = pymysql.connect(**args, user='roamly_support',
        password=core['SUPPORT_DB_PASSWORD'], database='roamly_support')
    platform = pymysql.connect(**args, user='roamly_platform',
        password=core['PLATFORM_DB_PASSWORD'], database='roamly_platform')
    scheduler = pymysql.connect(**args, user='roamly_xxl_job',
        password=xxl['XXL_JOB_DB_PASSWORD'], database='roamly_xxl_job',
        init_command="SET time_zone='+08:00'")
    try:
        wait_registration(scheduler)
        job = _job(scheduler)
        expected = ('CRON', AUDIT_DELIVERY_SCHEDULE, 'DO_NOTHING', 'FIRST',
                    'SERIAL_EXECUTION', 60, 2)
        if job is None or job[1:] != expected:
            raise AssertionError('Support audit XXL-JOB contract differs')
        job_id = job[0]
        set_active(scheduler, job_id, False)
        checks.append('five-second serial audit job definition verified')

        with support.cursor() as cursor:
            cursor.execute("SELECT version,success FROM flyway_schema_history "
                           "WHERE version IS NOT NULL ORDER BY installed_rank")
            if cursor.fetchall() != (('1', 1), ('2', 1)):
                raise AssertionError('Support Flyway history differs')
            try:
                cursor.execute('SELECT 1 FROM roamly_platform.operation_audit_log LIMIT 1')
                raise AssertionError('Support account unexpectedly read platform')
            except pymysql.err.OperationalError as error:
                if error.args[0] != 1142:
                    raise
        checks.append('support remains V2 and cannot read platform database')

        with identity.cursor() as cursor:
            cursor.execute("""INSERT INTO admin_user(username,password_hash,display_name,
                role,status,force_password_change,version)
                VALUES(%s,%s,'审计任务验收','CUSTOMER_SERVICE','ACTIVE',0,0)""",
                (username, PASSWORD_HASH))
            admin_id = cursor.lastrowid
        token = post('/v1/admin/auth/login', {
            'username': username, 'password': 'Roamly123'})['data']['token']
        with support.cursor() as cursor:
            for index, ticket_id in enumerate(ticket_ids):
                cursor.execute("""INSERT INTO customer_service_ticket(
                    id,ticket_no,type,status,priority,applicant_type,applicant_id,
                    subject,created_by_type,created_by_id,last_message_time,
                    sla_deadline,sla_breached,has_internal_note,version)
                    VALUES(%s,%s,'GENERAL','OPEN','NORMAL','CONSUMER',%s,
                    '审计任务验收','CONSUMER',%s,NOW(),DATE_ADD(NOW(),INTERVAL 4 HOUR),
                    0,0,1)""", (ticket_id, f'AUDIT-JOB-{suffix}-{index}',
                                 base + 100 + index, base + 100 + index))

        _claim(ticket_ids[0], token)
        time.sleep(7)
        with support.cursor() as cursor:
            cursor.execute("""SELECT event_id,delivery_state,attempts FROM event_outbox
                WHERE aggregate_id=%s ORDER BY created_at DESC LIMIT 1""",
                (str(ticket_ids[0]),))
            first = cursor.fetchone()
        if first is None or first[1:] != ('PENDING', 0):
            raise AssertionError('Disabled audit job allowed a local scheduler to claim event')
        event_ids.append(first[0])
        checks.append('disabled job leaves event pending with zero attempts')

        success_before = max_log(scheduler, job_id)
        set_active(scheduler, job_id, True, 5000)
        success_log = _wait_job_log(scheduler, job_id, success_before, True)
        _wait_delivery(support, platform, ticket_ids[0], first[0])
        checks.append('enabled job confirms original event and one platform audit fact')

        set_active(scheduler, job_id, False)
        capture(ssh, 'docker stop -t 20 roamly-cloud-platform-1')
        platform_stopped = True
        failure_before = max_log(scheduler, job_id)
        _claim(ticket_ids[1], token)
        set_active(scheduler, job_id, True, 5000)
        failure_log = _wait_job_log(scheduler, job_id, failure_before, False)
        set_active(scheduler, job_id, False)
        with support.cursor() as cursor:
            cursor.execute("""SELECT event_id,delivery_state,attempts FROM event_outbox
                WHERE aggregate_id=%s ORDER BY created_at DESC LIMIT 1""",
                (str(ticket_ids[1]),))
            failed = cursor.fetchone()
        if failed is None or failed[1] == 'CONFIRMED' or failed[2] < 1:
            raise AssertionError('Platform outage did not retain attempted audit event')
        event_ids.append(failed[0])
        checks.append('platform outage reports job failure and retains attempted event')

        capture(ssh, 'docker start roamly-cloud-platform-1')
        wait_healthy(ssh, 'roamly-cloud-platform-1')
        platform_stopped = False
        recovery_before = max_log(scheduler, job_id)
        set_active(scheduler, job_id, True, 5000)
        recovery_log = _wait_job_log(scheduler, job_id, recovery_before, True)
        recovered = _wait_delivery(support, platform, ticket_ids[1], failed[0])
        if recovered[0] != failed[0]:
            raise AssertionError('Audit recovery changed event ID')
        checks.append('platform recovery confirms same event exactly once')
        set_active(scheduler, job_id, True, 5000)
    finally:
        if platform_stopped:
            try:
                capture(ssh, 'docker start roamly-cloud-platform-1')
                wait_healthy(ssh, 'roamly-cloud-platform-1')
            except Exception:
                pass
        try:
            job = _job(scheduler)
            if job:
                set_active(scheduler, job[0], True, 5000)
            if token:
                try:
                    request('POST', '/v1/admin/auth/logout', token, expected=204)
                except Exception:
                    pass
            if event_ids:
                placeholders = ','.join(['%s'] * len(event_ids))
                with platform.cursor() as cursor:
                    cursor.execute('DELETE FROM operation_audit_log WHERE trace_id IN ('
                                   + placeholders + ')', tuple(event_ids))
                    cursor.execute("""DELETE FROM command_deduplication
                        WHERE caller_service='roamly-support'
                          AND command_type='AUDIT_APPEND' AND idempotency_key IN ("""
                        + placeholders + ')', tuple(event_ids))
            with support.cursor() as cursor:
                placeholders = ','.join(['%s'] * len(ticket_ids))
                cursor.execute('DELETE FROM customer_service_message WHERE ticket_id IN ('
                               + placeholders + ')', ticket_ids)
                cursor.execute("DELETE FROM event_outbox WHERE producer_service='roamly-support' "
                               "AND aggregate_id IN (" + placeholders + ')',
                               tuple(str(value) for value in ticket_ids))
                cursor.execute('DELETE FROM customer_service_ticket WHERE id IN ('
                               + placeholders + ')', ticket_ids)
            with identity.cursor() as cursor:
                cursor.execute('DELETE FROM admin_user WHERE username=%s', (username,))
        finally:
            identity.close(); support.close(); platform.close(); scheduler.close()
            tunnel.__exit__(None, None, None)

    return {'checks': checks, 'fixtureRows': 0, 'jobId': job_id,
            'schedule': AUDIT_DELIVERY_SCHEDULE,
            'successLogId': success_log[0], 'failureLogId': failure_log[0],
            'recoveryLogId': recovery_log[0]}


def set_audit_job_enabled(ssh, enabled):
    """Pause or resume only the support audit delivery job."""
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/xxl-job/secrets.env') as stream:
        xxl = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                   if '=' in line)
    tunnel = forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306)
    port = tunnel.__enter__()
    scheduler = pymysql.connect(host='127.0.0.1', port=port, autocommit=True,
        user='roamly_xxl_job', password=xxl['XXL_JOB_DB_PASSWORD'],
        database='roamly_xxl_job')
    try:
        job = _job(scheduler)
        if job is None:
            raise RuntimeError('Support audit job is missing')
        set_active(scheduler, job[0], enabled, 5000)
    finally:
        scheduler.close(); tunnel.__exit__(None, None, None)


def verify_handler_unavailable(ssh):
    """Prove that the previous support image cannot execute the new handler."""
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/xxl-job/secrets.env') as stream:
        xxl = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                   if '=' in line)
    tunnel = forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306)
    port = tunnel.__enter__()
    scheduler = pymysql.connect(host='127.0.0.1', port=port, autocommit=True,
        user='roamly_xxl_job', password=xxl['XXL_JOB_DB_PASSWORD'],
        database='roamly_xxl_job')
    try:
        wait_registration(scheduler)
        job = _job(scheduler)
        before = max_log(scheduler, job[0])
        set_active(scheduler, job[0], True, 5000)
        result = _wait_job_log(scheduler, job[0], before, False)
        set_active(scheduler, job[0], False)
        return result[0]
    finally:
        scheduler.close(); tunnel.__exit__(None, None, None)
