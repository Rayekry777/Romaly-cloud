"""Verify public payment orchestration across trade, finance and product on the test VM."""
from datetime import datetime, timedelta
import hashlib
import json
import secrets
import time
import urllib.error
import urllib.request

import pymysql

from remote import HOST, REMOTE_ROOT
from vm_tunnel import container_ip, forward


PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'


def request(method, path, body=None, token=None, key=None, expected=200, timeout=40):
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
        data = json.loads(raw) if raw else None
        if response.status != expected:
            code = data.get('code') if isinstance(data, dict) else None
            raise AssertionError(f'{method} {path}: expected {expected}, got {response.status}, code={code}')
        return data


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=240)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1800:] or 'Remote verification command failed')
    return value


def openapi(port):
    with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
        return json.loads(response.read())


def verify_refs(document):
    schemas = document.get('components', {}).get('schemas', {})
    missing = []

    def walk(value):
        if isinstance(value, dict):
            reference = value.get('$ref')
            if reference and reference.startswith('#/components/schemas/') \
                    and reference.rsplit('/', 1)[-1] not in schemas:
                missing.append(reference)
            for nested in value.values():
                walk(nested)
        elif isinstance(value, list):
            for nested in value:
                walk(nested)
    walk(document)
    if missing:
        raise AssertionError('OpenAPI contains unresolved schema references')


def resolution_key(order_id, public_key):
    return hashlib.sha256(f'{order_id}|{public_key}'.encode()).hexdigest()


def verify(ssh):
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    base = 8_950_000_000 + int(suffix)
    shop_id, product_id = base, base + 10
    orders = {'success': base + 20, 'failure': base + 21, 'rollback': base + 22}
    phone = '135' + suffix
    public_keys = {
        'success': 'payment-success-' + suffix,
        'failure': 'payment-failure-' + suffix,
        'rollback': 'payment-rollback-' + suffix,
        'cross': 'payment-cross-key-' + suffix,
    }
    trigger = 'verify_payment_outbox_' + suffix
    trigger_created = False
    user_id = None
    checks = []
    before_nonces = {'product': set(), 'finance': set()}

    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-trade-1'), 8080) as trade_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-finance-1'), 8080) as finance_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True)
        identity = pymysql.connect(**args, user='roamly_identity',
            password=core['IDENTITY_DB_PASSWORD'], database='roamly_identity')
        merchant = pymysql.connect(**args, user='roamly_merchant',
            password=core['MERCHANT_DB_PASSWORD'], database='roamly_merchant')
        product = pymysql.connect(**args, user='roamly_product',
            password=core['PRODUCT_DB_PASSWORD'], database='roamly_product')
        trade = pymysql.connect(**args, user='roamly_trade',
            password=core['TRADE_DB_PASSWORD'], database='roamly_trade')
        finance = pymysql.connect(**args, user='roamly_finance',
            password=core['FINANCE_DB_PASSWORD'], database='roamly_finance')
        root = pymysql.connect(**args, user='root', password=core['MYSQL_ROOT_PASSWORD'])
        try:
            for name, connection in (('product', product), ('finance', finance)):
                with connection.cursor() as cursor:
                    cursor.execute("SELECT idempotency_key FROM command_deduplication "
                        "WHERE caller_service='roamly-trade' AND command_type='INTERNAL_REQUEST_NONCE'")
                    before_nonces[name] = {row[0] for row in cursor.fetchall()}

            with identity.cursor() as cursor:
                cursor.execute("INSERT INTO user(phone,password_hash,nick_name,icon) VALUES(%s,%s,'支付验收','')",
                               (phone, PASSWORD_HASH))
                user_id = cursor.lastrowid
            token = request('POST', '/v1/auth/password-sessions',
                            {'phone': phone, 'password': 'Roamly123'})['data']['accessToken']
            with merchant.cursor() as cursor:
                cursor.execute('''INSERT INTO shop(id,name,type_id,address,x,y,sold,comments,score,status,
                    source_application_id,business_hours_json,activated_at)
                    VALUES(%s,'支付验收门店',1,'测试路3号',120.1,30.2,0,0,50,'ACTIVE',%s,'{}',NOW())''',
                               (shop_id, shop_id))
            with product.cursor() as cursor:
                cursor.execute('''INSERT INTO voucher_product(
                    id,shop_id,product_type,title,detail_media_ids_json,price_amount,market_amount,
                    merchant_subsidy_amount,platform_discount_amount,total_use_count,total_stock,
                    available_stock,sold_count,purchase_limit,sale_begin_time,sale_end_time,
                    validity_type,valid_days,usage_rules_json,excluded_dates_json,review_status,
                    sale_status,version)
                    VALUES(%s,%s,'MULTI_USE','支付验收次卡','[]',500,700,20,30,3,20,14,5,20,
                    DATE_SUB(NOW(),INTERVAL 1 DAY),DATE_ADD(NOW(),INTERVAL 1 DAY),
                    'DAYS_AFTER_PURCHASE',30,'[]','[]','APPROVED','ON_SALE',4)''',
                               (product_id, shop_id))
            with trade.cursor() as cursor:
                for name, order_id in orders.items():
                    cursor.execute('''INSERT INTO voucher_order(
                        id,user_id,product_id,shop_id,product_title,unit_price,quantity,total_amount,
                        merchant_subsidy_amount,platform_discount_amount,pay_amount,order_source,
                        deal_channel,status,after_sale_status,payment_expire_time,idempotency_key,
                        request_fingerprint,create_time,update_time)
                        VALUES(%s,%s,%s,%s,'支付验收次卡',500,2,1001,41,60,900,'ROAMLY','DIRECT',
                        'PENDING_PAYMENT','NONE',DATE_ADD(NOW(),INTERVAL 12 HOUR),%s,%s,NOW(),NOW())''',
                        (order_id, user_id, product_id, shop_id, 'fixture-' + name + '-' + suffix,
                         hashlib.sha256(name.encode()).hexdigest()))

            success_path = f'/v1/users/me/orders/{orders["success"]}/payments'
            success = request('POST', success_path, {'scenario': 'MOCK_SUCCESS'}, token,
                              public_keys['success'])['data']
            if success['orderId'] != str(orders['success']) or success['status'] != 'SUCCEEDED' \
                    or success['amount'] != 900 or not success['transactionId'] or not success['paidTime']:
                raise AssertionError('Public successful payment response differs from monolith')
            with trade.cursor() as cursor:
                cursor.execute('SELECT status,pay_time FROM voucher_order WHERE id=%s', (orders['success'],))
                order_row = cursor.fetchone()
                cursor.execute('''SELECT sequence_no,total_use_count,remaining_use_count,sale_amount,
                    merchant_subsidy_amount,platform_discount_amount,customer_paid_amount,status,
                    TIMESTAMPDIFF(DAY,valid_begin_time,expire_time),LENGTH(voucher_code),LENGTH(voucher_code_hmac)
                    FROM user_voucher WHERE order_id=%s ORDER BY sequence_no''', (orders['success'],))
                vouchers = cursor.fetchall()
                cursor.execute('''SELECT event_type,topic,global_outcome,outcome_evidence
                    FROM event_outbox WHERE aggregate_id=%s
                    AND event_type IN ('PaymentSucceeded','VoucherIssued','PAYMENT_UPDATED')
                    ORDER BY event_type''', (str(orders['success']),))
                events = cursor.fetchall()
            if order_row[0] != 'PAID' or len(vouchers) != 2 \
                    or [row[:8] for row in vouchers] != [
                        (1, 3, 3, 500, 20, 30, 450, 'UNUSED'),
                        (2, 3, 3, 501, 21, 30, 450, 'UNUSED')] \
                    or any(row[8:] != (30, 12, 64) for row in vouchers):
                raise AssertionError('Paid order or issued voucher snapshots differ')
            if len(events) != 3 or any(row[2:] != ('COMMITTED', 'seata-global-transaction-returned-success')
                                       for row in events):
                raise AssertionError('Payment Outbox events are not committed')
            with finance.cursor() as cursor:
                cursor.execute('SELECT id,status,amount,failure_reason FROM payment_transaction WHERE order_id=%s',
                               (orders['success'],))
                payment = cursor.fetchone()
                cursor.execute("SELECT shop_id,entry_type,account_side,amount FROM fund_ledger_entry "
                               "WHERE order_id=%s", (orders['success'],))
                ledger = cursor.fetchone()
            with product.cursor() as cursor:
                cursor.execute('SELECT available_stock,sold_count FROM voucher_product WHERE id=%s', (product_id,))
                product_state = cursor.fetchone()
            if payment[1:] != ('SUCCEEDED', 900, None) or ledger != (shop_id, 'PAYMENT_FROZEN', 'CREDIT', 900) \
                    or product_state != (14, 7):
                raise AssertionError('Finance or product success facts differ')
            checks.append('public success globally commits order, payment, vouchers, sales, ledger and Outbox')

            replay = request('POST', success_path, {'scenario': 'MOCK_FAILURE'}, token,
                             public_keys['success'])['data']
            cross = request('POST', success_path, {'scenario': 'MOCK_FAILURE'}, token,
                            public_keys['cross'])['data']
            if replay['transactionId'] != success['transactionId'] or replay['status'] != 'SUCCEEDED' \
                    or cross['transactionId'] != success['transactionId']:
                raise AssertionError('Payment replay did not return original completed fact')
            with trade.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM user_voucher WHERE order_id=%s', (orders['success'],))
                voucher_count = cursor.fetchone()[0]
                cursor.execute("SELECT COUNT(*) FROM event_outbox WHERE aggregate_id=%s AND event_type IN "
                               "('PaymentSucceeded','VoucherIssued','PAYMENT_UPDATED')", (str(orders['success']),))
                event_count = cursor.fetchone()[0]
            with finance.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM payment_transaction WHERE order_id=%s', (orders['success'],))
                payment_count = cursor.fetchone()[0]
            if (voucher_count, event_count, payment_count) != (2, 3, 1):
                raise AssertionError('Payment replay duplicated business facts')
            checks.append('same-key changed scenario and cross-key replay keep one completed fact')

            failure_path = f'/v1/users/me/orders/{orders["failure"]}/payments'
            failed = request('POST', failure_path, {'scenario': 'MOCK_FAILURE'}, token,
                             public_keys['failure'])['data']
            if failed['status'] != 'FAILED' or failed['paidTime'] is not None:
                raise AssertionError('Mock failure response differs')
            with trade.cursor() as cursor:
                cursor.execute('SELECT status FROM voucher_order WHERE id=%s', (orders['failure'],))
                failure_order = cursor.fetchone()[0]
                cursor.execute('SELECT COUNT(*) FROM user_voucher WHERE order_id=%s', (orders['failure'],))
                failure_vouchers = cursor.fetchone()[0]
            with finance.cursor() as cursor:
                cursor.execute('SELECT status FROM payment_transaction WHERE order_id=%s', (orders['failure'],))
                failure_payment = cursor.fetchone()[0]
                cursor.execute('SELECT COUNT(*) FROM fund_ledger_entry WHERE order_id=%s', (orders['failure'],))
                failure_ledger = cursor.fetchone()[0]
            if (failure_order, failure_vouchers, failure_payment, failure_ledger) \
                    != ('PENDING_PAYMENT', 0, 'FAILED', 0):
                raise AssertionError('Mock failure changed success-only facts')
            checks.append('Mock failure persists only FAILED finance fact')

            with root.cursor() as cursor:
                cursor.execute('USE roamly_trade')
                cursor.execute(f'''CREATE TRIGGER `{trigger}` BEFORE INSERT ON event_outbox FOR EACH ROW
                    BEGIN IF NEW.aggregate_id='{orders['rollback']}' AND NEW.event_type='PaymentSucceeded' THEN
                    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='verification rollback'; END IF; END''')
                trigger_created = True
            rollback_path = f'/v1/users/me/orders/{orders["rollback"]}/payments'
            rolled = request('POST', rollback_path, {'scenario': 'MOCK_SUCCESS'}, token,
                             public_keys['rollback'], 500)
            if rolled.get('code') != 'INTERNAL_ERROR':
                raise AssertionError('Injected final trade failure did not return controlled error')
            with trade.cursor() as cursor:
                cursor.execute('SELECT status,pay_time FROM voucher_order WHERE id=%s', (orders['rollback'],))
                rolled_order = cursor.fetchone()
                cursor.execute('SELECT COUNT(*) FROM user_voucher WHERE order_id=%s', (orders['rollback'],))
                rolled_vouchers = cursor.fetchone()[0]
            with finance.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM payment_transaction WHERE order_id=%s', (orders['rollback'],))
                rolled_payment = cursor.fetchone()[0]
                cursor.execute('SELECT COUNT(*) FROM fund_ledger_entry WHERE order_id=%s', (orders['rollback'],))
                rolled_ledger = cursor.fetchone()[0]
            with product.cursor() as cursor:
                cursor.execute('SELECT sold_count FROM voucher_product WHERE id=%s', (product_id,))
                rolled_sold = cursor.fetchone()[0]
            if rolled_order != ('PENDING_PAYMENT', None) or rolled_vouchers or rolled_payment \
                    or rolled_ledger or rolled_sold != 7:
                raise AssertionError('Injected Outbox failure was not globally rolled back')
            with root.cursor() as cursor:
                cursor.execute(f'DROP TRIGGER IF EXISTS roamly_trade.`{trigger}`')
                trigger_created = False
            recovered = request('POST', rollback_path, {'scenario': 'MOCK_SUCCESS'}, token,
                                public_keys['rollback'])['data']
            if recovered['status'] != 'SUCCEEDED':
                raise AssertionError('Rolled-back payment did not recover with the same key')
            checks.append('final trade branch failure rolls back finance, trade and product then same-key recovers')

            anonymous = request('POST', success_path, {'scenario': 'MOCK_SUCCESS'}, None,
                                'payment-anonymous-' + suffix, 401)
            invalid = request('POST', success_path, {'scenario': 'INVALID'}, token,
                              'payment-invalid-' + suffix, 400)
            if anonymous.get('code') != 'UNAUTHORIZED' or invalid.get('code') != 'VALIDATION_FAILED':
                raise AssertionError('Public payment authentication or validation differs')
            checks.append('public authentication and request validation fail closed')

            trade_api, finance_api = openapi(trade_port), openapi(finance_port)
            verify_refs(trade_api)
            verify_refs(finance_api)
            public_path = '/v1/users/me/orders/{orderId}/payments'
            resolution_path = '/internal/v1/payments/orders/{orderId}/resolutions/{idempotencyKey}'
            if public_path not in trade_api.get('paths', {}) \
                    or trade_api['paths'][public_path]['post'].get('operationId') != 'payMyVoucherOrder' \
                    or resolution_path not in finance_api.get('paths', {}):
                raise AssertionError('Deployed payment OpenAPI differs')
            checks.append('actual trade and finance OpenAPI have resolved payment contracts')

            def seata_row_counts():
                with root.cursor() as cursor:
                    counts = {}
                    for database in ('roamly_trade', 'roamly_finance', 'roamly_product'):
                        cursor.execute('SELECT COUNT(*) FROM ' + database + '.undo_log')
                        counts[database + '.undo_log'] = cursor.fetchone()[0]
                    for table in ('global_table', 'branch_table', 'lock_table'):
                        cursor.execute('SELECT COUNT(*) FROM roamly_seata.' + table)
                        counts['roamly_seata.' + table] = cursor.fetchone()[0]
                return counts

            deadline = time.monotonic() + 120
            counts = seata_row_counts()
            while any(counts.values()):
                if time.monotonic() >= deadline:
                    with root.cursor() as cursor:
                        cursor.execute('''SELECT status,application_id,transaction_service_group,
                            transaction_name,begin_time,timeout
                            FROM roamly_seata.global_table ORDER BY begin_time''')
                        global_rows = cursor.fetchall()
                    raise AssertionError('Seata retained completed payment transaction rows: '
                                         + json.dumps({'counts': counts,
                                             'globalTransactions': global_rows}, sort_keys=True))
                time.sleep(1)
                counts = seata_row_counts()
            checks.append('Seata undo and coordinator rows are clean after commit and rollback')
        finally:
            if trigger_created:
                try:
                    with root.cursor() as cursor:
                        cursor.execute(f'DROP TRIGGER IF EXISTS roamly_trade.`{trigger}`')
                except Exception:
                    pass
            try:
                with finance.cursor() as cursor:
                    cursor.execute('DELETE FROM fund_ledger_entry WHERE order_id IN (%s,%s,%s)', tuple(orders.values()))
                    cursor.execute('DELETE FROM payment_transaction WHERE order_id IN (%s,%s,%s)', tuple(orders.values()))
                    keys = [resolution_key(orders[name], public_keys[name]) for name in ('success','failure','rollback')]
                    keys.append(resolution_key(orders['success'], public_keys['cross']))
                    cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-trade' "
                                   "AND command_type='PAYMENT_CAPTURE' AND idempotency_key IN (%s,%s,%s,%s)", keys)
                    cursor.execute("SELECT idempotency_key FROM command_deduplication WHERE caller_service='roamly-trade' "
                                   "AND command_type='INTERNAL_REQUEST_NONCE'")
                    extra = [row[0] for row in cursor.fetchall() if row[0] not in before_nonces['finance']]
                    if extra:
                        cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-trade' "
                                       "AND command_type='INTERNAL_REQUEST_NONCE' AND idempotency_key IN ("
                                       + ','.join(['%s'] * len(extra)) + ')', extra)
                with trade.cursor() as cursor:
                    cursor.execute('DELETE FROM user_voucher WHERE order_id IN (%s,%s,%s)', tuple(orders.values()))
                    cursor.execute('DELETE FROM event_outbox WHERE aggregate_id IN (%s,%s,%s)',
                                   tuple(str(value) for value in orders.values()))
                    cursor.execute('DELETE FROM voucher_order WHERE id IN (%s,%s,%s)', tuple(orders.values()))
                with product.cursor() as cursor:
                    cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-trade' "
                                   "AND command_type='PRODUCT_SOLD_CONFIRM' AND idempotency_key IN (%s,%s)",
                                   ('payment-sold-' + str(orders['success']),
                                    'payment-sold-' + str(orders['rollback'])))
                    cursor.execute("SELECT idempotency_key FROM command_deduplication WHERE caller_service='roamly-trade' "
                                   "AND command_type='INTERNAL_REQUEST_NONCE'")
                    extra = [row[0] for row in cursor.fetchall() if row[0] not in before_nonces['product']]
                    if extra:
                        cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-trade' "
                                       "AND command_type='INTERNAL_REQUEST_NONCE' AND idempotency_key IN ("
                                       + ','.join(['%s'] * len(extra)) + ')', extra)
                    cursor.execute('DELETE FROM voucher_product WHERE id=%s', (product_id,))
                with merchant.cursor() as cursor:
                    cursor.execute('DELETE FROM shop WHERE id=%s', (shop_id,))
                if user_id:
                    with identity.cursor() as cursor:
                        cursor.execute('DELETE FROM user WHERE id=%s', (user_id,))
            finally:
                for connection in (identity, merchant, product, trade, finance, root):
                    connection.close()

    return {'checks': checks, 'fixtureRows': 0}
