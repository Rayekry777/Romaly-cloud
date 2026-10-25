"""Verify payment versus delayed-close races against the deployed microservices."""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
import hashlib
import json
from pathlib import Path
import secrets
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid

import pymysql

from remote import HOST, REMOTE_ROOT, connect
from trade_xxl_job import DELIVERY_SCHEDULE
from verify_trade_order_delay import activate, wait_executor_registration
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
CONSUMER = 'roamly-trade-order-delay-consumer'
PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'


def request(method, path, body=None, token=None, key=None, timeout=40):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    if key:
        headers['Idempotency-Key'] = key
    payload = None if body is None else json.dumps(body).encode()
    value = urllib.request.Request(f'http://{HOST}:18080/api{path}', data=payload,
                                   headers=headers, method=method)
    try:
        response = urllib.request.urlopen(value, timeout=timeout)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        return response.status, json.loads(raw) if raw else None


def wait_until(moment):
    remaining = (moment - datetime.now()).total_seconds()
    if remaining > 0:
        time.sleep(remaining)


def wait_for(query, expected, timeout=120, interval=0.25):
    deadline = time.monotonic() + timeout
    last = None
    while time.monotonic() < deadline:
        last = query()
        if expected(last):
            return last
        time.sleep(interval)
    raise AssertionError('Timed out waiting for payment-close race state; last=' + repr(last))


def resolution_key(order_id, public_key):
    return hashlib.sha256(f'{order_id}|{public_key}'.encode()).hexdigest()


def insert_fixture(merchant, product, trade, user_id, label, due_after_seconds=45):
    base = 9_040_000_000 + secrets.randbelow(10**7) * 10
    shop_id, product_id, order_id = base, base + 1, base + 2
    event_id = str(uuid.uuid4())
    deliver_at = (datetime.now() + timedelta(seconds=due_after_seconds)).replace(microsecond=0)
    occurred_at = deliver_at - timedelta(minutes=15)
    payload = json.dumps({'orderId': str(order_id), 'deliverAt': deliver_at.isoformat()},
                         separators=(',', ':'))
    with merchant.cursor() as cursor:
        cursor.execute("""INSERT INTO shop(id,name,type_id,address,x,y,sold,comments,score,status,
            source_application_id,business_hours_json,activated_at)
            VALUES(%s,%s,1,'测试路6号',120.1,30.2,0,0,50,'ACTIVE',%s,'{}',NOW())""",
            (shop_id, '支付关单竞态门店-' + label, shop_id))
    with product.cursor() as cursor:
        cursor.execute("""INSERT INTO voucher_product(id,shop_id,product_type,title,
            detail_media_ids_json,price_amount,market_amount,merchant_subsidy_amount,
            platform_discount_amount,total_use_count,total_stock,available_stock,sold_count,
            purchase_limit,sale_begin_time,sale_end_time,validity_type,valid_days,
            usage_rules_json,excluded_dates_json,review_status,sale_status,version)
            VALUES(%s,%s,'CASH',%s,'[]',500,700,20,30,1,1,0,0,99,
            DATE_SUB(NOW(),INTERVAL 1 DAY),DATE_ADD(NOW(),INTERVAL 1 DAY),
            'DAYS_AFTER_PURCHASE',30,'[]','[]','APPROVED','SOLD_OUT',4)""",
            (product_id, shop_id, '支付关单竞态商品-' + label))
    with trade.cursor() as cursor:
        cursor.execute("""INSERT INTO voucher_order(id,user_id,product_id,shop_id,product_title,
            unit_price,quantity,total_amount,merchant_subsidy_amount,platform_discount_amount,
            pay_amount,order_source,deal_channel,pay_type,status,after_sale_status,
            payment_expire_time,idempotency_key,request_fingerprint,create_time,update_time)
            VALUES(%s,%s,%s,%s,%s,500,1,500,20,30,450,'ROAMLY','DIRECT',3,
            'PENDING_PAYMENT','NONE',%s,%s,%s,%s,NOW())""",
            (order_id, user_id, product_id, shop_id, '支付关单竞态商品-' + label,
             deliver_at, 'race-fixture-' + event_id, 'f' * 64, occurred_at))
        cursor.execute("""INSERT INTO event_outbox(event_id,event_type,aggregate_type,aggregate_id,
            aggregate_version,occurred_at,trace_id,producer_service,topic,payload,
            global_xid,global_outcome,delivery_state,available_at)
            VALUES(%s,'OrderCloseScheduled','VoucherOrder',%s,0,%s,%s,'roamly-trade',
            'roamly.order-delay',%s,NULL,'COMMITTED','PENDING',NOW(6))""",
            (event_id, str(order_id), occurred_at, event_id, payload))
    return {'shopId': shop_id, 'productId': product_id, 'orderId': order_id,
            'eventId': event_id, 'deliverAt': deliver_at,
            'publicKey': 'payment-race-' + label + '-' + event_id[:12],
            'restoreKey': 'order-expiry-restore:'
                + hashlib.sha256(str(order_id).encode()).hexdigest()}


def delivery_confirmed(trade, fixture):
    with trade.cursor() as cursor:
        cursor.execute('SELECT delivery_state FROM event_outbox WHERE event_id=%s',
                       (fixture['eventId'],))
        row = cursor.fetchone()
    return row is not None and row[0] == 'CONFIRMED'


def delivery_state(trade, fixture):
    with trade.cursor() as cursor:
        cursor.execute('SELECT delivery_state,attempts FROM event_outbox WHERE event_id=%s',
                       (fixture['eventId'],))
        row = cursor.fetchone()
    return {'outbox': row, 'deliverAt': fixture['deliverAt'].isoformat(),
            'observedAt': datetime.now().isoformat()}


def race_state(product, trade, finance, fixture):
    order_id = fixture['orderId']
    with trade.cursor() as cursor:
        cursor.execute('SELECT status FROM voucher_order WHERE id=%s', (order_id,))
        order = cursor.fetchone()
        cursor.execute('SELECT COUNT(*) FROM user_voucher WHERE order_id=%s', (order_id,))
        vouchers = cursor.fetchone()[0]
        cursor.execute("""SELECT event_type,COUNT(*) FROM event_outbox
            WHERE aggregate_id=%s AND event_type IN
              ('OrderClosed','PaymentSucceeded','VoucherIssued','PAYMENT_UPDATED')
            GROUP BY event_type""", (str(order_id),))
        events = dict(cursor.fetchall())
        cursor.execute('SELECT COUNT(*) FROM event_consumption WHERE consumer_name=%s AND event_id=%s',
                       (CONSUMER, fixture['eventId']))
        inbox = cursor.fetchone()[0]
    with product.cursor() as cursor:
        cursor.execute('SELECT available_stock,sold_count,sale_status FROM voucher_product WHERE id=%s',
                       (fixture['productId'],))
        product_state = cursor.fetchone()
        cursor.execute("""SELECT command_type,COUNT(*) FROM command_deduplication
            WHERE caller_service='roamly-trade' AND idempotency_key IN (%s,%s)
            GROUP BY command_type""",
            (fixture['restoreKey'], 'payment-sold-' + str(order_id)))
        commands = dict(cursor.fetchall())
    with finance.cursor() as cursor:
        cursor.execute('SELECT status,COUNT(*) FROM payment_transaction WHERE order_id=%s GROUP BY status',
                       (order_id,))
        payments = dict(cursor.fetchall())
        cursor.execute('SELECT COUNT(*) FROM fund_ledger_entry WHERE order_id=%s', (order_id,))
        ledger = cursor.fetchone()[0]
    return {'order': order[0] if order else None, 'vouchers': vouchers, 'events': events,
            'inbox': inbox, 'product': product_state, 'commands': commands,
            'payments': payments, 'ledger': ledger}


def payment_wins(root, product, trade, finance, token, fixture):
    trigger = 'verify_payment_race_' + fixture['eventId'].replace('-', '')[:16]
    lock_name = 'verify_payment_' + fixture['eventId'].replace('-', '')[:16]
    with root.cursor() as cursor:
        cursor.execute('USE roamly_trade')
        cursor.execute(f"""CREATE TRIGGER `{trigger}` BEFORE UPDATE ON voucher_order
            FOR EACH ROW BEGIN
              IF NEW.id={fixture['orderId']} AND NEW.status='PAID' THEN
                SET @verify_payment_lock = GET_LOCK('{lock_name}',8);
                IF @verify_payment_lock=1 THEN DO RELEASE_LOCK('{lock_name}'); END IF;
              END IF;
            END""")
        cursor.execute('SELECT GET_LOCK(%s,0)', (lock_name,))
        if cursor.fetchone()[0] != 1:
            raise AssertionError('Payment-favored race could not acquire the verification lock')
    try:
        wait_until(fixture['deliverAt'] - timedelta(seconds=5))
        with ThreadPoolExecutor(max_workers=1) as executor:
            future = executor.submit(request, 'POST',
                f'/v1/users/me/orders/{fixture["orderId"]}/payments',
                {'scenario': 'MOCK_SUCCESS'}, token, fixture['publicKey'], 40)
            wait_until(fixture['deliverAt'] + timedelta(milliseconds=200))
            with root.cursor() as cursor:
                cursor.execute('SELECT RELEASE_LOCK(%s)', (lock_name,))
            status, body = future.result(timeout=40)
        if status != 200 or body.get('data', {}).get('status') != 'SUCCEEDED':
            raise AssertionError('Payment-favored race did not return the successful payment fact: '
                                 + json.dumps({'status': status,
                                               'code': body.get('code') if body else None}))
    finally:
        with root.cursor() as cursor:
            cursor.execute('SELECT RELEASE_LOCK(%s)', (lock_name,))
            cursor.execute(f'DROP TRIGGER IF EXISTS roamly_trade.`{trigger}`')
    final = wait_for(lambda: race_state(product, trade, finance, fixture),
        lambda value: value['inbox'] == 1 and value['order'] == 'PAID')
    expected_events = {'PaymentSucceeded': 1, 'VoucherIssued': 1, 'PAYMENT_UPDATED': 1}
    if final['vouchers'] != 1 or final['events'] != expected_events \
            or final['product'] != (0, 1, 'SOLD_OUT') \
            or final['commands'].get('PRODUCT_STOCK_RESTORE', 0) != 0 \
            or final['commands'].get('PRODUCT_SOLD_CONFIRM', 0) != 1 \
            or final['payments'] != {'SUCCEEDED': 1} or final['ledger'] != 1:
        raise AssertionError('Payment-favored race produced mixed payment and close facts')


def close_wins(product_lock, product, trade, finance, token, fixture):
    with product_lock.cursor() as cursor:
        cursor.execute('LOCK TABLES voucher_product WRITE')
    try:
        wait_until(fixture['deliverAt'] - timedelta(seconds=1))
        with ThreadPoolExecutor(max_workers=1) as executor:
            future = executor.submit(request, 'POST',
                f'/v1/users/me/orders/{fixture["orderId"]}/payments',
                {'scenario': 'MOCK_SUCCESS'}, token, fixture['publicKey'], 40)
            wait_until(fixture['deliverAt'] + timedelta(seconds=3))
            with product_lock.cursor() as cursor:
                cursor.execute('UNLOCK TABLES')
            status, body = future.result(timeout=40)
    finally:
        try:
            with product_lock.cursor() as cursor:
                cursor.execute('UNLOCK TABLES')
        except Exception:
            pass
    if status != 409 or body.get('code') not in {'ORDER_STATUS_CONFLICT', 'ORDER_PAYMENT_EXPIRED'}:
        raise AssertionError('Close-favored race did not reject the losing payment command')
    final = wait_for(lambda: race_state(product, trade, finance, fixture),
        lambda value: value['inbox'] == 1 and value['order'] == 'CANCELED')
    if final['vouchers'] != 0 or final['events'] != {'OrderClosed': 1} \
            or final['product'] != (1, 0, 'ON_SALE') \
            or final['commands'].get('PRODUCT_STOCK_RESTORE', 0) != 1 \
            or final['commands'].get('PRODUCT_SOLD_CONFIRM', 0) != 0 \
            or final['payments'] or final['ledger'] != 0:
        raise AssertionError('Close-favored race produced mixed close and payment facts')


def cleanup(identity, merchant, product, trade, finance, root, fixtures, user_id,
            finance_nonces, product_nonces):
    order_ids = [item['orderId'] for item in fixtures]
    product_ids = [item['productId'] for item in fixtures]
    shop_ids = [item['shopId'] for item in fixtures]
    event_ids = [item['eventId'] for item in fixtures]
    with root.cursor() as cursor:
        for database in ('roamly_trade', 'roamly_finance'):
            cursor.execute("SHOW TRIGGERS FROM " + database
                           + " LIKE 'verify_payment_race_%'")
            for row in cursor.fetchall():
                cursor.execute('DROP TRIGGER IF EXISTS ' + database + '.`' + row[0] + '`')
    with finance.cursor() as cursor:
        cursor.execute('DELETE FROM fund_ledger_entry WHERE order_id IN ('
                       + ','.join(['%s'] * len(order_ids)) + ')', order_ids)
        cursor.execute('DELETE FROM payment_transaction WHERE order_id IN ('
                       + ','.join(['%s'] * len(order_ids)) + ')', order_ids)
        keys = [resolution_key(item['orderId'], item['publicKey']) for item in fixtures]
        cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-trade' "
                       "AND command_type='PAYMENT_CAPTURE' AND idempotency_key IN ("
                       + ','.join(['%s'] * len(keys)) + ')', keys)
        cursor.execute("SELECT idempotency_key FROM command_deduplication WHERE caller_service='roamly-trade' "
                       "AND command_type='INTERNAL_REQUEST_NONCE'")
        extra = [row[0] for row in cursor.fetchall() if row[0] not in finance_nonces]
        if extra:
            cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-trade' "
                           "AND command_type='INTERNAL_REQUEST_NONCE' AND idempotency_key IN ("
                           + ','.join(['%s'] * len(extra)) + ')', extra)
    with trade.cursor() as cursor:
        cursor.execute('DELETE FROM user_voucher WHERE order_id IN ('
                       + ','.join(['%s'] * len(order_ids)) + ')', order_ids)
        cursor.execute('DELETE FROM event_consumption WHERE consumer_name=%s AND event_id IN ('
                       + ','.join(['%s'] * len(event_ids)) + ')', (CONSUMER, *event_ids))
        cursor.execute('DELETE FROM event_outbox WHERE aggregate_id IN ('
                       + ','.join(['%s'] * len(order_ids)) + ')', tuple(map(str, order_ids)))
        cursor.execute('DELETE FROM voucher_order WHERE id IN ('
                       + ','.join(['%s'] * len(order_ids)) + ')', order_ids)
    with product.cursor() as cursor:
        cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-trade' "
                       "AND idempotency_key IN (" + ','.join(['%s'] * (len(fixtures) * 2)) + ')',
                       [value for item in fixtures for value in
                        (item['restoreKey'], 'payment-sold-' + str(item['orderId']))])
        cursor.execute("SELECT idempotency_key FROM command_deduplication WHERE caller_service='roamly-trade' "
                       "AND command_type='INTERNAL_REQUEST_NONCE'")
        extra = [row[0] for row in cursor.fetchall() if row[0] not in product_nonces]
        if extra:
            cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-trade' "
                           "AND command_type='INTERNAL_REQUEST_NONCE' AND idempotency_key IN ("
                           + ','.join(['%s'] * len(extra)) + ')', extra)
        cursor.execute('DELETE FROM voucher_product WHERE id IN ('
                       + ','.join(['%s'] * len(product_ids)) + ')', product_ids)
    with merchant.cursor() as cursor:
        cursor.execute('DELETE FROM shop WHERE id IN ('
                       + ','.join(['%s'] * len(shop_ids)) + ')', shop_ids)
    if user_id:
        with identity.cursor() as cursor:
            cursor.execute('DELETE FROM user WHERE id=%s', (user_id,))


def verify(ssh):
    fixtures = []
    user_id = None
    expiry_status = 1
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
            core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
        with sftp.open(REMOTE_ROOT + '/xxl-job/secrets.env') as stream:
            xxl_env = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
        with sftp.open(REMOTE_ROOT + '/trade-verified.json') as stream:
            trade_evidence = json.loads(stream.read())
        with sftp.open(REMOTE_ROOT + '/finance-verified.json') as stream:
            finance_evidence = json.loads(stream.read())
    application_sha = trade_evidence['gitSha']
    if finance_evidence['gitSha'] != application_sha:
        raise AssertionError('Deployed trade and finance revisions differ')

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        args = dict(host='127.0.0.1', port=port, autocommit=True)
        identity = pymysql.connect(**args, user='roamly_identity',
            password=core['IDENTITY_DB_PASSWORD'], database='roamly_identity')
        merchant = pymysql.connect(**args, user='roamly_merchant',
            password=core['MERCHANT_DB_PASSWORD'], database='roamly_merchant')
        product = pymysql.connect(**args, user='roamly_product',
            password=core['PRODUCT_DB_PASSWORD'], database='roamly_product')
        product_lock = pymysql.connect(**args, user='roamly_product',
            password=core['PRODUCT_DB_PASSWORD'], database='roamly_product')
        trade = pymysql.connect(**args, user='roamly_trade',
            password=core['TRADE_DB_PASSWORD'], database='roamly_trade')
        finance = pymysql.connect(**args, user='roamly_finance',
            password=core['FINANCE_DB_PASSWORD'], database='roamly_finance')
        root = pymysql.connect(**args, user='root', password=core['MYSQL_ROOT_PASSWORD'])
        xxl = pymysql.connect(**args, user='roamly_xxl_job',
            password=xxl_env['XXL_JOB_DB_PASSWORD'], database='roamly_xxl_job')
        try:
            wait_executor_registration(xxl)
            with xxl.cursor() as cursor:
                cursor.execute("SELECT id,executor_handler,trigger_status FROM xxl_job_info "
                               "WHERE executor_handler IN ('tradeOrderDelayDelivery','tradeOrderExpiry')")
                jobs = {row[1]: row for row in cursor.fetchall()}
                delay_id = jobs['tradeOrderDelayDelivery'][0]
                expiry_id = jobs['tradeOrderExpiry'][0]
                expiry_status = jobs['tradeOrderExpiry'][2]
                cursor.execute('UPDATE xxl_job_info SET trigger_status=0,trigger_next_time=0 WHERE id=%s',
                               (expiry_id,))
                activate(xxl, delay_id)
            with finance.cursor() as cursor:
                cursor.execute("SELECT idempotency_key FROM command_deduplication WHERE caller_service='roamly-trade' "
                               "AND command_type='INTERNAL_REQUEST_NONCE'")
                finance_nonces = {row[0] for row in cursor.fetchall()}
            with product.cursor() as cursor:
                cursor.execute("SELECT idempotency_key FROM command_deduplication WHERE caller_service='roamly-trade' "
                               "AND command_type='INTERNAL_REQUEST_NONCE'")
                product_nonces = {row[0] for row in cursor.fetchall()}
            suffix = str(secrets.randbelow(10**8)).zfill(8)
            with identity.cursor() as cursor:
                cursor.execute("INSERT INTO user(phone,password_hash,nick_name,icon) VALUES(%s,%s,'竞态验收','')",
                               ('134' + suffix, PASSWORD_HASH))
                user_id = cursor.lastrowid
            status, login = request('POST', '/v1/auth/password-sessions',
                                    {'phone': '134' + suffix, 'password': 'Roamly123'})
            if status != 200:
                raise AssertionError('Race fixture consumer login failed')
            token = login['data']['accessToken']

            payment_fixture = insert_fixture(merchant, product, trade, user_id, 'payment-wins')
            fixtures.append(payment_fixture)
            try:
                wait_for(lambda: delivery_confirmed(trade, payment_fixture), bool, timeout=35)
            except AssertionError as error:
                raise AssertionError('Payment-favored schedule was not published: '
                                     + json.dumps(delivery_state(trade, payment_fixture))) from error
            payment_wins(root, product, trade, finance, token, payment_fixture)

            close_fixture = insert_fixture(merchant, product, trade, user_id, 'close-wins')
            fixtures.append(close_fixture)
            try:
                wait_for(lambda: delivery_confirmed(trade, close_fixture), bool, timeout=35)
            except AssertionError as error:
                raise AssertionError('Close-favored schedule was not published: '
                                     + json.dumps(delivery_state(trade, close_fixture))) from error
            close_wins(product_lock, product, trade, finance, token, close_fixture)

            def seata_clean():
                with root.cursor() as cursor:
                    counts = []
                    for database in ('roamly_trade', 'roamly_finance', 'roamly_product'):
                        cursor.execute('SELECT COUNT(*) FROM ' + database + '.undo_log')
                        counts.append(cursor.fetchone()[0])
                    for table in ('global_table', 'branch_table', 'lock_table'):
                        cursor.execute('SELECT COUNT(*) FROM roamly_seata.' + table)
                        counts.append(cursor.fetchone()[0])
                return not any(counts)
            wait_for(seata_clean, bool, timeout=120, interval=1)
            checks = [
                'payment holds the order lock while delayed close waits, then PAID wins without stock restoration',
                'delayed close holds the order lock while payment waits, then CANCELED wins without payment facts',
                'both race outcomes keep vouchers, sales, ledger, Outbox, Inbox and product commands consistent',
                'three business undo logs and Seata coordinator rows are clean after both races',
            ]
        finally:
            try:
                with xxl.cursor() as cursor:
                    if 'expiry_id' in locals():
                        cursor.execute('UPDATE xxl_job_info SET trigger_status=%s WHERE id=%s',
                                       (expiry_status, expiry_id))
                if fixtures and 'finance_nonces' in locals() and 'product_nonces' in locals():
                    cleanup(identity, merchant, product, trade, finance, root, fixtures, user_id,
                            finance_nonces, product_nonces)
            finally:
                for connection in (identity, merchant, product, product_lock, trade, finance, root, xxl):
                    connection.close()
    return {'applicationGitSha': application_sha, 'checks': checks, 'fixtureRows': 0}


def main():
    verification_base = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT,
                                                 text=True).strip()
    with connect() as ssh:
        result = verify(ssh)
    evidence = {
        'applicationGitSha': result['applicationGitSha'],
        'verificationBaseGitSha': verification_base,
        'verifiedAt': datetime.now(timezone.utc).isoformat(),
        'checks': result['checks'],
        'allPassed': True,
        'fixtureRows': result['fixtureRows'],
        'delaySchedule': DELIVERY_SCHEDULE,
        'credentialsExposed': False,
        'notVerified': ['process kill during race', 'power failure',
                        'multi-instance retry storm', 'TLS'],
    }
    path = ROOT / 'docs/verification/trade-payment-race.json'
    path.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({'checks': len(result['checks']),
                      'applicationGitSha': result['applicationGitSha']}, indent=2))


if __name__ == '__main__':
    try:
        main()
    except Exception as error:
        print(type(error).__name__ + ': ' + str(error), file=sys.stderr)
        raise
