"""Verify support SLA refresh and idle close through the real XXL-JOB runtime."""
import secrets
import time

import pymysql

from remote import REMOTE_ROOT
from support_xxl_job import IDLE_CLOSE_SCHEDULE, SLA_SCHEDULE
from vm_tunnel import container_ip, forward


HANDLERS = ('supportSlaRefresh', 'supportIdleClose')


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=300)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1800:] or 'Remote command failed')
    return value


def wait_healthy(ssh, container, timeout=180):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        state = capture(ssh, "docker inspect " + container
            + " --format '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}'")
        if state == 'healthy':
            return
        time.sleep(2)
    raise AssertionError(container + ' did not become healthy')


def wait_registration(database, after_update=None, timeout=90):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        with database.cursor() as cursor:
            cursor.execute("""SELECT registry_value,
                DATE_FORMAT(update_time,'%%Y-%%m-%%d %%H:%%i:%%s'),
                TIMESTAMPDIFF(SECOND,update_time,NOW())
                FROM xxl_job_registry WHERE registry_group='EXECUTOR'
                  AND registry_key='roamly-support'""")
            rows = cursor.fetchall()
        if len(rows) == 1 and rows[0][0] == 'http://support:9994' \
                and rows[0][1] is not None and -5 <= rows[0][2] <= 30 \
                and (after_update is None or rows[0][1] > after_update):
            return rows[0][1]
        time.sleep(1)
    raise AssertionError('Support executor did not publish a fresh internal registration')


def set_active(database, job_id, active, trigger_delay_ms=5000):
    with database.cursor() as cursor:
        cursor.execute("""UPDATE xxl_job_info SET trigger_status=%s,
            trigger_next_time=%s,update_time=NOW() WHERE id=%s""",
            (1 if active else 0,
             int(time.time() * 1000) + trigger_delay_ms if active else 0, job_id))


def max_log(database, job_id):
    with database.cursor() as cursor:
        cursor.execute('SELECT COALESCE(MAX(id),0) FROM xxl_job_log WHERE job_id=%s', (job_id,))
        return cursor.fetchone()[0]


def wait_log(database, job_id, after, success, timeout=150):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        with database.cursor() as cursor:
            cursor.execute("""SELECT id,trigger_code,handle_code,executor_address,handle_msg
                FROM xxl_job_log WHERE job_id=%s AND id>%s ORDER BY id LIMIT 1""",
                (job_id, after))
            row = cursor.fetchone()
        if row and ((row[1] == 200 and row[2] == 200) if success else row[1] != 200):
            if success and row[3] != 'http://support:9994':
                raise AssertionError('Support job used an unexpected executor address')
            if not success and row[3] not in (None, 'http://support:9994'):
                raise AssertionError('Support job failure used an unexpected executor address')
            return row
        time.sleep(1)
    expectation = 'success' if success else 'trigger failure'
    raise AssertionError('Timed out waiting for support XXL-JOB ' + expectation)


def connect_databases(ssh):
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
            core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
        with sftp.open(REMOTE_ROOT + '/xxl-job/secrets.env') as stream:
            xxl = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    mysql_ip = container_ip(ssh, 'roamly-cloud-mysql-1')
    tunnel = forward(ssh, mysql_ip, 3306)
    port = tunnel.__enter__()
    args = dict(host='127.0.0.1', port=port, autocommit=True)
    support = pymysql.connect(**args, user='roamly_support',
        password=core['SUPPORT_DB_PASSWORD'], database='roamly_support')
    scheduler = pymysql.connect(**args, user='roamly_xxl_job',
        password=xxl['XXL_JOB_DB_PASSWORD'], database='roamly_xxl_job',
        init_command="SET time_zone='+08:00'")
    return tunnel, support, scheduler


def read_jobs(database):
    with database.cursor() as cursor:
        cursor.execute("""SELECT id,executor_handler,schedule_type,schedule_conf,
            misfire_strategy,executor_route_strategy,executor_block_strategy,
            executor_timeout,executor_fail_retry_count FROM xxl_job_info
            WHERE executor_handler IN ('supportSlaRefresh','supportIdleClose')""")
        rows = cursor.fetchall()
    return {row[1]: row for row in rows}


def verify(ssh):
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    base = 9_570_000_000 + int(suffix) * 20
    ids = tuple(base + index for index in range(1, 11))
    checks = []
    tunnel, support, scheduler = connect_databases(ssh)
    support_stopped = False
    failure_log = recovery_log = None
    try:
        with support.cursor() as cursor:
            cursor.execute("SELECT version,success FROM flyway_schema_history "
                           "WHERE version IS NOT NULL ORDER BY installed_rank")
            if cursor.fetchall() != (('1', 1), ('2', 1)):
                raise AssertionError('Support Flyway history differs')
            try:
                cursor.execute('SELECT 1 FROM roamly_identity.user LIMIT 1')
                raise AssertionError('Support account unexpectedly read identity')
            except pymysql.err.OperationalError as error:
                if error.args[0] != 1142:
                    raise
        checks.append('support remains V2 and its account cannot read identity')

        registered_at = wait_registration(scheduler)
        jobs = read_jobs(scheduler)
        expected = {
            'supportSlaRefresh': ('CRON', SLA_SCHEDULE, 'DO_NOTHING', 'FIRST',
                                  'SERIAL_EXECUTION', 60, 2),
            'supportIdleClose': ('CRON', IDLE_CLOSE_SCHEDULE, 'DO_NOTHING', 'FIRST',
                                 'SERIAL_EXECUTION', 120, 2)}
        if set(jobs) != set(expected):
            raise AssertionError('Support XXL-JOB handler set differs')
        for handler, contract in expected.items():
            if jobs[handler][2:] != contract:
                raise AssertionError('Support XXL-JOB contract differs: ' + handler)
            set_active(scheduler, jobs[handler][0], False)
        checks.append('support executor registered with reviewed minute and hourly serial schedules')

        rows = (
            (ids[0], 'OPEN', 0, -1, 0, 0, 4),
            (ids[1], 'RESOLVED', 0, -1, -8, -8, 4),
            (ids[2], 'OPEN', 0, 60, 0, 0, 4),
            (ids[3], 'RESOLVED', 0, 60, -8, -8, 4),
            (ids[4], 'WAITING_CUSTOMER', 0, 60, -8, 0, 4),
            (ids[5], 'WAITING_MERCHANT', 0, 60, 0, -8, 4),
            (ids[6], 'WAITING_INTERNAL', 0, 60, -8, -8, 4),
            (ids[7], 'OPEN', 0, 60, -8, -8, 4),
            (ids[8], 'RESOLVED', 0, 60, 0, 0, 4))
        with support.cursor() as cursor:
            for index, (ticket_id, status, breached, sla_minutes,
                        message_days, update_days, version) in enumerate(rows):
                cursor.execute("""INSERT INTO customer_service_ticket(
                    id,ticket_no,type,status,priority,applicant_type,applicant_id,
                    subject,created_by_type,created_by_id,last_message_time,sla_deadline,
                    sla_breached,version,create_time,update_time)
                    VALUES(%s,%s,'GENERAL',%s,'NORMAL','CONSUMER',%s,%s,'CONSUMER',%s,
                    DATE_ADD(NOW(),INTERVAL %s DAY),DATE_ADD(NOW(),INTERVAL %s MINUTE),
                    %s,%s,DATE_SUB(NOW(),INTERVAL 9 DAY),DATE_ADD(NOW(),INTERVAL %s DAY))""",
                    (ticket_id, 'SLA' + suffix + str(index), status, base + 100,
                     'SLA维护验收' + str(index), base + 100, message_days,
                     sla_minutes, breached, version, update_days))

        sla_id = jobs['supportSlaRefresh'][0]
        idle_id = jobs['supportIdleClose'][0]
        before_sla = max_log(scheduler, sla_id)
        set_active(scheduler, sla_id, True)
        sla_log = wait_log(scheduler, sla_id, before_sla, True)
        set_active(scheduler, sla_id, False)
        with support.cursor() as cursor:
            cursor.execute("SELECT id,sla_breached,version FROM customer_service_ticket "
                           "WHERE id IN (%s,%s,%s) ORDER BY id", ids[:3])
            if cursor.fetchall() != ((ids[0], 1, 4), (ids[1], 0, 4), (ids[2], 0, 4)):
                raise AssertionError('SLA refresh facts differ from the monolith rule')
        checks.append('minute handler marks only overdue non-terminal tickets without changing version')

        before_idle = max_log(scheduler, idle_id)
        set_active(scheduler, idle_id, True)
        idle_log = wait_log(scheduler, idle_id, before_idle, True)
        set_active(scheduler, idle_id, False)
        with support.cursor() as cursor:
            cursor.execute("""SELECT id,status,version,closed_time IS NOT NULL,
                TIMESTAMPDIFF(SECOND,closed_time,reopen_deadline)
                FROM customer_service_ticket WHERE id IN (%s,%s,%s,%s,%s,%s)
                ORDER BY id""", ids[3:9])
            facts = cursor.fetchall()
        expected_facts = (
            (ids[3], 'CLOSED', 5, 1, 604800),
            (ids[4], 'CLOSED', 5, 1, 604800),
            (ids[5], 'CLOSED', 5, 1, 604800),
            (ids[6], 'WAITING_INTERNAL', 4, 0, None),
            (ids[7], 'OPEN', 4, 0, None),
            (ids[8], 'RESOLVED', 4, 0, None))
        if facts != expected_facts:
            raise AssertionError('Idle close facts differ from the monolith rule')
        checks.append('hourly handler honors status and either-idle-clock rules with seven-day reopen window')

        repeat_before = max_log(scheduler, idle_id)
        set_active(scheduler, idle_id, True)
        repeat_log = wait_log(scheduler, idle_id, repeat_before, True)
        set_active(scheduler, idle_id, False)
        with support.cursor() as cursor:
            cursor.execute("SELECT id,version FROM customer_service_ticket WHERE id IN (%s,%s,%s) "
                           "ORDER BY id", ids[3:6])
            if cursor.fetchall() != ((ids[3], 5), (ids[4], 5), (ids[5], 5)):
                raise AssertionError('Repeated idle close advanced versions twice')
        checks.append('repeated idle close is a no-op and does not advance ticket versions twice')

        with support.cursor() as cursor:
            cursor.execute("""INSERT INTO customer_service_ticket(
                id,ticket_no,type,status,priority,applicant_type,applicant_id,
                subject,created_by_type,created_by_id,last_message_time,sla_deadline,
                sla_breached,version)
                VALUES(%s,%s,'GENERAL','OPEN','NORMAL','CONSUMER',%s,'SLA故障恢复',
                'CONSUMER',%s,NOW(),DATE_SUB(NOW(),INTERVAL 1 MINUTE),0,2)""",
                (ids[9], 'SLAF' + suffix, base + 100, base + 100))
        failed_before = max_log(scheduler, sla_id)
        capture(ssh, 'docker stop roamly-cloud-support-1')
        support_stopped = True
        set_active(scheduler, sla_id, True)
        failure_log = wait_log(scheduler, sla_id, failed_before, False)
        set_active(scheduler, sla_id, False)
        with support.cursor() as cursor:
            cursor.execute('SELECT sla_breached,version FROM customer_service_ticket WHERE id=%s',
                           (ids[9],))
            if cursor.fetchone() != (0, 2):
                raise AssertionError('Executor outage changed support facts')
        capture(ssh, 'docker start roamly-cloud-support-1')
        support_stopped = False
        wait_healthy(ssh, 'roamly-cloud-support-1')
        wait_registration(scheduler, registered_at)
        recovery_before = max_log(scheduler, sla_id)
        set_active(scheduler, sla_id, True)
        recovery_log = wait_log(scheduler, sla_id, recovery_before, True)
        set_active(scheduler, sla_id, False)
        with support.cursor() as cursor:
            cursor.execute('SELECT sla_breached,version FROM customer_service_ticket WHERE id=%s',
                           (ids[9],))
            if cursor.fetchone() != (1, 2):
                raise AssertionError('Recovered SLA job did not apply the pending fact')
        checks.append('executor outage records a trigger failure and recovery applies the pending SLA fact')

        for handler in HANDLERS:
            set_active(scheduler, jobs[handler][0], True, 5000)
        deadline = time.monotonic() + 30
        while time.monotonic() < deadline:
            with scheduler.cursor() as cursor:
                cursor.execute("""SELECT COUNT(*) FROM xxl_job_info
                    WHERE executor_handler IN ('supportSlaRefresh','supportIdleClose')
                      AND trigger_status=1 AND trigger_next_time>%s""",
                    (int(time.time() * 1000),))
                if cursor.fetchone()[0] == 2:
                    break
            time.sleep(1)
        else:
            raise AssertionError('Support schedules did not advance to future triggers')
        checks.append('both maintenance schedules remain active with future trigger times')
    finally:
        if support_stopped:
            try:
                capture(ssh, 'docker start roamly-cloud-support-1')
                wait_healthy(ssh, 'roamly-cloud-support-1')
            except Exception:
                pass
        try:
            with support.cursor() as cursor:
                placeholders = ','.join(['%s'] * len(ids))
                cursor.execute('DELETE FROM customer_service_ticket WHERE id IN ('
                               + placeholders + ')', ids)
            jobs = read_jobs(scheduler)
            for handler in HANDLERS:
                if handler in jobs:
                    set_active(scheduler, jobs[handler][0], True, 5000)
        finally:
            support.close()
            scheduler.close()
            tunnel.__exit__(None, None, None)

    return {'checks': checks, 'fixtureRows': 0,
            'jobHandlers': list(HANDLERS),
            'schedules': {'supportSlaRefresh': SLA_SCHEDULE,
                          'supportIdleClose': IDLE_CLOSE_SCHEDULE},
            'slaLogId': sla_log[0], 'idleLogId': idle_log[0],
            'repeatLogId': repeat_log[0],
            'failureLogId': failure_log[0], 'recoveryLogId': recovery_log[0]}


def set_jobs_enabled(ssh, enabled):
    """Pause or resume both reviewed jobs around cross-version rollback."""
    tunnel, support, scheduler = connect_databases(ssh)
    try:
        jobs = read_jobs(scheduler)
        if set(jobs) != set(HANDLERS):
            raise RuntimeError('Support maintenance jobs are missing')
        for handler in HANDLERS:
            set_active(scheduler, jobs[handler][0], enabled, 5000)
    finally:
        support.close(); scheduler.close(); tunnel.__exit__(None, None, None)
