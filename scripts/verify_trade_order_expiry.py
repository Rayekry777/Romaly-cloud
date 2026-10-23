"""Verify trade order expiry, Seata rollback and XXL-JOB recovery on the test VM."""
import hashlib
import json
import secrets
import time

import pymysql

from remote import REMOTE_ROOT
from trade_xxl_job import SCHEDULE
from vm_tunnel import container_ip, forward


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=300)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1800:] or 'Remote verification command failed')
    return value


def wait_healthy(ssh, container):
    for _ in range(90):
        state = capture(ssh, "docker inspect " + container
            + " --format '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}'")
        if state == 'healthy':
            return
        time.sleep(2)
    raise AssertionError(container + ' did not become healthy')


def wait_job_log(database, job_id, after, handle_code, timeout=150):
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
            if row[1] != 200 or row[3] != 'http://trade:9996':
                raise AssertionError('Trade expiry job used an unexpected trigger or executor address')
            return row
        time.sleep(1)
    raise AssertionError(f'Timed out waiting for trade XXL-JOB handle code {handle_code}')


def activate(database, job_id):
    with database.cursor() as cursor:
        cursor.execute("""
            UPDATE xxl_job_info SET trigger_status=1,trigger_next_time=%s,update_time=NOW()
            WHERE id=%s
            """, (int(time.time() * 1000) + 1000, job_id))


def wait_executor_registration(database, not_before_epoch=0, timeout=90):
    """Wait until the trade executor has registered from the current runtime."""
    deadline = time.monotonic() + timeout
    registry = []
    while time.monotonic() < deadline:
        with database.cursor() as cursor:
            cursor.execute("""SELECT registry_value,UNIX_TIMESTAMP(update_time)
                FROM xxl_job_registry
                WHERE registry_group='EXECUTOR' AND registry_key='roamly-trade'""")
            registry = cursor.fetchall()
        if len(registry) == 1 and registry[0][0] == 'http://trade:9996' \
                and registry[0][1] is not None and registry[0][1] >= not_before_epoch:
            return registry[0][1]
        time.sleep(1)
    raise AssertionError('Trade executor did not publish a fresh internal registration')


def verify_restored_runtime(ssh, not_before_epoch):
    """Verify the restored image has registered and retained its reviewed runtime contract."""
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
            core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
        with sftp.open(REMOTE_ROOT + '/xxl-job/secrets.env') as stream:
            xxl_env = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)

    mysql_ip = container_ip(ssh, 'roamly-cloud-mysql-1')
    with forward(ssh, mysql_ip, 3306) as port:
        args = dict(host='127.0.0.1', port=port, autocommit=True)
        trade = pymysql.connect(**args, user='roamly_trade',
            password=core['TRADE_DB_PASSWORD'], database='roamly_trade')
        xxl = pymysql.connect(**args, user='roamly_xxl_job',
            password=xxl_env['XXL_JOB_DB_PASSWORD'], database='roamly_xxl_job')
        try:
            registered_at = wait_executor_registration(xxl, not_before_epoch)
            with trade.cursor() as cursor:
                cursor.execute("SELECT version,success FROM flyway_schema_history "
                               "WHERE version IS NOT NULL ORDER BY installed_rank")
                if cursor.fetchall() != (('1', 1), ('2', 1), ('3', 1)):
                    raise AssertionError('Trade Flyway history differs after image restore')
            with xxl.cursor() as cursor:
                cursor.execute("""SELECT schedule_type,schedule_conf,executor_route_strategy,
                    executor_block_strategy,executor_timeout,executor_fail_retry_count
                    FROM xxl_job_info WHERE executor_handler='tradeOrderExpiry'""")
                job = cursor.fetchone()
                if job != ('CRON', SCHEDULE, 'FIRST', 'SERIAL_EXECUTION', 60, 2):
                    raise AssertionError('Trade expiry schedule differs after image restore')
            return {'registeredAt': registered_at, 'fixtureRows': 0}
        finally:
            trade.close()
            xxl.close()


def verify(ssh):
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    base = 8_940_000_000 + int(suffix)
    shop_id, product_id, order_id = base, base + 10, base + 20
    restore_key = 'order-expiry-restore:' + hashlib.sha256(str(order_id).encode()).hexdigest()
    checks = []
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
            core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
        with sftp.open(REMOTE_ROOT + '/xxl-job/secrets.env') as stream:
            xxl_env = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)

    mysql_ip = container_ip(ssh, 'roamly-cloud-mysql-1')
    with forward(ssh, mysql_ip, 3306) as port:
        args = dict(host='127.0.0.1', port=port, autocommit=True)
        merchant = pymysql.connect(**args, user='roamly_merchant',
            password=core['MERCHANT_DB_PASSWORD'], database='roamly_merchant')
        product = pymysql.connect(**args, user='roamly_product',
            password=core['PRODUCT_DB_PASSWORD'], database='roamly_product')
        trade = pymysql.connect(**args, user='roamly_trade',
            password=core['TRADE_DB_PASSWORD'], database='roamly_trade')
        xxl = pymysql.connect(**args, user='roamly_xxl_job',
            password=xxl_env['XXL_JOB_DB_PASSWORD'], database='roamly_xxl_job')
        try:
            with trade.cursor() as cursor:
                cursor.execute("SELECT version,success FROM flyway_schema_history "
                               "WHERE version IS NOT NULL ORDER BY installed_rank")
                if cursor.fetchall() != (('1', 1), ('2', 1), ('3', 1)):
                    raise AssertionError('Trade Flyway history differs')
                cursor.execute("""SELECT column_name FROM information_schema.statistics
                    WHERE table_schema=DATABASE() AND table_name='voucher_order'
                      AND index_name='idx_order_status_payment_expire' ORDER BY seq_in_index""")
                if [row[0] for row in cursor.fetchall()] != ['status', 'payment_expire_time', 'id']:
                    raise AssertionError('Order expiry scan index differs')
            checks.append('trade Flyway V3 adds the reviewed expiry scan index')

            wait_executor_registration(xxl)
            with xxl.cursor() as cursor:
                cursor.execute("""SELECT id,schedule_type,schedule_conf,executor_route_strategy,
                    executor_block_strategy,executor_timeout,executor_fail_retry_count
                    FROM xxl_job_info WHERE executor_handler='tradeOrderExpiry'""")
                job = cursor.fetchone()
                if job is None or job[1:] != ('CRON', SCHEDULE, 'FIRST', 'SERIAL_EXECUTION', 60, 2):
                    raise AssertionError('Trade expiry schedule differs from the reviewed contract')
                job_id = job[0]
                cursor.execute('UPDATE xxl_job_info SET trigger_status=0,trigger_next_time=0 WHERE id=%s',
                               (job_id,))
                cursor.execute('SELECT COALESCE(MAX(id),0) FROM xxl_job_log WHERE job_id=%s', (job_id,))
                before = cursor.fetchone()[0]
            checks.append('trade executor registered with reviewed thirty-second serial schedule')

            with merchant.cursor() as cursor:
                cursor.execute("""INSERT INTO shop(id,name,type_id,address,x,y,sold,comments,score,status,
                    source_application_id,business_hours_json,activated_at)
                    VALUES(%s,'过期关单验收门店',1,'测试路3号',120.1,30.2,0,0,50,'ACTIVE',%s,'{}',NOW())""",
                    (shop_id, shop_id))
            with product.cursor() as cursor:
                cursor.execute("""INSERT INTO voucher_product(id,shop_id,product_type,title,
                    detail_media_ids_json,price_amount,market_amount,merchant_subsidy_amount,
                    platform_discount_amount,total_use_count,total_stock,available_stock,sold_count,
                    purchase_limit,sale_begin_time,sale_end_time,validity_type,valid_days,
                    usage_rules_json,excluded_dates_json,review_status,sale_status,version)
                    VALUES(%s,%s,'CASH','过期关单验收商品','[]',500,700,20,30,1,2,0,0,99,
                    DATE_SUB(NOW(),INTERVAL 1 DAY),DATE_ADD(NOW(),INTERVAL 1 DAY),
                    'DAYS_AFTER_PURCHASE',30,'[]','[]','APPROVED','SOLD_OUT',4)""", (product_id, shop_id))
            with trade.cursor() as cursor:
                cursor.execute("""INSERT INTO voucher_order(id,user_id,product_id,shop_id,product_title,
                    unit_price,quantity,total_amount,merchant_subsidy_amount,platform_discount_amount,
                    pay_amount,order_source,deal_channel,pay_type,status,after_sale_status,
                    payment_expire_time,idempotency_key,request_fingerprint,create_time,update_time)
                    VALUES(%s,%s,%s,%s,'过期关单验收商品',500,2,1000,40,60,900,'ROAMLY','DIRECT',3,
                    'PENDING_PAYMENT','NONE',DATE_SUB(NOW(),INTERVAL 1 MINUTE),%s,%s,
                    DATE_SUB(NOW(),INTERVAL 16 MINUTE),NOW())""",
                    (order_id, base + 30, product_id, shop_id, 'expiry-' + suffix, 'a' * 64))

            capture(ssh, 'docker stop roamly-cloud-product-1')
            try:
                activate(xxl, job_id)
                failed = wait_job_log(xxl, job_id, before, 500)
                with trade.cursor() as cursor:
                    cursor.execute('SELECT status FROM voucher_order WHERE id=%s', (order_id,))
                    status = cursor.fetchone()[0]
                    cursor.execute("SELECT COUNT(*) FROM event_outbox WHERE event_type='OrderClosed' "
                                   "AND aggregate_id=%s", (str(order_id),))
                    closed_events = cursor.fetchone()[0]
                if status != 'PENDING_PAYMENT' or closed_events != 0:
                    raise AssertionError('Product outage did not roll back trade close and Outbox')
                with product.cursor() as cursor:
                    cursor.execute('SELECT available_stock,sale_status FROM voucher_product WHERE id=%s',
                                   (product_id,))
                    if cursor.fetchone() != (0, 'SOLD_OUT'):
                        raise AssertionError('Product outage changed inventory')
                checks.append('product outage rolls back order close and retains pending order')
            finally:
                capture(ssh, 'docker start roamly-cloud-product-1')
                wait_healthy(ssh, 'roamly-cloud-product-1')

            activate(xxl, job_id)
            succeeded = wait_job_log(xxl, job_id, failed[0], 200)
            with trade.cursor() as cursor:
                cursor.execute('SELECT status FROM voucher_order WHERE id=%s', (order_id,))
                if cursor.fetchone()[0] != 'CANCELED':
                    raise AssertionError('Recovered expiry scan did not cancel the order')
                cursor.execute("""SELECT event_id,aggregate_version,global_outcome,outcome_evidence,
                    payload->>'$.status',payload->>'$.reason' FROM event_outbox
                    WHERE event_type='OrderClosed' AND aggregate_id=%s""", (str(order_id),))
                event = cursor.fetchone()
                if event is None or event[1:] != (1, 'COMMITTED',
                        'seata-global-transaction-returned-success', 'CANCELED', 'PAYMENT_EXPIRED'):
                    raise AssertionError('Committed OrderClosed Outbox differs')
            with product.cursor() as cursor:
                cursor.execute('SELECT available_stock,sale_status,version FROM voucher_product WHERE id=%s',
                               (product_id,))
                restored = cursor.fetchone()
                if restored != (2, 'ON_SALE', 5):
                    raise AssertionError('Recovered expiry scan did not restore inventory once')
                cursor.execute("""SELECT COUNT(*) FROM command_deduplication
                    WHERE caller_service='roamly-trade' AND command_type='PRODUCT_STOCK_RESTORE'
                      AND idempotency_key=%s""", (restore_key,))
                if cursor.fetchone()[0] != 1:
                    raise AssertionError('Stock restoration receipt is missing or duplicated')
            checks.append('recovery atomically cancels order, restores inventory and commits OrderClosed')

            activate(xxl, job_id)
            repeated = wait_job_log(xxl, job_id, succeeded[0], 200)
            with product.cursor() as cursor:
                cursor.execute('SELECT available_stock,sale_status,version FROM voucher_product WHERE id=%s',
                               (product_id,))
                if cursor.fetchone() != restored:
                    raise AssertionError('Repeated scan restored inventory twice')
            with trade.cursor() as cursor:
                cursor.execute("SELECT COUNT(*) FROM event_outbox WHERE event_type='OrderClosed' "
                               "AND aggregate_id=%s", (str(order_id),))
                if cursor.fetchone()[0] != 1:
                    raise AssertionError('Repeated scan duplicated OrderClosed')
            checks.append('repeated scan does not restore stock or append OrderClosed twice')

            active = None
            for _ in range(30):
                with xxl.cursor() as cursor:
                    cursor.execute('SELECT trigger_status,trigger_next_time FROM xxl_job_info WHERE id=%s',
                                   (job_id,))
                    active = cursor.fetchone()
                if active[0] == 1 and active[1] > int(time.time() * 1000):
                    break
                time.sleep(1)
            if active[0] != 1 or active[1] <= int(time.time() * 1000):
                raise AssertionError('Trade expiry schedule did not advance to a future trigger')
            checks.append('XXL-JOB failure and recovery logs are recorded and schedule remains active')
        finally:
            try:
                with trade.cursor() as cursor:
                    cursor.execute('DELETE FROM event_outbox WHERE aggregate_id=%s', (str(order_id),))
                    cursor.execute('DELETE FROM voucher_order WHERE id=%s', (order_id,))
                with product.cursor() as cursor:
                    cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-trade' "
                                   "AND command_type='PRODUCT_STOCK_RESTORE' AND idempotency_key=%s",
                                   (restore_key,))
                    cursor.execute('DELETE FROM voucher_product WHERE id=%s', (product_id,))
                with merchant.cursor() as cursor:
                    cursor.execute('DELETE FROM shop WHERE id=%s', (shop_id,))
            finally:
                merchant.close(); product.close(); trade.close(); xxl.close()

    return {'checks': checks, 'fixtureRows': 0, 'jobHandler': 'tradeOrderExpiry',
            'schedule': SCHEDULE, 'failureLogId': failed[0],
            'recoveryLogId': succeeded[0], 'repeatLogId': repeated[0]}
