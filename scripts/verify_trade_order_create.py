"""Verify formal voucher-order creation, Seata rollback and concurrency on the test VM."""
from concurrent.futures import ThreadPoolExecutor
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


def request(method, path, body=None, token=None, key=None, expected=200, timeout=30):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = token if token.startswith('Bearer ') else 'Bearer ' + token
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
        if response.status != expected:
            try:
                code = json.loads(raw).get('code')
            except (json.JSONDecodeError, AttributeError):
                code = None
            raise AssertionError(
                f'{method} {path}: expected {expected}, got {response.status}, code={code}')
        return json.loads(raw) if raw else None


def status_request(path, body, token, key):
    headers = {'Content-Type': 'application/json', 'Authorization': 'Bearer ' + token,
               'Idempotency-Key': key}
    value = urllib.request.Request(f'http://{HOST}:18080/api{path}',
        data=json.dumps(body).encode(), headers=headers, method='POST')
    try:
        response = urllib.request.urlopen(value, timeout=35)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        return response.status, json.loads(raw) if raw else None


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=240)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1800:] or 'Remote verification command failed')
    return value


def wait_healthy(ssh, container):
    for _ in range(60):
        status = capture(ssh, "docker inspect " + container
            + " --format '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}'")
        if status == 'healthy':
            return
        time.sleep(2)
    raise RuntimeError(container + ' did not become healthy')


def restart(ssh, container):
    capture(ssh, 'docker start ' + container)
    wait_healthy(ssh, container)


def openapi(port):
    with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
        return json.loads(response.read())


def verify_refs(document):
    schemas = document.get('components', {}).get('schemas', {})
    missing = []
    operation_ids = []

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
    for item in document.get('paths', {}).values():
        for operation in item.values():
            if isinstance(operation, dict) and operation.get('operationId'):
                operation_ids.append(operation['operationId'])
    if missing or len(operation_ids) != len(set(operation_ids)):
        raise AssertionError('OpenAPI refs or operation IDs are invalid')


def reserve_key(user_id, key):
    digest = hashlib.sha256(f'{user_id}|{key}'.encode()).hexdigest()
    return 'order-reserve:' + digest


def wait_for(predicate, message, attempts=60):
    for _ in range(attempts):
        if predicate():
            return
        time.sleep(1)
    raise AssertionError(message)


def verify(ssh):
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    base = 8_920_000_000 + int(suffix)
    shop_id, product_id = base, base + 10
    historical_order, historical_voucher = base + 20, base + 30
    phones = ['136' + suffix, '137' + suffix, '138' + suffix]
    tokens = []
    user_ids = []
    created_order_ids = []
    trigger = 'verify_order_failure_' + suffix
    trigger_created = False
    checks = []
    trade_openapi = None
    path = f'/v1/voucher-products/{product_id}/orders'
    success_key = 'order-create-' + suffix
    conflict_key = success_key
    limit_key = 'order-limit-' + suffix
    concurrent_keys = ['order-race-a-' + suffix, 'order-race-b-' + suffix]
    rollback_key = 'order-rollback-' + suffix
    outage_key = 'order-seata-down-' + suffix
    command_keys = set()
    containers = {'seata': 'roamly-cloud-seata-server-1'}

    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-trade-1'), 8080) as trade_port:
        connect_args = dict(host='127.0.0.1', port=mysql_port, autocommit=True)
        identity = pymysql.connect(**connect_args, user='roamly_identity',
            password=core['IDENTITY_DB_PASSWORD'], database='roamly_identity')
        merchant = pymysql.connect(**connect_args, user='roamly_merchant',
            password=core['MERCHANT_DB_PASSWORD'], database='roamly_merchant')
        product = pymysql.connect(**connect_args, user='roamly_product',
            password=core['PRODUCT_DB_PASSWORD'], database='roamly_product')
        trade = pymysql.connect(**connect_args, user='roamly_trade',
            password=core['TRADE_DB_PASSWORD'], database='roamly_trade')
        root = pymysql.connect(**connect_args, user='root', password=core['MYSQL_ROOT_PASSWORD'])
        with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/seata/.env') as stream:
            seata_env = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                             if '=' in line)
        seata = pymysql.connect(**connect_args, user='roamly_seata',
            password=seata_env['SEATA_DB_PASSWORD'], database='roamly_seata')
        nonce_before = set()
        try:
            with product.cursor() as cursor:
                cursor.execute("SELECT idempotency_key FROM command_deduplication "
                    "WHERE caller_service='roamly-trade' AND command_type='INTERNAL_REQUEST_NONCE'")
                nonce_before = {row[0] for row in cursor.fetchall()}
            with identity.cursor() as cursor:
                for phone in phones:
                    cursor.execute("INSERT INTO user(phone,password_hash,nick_name,icon) VALUES(%s,%s,%s,'')",
                                   (phone, PASSWORD_HASH, '正式下单验收'))
                    user_ids.append(cursor.lastrowid)
            for phone in phones:
                login = request('POST', '/v1/auth/password-sessions',
                                {'phone': phone, 'password': 'Roamly123'})
                tokens.append(login['data']['accessToken'])
            with merchant.cursor() as cursor:
                cursor.execute('''INSERT INTO shop(id,name,type_id,address,x,y,sold,comments,score,status,
                    source_application_id,business_hours_json,activated_at)
                    VALUES(%s,'正式下单门店',1,'测试路2号',120.1,30.2,0,0,50,'ACTIVE',%s,'{}',NOW())''',
                               (shop_id, shop_id))
            with product.cursor() as cursor:
                cursor.execute('''INSERT INTO voucher_product(
                    id,shop_id,product_type,title,detail_media_ids_json,price_amount,market_amount,
                    merchant_subsidy_amount,platform_discount_amount,total_use_count,total_stock,
                    available_stock,sold_count,purchase_limit,sale_begin_time,sale_end_time,
                    validity_type,valid_days,usage_rules_json,excluded_dates_json,review_status,
                    sale_status,version)
                    VALUES(%s,%s,'CASH','正式下单商品','[]',500,700,20,30,1,20,8,5,3,
                    DATE_SUB(NOW(),INTERVAL 1 DAY),DATE_ADD(NOW(),INTERVAL 1 DAY),
                    'DAYS_AFTER_PURCHASE',30,'[]','[]','APPROVED','ON_SALE',4)''',
                               (product_id, shop_id))
            with trade.cursor() as cursor:
                cursor.execute('''INSERT INTO voucher_order(id,user_id,product_id,shop_id,product_title,
                    unit_price,quantity,total_amount,pay_amount,status,idempotency_key,request_fingerprint)
                    VALUES(%s,%s,%s,%s,'历史退款商品',500,1,500,450,'PAID',%s,%s)''',
                    (historical_order, user_ids[0], product_id, shop_id,
                     'formal-refunded-' + suffix, 'a' * 64))
                cursor.execute('''INSERT INTO user_voucher(id,user_id,order_id,sequence_no,product_id,shop_id,
                    voucher_code,total_use_count,remaining_use_count,status)
                    VALUES(%s,%s,%s,1,%s,%s,%s,1,1,'REFUNDED')''',
                    (historical_voucher, user_ids[0], historical_order, product_id, shop_id,
                     'formal-' + suffix))

            result = request('POST', path, {'quantity': 2}, tokens[0], success_key, 201)['data']
            order_id = int(result['id'])
            created_order_ids.append(order_id)
            command_keys.add(reserve_key(user_ids[0], success_key))
            if result['orderNo'] != result['id'] or result['userId'] != str(user_ids[0]) \
                    or result['shopId'] != str(shop_id) or result['productId'] != str(product_id) \
                    or result['quantity'] != 2 or result['unitAmount'] != 500 \
                    or result['totalAmount'] != 1000 or result['merchantSubsidyAmount'] != 40 \
                    or result['platformDiscountAmount'] != 60 or result['payAmount'] != 900 \
                    or result['status'] != 'PENDING_PAYMENT' or result['productType'] != 'CASH' \
                    or result['productTypeLabel'] != '代金券' \
                    or datetime.fromisoformat(result['expireTime']) - datetime.fromisoformat(result['createdTime']) \
                    != timedelta(minutes=15):
                raise AssertionError('Created order response differs from monolith snapshot')
            with trade.cursor() as cursor:
                cursor.execute('''SELECT quantity,unit_price,total_amount,merchant_subsidy_amount,
                    platform_discount_amount,pay_amount,status,after_sale_status,global_outcome,
                    global_xid,outcome_evidence,JSON_EXTRACT(payload,'$.idempotencyKey')
                    FROM voucher_order o JOIN event_outbox e ON e.aggregate_id=CAST(o.id AS CHAR)
                    WHERE o.id=%s AND e.event_type='OrderCreated' ''', (order_id,))
                row = cursor.fetchone()
            if row[:8] != (2, 500, 1000, 40, 60, 900, 'PENDING_PAYMENT', 'NONE') \
                    or row[8] != 'COMMITTED' or not row[9] \
                    or row[10] != 'seata-global-transaction-returned-success' or row[11] is not None:
                raise AssertionError('Order, immutable amounts or committed Outbox differs')
            success_xid = row[9]
            with product.cursor() as cursor:
                cursor.execute('SELECT available_stock,version FROM voucher_product WHERE id=%s', (product_id,))
                if cursor.fetchone() != (6, 5):
                    raise AssertionError('Versioned stock reservation was not committed')
                cursor.execute("SELECT COUNT(*) FROM command_deduplication WHERE caller_service='roamly-trade' "
                    "AND command_type='PRODUCT_STOCK_RESERVE' AND idempotency_key=%s",
                    (reserve_key(user_ids[0], success_key),))
                if cursor.fetchone()[0] != 1:
                    raise AssertionError('Product command deduplication receipt is missing')
            checks.append('Seata committed product stock, trade order snapshot and held Outbox evidence')

            replay = request('POST', path, {'quantity': 2}, tokens[0], success_key, 201)['data']
            if replay['id'] != str(order_id) or replay['productType'] != 'CASH':
                raise AssertionError('Same request did not replay original order')
            with product.cursor() as cursor:
                cursor.execute('SELECT available_stock,version FROM voucher_product WHERE id=%s', (product_id,))
                if cursor.fetchone() != (6, 5):
                    raise AssertionError('Replay reserved stock twice')
            conflict = request('POST', path, {'quantity': 1}, tokens[0], conflict_key, 409)
            if conflict.get('code') != 'ORDER_IDEMPOTENCY_CONFLICT':
                raise AssertionError('Changed idempotency request error differs')
            limited = request('POST', path, {'quantity': 1}, tokens[0], limit_key, 409)
            if limited.get('code') != 'VOUCHER_PURCHASE_LIMIT_REACHED':
                raise AssertionError('Formal order did not count refunded historical order')
            checks.append('same-key replay, fingerprint conflict and formal non-canceled limit semantics')

            with product.cursor() as cursor:
                cursor.execute("UPDATE voucher_product SET available_stock=1,sale_status='ON_SALE',"
                    "purchase_limit=99,version=version+1 WHERE id=%s", (product_id,))
            with ThreadPoolExecutor(max_workers=2) as pool:
                futures = [pool.submit(status_request, path, {'quantity': 1}, tokens[index + 1],
                                       concurrent_keys[index]) for index in range(2)]
                race = [future.result() for future in futures]
            if sorted(value[0] for value in race) != [201, 409] \
                    or next(value[1] for value in race if value[0] == 409).get('code') \
                    != 'VOUCHER_OUT_OF_STOCK':
                raise AssertionError('Last-stock concurrency did not produce one winner')
            winner = next(value[1]['data'] for value in race if value[0] == 201)
            created_order_ids.append(int(winner['id']))
            for index, value in enumerate(race):
                if value[0] == 201:
                    command_keys.add(reserve_key(user_ids[index + 1], concurrent_keys[index]))
            with product.cursor() as cursor:
                cursor.execute('SELECT available_stock,sale_status FROM voucher_product WHERE id=%s',
                               (product_id,))
                if cursor.fetchone() != (0, 'SOLD_OUT'):
                    raise AssertionError('Last-stock winner did not sell out product exactly once')
            checks.append('different-user last-stock concurrency has one legal winner')

            with product.cursor() as cursor:
                cursor.execute("UPDATE voucher_product SET available_stock=2,sale_status='ON_SALE',"
                    "purchase_limit=99,version=version+1 WHERE id=%s", (product_id,))
                cursor.execute('SELECT available_stock,version FROM voucher_product WHERE id=%s', (product_id,))
                rollback_before = cursor.fetchone()
            with root.cursor() as cursor:
                cursor.execute('USE roamly_trade')
                cursor.execute(f'''CREATE TRIGGER `{trigger}` BEFORE INSERT ON voucher_order FOR EACH ROW
                    BEGIN IF NEW.idempotency_key='{rollback_key}' THEN
                    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='verification rollback'; END IF; END''')
                trigger_created = True
            failed = request('POST', path, {'quantity': 1}, tokens[0], rollback_key, 500, timeout=40)
            if failed.get('code') not in ('INTERNAL_ERROR', 'ORDER_CREATE_FAILED'):
                raise AssertionError('Injected trade SQL failure did not return controlled server error')
            command_keys.add(reserve_key(user_ids[0], rollback_key))

            def rollback_restored():
                with product.cursor() as cursor:
                    cursor.execute('SELECT available_stock,version FROM voucher_product WHERE id=%s',
                                   (product_id,))
                    state = cursor.fetchone()
                    cursor.execute("SELECT COUNT(*) FROM command_deduplication "
                        "WHERE caller_service='roamly-trade' AND command_type='PRODUCT_STOCK_RESERVE' "
                        "AND idempotency_key=%s", (reserve_key(user_ids[0], rollback_key),))
                    receipt = cursor.fetchone()[0]
                return state == rollback_before and receipt == 0
            wait_for(rollback_restored, 'Seata did not roll back product branch after trade SQL failure')
            with trade.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM voucher_order WHERE user_id=%s AND idempotency_key=%s',
                               (user_ids[0], rollback_key))
                if cursor.fetchone()[0] != 0:
                    raise AssertionError('Failed global transaction retained order')
            checks.append('injected trade SQL failure rolls back product stock and command receipt')

            capture(ssh, 'docker stop ' + containers['seata'])
            try:
                with product.cursor() as cursor:
                    cursor.execute('SELECT available_stock,version FROM voucher_product WHERE id=%s',
                                   (product_id,))
                    outage_before = cursor.fetchone()
                outage_status, _ = status_request(path, {'quantity': 1}, tokens[0], outage_key)
                if outage_status not in (500, 503):
                    raise AssertionError('Seata outage did not fail the order command')
                with product.cursor() as cursor:
                    cursor.execute('SELECT available_stock,version FROM voucher_product WHERE id=%s',
                                   (product_id,))
                    if cursor.fetchone() != outage_before:
                        raise AssertionError('Seata outage changed product stock')
                with trade.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM voucher_order WHERE user_id=%s AND idempotency_key=%s',
                                   (user_ids[0], outage_key))
                    if cursor.fetchone()[0] != 0:
                        raise AssertionError('Seata outage created an order')
            finally:
                restart(ssh, containers['seata'])
            checks.append('Seata outage fails closed without product or trade business writes')

            with product.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM undo_log')
                product_undo = cursor.fetchone()[0]
            with trade.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM undo_log')
                trade_undo = cursor.fetchone()[0]
            def coordinator_clear():
                with seata.cursor() as cursor:
                    cursor.execute("SELECT COUNT(*) FROM global_table WHERE xid=%s", (success_xid,))
                    own = cursor.fetchone()[0]
                    cursor.execute('SELECT (SELECT COUNT(*) FROM global_table)+(SELECT COUNT(*) FROM branch_table)'
                                   '+(SELECT COUNT(*) FROM lock_table)')
                    active = cursor.fetchone()[0]
                return own == 0 and active == 0
            wait_for(coordinator_clear, 'Seata coordinator did not clear completed business branches')
            if product_undo or trade_undo:
                raise AssertionError('Business undo_log rows were not cleared')
            checks.append('business undo logs and coordinator active rows are cleared')

            trade_openapi = openapi(trade_port)
            verify_refs(trade_openapi)
            operation = trade_openapi['paths']['/v1/voucher-products/{productId}/orders']['post']
            parameters = {item.get('name'): item for item in operation.get('parameters', [])}
            if operation.get('operationId') != 'createVoucherProductOrder' \
                    or operation.get('security') != [{'BearerAuth': []}] \
                    or 'Idempotency-Key' not in parameters \
                    or not {'201', '400', '401', '404', '409', '503'} <= set(operation['responses']):
                raise AssertionError('Deployed order OpenAPI contract differs')
            with urllib.request.urlopen(f'http://127.0.0.1:{trade_port}/doc.html', timeout=15) as response:
                if response.status != 200:
                    raise AssertionError('Trade Knife4j is unavailable')
            if request('POST', path, {'quantity': 1}, tokens[0], None, 400).get('code') \
                    != 'MISSING_REQUEST_HEADER':
                raise AssertionError('Missing Idempotency-Key error differs')
            checks.append('actual OpenAPI, Knife4j and mandatory idempotency header')

            with product.cursor() as cursor:
                cursor.execute('SELECT version FROM flyway_schema_history ORDER BY installed_rank')
                if [row[0] for row in cursor.fetchall()] != ['1', '2']:
                    raise AssertionError('Product Flyway history changed')
            with trade.cursor() as cursor:
                cursor.execute('SELECT version FROM flyway_schema_history ORDER BY installed_rank')
                if [row[0] for row in cursor.fetchall()] != ['1', '2']:
                    raise AssertionError('Trade Flyway history changed')
            checks.append('product and trade remain at Flyway V2')
        finally:
            try:
                state = capture(ssh, "docker inspect roamly-cloud-seata-server-1 --format '{{.State.Running}}'")
                if state != 'true':
                    restart(ssh, 'roamly-cloud-seata-server-1')
            except Exception:
                pass
            if trigger_created:
                try:
                    with root.cursor() as cursor:
                        cursor.execute('USE roamly_trade')
                        cursor.execute(f'DROP TRIGGER IF EXISTS `{trigger}`')
                except Exception:
                    pass
            for token in tokens:
                try:
                    request('DELETE', '/v1/auth/session', token=token, expected=204)
                except Exception:
                    pass
            with trade.cursor() as cursor:
                if user_ids:
                    placeholders = ','.join(['%s'] * len(user_ids))
                    cursor.execute('SELECT id FROM voucher_order WHERE product_id=%s AND user_id IN ('
                                   + placeholders + ')', (product_id, *user_ids))
                    cleanup_orders = [row[0] for row in cursor.fetchall()]
                    if cleanup_orders:
                        event_placeholders = ','.join(['%s'] * len(cleanup_orders))
                        cursor.execute("DELETE FROM event_outbox WHERE aggregate_type='VoucherOrder' "
                            'AND aggregate_id IN (' + event_placeholders + ')',
                            tuple(str(value) for value in cleanup_orders))
                    cursor.execute('DELETE FROM user_voucher WHERE product_id=%s AND user_id IN ('
                                   + placeholders + ')', (product_id, *user_ids))
                    cursor.execute('DELETE FROM voucher_order WHERE product_id=%s AND user_id IN ('
                                   + placeholders + ')', (product_id, *user_ids))
            with product.cursor() as cursor:
                if command_keys:
                    placeholders = ','.join(['%s'] * len(command_keys))
                    cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-trade' "
                        "AND command_type='PRODUCT_STOCK_RESERVE' AND idempotency_key IN ("
                        + placeholders + ')', tuple(command_keys))
                cursor.execute("SELECT idempotency_key FROM command_deduplication "
                    "WHERE caller_service='roamly-trade' AND command_type='INTERNAL_REQUEST_NONCE'")
                nonce_after = {row[0] for row in cursor.fetchall()}
                extra = nonce_after - nonce_before
                if extra:
                    placeholders = ','.join(['%s'] * len(extra))
                    cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-trade' "
                        "AND command_type='INTERNAL_REQUEST_NONCE' AND idempotency_key IN ("
                        + placeholders + ')', tuple(extra))
                cursor.execute('DELETE FROM voucher_product WHERE id=%s', (product_id,))
            with merchant.cursor() as cursor:
                cursor.execute('DELETE FROM shop WHERE id=%s', (shop_id,))
            if user_ids:
                with identity.cursor() as cursor:
                    placeholders = ','.join(['%s'] * len(user_ids))
                    cursor.execute('DELETE FROM user_profile WHERE user_id IN (' + placeholders + ')',
                                   tuple(user_ids))
                    cursor.execute('DELETE FROM user WHERE id IN (' + placeholders + ')', tuple(user_ids))
            for database in (seata, root, trade, product, merchant, identity):
                database.close()
    checks.append('all four-database fixtures, trigger, receipts and nonce deltas cleaned')
    return {'checks': checks, 'tradeOpenapi': trade_openapi, 'fixtureRows': 8,
            'createdOrders': len(created_order_ids)}
