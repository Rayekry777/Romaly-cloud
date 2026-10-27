"""Verify refund execution, lease recovery and failure handling on the authorized VM."""
from datetime import datetime, timezone
import json
import secrets
import time
import urllib.error
import urllib.request
import uuid

import pymysql

from finance_xxl_job import EXECUTION_SCHEDULE, OUTBOX_SCHEDULE
from remote import HOST, REMOTE_ROOT
from vm_tunnel import container_ip, forward


CONSUMER = 'roamly-finance-refund-execution'


def wait_for(label, query, accepted, timeout=150):
    deadline = time.monotonic() + timeout
    last = None
    while time.monotonic() < deadline:
        last = query()
        if accepted(last):
            return last
        time.sleep(1)
    raise AssertionError(label + ' timed out; last=' + repr(last))


def activate(database, job_id):
    with database.cursor() as cursor:
        cursor.execute("""UPDATE xxl_job_info SET trigger_status=1,
            trigger_next_time=%s,update_time=NOW() WHERE id=%s""",
            (int(time.time() * 1000) + 1000, job_id))


def insert_fixture(trade, finance, base, scenario, processing=False):
    order_id, voucher_id, refund_id, item_id, attempt_id, payment_id = range(base, base + 6)
    user_id, shop_id = base + 20, base + 21
    with trade.cursor() as cursor:
        cursor.execute("""INSERT INTO voucher_order(
            id,user_id,product_id,shop_id,product_title,unit_price,quantity,total_amount,
            pay_amount,status,after_sale_status,idempotency_key,request_fingerprint,pay_time)
            VALUES(%s,%s,31,%s,'退款执行验收商品',1000,1,700,700,'PAID','REFUNDING',%s,%s,NOW())""",
            (order_id, user_id, shop_id, 'exec-order-' + str(order_id), 'e' * 64))
        cursor.execute("""INSERT INTO user_voucher(
            id,user_id,order_id,sequence_no,product_id,shop_id,voucher_code,total_use_count,
            remaining_use_count,sale_amount,merchant_subsidy_amount,platform_discount_amount,
            customer_paid_amount,status,refund_anytime,refund_expired)
            VALUES(%s,%s,%s,1,31,%s,%s,1,1,1000,100,200,700,'REFUNDING',1,1)""",
            (voucher_id, user_id, order_id, shop_id, 'exec-code-' + str(voucher_id)))
    status = 'PROCESSING' if processing else 'WAITING'
    refund_execution = 'PROCESSING' if processing else 'WAITING_EXECUTION'
    item_status = 'PROCESSING' if processing else 'PENDING'
    with finance.cursor() as cursor:
        cursor.execute("""INSERT INTO payment_transaction(
            id,order_id,user_id,idempotency_key,provider,status,amount,created_time,updated_time)
            VALUES(%s,%s,%s,%s,'MOCK','SUCCEEDED',700,NOW(),NOW())""",
            (payment_id, order_id, user_id, 'exec-payment-' + str(payment_id)))
        cursor.execute("""INSERT INTO voucher_refund(
            id,voucher_id,order_id,user_id,shop_id,source,applicant_id,amount,status,reason,
            description,product_title,decision_status,execution_status,retry_count,
            approved_amount,payment_provider,version,idempotency_key,requested_time,
            approved_time,created_time,updated_time)
            VALUES(%s,%s,%s,%s,%s,'CONSUMER',%s,700,'PROCESSING','OTHER',
            '退款执行验收','退款执行验收商品','MANUAL_APPROVED',%s,0,700,'MOCK',4,%s,
            NOW(),NOW(),NOW(),NOW())""",
            (refund_id, voucher_id, order_id, user_id, shop_id, user_id,
             refund_execution, 'exec-refund-' + str(refund_id)))
        cursor.execute("""INSERT INTO voucher_refund_item(
            id,refund_id,voucher_id,redeemed,sale_amount,customer_paid_amount,
            platform_subsidy_amount,merchant_subsidy_amount,service_fee_amount,
            refundable_amount,refund_amount,status,reversed_income_amount,
            refunded_service_fee_amount)
            VALUES(%s,%s,%s,0,1000,700,200,100,20,700,0,%s,680,20)""",
            (item_id, refund_id, voucher_id, item_status))
        cursor.execute("""INSERT INTO voucher_refund_attempt(
            id,refund_id,idempotency_key,status,mock_scenario,request_amount,retry_count,
            lease_owner,lease_until,started_time)
            VALUES(%s,%s,%s,%s,%s,700,0,%s,
              CASE WHEN %s THEN DATE_SUB(NOW(),INTERVAL 5 SECOND) ELSE NULL END,
              CASE WHEN %s THEN DATE_SUB(NOW(),INTERVAL 40 SECOND) ELSE NULL END)""",
            (attempt_id, refund_id, 'exec-attempt-' + str(attempt_id), status, scenario,
             'stale-worker' if processing else None, processing, processing))
        event_id = str(uuid.uuid4())
        payload = json.dumps({'refundId': str(refund_id), 'orderId': str(order_id),
            'userId': str(user_id), 'shopId': str(shop_id), 'amount': 700,
            'status': 'PROCESSING', 'decisionStatus': 'MANUAL_APPROVED',
            'executionStatus': refund_execution}, separators=(',', ':'))
        cursor.execute("""INSERT INTO event_outbox(
            event_id,event_type,aggregate_type,aggregate_id,aggregate_version,occurred_at,
            trace_id,producer_service,topic,payload,global_outcome)
            VALUES(%s,'RefundExecutionRequested','VoucherRefund',%s,4,NOW(),%s,
            'roamly-finance','roamly.refund-execution',%s,'COMMITTED')""",
            (event_id, str(refund_id), event_id, payload))
    return {'order': order_id, 'voucher': voucher_id, 'refund': refund_id, 'item': item_id,
            'attempt': attempt_id, 'payment': payment_id, 'event': event_id}


def state(finance, trade, ids):
    with finance.cursor() as cursor:
        cursor.execute("""SELECT r.status,r.execution_status,r.retry_count,a.status,
            a.retry_count,i.status,p.status,
            (SELECT COUNT(*) FROM fund_ledger_entry WHERE order_id=r.order_id),
            (SELECT delivery_state FROM event_outbox WHERE event_id=%s),
            (SELECT COUNT(*) FROM event_consumption WHERE consumer_name=%s AND event_id=%s)
            FROM voucher_refund r JOIN voucher_refund_attempt a ON a.refund_id=r.id
            JOIN voucher_refund_item i ON i.refund_id=r.id
            JOIN payment_transaction p ON p.order_id=r.order_id WHERE r.id=%s""",
            (ids['event'], CONSUMER, ids['event'], ids['refund']))
        finance_row = cursor.fetchone()
    with trade.cursor() as cursor:
        cursor.execute("""SELECT o.after_sale_status,v.status
            FROM voucher_order o JOIN user_voucher v ON v.order_id=o.id WHERE o.id=%s""",
            (ids['order'],))
        trade_row = cursor.fetchone()
    return finance_row + trade_row


def gateway_internal_denied():
    request = urllib.request.Request(
        f'http://{HOST}:18080/api/internal/v1/refunds/results', data=b'{}',
        headers={'Content-Type': 'application/json'}, method='POST')
    try:
        response = urllib.request.urlopen(request, timeout=15)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        if response.status != 404:
            raise AssertionError('Gateway exposed internal refund result route')


def verify(ssh, stop_broker, start_broker):
    checks = []
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
            core = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                        if '=' in line)
        with sftp.open(REMOTE_ROOT + '/xxl-job/secrets.env') as stream:
            xxl_env = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                           if '=' in line)
    gateway_internal_denied()
    checks.append('Gateway rejects internal refund result route')
    fixtures = []
    trigger_name = None
    mysql_ip = container_ip(ssh, 'roamly-cloud-mysql-1')
    with forward(ssh, mysql_ip, 3306) as port:
        args = dict(host='127.0.0.1', port=port, autocommit=True)
        root = pymysql.connect(**args, user='root', password=core['MYSQL_ROOT_PASSWORD'])
        finance = pymysql.connect(**args, user='roamly_finance',
            password=core['FINANCE_DB_PASSWORD'], database='roamly_finance')
        trade = pymysql.connect(**args, user='roamly_trade',
            password=core['TRADE_DB_PASSWORD'], database='roamly_trade')
        platform = pymysql.connect(**args, user='roamly_platform',
            password=core['PLATFORM_DB_PASSWORD'], database='roamly_platform')
        xxl = pymysql.connect(**args, user='roamly_xxl_job',
            password=xxl_env['XXL_JOB_DB_PASSWORD'], database='roamly_xxl_job')
        verification_complete = False
        try:
            with xxl.cursor() as cursor:
                cursor.execute("""SELECT id,executor_handler,schedule_conf,
                    executor_block_strategy,trigger_status FROM xxl_job_info
                    WHERE executor_handler IN ('financeOutboxDelivery','financeRefundExecution')""")
                jobs = {row[1]: row for row in cursor.fetchall()}
                if jobs.get('financeOutboxDelivery', (None, None, None, None))[2:4] != (
                        OUTBOX_SCHEDULE, 'SERIAL_EXECUTION') \
                        or jobs.get('financeRefundExecution', (None, None, None, None))[2:4] != (
                            EXECUTION_SCHEDULE, 'SERIAL_EXECUTION'):
                    raise AssertionError('Finance XXL-JOB definitions differ')
                old_status = {name: row[4] for name, row in jobs.items()}
            wait_for('finance executor registration', lambda: _registry(xxl),
                     lambda value: value == ('http://finance:9995',), 90)
            for row in jobs.values():
                activate(xxl, row[0])
            checks.append('finance executor and two serial schedules registered')

            prefix = 9_730_000_000 + secrets.randbelow(100_000) * 100
            for offset, scenario, expected_attempts, expected_refund_retries in (
                    (0, 'SUCCESS', 1, 0), (10, 'FAIL_ONCE', 2, 1),
                    (20, 'DELAYED', 2, 1), (30, 'ALWAYS_FAIL', 3, 3)):
                ids = insert_fixture(trade, finance, prefix + offset, scenario)
                fixtures.append(ids)
                final = wait_for(scenario, lambda ids=ids: state(finance, trade, ids),
                    lambda row: row[1] in ('SUCCESS', 'MANUAL_REQUIRED'), 110)
                if scenario == 'ALWAYS_FAIL':
                    if final[:8] != ('FAILED', 'MANUAL_REQUIRED', expected_refund_retries, 'MANUAL_REQUIRED',
                                     3, 'FAILED', 'SUCCEEDED', 0) \
                            or final[10:] != ('REFUND_FAILED', 'REFUNDING'):
                        raise AssertionError('Manual refund result differs: ' + repr(final))
                else:
                    if final[:8] != ('SUCCEEDED', 'SUCCESS', expected_refund_retries, 'SUCCESS',
                                     expected_attempts, 'SUCCESS', 'REFUNDED', 3) \
                            or final[10:] != ('REFUNDED', 'REFUNDED'):
                        raise AssertionError(scenario + ' result differs: ' + repr(final))
                if final[8:10] != ('CONFIRMED', 1):
                    raise AssertionError('Outbox or Inbox result differs: ' + repr(final))
            checks.append('success, fail-once, delayed and three-failure manual outcomes')

            expired = insert_fixture(trade, finance, prefix + 40, 'SUCCESS', processing=True)
            fixtures.append(expired)
            recovered = wait_for('expired lease', lambda: state(finance, trade, expired),
                                 lambda row: row[1] == 'SUCCESS', 80)
            if recovered[3] != 'SUCCESS' or recovered[10:] != ('REFUNDED', 'REFUNDED'):
                raise AssertionError('Expired lease recovery differs')
            checks.append('expired processing lease recovered by bounded scan')

            rollback = insert_fixture(trade, finance, prefix + 50, 'SUCCESS')
            fixtures.append(rollback)
            trigger_name = 'verify_refund_ledger_' + secrets.token_hex(4)
            with root.cursor() as cursor:
                cursor.execute('''CREATE TRIGGER roamly_finance.''' + trigger_name + '''
                    BEFORE INSERT ON roamly_finance.fund_ledger_entry FOR EACH ROW
                    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='verification rollback' ''')
            failed = wait_for('Seata rollback injection', lambda: state(finance, trade, rollback),
                lambda row: row[3] == 'PROCESSING' and row[4] == 1, 70)
            if failed[7] != 0 or failed[10:] != ('REFUNDING', 'REFUNDING'):
                raise AssertionError('Late finance failure did not roll back trade')
            with root.cursor() as cursor:
                cursor.execute('DROP TRIGGER roamly_finance.' + trigger_name)
            trigger_name = None
            with finance.cursor() as cursor:
                cursor.execute("UPDATE voucher_refund_attempt SET lease_until=DATE_SUB(NOW(),INTERVAL 1 SECOND) WHERE id=%s",
                               (rollback['attempt'],))
            activate(xxl, jobs['financeRefundExecution'][0])
            wait_for('Seata rollback recovery', lambda: state(finance, trade, rollback),
                     lambda row: row[1] == 'SUCCESS', 90)
            checks.append('late finance failure rolls back trade and same key recovers')

            stop_broker()
            outage = insert_fixture(trade, finance, prefix + 60, 'SUCCESS')
            fixtures.append(outage)
            activate(xxl, jobs['financeOutboxDelivery'][0])
            retained = wait_for('Broker outage retained Outbox',
                lambda: _outbox(finance, outage['event']),
                lambda row: row[0] >= 1 and row[1] != 'CONFIRMED', 70)
            start_broker()
            activate(xxl, jobs['financeOutboxDelivery'][0])
            wait_for('Broker recovery', lambda: state(finance, trade, outage),
                     lambda row: row[1] == 'SUCCESS' and row[8] == 'CONFIRMED', 120)
            checks.append('Broker outage retains original Outbox and recovery completes')

            duplicate = fixtures[0]
            with finance.cursor() as cursor:
                cursor.execute("""UPDATE event_outbox SET delivery_state='PENDING',confirmed_at=NULL,
                    lease_token=NULL,lease_until=NULL,available_at=NOW() WHERE event_id=%s""",
                    (duplicate['event'],))
            activate(xxl, jobs['financeOutboxDelivery'][0])
            wait_for('duplicate event confirmation', lambda: _outbox(finance, duplicate['event']),
                     lambda row: row[1] == 'CONFIRMED' and row[0] >= 2, 90)
            repeated = state(finance, trade, duplicate)
            if repeated[4] != 1 or repeated[7] != 3 or repeated[9] != 1:
                raise AssertionError('Duplicate event changed refund facts')
            checks.append('duplicate event preserves one Inbox, one attempt and three ledger rows')
            aggregate_ids = tuple(str(item['refund']) for item in fixtures)
            wait_for('all finance Outbox delivery',
                lambda: _pending_outbox(finance, aggregate_ids), lambda count: count == 0, 120)
            with finance.cursor() as cursor:
                cursor.execute("SELECT event_id FROM event_outbox WHERE event_type='REFUND_UPDATED' "
                               "AND aggregate_id IN (" + ','.join(['%s'] * len(aggregate_ids)) + ')',
                               aggregate_ids)
                realtime_ids = tuple(row[0] for row in cursor.fetchall())
            wait_for('platform realtime Inbox', lambda: _platform_received(platform, realtime_ids),
                     lambda count: count == len(realtime_ids), 90)
            verification_complete = True
        finally:
            try:
                start_broker()
            except Exception:
                pass
            if trigger_name:
                with root.cursor() as cursor:
                    cursor.execute('DROP TRIGGER IF EXISTS roamly_finance.' + trigger_name)
            if not verification_complete and 'old_status' in locals():
                with xxl.cursor() as cursor:
                    for name, status in old_status.items():
                        cursor.execute("UPDATE xxl_job_info SET trigger_status=%s WHERE executor_handler=%s",
                                       (status, name))
            _cleanup(finance, trade, platform, fixtures)
            xxl.close(); platform.close(); trade.close(); finance.close(); root.close()
    checks.append('refund execution fixtures and technical records cleaned')
    return {'checks': checks, 'fixtureRows': 0,
            'verifiedAt': datetime.now(timezone.utc).isoformat()}


def _registry(database):
    with database.cursor() as cursor:
        cursor.execute("""SELECT registry_value FROM xxl_job_registry
            WHERE registry_group='EXECUTOR' AND registry_key='roamly-finance'
            ORDER BY registry_value""")
        return tuple(row[0] for row in cursor.fetchall())


def _outbox(database, event_id):
    with database.cursor() as cursor:
        cursor.execute('SELECT attempts,delivery_state FROM event_outbox WHERE event_id=%s',
                       (event_id,))
        return cursor.fetchone()


def _pending_outbox(database, aggregate_ids):
    marks = ','.join(['%s'] * len(aggregate_ids))
    with database.cursor() as cursor:
        cursor.execute("SELECT COUNT(*) FROM event_outbox WHERE aggregate_type='VoucherRefund' "
                       "AND aggregate_id IN (" + marks + ") AND delivery_state<>'CONFIRMED'",
                       aggregate_ids)
        return cursor.fetchone()[0]


def _platform_received(database, event_ids):
    if not event_ids:
        return 0
    marks = ','.join(['%s'] * len(event_ids))
    with database.cursor() as cursor:
        cursor.execute("SELECT COUNT(*) FROM event_consumption "
                       "WHERE consumer_name='roamly-platform-realtime' AND event_id IN ("
                       + marks + ')', event_ids)
        return cursor.fetchone()[0]


def _cleanup(finance, trade, platform, fixtures):
    if not fixtures:
        return
    refund_ids = tuple(item['refund'] for item in fixtures)
    order_ids = tuple(item['order'] for item in fixtures)
    voucher_ids = tuple(item['voucher'] for item in fixtures)
    event_ids = tuple(item['event'] for item in fixtures)
    attempt_keys = tuple('exec-attempt-' + str(item['attempt']) for item in fixtures)
    result_keys = tuple(key + ':result' for key in attempt_keys)
    marks = lambda values: ','.join(['%s'] * len(values))
    with finance.cursor() as cursor:
        cursor.execute("SELECT event_id FROM event_outbox WHERE aggregate_type='VoucherRefund' "
                       "AND aggregate_id IN (" + marks(tuple(map(str, refund_ids))) + ')',
                       tuple(map(str, refund_ids)))
        all_event_ids = tuple(row[0] for row in cursor.fetchall())
        cursor.execute('DELETE FROM event_consumption WHERE event_id IN (' + marks(event_ids) + ')', event_ids)
        cursor.execute("DELETE FROM event_outbox WHERE aggregate_type='VoucherRefund' AND aggregate_id IN ("
                       + marks(tuple(map(str, refund_ids))) + ')', tuple(map(str, refund_ids)))
        cursor.execute('DELETE FROM command_deduplication WHERE idempotency_key IN ('
                       + marks(attempt_keys) + ')', attempt_keys)
        cursor.execute('DELETE FROM fund_ledger_entry WHERE order_id IN (' + marks(order_ids) + ')', order_ids)
        cursor.execute('DELETE FROM voucher_refund_attempt WHERE refund_id IN (' + marks(refund_ids) + ')', refund_ids)
        cursor.execute('DELETE FROM voucher_refund_item WHERE refund_id IN (' + marks(refund_ids) + ')', refund_ids)
        cursor.execute('DELETE FROM voucher_refund WHERE id IN (' + marks(refund_ids) + ')', refund_ids)
        cursor.execute('DELETE FROM payment_transaction WHERE order_id IN (' + marks(order_ids) + ')', order_ids)
    if all_event_ids:
        with platform.cursor() as cursor:
            cursor.execute('DELETE FROM event_consumption WHERE event_id IN ('
                           + marks(all_event_ids) + ')', all_event_ids)
    with trade.cursor() as cursor:
        cursor.execute('DELETE FROM command_deduplication WHERE idempotency_key IN ('
                       + marks(result_keys) + ')', result_keys)
        cursor.execute('DELETE FROM user_voucher WHERE id IN (' + marks(voucher_ids) + ')', voucher_ids)
        cursor.execute('DELETE FROM voucher_order WHERE id IN (' + marks(order_ids) + ')', order_ids)

