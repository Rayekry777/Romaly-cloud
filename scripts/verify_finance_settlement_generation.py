"""Verify T+1 settlement generation and first execution on the authorized VM."""
from datetime import date, datetime, timedelta, timezone
import json
import secrets
import time

import pymysql

from finance_xxl_job import SETTLEMENT_SCHEDULE
from remote import REMOTE_ROOT
from vm_tunnel import container_ip, forward


def wait_for(label, query, accepted, timeout=150):
    deadline = time.monotonic() + timeout
    last = None
    while time.monotonic() < deadline:
        last = query()
        if accepted(last):
            return last
        time.sleep(1)
    raise AssertionError(label + ' timed out; last=' + repr(last))


def trigger_job(database, job_id, parameter='', expected_code=200, timeout=150):
    with database.cursor() as cursor:
        cursor.execute('SELECT COALESCE(MAX(id),0) FROM xxl_job_log WHERE job_id=%s',
                       (job_id,))
        before = cursor.fetchone()[0]
        cursor.execute("""UPDATE xxl_job_info SET trigger_status=1,executor_param=%s,
            trigger_next_time=%s,update_time=NOW() WHERE id=%s""",
            (parameter, int(time.time() * 1000) + 5000, job_id))
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        with database.cursor() as cursor:
            cursor.execute("""SELECT id,trigger_code,handle_code,executor_address
                FROM xxl_job_log WHERE job_id=%s AND id>%s AND handle_code<>0
                ORDER BY id LIMIT 1""", (job_id, before))
            row = cursor.fetchone()
        if row:
            if row[1] != 200 or row[2] != expected_code:
                raise AssertionError('Unexpected XXL-JOB result: ' + repr(row))
            if row[3] != 'http://finance:9995':
                raise AssertionError('XXL-JOB used unexpected finance executor')
            return row
        time.sleep(1)
    raise AssertionError('XXL-JOB trigger timed out for job ' + str(job_id))


def insert_ledgers(database, base, shop_id, settlement_date):
    previous = settlement_date - timedelta(days=1)
    rows = (
        (base, 'REDEMPTION_RECOGNIZED', 'CREDIT', 1000, previous, 1),
        (base + 1, 'SERVICE_FEE_RECOGNIZED', 'DEBIT', 100, previous, 2),
        (base + 2, 'SERVICE_FEE_REFUNDED', 'CREDIT', 20, previous, 3),
        (base + 3, 'SETTLEMENT_ADJUSTMENT', 'DEBIT', 50, previous, 4),
        (base + 4, 'PAYMENT_FROZEN', 'CREDIT', 700, previous, 5),
        (base + 5, 'REDEMPTION_RECOGNIZED', 'CREDIT', 900,
         settlement_date, 1))
    with database.cursor() as cursor:
        for identifier, kind, side, amount, day, hour in rows:
            cursor.execute("""INSERT INTO fund_ledger_entry(
                id,shop_id,order_id,voucher_id,business_event_id,entry_type,account_side,
                amount,occurred_time,create_time) VALUES(%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)""",
                (identifier, shop_id, base + 40, base + 50,
                 'settlement-verify-' + str(identifier), kind, side, amount,
                 datetime.combine(day, datetime.min.time()) + timedelta(hours=hour),
                 datetime.now()))
    return tuple(row[0] for row in rows)


def batch_state(database, shop_id, settlement_date):
    with database.cursor() as cursor:
        cursor.execute("""SELECT b.id,b.status,b.total_amount,b.version,
            (SELECT COUNT(*) FROM settlement_item i WHERE i.batch_id=b.id),
            (SELECT COUNT(*) FROM settlement_attempt a WHERE a.batch_id=b.id),
            (SELECT status FROM settlement_attempt a WHERE a.batch_id=b.id ORDER BY id LIMIT 1),
            (SELECT retry_count FROM settlement_attempt a WHERE a.batch_id=b.id ORDER BY id LIMIT 1)
            FROM settlement_batch b WHERE b.shop_id=%s AND b.settlement_date=%s""",
            (shop_id, settlement_date))
        return cursor.fetchone()


def outbox_state(database, batch_id):
    with database.cursor() as cursor:
        cursor.execute("""SELECT event_type,event_id,delivery_state,attempts
            FROM event_outbox WHERE aggregate_type='SettlementBatch' AND aggregate_id=%s
            ORDER BY event_type""", (str(batch_id),))
        return cursor.fetchall()


def verify(ssh, stop_broker, start_broker):
    checks = []
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
            core = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                        if '=' in line)
        with sftp.open(REMOTE_ROOT + '/xxl-job/secrets.env') as stream:
            xxl_env = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                           if '=' in line)
    mysql_ip = container_ip(ssh, 'roamly-cloud-mysql-1')
    fixtures = []
    all_event_ids = ()
    with forward(ssh, mysql_ip, 3306) as port:
        args = dict(host='127.0.0.1', port=port, autocommit=True)
        finance = pymysql.connect(**args, user='roamly_finance',
            password=core['FINANCE_DB_PASSWORD'], database='roamly_finance')
        platform = pymysql.connect(**args, user='roamly_platform',
            password=core['PLATFORM_DB_PASSWORD'], database='roamly_platform')
        xxl = pymysql.connect(**args, user='roamly_xxl_job',
            password=xxl_env['XXL_JOB_DB_PASSWORD'], database='roamly_xxl_job')
        try:
            with finance.cursor() as cursor:
                cursor.execute("SELECT version FROM flyway_schema_history WHERE success=1 "
                               "ORDER BY installed_rank DESC LIMIT 1")
                if cursor.fetchone() != ('8',):
                    raise AssertionError('Finance Flyway V8 not active')
                cursor.execute("""SELECT COUNT(*),MIN(non_unique),COUNT(DISTINCT column_name)
                    FROM information_schema.statistics WHERE table_schema='roamly_finance'
                    AND table_name='settlement_item'
                    AND index_name='uk_settlement_item_ledger_entry'""")
                if cursor.fetchone() != (1, 0, 1):
                    raise AssertionError('Settlement ledger unique guard differs')
            checks.append('finance V8 and global settlement ledger unique guard active')

            with xxl.cursor() as cursor:
                cursor.execute("""SELECT id,schedule_conf,executor_block_strategy,trigger_status,
                    executor_param FROM xxl_job_info
                    WHERE executor_handler='financeSettlementGeneration'""")
                job = cursor.fetchone()
                cursor.execute("SELECT id FROM xxl_job_info WHERE executor_handler='financeOutboxDelivery'")
                outbox_job = cursor.fetchone()
            if job is None or job[1:3] != (SETTLEMENT_SCHEDULE, 'SERIAL_EXECUTION') \
                    or outbox_job is None:
                raise AssertionError('Settlement XXL-JOB definition differs')
            checks.append('02:00 serial settlement schedule registered')

            settlement_date = date.today() + timedelta(days=40)
            prefix = 9_860_000_000 + secrets.randbelow(50_000) * 100
            shop_id = prefix + 80
            ledger_ids = insert_ledgers(finance, prefix, shop_id, settlement_date)
            fixtures.append((shop_id, settlement_date, ledger_ids))
            trigger_job(xxl, job[0], settlement_date.isoformat())
            generated = wait_for('settlement generation',
                lambda: batch_state(finance, shop_id, settlement_date),
                lambda row: row is not None and row[1] == 'SUCCEEDED', 120)
            if generated[2:] != (870, 1, 4, 1, 'SUCCESS', 1):
                raise AssertionError('Settlement aggregate differs: ' + repr(generated))
            with finance.cursor() as cursor:
                cursor.execute("""SELECT l.entry_type,i.amount FROM settlement_item i
                    JOIN fund_ledger_entry l ON l.id=i.ledger_entry_id
                    WHERE i.batch_id=%s ORDER BY l.id""", (generated[0],))
                if cursor.fetchall() != (
                        ('REDEMPTION_RECOGNIZED', 1000),
                        ('SERVICE_FEE_RECOGNIZED', -100),
                        ('SERVICE_FEE_REFUNDED', 20),
                        ('SETTLEMENT_ADJUSTMENT', -50)):
                    raise AssertionError('Settlement item amount direction differs')
            checks.append('previous-day eligibility, amount direction and first Mock success')

            trigger_job(xxl, job[0], settlement_date.isoformat())
            repeated = batch_state(finance, shop_id, settlement_date)
            if repeated != generated:
                raise AssertionError('Duplicate generation changed settlement facts')
            checks.append('duplicate task keeps one batch, four items and one attempt')

            expired_shop = prefix + 81
            expired_batch, expired_attempt = prefix + 60, prefix + 61
            with finance.cursor() as cursor:
                cursor.execute("""INSERT INTO settlement_batch(id,shop_id,settlement_date,status,
                    total_amount,version) VALUES(%s,%s,%s,'PROCESSING',330,0)""",
                    (expired_batch, expired_shop, settlement_date))
                cursor.execute("""INSERT INTO settlement_attempt(id,batch_id,idempotency_key,
                    status,request_amount,mock_scenario,retry_count,lease_owner,lease_until)
                    VALUES(%s,%s,%s,'PROCESSING',330,'SUCCESS',1,'dead-worker',
                    DATE_SUB(NOW(),INTERVAL 5 SECOND))""",
                    (expired_attempt, expired_batch,
                     'settlement:' + str(expired_shop) + ':' + settlement_date.isoformat()))
            fixtures.append((expired_shop, settlement_date, ()))
            trigger_job(xxl, job[0], settlement_date.isoformat())
            recovered = wait_for('expired settlement lease',
                lambda: batch_state(finance, expired_shop, settlement_date),
                lambda row: row is not None and row[1] == 'SUCCEEDED', 90)
            if recovered[6:] != ('SUCCESS', 2):
                raise AssertionError('Expired settlement lease recovery differs')
            checks.append('expired processing lease recovers with original idempotency key')

            outage_date = settlement_date + timedelta(days=1)
            outage_shop = prefix + 82
            outage_ledgers = insert_ledgers(finance, prefix + 10, outage_shop, outage_date)
            fixtures.append((outage_shop, outage_date, outage_ledgers))
            with xxl.cursor() as cursor:
                cursor.execute("UPDATE xxl_job_info SET trigger_status=0,trigger_next_time=0 "
                               "WHERE id=%s", (outbox_job[0],))
            trigger_job(xxl, job[0], outage_date.isoformat())
            outage_batch = wait_for('broker outage settlement',
                lambda: batch_state(finance, outage_shop, outage_date),
                lambda row: row is not None and row[1] == 'SUCCEEDED', 90)
            pending = outbox_state(finance, outage_batch[0])
            if len(pending) != 2 or any(row[2:] != ('PENDING', 0) for row in pending):
                raise AssertionError('Disabled Outbox task changed settlement events')
            stop_broker()
            trigger_job(xxl, outbox_job[0], expected_code=500)
            retained = wait_for('settlement outbox retained',
                lambda: outbox_state(finance, outage_batch[0]),
                lambda rows: len(rows) == 2 and any(row[3] >= 1 for row in rows)
                    and any(row[2] != 'CONFIRMED' for row in rows), 70)
            start_broker()
            trigger_job(xxl, outbox_job[0])
            confirmed = wait_for('settlement outbox recovery',
                lambda: outbox_state(finance, outage_batch[0]),
                lambda rows: len(rows) == 2 and all(row[2] == 'CONFIRMED' for row in rows), 120)
            all_event_ids = tuple(row[1] for row in confirmed)
            realtime_id = next(row[1] for row in confirmed if row[0] == 'SETTLEMENT_UPDATED')
            wait_for('platform settlement realtime inbox',
                lambda: _platform_count(platform, realtime_id), lambda count: count == 1, 90)
            checks.append('Broker outage retains business result and original Outbox events recover')
            checks.append('platform consumes one SETTLEMENT_UPDATED Inbox record')

            with xxl.cursor() as cursor:
                cursor.execute("""UPDATE xxl_job_info SET executor_param='',trigger_status=1,
                    update_time=NOW() WHERE id=%s""", (job[0],))
        finally:
            try:
                start_broker()
            except Exception:
                pass
            _cleanup(finance, platform, fixtures, all_event_ids)
            xxl.close(); platform.close(); finance.close()
    checks.append('settlement fixtures and technical event records cleaned')
    return {'checks': checks, 'fixtureRows': 0,
            'verifiedAt': datetime.now(timezone.utc).isoformat()}


def _platform_count(database, event_id):
    with database.cursor() as cursor:
        cursor.execute("SELECT COUNT(*) FROM event_consumption WHERE event_id=%s", (event_id,))
        return cursor.fetchone()[0]


def _cleanup(finance, platform, fixtures, event_ids):
    if event_ids:
        marks = ','.join(['%s'] * len(event_ids))
        with platform.cursor() as cursor:
            cursor.execute('DELETE FROM event_consumption WHERE event_id IN (' + marks + ')', event_ids)
    for shop_id, settlement_date, ledger_ids in fixtures:
        with finance.cursor() as cursor:
            cursor.execute("SELECT id FROM settlement_batch WHERE shop_id=%s AND settlement_date=%s",
                           (shop_id, settlement_date))
            batch_ids = tuple(row[0] for row in cursor.fetchall())
            if batch_ids:
                marks = ','.join(['%s'] * len(batch_ids))
                cursor.execute("SELECT event_id FROM event_outbox WHERE aggregate_type='SettlementBatch' "
                               "AND aggregate_id IN (" + marks + ')', tuple(map(str, batch_ids)))
                owned_events = tuple(row[0] for row in cursor.fetchall())
                if owned_events:
                    event_marks = ','.join(['%s'] * len(owned_events))
                    cursor.execute('DELETE FROM event_consumption WHERE event_id IN ('
                                   + event_marks + ')', owned_events)
                    with platform.cursor() as remote:
                        remote.execute('DELETE FROM event_consumption WHERE event_id IN ('
                                       + event_marks + ')', owned_events)
                cursor.execute("DELETE FROM event_outbox WHERE aggregate_type='SettlementBatch' "
                               "AND aggregate_id IN (" + marks + ')', tuple(map(str, batch_ids)))
                cursor.execute('DELETE FROM settlement_attempt WHERE batch_id IN (' + marks + ')', batch_ids)
                cursor.execute('DELETE FROM settlement_item WHERE batch_id IN (' + marks + ')', batch_ids)
                cursor.execute('DELETE FROM settlement_batch WHERE id IN (' + marks + ')', batch_ids)
            if ledger_ids:
                marks = ','.join(['%s'] * len(ledger_ids))
                cursor.execute('DELETE FROM fund_ledger_entry WHERE id IN (' + marks + ')', ledger_ids)
