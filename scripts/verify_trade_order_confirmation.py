"""Verify public order confirmation through Gateway and all authoritative services."""
from datetime import datetime, timedelta
import json
import secrets
import time
import urllib.error
import urllib.request

import pymysql

from remote import HOST, REMOTE_ROOT
from vm_tunnel import container_ip, forward


PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'


def request(method, path, body=None, token=None, expected=200, timeout=20):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = token if token.startswith('Bearer ') else 'Bearer ' + token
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
            raise AssertionError(f'{method} {path}: expected {expected}, got {response.status}')
        return json.loads(raw) if raw else None


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=180)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1600:] or 'Remote verification command failed')
    return value


def wait_healthy(ssh, container):
    for _ in range(45):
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


def verify(ssh):
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    phone = '139' + suffix
    fixture = 8_910_000_000 + int(suffix)
    shop_id = fixture
    product_id = fixture + 10
    active_order = fixture + 20
    excluded_order = fixture + 21
    voucher_id = fixture + 30
    token = None
    user_id = None
    checks = []
    trade_openapi = None
    merchant_openapi = None
    containers = {
        'identity': 'roamly-cloud-identity-1',
        'product': 'roamly-cloud-product-1',
        'merchant': 'roamly-cloud-merchant-1'
    }
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-trade-1'), 8080) as trade_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-merchant-1'), 8080) as merchant_port:
        identity = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_identity',
            password=core['IDENTITY_DB_PASSWORD'], database='roamly_identity', autocommit=True)
        merchant = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_merchant',
            password=core['MERCHANT_DB_PASSWORD'], database='roamly_merchant', autocommit=True)
        product = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_product',
            password=core['PRODUCT_DB_PASSWORD'], database='roamly_product', autocommit=True)
        trade = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_trade',
            password=core['TRADE_DB_PASSWORD'], database='roamly_trade', autocommit=True)
        try:
            with identity.cursor() as cursor:
                cursor.execute('INSERT INTO user(phone,password_hash,nick_name,icon) VALUES(%s,%s,%s,\'\')',
                               (phone, PASSWORD_HASH, '订单确认验收'))
                user_id = cursor.lastrowid
            with merchant.cursor() as cursor:
                cursor.execute('''INSERT INTO shop(id,name,type_id,address,x,y,sold,comments,score,status,
                    source_application_id,business_hours_json,activated_at)
                    VALUES(%s,'订单确认门店',1,'测试路1号',120.1,30.2,0,0,50,'ACTIVE',%s,'{}',NOW())''',
                               (shop_id, shop_id))
            with product.cursor() as cursor:
                cursor.execute('''INSERT INTO voucher_product(
                    id,shop_id,product_type,title,detail_media_ids_json,price_amount,market_amount,
                    merchant_subsidy_amount,platform_discount_amount,total_use_count,total_stock,
                    available_stock,sold_count,purchase_limit,sale_begin_time,sale_end_time,
                    validity_type,valid_days,usage_rules_json,excluded_dates_json,review_status,
                    sale_status,version)
                    VALUES(%s,%s,'MULTI_USE','订单确认商品','[]',500,700,20,30,8,20,8,5,3,
                    DATE_SUB(NOW(),INTERVAL 1 DAY),DATE_ADD(NOW(),INTERVAL 1 DAY),
                    'DAYS_AFTER_PURCHASE',30,'[]','[]','APPROVED','ON_SALE',4)''',
                               (product_id, shop_id))
            with trade.cursor() as cursor:
                cursor.execute('''INSERT INTO voucher_order(id,user_id,product_id,shop_id,product_title,
                    unit_price,quantity,total_amount,pay_amount,status,payment_expire_time,
                    idempotency_key,request_fingerprint)
                    VALUES(%s,%s,%s,%s,'订单确认商品',500,1,500,450,'PENDING_PAYMENT',
                    DATE_ADD(NOW(),INTERVAL 10 MINUTE),%s,%s)''',
                    (active_order, user_id, product_id, shop_id, 'confirm-active-' + suffix, 'a' * 64))
                cursor.execute('''INSERT INTO voucher_order(id,user_id,product_id,shop_id,product_title,
                    unit_price,quantity,total_amount,pay_amount,status,idempotency_key,request_fingerprint)
                    VALUES(%s,%s,%s,%s,'已退款商品',500,50,25000,22500,'PAID',%s,%s)''',
                    (excluded_order, user_id, product_id, shop_id, 'confirm-refunded-' + suffix, 'b' * 64))
                cursor.execute('''INSERT INTO user_voucher(id,user_id,order_id,sequence_no,product_id,shop_id,
                    voucher_code,total_use_count,remaining_use_count,status)
                    VALUES(%s,%s,%s,1,%s,%s,%s,1,1,'REFUNDED')''',
                    (voucher_id, user_id, excluded_order, product_id, shop_id, 'confirm-' + suffix))

            login = request('POST', '/v1/auth/password-sessions',
                            {'phone': phone, 'password': 'Roamly123'})
            token = login['data']['accessToken']
            path = f'/v1/voucher-products/{product_id}/order-confirmations'
            result = request('POST', path, {'quantity': 2}, token=token)['data']
            if result['productId'] != str(product_id) or result['shopId'] != str(shop_id) \
                    or result['unitAmount'] != 500 or result['quantity'] != 2 \
                    or result['minQuantity'] != 1 or result['maxQuantity'] != 3 \
                    or result['totalAmount'] != 1000 or result['merchantSubsidyAmount'] != 40 \
                    or result['platformDiscountAmount'] != 60 or result['payAmount'] != 900 \
                    or result['availableStock'] != 8:
                raise AssertionError('Order confirmation result differs from monolith calculation')
            server_time = datetime.fromisoformat(result['serverTime'])
            expiry = datetime.fromisoformat(result['paymentExpireTime'])
            if expiry - server_time != timedelta(minutes=15):
                raise AssertionError('Payment window differs from 15 minutes')
            checks.append('real consumer session, three authorities, amounts and 15-minute window')

            history = request('POST', path, {'quantity': 3}, token=token, expected=409)
            if history.get('code') != 'VOUCHER_PURCHASE_LIMIT_REACHED' \
                    or history.get('message') != '超过每人限购数量':
                raise AssertionError('Historical purchase limit differs')
            checks.append('trade history includes active order and excludes refunded voucher order')

            if request('POST', path, {'quantity': 0}, token=token, expected=400).get('code') \
                    != 'VALIDATION_FAILED':
                raise AssertionError('Quantity validation differs')
            if request('POST', path, {'quantity': 1}, expected=401).get('code') != 'UNAUTHORIZED':
                raise AssertionError('Missing consumer session was accepted')
            if request('POST', path, {'quantity': 1}, token='Bearer invalid', expected=401).get('code') \
                    != 'UNAUTHORIZED':
                raise AssertionError('Invalid consumer session was accepted')
            checks.append('400 and consumer 401 contracts')

            with product.cursor() as cursor:
                cursor.execute("UPDATE voucher_product SET sale_status='OFF_SALE' WHERE id=%s", (product_id,))
            if request('POST', path, {'quantity': 1}, token=token, expected=404).get('code') \
                    != 'VOUCHER_PRODUCT_NOT_FOUND':
                raise AssertionError('Off-sale product error differs')
            with product.cursor() as cursor:
                cursor.execute("UPDATE voucher_product SET sale_status='ON_SALE' WHERE id=%s", (product_id,))
            with merchant.cursor() as cursor:
                cursor.execute("UPDATE shop SET status='CLOSED' WHERE id=%s", (shop_id,))
            if request('POST', path, {'quantity': 1}, token=token, expected=404).get('code') \
                    != 'VOUCHER_PRODUCT_NOT_FOUND':
                raise AssertionError('Inactive shop error differs')
            with merchant.cursor() as cursor:
                cursor.execute("UPDATE shop SET status='ACTIVE' WHERE id=%s", (shop_id,))
            checks.append('product and merchant availability map to monolith 404')

            with trade.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM voucher_order WHERE user_id=%s', (user_id,))
                orders_before = cursor.fetchone()[0]
                cursor.execute('SELECT COUNT(*) FROM user_voucher WHERE user_id=%s', (user_id,))
                vouchers_before = cursor.fetchone()[0]
            request('POST', path, {'quantity': 2}, token=token)
            with trade.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM voucher_order WHERE user_id=%s', (user_id,))
                orders_after = cursor.fetchone()[0]
                cursor.execute('SELECT COUNT(*) FROM user_voucher WHERE user_id=%s', (user_id,))
                vouchers_after = cursor.fetchone()[0]
            if (orders_before, vouchers_before) != (orders_after, vouchers_after):
                raise AssertionError('Order confirmation wrote trade business facts')
            checks.append('confirmation is read-only and does not reserve stock')

            trade_openapi = openapi(trade_port)
            merchant_openapi = openapi(merchant_port)
            verify_refs(trade_openapi)
            verify_refs(merchant_openapi)
            operation = trade_openapi['paths']['/v1/voucher-products/{productId}/order-confirmations']['post']
            if operation.get('operationId') != 'confirmVoucherProductOrder' \
                    or operation.get('security') != [{'BearerAuth': []}] \
                    or not {'400', '401', '404', '409', '500', '503'} <= set(operation['responses']):
                raise AssertionError('Trade deployed OpenAPI contract differs')
            if '/internal/v1/shops/{shopId}/trade-availability' not in merchant_openapi['paths']:
                raise AssertionError('Merchant trade availability is missing from OpenAPI')
            with urllib.request.urlopen(f'http://127.0.0.1:{trade_port}/doc.html', timeout=15) as response:
                if response.status != 200:
                    raise AssertionError('Trade Knife4j is unavailable')
            blocked = request('GET', f'/internal/v1/shops/{shop_id}/trade-availability', expected=404)
            if blocked is not None:
                raise AssertionError('Gateway returned a body for blocked internal path')
            checks.append('actual OpenAPI, Knife4j and Gateway internal isolation')

            for name, expected_code in [('product', 'PRODUCT_AUTHORITY_UNAVAILABLE'),
                    ('merchant', 'MERCHANT_AUTHORITY_UNAVAILABLE'),
                    ('identity', 'CONSUMER_AUTH_SERVICE_UNAVAILABLE')]:
                container = containers[name]
                capture(ssh, 'docker stop ' + container)
                try:
                    failure = request('POST', path, {'quantity': 1}, token=token, expected=503, timeout=25)
                    if failure.get('code') != expected_code:
                        raise AssertionError(name + ' outage error differs')
                finally:
                    restart(ssh, container)
                for attempt in range(10):
                    try:
                        request('POST', path, {'quantity': 1}, token=token)
                        break
                    except Exception:
                        if attempt == 9:
                            raise
                        time.sleep(2)
            checks.append('identity, product and merchant outages fail closed and recover')

            with trade.cursor() as cursor:
                cursor.execute('SELECT version FROM flyway_schema_history ORDER BY installed_rank')
                if [row[0] for row in cursor.fetchall()] != ['1', '2']:
                    raise AssertionError('Trade Flyway history changed')
            checks.append('trade remains at Flyway V2')
        finally:
            for container in containers.values():
                try:
                    state = capture(ssh, "docker inspect " + container + " --format '{{.State.Running}}'")
                    if state != 'true':
                        restart(ssh, container)
                except Exception:
                    pass
            if token:
                try:
                    request('DELETE', '/v1/auth/session', token=token, expected=204)
                except Exception:
                    pass
            with trade.cursor() as cursor:
                cursor.execute('DELETE FROM user_voucher WHERE id=%s', (voucher_id,))
                cursor.execute('DELETE FROM voucher_order WHERE id IN (%s,%s)',
                               (active_order, excluded_order))
            with product.cursor() as cursor:
                cursor.execute('DELETE FROM voucher_product WHERE id=%s', (product_id,))
            with merchant.cursor() as cursor:
                cursor.execute('DELETE FROM shop WHERE id=%s', (shop_id,))
            if user_id:
                with identity.cursor() as cursor:
                    cursor.execute('DELETE FROM user_profile WHERE user_id=%s', (user_id,))
                    cursor.execute('DELETE FROM user WHERE id=%s', (user_id,))
            for database in (trade, product, merchant, identity):
                database.close()
    checks.append('all cross-database fixtures cleaned')
    return {'checks': checks, 'tradeOpenapi': trade_openapi,
            'merchantOpenapi': merchant_openapi, 'fixtureRows': 7}
