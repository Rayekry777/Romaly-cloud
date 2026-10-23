"""Verify delayed order closing, Inbox idempotency and failure recovery on the test VM."""
from datetime import datetime, timedelta
import hashlib
import json
import secrets
import time
import uuid

import pymysql

from deploy_rocketmq import compose_command, wait_registered
from remote import REMOTE_ROOT
from trade_xxl_job import DELIVERY_SCHEDULE, SCHEDULE
from verify_trade_order_expiry import wait_executor_registration
from vm_tunnel import container_ip, forward


DELAY_HANDLER = 'tradeOrderDelayDelivery'
EXPIRY_HANDLER = 'tradeOrderExpiry'
CONSUMER = 'roamly-trade-order-delay-consumer'


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=300)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1800:] or 'Remote verification command failed')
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


def wait_for(query, expected, timeout=120, interval=0.5):
    deadline = time.monotonic() + timeout
    last = None
    while time.monotonic() < deadline:
        last = query()
        if expected(last):
            return last
        time.sleep(interval)
    raise AssertionError('Timed out waiting for delayed-order state; last=' + repr(last))


def activate(database, job_id):
    with database.cursor() as cursor:
        cursor.execute("""UPDATE xxl_job_info SET trigger_status=1,
            trigger_next_time=%s,update_time=NOW() WHERE id=%s""",
            (int(time.time() * 1000) + 1000, job_id))


def fixture_ids():
    suffix = secrets.randbelow(10**8)
    base = 8_960_000_000 + suffix * 10
    return base, base + 1, base + 2, base + 3


def insert_fixture(merchant, product, trade, due_after_seconds):
    shop_id, product_id, order_id, user_id = fixture_ids()
    event_id = str(uuid.uuid4())
    now = datetime.now()
    now = now.replace(microsecond=0)
    deliver_at = now + timedelta(seconds=due_after_seconds)
    occurred_at = deliver_at - timedelta(minutes=15)
    restore_key = 'order-expiry-restore:' + hashlib.sha256(str(order_id).encode()).hexdigest()
    with merchant.cursor() as cursor:
        cursor.execute("""INSERT INTO shop(id,name,type_id,address,x,y,sold,comments,score,status,
            source_application_id,business_hours_json,activated_at)
            VALUES(%s,'延迟关单验收门店',1,'测试路5号',120.1,30.2,0,0,50,'ACTIVE',%s,'{}',NOW())""",
            (shop_id, shop_id))
    with product.cursor() as cursor:
        cursor.execute("""INSERT INTO voucher_product(id,shop_id,product_type,title,
            detail_media_ids_json,price_amount,market_amount,merchant_subsidy_amount,
            platform_discount_amount,total_use_count,total_stock,available_stock,sold_count,
            purchase_limit,sale_begin_time,sale_end_time,validity_type,valid_days,
            usage_rules_json,excluded_dates_json,review_status,sale_status,version)
            VALUES(%s,%s,'CASH','延迟关单验收商品','[]',500,700,20,30,1,1,0,0,99,
            DATE_SUB(NOW(),INTERVAL 1 DAY),DATE_ADD(NOW(),INTERVAL 1 DAY),
            'DAYS_AFTER_PURCHASE',30,'[]','[]','APPROVED','SOLD_OUT',4)""", (product_id, shop_id))
    payload = json.dumps({'orderId': str(order_id), 'deliverAt': deliver_at.isoformat()},
                         separators=(',', ':'))
    with trade.cursor() as cursor:
        cursor.execute("""INSERT INTO voucher_order(id,user_id,product_id,shop_id,product_title,
            unit_price,quantity,total_amount,merchant_subsidy_amount,platform_discount_amount,
            pay_amount,order_source,deal_channel,pay_type,status,after_sale_status,
            payment_expire_time,idempotency_key,request_fingerprint,create_time,update_time)
            VALUES(%s,%s,%s,%s,'延迟关单验收商品',500,1,500,20,30,450,'ROAMLY','DIRECT',3,
            'PENDING_PAYMENT','NONE',%s,%s,%s,%s,NOW())""",
            (order_id, user_id, product_id, shop_id, deliver_at,
             'delay-' + event_id, 'd' * 64, occurred_at))
        cursor.execute("""INSERT INTO event_outbox(event_id,event_type,aggregate_type,aggregate_id,
            aggregate_version,occurred_at,trace_id,producer_service,topic,payload,
            global_xid,global_outcome,delivery_state,available_at)
            VALUES(%s,'OrderCloseScheduled','VoucherOrder',%s,0,%s,%s,'roamly-trade',
            'roamly.order-delay',%s,NULL,'COMMITTED','PENDING',NOW(6))""",
            (event_id, str(order_id), occurred_at, event_id, payload))
    return {'shopId': shop_id, 'productId': product_id, 'orderId': order_id,
            'eventId': event_id, 'deliverAt': deliver_at, 'restoreKey': restore_key}


def state(product, trade, fixture):
    with trade.cursor() as cursor:
        cursor.execute("SELECT status FROM voucher_order WHERE id=%s", (fixture['orderId'],))
        order = cursor.fetchone()
        cursor.execute("""SELECT delivery_state,attempts FROM event_outbox
            WHERE event_id=%s""", (fixture['eventId'],))
        outbox = cursor.fetchone()
        cursor.execute("""SELECT COUNT(*) FROM event_consumption
            WHERE consumer_name=%s AND event_id=%s""", (CONSUMER, fixture['eventId']))
        inbox = cursor.fetchone()[0]
        cursor.execute("""SELECT COUNT(*) FROM event_outbox
            WHERE aggregate_id=%s AND event_type='OrderClosed'""", (str(fixture['orderId']),))
        closed_events = cursor.fetchone()[0]
    with product.cursor() as cursor:
        cursor.execute("SELECT available_stock,sale_status FROM voucher_product WHERE id=%s",
                       (fixture['productId'],))
        stock = cursor.fetchone()
        cursor.execute("""SELECT COUNT(*) FROM command_deduplication
            WHERE caller_service='roamly-trade' AND command_type='PRODUCT_STOCK_RESTORE'
              AND idempotency_key=%s""", (fixture['restoreKey'],))
        restores = cursor.fetchone()[0]
    return {'order': order[0] if order else None, 'outbox': outbox, 'inbox': inbox,
            'closedEvents': closed_events, 'stock': stock, 'restores': restores}


def assert_closed(value):
    return value['order'] == 'CANCELED' and value['outbox'][0] == 'CONFIRMED' \
        and value['inbox'] == 1 and value['closedEvents'] == 1 \
        and value['stock'] == (1, 'ON_SALE') and value['restores'] == 1


def cleanup(merchant, product, trade, fixtures):
    event_ids = [item['eventId'] for item in fixtures]
    order_ids = [item['orderId'] for item in fixtures]
    product_ids = [item['productId'] for item in fixtures]
    shop_ids = [item['shopId'] for item in fixtures]
    with trade.cursor() as cursor:
        cursor.execute("DELETE FROM event_consumption WHERE consumer_name=%s AND event_id IN ("
                       + ','.join(['%s'] * len(event_ids)) + ')', (CONSUMER, *event_ids))
        cursor.execute("DELETE FROM event_outbox WHERE aggregate_type='VoucherOrder' AND aggregate_id IN ("
                       + ','.join(['%s'] * len(order_ids)) + ')', tuple(map(str, order_ids)))
        cursor.execute("DELETE FROM voucher_order WHERE id IN (" + ','.join(['%s'] * len(order_ids)) + ')', order_ids)
    with product.cursor() as cursor:
        cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-trade' "
                       "AND command_type='PRODUCT_STOCK_RESTORE' AND idempotency_key IN ("
                       + ','.join(['%s'] * len(fixtures)) + ')',
                       [item['restoreKey'] for item in fixtures])
        cursor.execute("DELETE FROM voucher_product WHERE id IN ("
                       + ','.join(['%s'] * len(product_ids)) + ')', product_ids)
    with merchant.cursor() as cursor:
        cursor.execute("DELETE FROM shop WHERE id IN (" + ','.join(['%s'] * len(shop_ids)) + ')', shop_ids)


def verify(ssh):
    checks = []
    fixtures = []
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
            core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
        with sftp.open(REMOTE_ROOT + '/xxl-job/secrets.env') as stream:
            xxl_env = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
        with sftp.open(REMOTE_ROOT + '/rocketmq-verified.json') as stream:
            rocketmq = json.loads(stream.read())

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
        expiry_status = 1
        try:
            wait_executor_registration(xxl)
            with trade.cursor() as cursor:
                cursor.execute("SELECT version,success FROM flyway_schema_history "
                               "WHERE version IS NOT NULL ORDER BY installed_rank")
                if cursor.fetchall() != (('1', 1), ('2', 1), ('3', 1)):
                    raise AssertionError('Trade Flyway history differs')
            with xxl.cursor() as cursor:
                cursor.execute("""SELECT id,executor_handler,schedule_conf,executor_block_strategy,
                    trigger_status FROM xxl_job_info WHERE executor_handler IN (%s,%s)
                    ORDER BY executor_handler""", (DELAY_HANDLER, EXPIRY_HANDLER))
                jobs = {row[1]: row for row in cursor.fetchall()}
                if jobs[DELAY_HANDLER][2:4] != (DELIVERY_SCHEDULE, 'SERIAL_EXECUTION') \
                        or jobs[EXPIRY_HANDLER][2] != SCHEDULE:
                    raise AssertionError('Trade scheduler definitions differ')
                delay_id = jobs[DELAY_HANDLER][0]
                expiry_id = jobs[EXPIRY_HANDLER][0]
                expiry_status = jobs[EXPIRY_HANDLER][4]
                cursor.execute("UPDATE xxl_job_info SET trigger_status=0,trigger_next_time=0 WHERE id=%s",
                               (expiry_id,))
                activate(xxl, delay_id)
            checks.append('trade executor registered with five-second delivery and scan fallback definitions')

            normal = insert_fixture(merchant, product, trade, 35)
            fixtures.append(normal)
            wait_for(lambda: state(product, trade, normal),
                     lambda value: value['outbox'][0] == 'CONFIRMED', 30)
            if datetime.now() >= normal['deliverAt'] - timedelta(seconds=3):
                raise AssertionError('Delay fixture was published too late for an early-delivery assertion')
            early = state(product, trade, normal)
            if early['order'] != 'PENDING_PAYMENT' or early['inbox'] != 0 or early['stock'] != (0, 'SOLD_OUT'):
                raise AssertionError('Delayed message became visible before its authority deadline')
            wait_for(lambda: state(product, trade, normal), assert_closed, 90)
            checks.append('DELAY message remains invisible before deadline and closes exactly once after deadline')

            outage = insert_fixture(merchant, product, trade, 50)
            fixtures.append(outage)
            command = compose_command(rocketmq['release'])
            capture(ssh, command + ' stop rocketmq-broker rocketmq-nameserver')
            try:
                failed = wait_for(lambda: state(product, trade, outage),
                    lambda value: value['outbox'][1] > 0 and value['outbox'][0] != 'CONFIRMED', 30)
                if failed['order'] != 'PENDING_PAYMENT' or failed['inbox'] != 0:
                    raise AssertionError('Broker outage changed business state')
            finally:
                capture(ssh, command + ' up -d --wait --wait-timeout 180 rocketmq-nameserver rocketmq-broker')
                wait_registered(ssh)
            wait_for(lambda: state(product, trade, outage),
                     lambda value: value['outbox'][0] == 'CONFIRMED', 35)
            wait_for(lambda: state(product, trade, outage), assert_closed, 100)
            checks.append('Broker outage retains original Outbox event and recovery closes once')

            dependency = insert_fixture(merchant, product, trade, 40)
            fixtures.append(dependency)
            wait_for(lambda: state(product, trade, dependency),
                     lambda value: value['outbox'][0] == 'CONFIRMED', 30)
            remaining = (dependency['deliverAt'] - datetime.now()).total_seconds()
            if remaining > 4:
                time.sleep(remaining - 4)
            capture(ssh, 'docker stop roamly-cloud-product-1')
            try:
                time.sleep(9)
                failed = state(product, trade, dependency)
                if failed['order'] != 'PENDING_PAYMENT' or failed['inbox'] != 0 \
                        or failed['closedEvents'] != 0 or failed['stock'] != (0, 'SOLD_OUT'):
                    raise AssertionError('Product outage did not roll back Inbox and order transition')
            finally:
                capture(ssh, 'docker start roamly-cloud-product-1')
                wait_healthy(ssh, 'roamly-cloud-product-1')
            wait_for(lambda: state(product, trade, dependency), assert_closed, 120)
            checks.append('product outage rolls back Inbox/order and Broker retry later commits once')

            repeated = state(product, trade, normal)
            time.sleep(8)
            if state(product, trade, normal) != repeated:
                raise AssertionError('Completed delayed close changed after duplicate window')
            checks.append('Inbox and product command keys prevent duplicate close and stock restoration')

            with xxl.cursor() as cursor:
                cursor.execute("UPDATE xxl_job_info SET trigger_status=%s WHERE id=%s",
                               (expiry_status, expiry_id))
            cleanup(merchant, product, trade, fixtures)
            fixtures.clear()
            checks.append('fixtures removed while both compensation paths remain configured')
        finally:
            try:
                with xxl.cursor() as cursor:
                    if 'expiry_id' in locals():
                        cursor.execute("UPDATE xxl_job_info SET trigger_status=%s WHERE id=%s",
                                       (expiry_status, expiry_id))
                if fixtures:
                    cleanup(merchant, product, trade, fixtures)
            finally:
                merchant.close(); product.close(); trade.close(); xxl.close()

    return {'checks': checks, 'fixtureRows': 0, 'delaySchedule': DELIVERY_SCHEDULE,
            'consumerGroup': CONSUMER}
