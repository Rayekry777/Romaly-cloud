"""Verify product audit delivery through the real XXL-JOB runtime."""
import json
import secrets
import time

import pymysql

from product_xxl_job import AUDIT_DELIVERY_SCHEDULE
from remote import REMOTE_ROOT
from verify_product_draft_create import verify as verify_business
from verify_support_sla import capture, max_log, set_active
from vm_tunnel import container_ip, forward


HANDLER = 'productAuditDelivery'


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


def _job(database):
    with database.cursor() as cursor:
        cursor.execute("""SELECT id,schedule_type,schedule_conf,misfire_strategy,
            executor_route_strategy,executor_block_strategy,executor_timeout,
            executor_fail_retry_count FROM xxl_job_info WHERE executor_handler=%s""",
            (HANDLER,))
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


def verify(ssh, service_release, broker_release):
    tunnel, product, scheduler = _connections(ssh)
    synthetic = 'product-job-gate-' + secrets.token_hex(8)
    checks = []
    try:
        _wait_registration(scheduler)
        job = _job(scheduler)
        expected = ('CRON', AUDIT_DELIVERY_SCHEDULE, 'DO_NOTHING', 'FIRST',
                    'SERIAL_EXECUTION', 60, 2)
        if job is None or job[1:] != expected:
            raise AssertionError('Product audit XXL-JOB contract differs')
        job_id = job[0]
        set_active(scheduler, job_id, False)
        checks.append('product executor and five-second serial job definition verified')

        payload = json.dumps({'actorType': 'MERCHANT', 'actorId': '0',
            'action': 'MERCHANT_VOUCHER_DRAFT_CREATED',
            'objectType': 'VOUCHER_PRODUCT', 'objectId': '0',
            'result': 'SUCCEEDED', 'detail': None, 'traceId': synthetic},
            separators=(',', ':'))
        with product.cursor() as cursor:
            cursor.execute("""INSERT INTO event_outbox(event_id,event_type,aggregate_type,
                aggregate_id,aggregate_version,occurred_at,trace_id,producer_service,topic,
                payload,global_outcome,delivery_state,attempts,available_at)
                VALUES(%s,'OperationAuditRecorded','VoucherProduct','0',0,NOW(6),%s,
                'roamly-product','roamly.domain-event',%s,'COMMITTED','PENDING',0,NOW(6))""",
                (synthetic, synthetic, payload))
        time.sleep(7)
        with product.cursor() as cursor:
            cursor.execute('SELECT delivery_state,attempts FROM event_outbox WHERE event_id=%s',
                           (synthetic,))
            if cursor.fetchone() != ('PENDING', 0):
                raise AssertionError('Disabled product job allowed local polling')
            cursor.execute('DELETE FROM event_outbox WHERE event_id=%s', (synthetic,))
        checks.append('disabled job leaves eligible event pending with zero attempts')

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
        return {'checks': checks, 'fixtureRows': 0, 'jobId': job_id,
                'schedule': AUDIT_DELIVERY_SCHEDULE, 'business': business,
                'successLogs': successes, 'failureLogs': failures}
    finally:
        try:
            with product.cursor() as cursor:
                cursor.execute('DELETE FROM event_outbox WHERE event_id=%s', (synthetic,))
            job = _job(scheduler)
            if job:
                set_active(scheduler, job[0], True, 5000)
        finally:
            product.close(); scheduler.close(); tunnel.__exit__(None, None, None)


def set_job_enabled(ssh, enabled):
    tunnel, product, scheduler = _connections(ssh)
    try:
        job = _job(scheduler)
        if job is None:
            raise RuntimeError('Product audit job is missing')
        set_active(scheduler, job[0], enabled, 5000)
    finally:
        product.close(); scheduler.close(); tunnel.__exit__(None, None, None)


def verify_previous_failure(ssh):
    tunnel, product, scheduler = _connections(ssh)
    try:
        job = _job(scheduler)
        before = max_log(scheduler, job[0])
        set_active(scheduler, job[0], True, 5000)
        failure = _wait_failure(scheduler, job[0], before)
        set_active(scheduler, job[0], False)
        return failure[0]
    finally:
        product.close(); scheduler.close(); tunnel.__exit__(None, None, None)
