"""Verify product audit delivery through the real XXL-JOB runtime."""
import json
import secrets
import time

import pymysql

from product_xxl_job import AUDIT_DELIVERY_SCHEDULE, GLOBAL_OUTCOME_SCHEDULE
from remote import REMOTE_ROOT
from verify_product_draft_create import verify as verify_business
from verify_support_sla import capture, max_log, set_active
from vm_tunnel import container_ip, forward


HANDLER = 'productAuditDelivery'
OUTCOME_HANDLER = 'productGlobalOutcomeRecovery'


def _connections(ssh):
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
            core = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                        if '=' in line)
        with sftp.open(REMOTE_ROOT + '/xxl-job/secrets.env') as stream:
            xxl = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                       if '=' in line)
    tunnel = forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306)
    port = tunnel.__enter__()
    product = pymysql.connect(host='127.0.0.1', port=port, autocommit=True,
        user='roamly_product', password=core['PRODUCT_DB_PASSWORD'],
        database='roamly_product')
    scheduler = pymysql.connect(host='127.0.0.1', port=port, autocommit=True,
        user='roamly_xxl_job', password=xxl['XXL_JOB_DB_PASSWORD'],
        database='roamly_xxl_job')
    return tunnel, product, scheduler


def _job(database, handler=HANDLER):
    with database.cursor() as cursor:
        cursor.execute("""SELECT id,schedule_type,schedule_conf,misfire_strategy,
            executor_route_strategy,executor_block_strategy,executor_timeout,
            executor_fail_retry_count FROM xxl_job_info WHERE executor_handler=%s""",
            (handler,))
        return cursor.fetchone()


def _wait_registration(database, present=True, timeout=100):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        with database.cursor() as cursor:
            cursor.execute("""SELECT registry_value FROM xxl_job_registry
                WHERE registry_group='EXECUTOR' AND registry_key='roamly-product'""")
            rows = cursor.fetchall()
        matched = len(rows) == 1 and rows[0][0] == 'http://product:9993'
        if matched == present:
            return
        time.sleep(1)
    raise AssertionError('Product executor registration state differs')


def _wait_failure(database, job_id, after, timeout=120):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        with database.cursor() as cursor:
            cursor.execute("""SELECT id,trigger_code,handle_code FROM xxl_job_log
                WHERE job_id=%s AND id>%s AND (trigger_code<>200 OR handle_code<>200)
                ORDER BY id LIMIT 1""", (job_id, after))
            row = cursor.fetchone()
        if row:
            return row
        time.sleep(1)
    raise AssertionError('Product audit job failure log missing')


def _wait_jobs_quiet(database, job_ids, timeout=30):
    """Wait until a disabled scheduler has no dispatched or recently changing executions."""
    deadline = time.monotonic() + timeout
    previous = None
    stable = 0
    placeholders = ','.join(['%s'] * len(job_ids))
    while time.monotonic() < deadline:
        with database.cursor() as cursor:
            cursor.execute(f"""SELECT COALESCE(MAX(id),0),
                SUM(CASE WHEN trigger_code=200 AND handle_code=0 THEN 1 ELSE 0 END)
                FROM xxl_job_log WHERE job_id IN ({placeholders})""", tuple(job_ids))
            maximum, active = cursor.fetchone()
        current = (maximum, int(active or 0))
        stable = stable + 1 if current == previous and current[1] == 0 else 0
        if stable >= 5:
            return
        previous = current
        time.sleep(1)
    raise AssertionError('Product XXL-JOB executions did not become quiet after disable')


def verify(ssh, service_release, broker_release):
    tunnel, product, scheduler = _connections(ssh)
    synthetic = 'product-job-gate-' + secrets.token_hex(8)
    outcome_event = 'product-outcome-gate-' + secrets.token_hex(8)
    checks = []
    try:
        _wait_registration(scheduler)
        job = _job(scheduler)
        outcome_job = _job(scheduler, OUTCOME_HANDLER)
        expected = ('CRON', AUDIT_DELIVERY_SCHEDULE, 'DO_NOTHING', 'FIRST',
                    'SERIAL_EXECUTION', 60, 2)
        if job is None or job[1:] != expected:
            raise AssertionError('Product audit XXL-JOB contract differs')
        outcome_expected = ('CRON', GLOBAL_OUTCOME_SCHEDULE, 'DO_NOTHING', 'FIRST',
                            'SERIAL_EXECUTION', 60, 2)
        if outcome_job is None or outcome_job[1:] != outcome_expected:
            raise AssertionError('Product global-outcome XXL-JOB contract differs')
        job_id = job[0]
        outcome_job_id = outcome_job[0]
        set_active(scheduler, job_id, False)
        set_active(scheduler, outcome_job_id, False)
        _wait_jobs_quiet(scheduler, (job_id, outcome_job_id))
        checks.append('product executor and both five-second serial job definitions verified')

        payload = json.dumps({'actorType': 'MERCHANT', 'actorId': '0',
            'action': 'MERCHANT_VOUCHER_DRAFT_CREATED',
            'objectType': 'VOUCHER_PRODUCT', 'objectId': '0',
            'result': 'SUCCEEDED', 'detail': None, 'traceId': synthetic},
            separators=(',', ':'))
        missing_xid = 'verify-missing-' + secrets.token_hex(12)
        with product.cursor() as cursor:
            cursor.execute("""INSERT INTO event_outbox(event_id,event_type,aggregate_type,
                aggregate_id,aggregate_version,occurred_at,trace_id,producer_service,topic,
                payload,global_outcome,delivery_state,attempts,available_at)
                VALUES(%s,'OperationAuditRecorded','VoucherProduct','0',0,NOW(6),%s,
                'roamly-product','roamly.domain-event',%s,'COMMITTED','PENDING',0,NOW(6))""",
                (synthetic, synthetic, payload))
            cursor.execute("""INSERT INTO event_outbox(event_id,event_type,aggregate_type,
                aggregate_id,aggregate_version,occurred_at,trace_id,producer_service,topic,
                payload,global_xid,global_outcome,delivery_state,attempts,available_at)
                VALUES(%s,'ProductDiscoveryChanged','VoucherProduct','0',0,NOW(6),%s,
                'roamly-product','roamly.domain-event',JSON_OBJECT('verification',TRUE),
                %s,'UNKNOWN','PENDING',0,DATE_SUB(NOW(6),INTERVAL 2 SECOND))""",
                (outcome_event, outcome_event, missing_xid))
        time.sleep(7)
        with product.cursor() as cursor:
            cursor.execute('SELECT delivery_state,attempts FROM event_outbox WHERE event_id=%s',
                           (synthetic,))
            if cursor.fetchone() != ('PENDING', 0):
                raise AssertionError('Disabled product job allowed local polling')
            cursor.execute("""SELECT global_outcome,outcome_evidence,delivery_state,attempts
                FROM event_outbox WHERE event_id=%s""", (outcome_event,))
            if cursor.fetchone() != ('UNKNOWN', None, 'PENDING', 0):
                raise AssertionError('Disabled XXL-JOB allowed local global-outcome polling')
            cursor.execute('DELETE FROM event_outbox WHERE event_id=%s', (synthetic,))
        checks.append('disabled jobs leave audit and UNKNOWN events untouched by local polling')

        before = max_log(scheduler, job_id)
        set_active(scheduler, job_id, True, 5000)
        business = verify_business(ssh, service_release, broker_release)
        with scheduler.cursor() as cursor:
            cursor.execute("""SELECT COUNT(*) FROM xxl_job_log WHERE job_id=%s AND id>%s
                AND trigger_code=200 AND handle_code=200""", (job_id, before))
            successes = cursor.fetchone()[0]
            cursor.execute("""SELECT COUNT(*) FROM xxl_job_log WHERE job_id=%s AND id>%s
                AND trigger_code=200 AND handle_code<>200""", (job_id, before))
            failures = cursor.fetchone()[0]
        if successes < 1 or failures < 1:
            raise AssertionError('Product business verification lacked success/failure job logs')
        checks.append('real product facts produce successful and Broker-outage failed job logs')
        checks.extend(business['checks'])
        set_active(scheduler, job_id, False)
        before_outcome = max_log(scheduler, outcome_job_id)
        set_active(scheduler, outcome_job_id, True, 5000)
        outcome_failure = _wait_failure(scheduler, outcome_job_id, before_outcome)
        set_active(scheduler, outcome_job_id, False)
        with product.cursor() as cursor:
            cursor.execute("""SELECT global_outcome,outcome_evidence,delivery_state,attempts
                FROM event_outbox WHERE event_id=%s""", (outcome_event,))
            if cursor.fetchone() != ('UNKNOWN', None, 'PENDING', 0):
                raise AssertionError('HELD global outcome changed the original Outbox event')
            cursor.execute('DELETE FROM event_outbox WHERE event_id=%s', (outcome_event,))
        checks.append('missing TC outcome is retained and reported as an XXL-JOB failure')
        return {'checks': checks, 'fixtureRows': 0, 'jobId': job_id,
                'schedule': AUDIT_DELIVERY_SCHEDULE, 'business': business,
                'successLogs': successes, 'failureLogs': failures,
                'globalOutcomeJobId': outcome_job_id,
                'globalOutcomeSchedule': GLOBAL_OUTCOME_SCHEDULE,
                'globalOutcomeFailureLogId': outcome_failure[0]}
    finally:
        try:
            with product.cursor() as cursor:
                cursor.execute('DELETE FROM event_outbox WHERE event_id=%s', (synthetic,))
                cursor.execute('DELETE FROM event_outbox WHERE event_id=%s', (outcome_event,))
            job = _job(scheduler)
            if job:
                set_active(scheduler, job[0], True, 5000)
            outcome_job = _job(scheduler, OUTCOME_HANDLER)
            if outcome_job:
                set_active(scheduler, outcome_job[0], True, 5000)
        finally:
            product.close(); scheduler.close(); tunnel.__exit__(None, None, None)


def set_job_enabled(ssh, enabled):
    tunnel, product, scheduler = _connections(ssh)
    try:
        jobs = (_job(scheduler), _job(scheduler, OUTCOME_HANDLER))
        if any(job is None for job in jobs):
            raise RuntimeError('Product maintenance job is missing')
        for job in jobs:
            set_active(scheduler, job[0], enabled, 5000)
    finally:
        product.close(); scheduler.close(); tunnel.__exit__(None, None, None)


def verify_previous_failure(ssh):
    tunnel, product, scheduler = _connections(ssh)
    try:
        job = _job(scheduler, OUTCOME_HANDLER)
        before = max_log(scheduler, job[0])
        try:
            set_active(scheduler, job[0], True, 5000)
            return _wait_failure(scheduler, job[0], before)[0]
        finally:
            set_active(scheduler, job[0], False)
    finally:
        product.close(); scheduler.close(); tunnel.__exit__(None, None, None)
