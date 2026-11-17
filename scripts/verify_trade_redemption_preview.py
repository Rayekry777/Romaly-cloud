"""Verify the public merchant code-redemption preview against real VM services."""
from datetime import datetime, timedelta
import hashlib
import json
import secrets
import socket
import time
import urllib.error
import urllib.request

import pymysql

from remote import HOST, REMOTE_ROOT
from vm_tunnel import container_ip, forward


PASSWORD = 'Roamly123'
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
        raise RuntimeError(err.read().decode().strip()[-1600:] or 'Remote verification failed')
    return value


def wait_healthy(ssh, container):
    for _ in range(60):
        status = capture(ssh, "docker inspect " + container
                         + " --format '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}'")
        if status == 'healthy':
            time.sleep(3)
            return
        time.sleep(2)
    raise RuntimeError(container + ' did not become healthy')


def restart(ssh, container):
    capture(ssh, 'docker start ' + container)
    wait_healthy(ssh, container)


def openapi(port):
    with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
        return json.loads(response.read())


class RedisProtocol:
    def __init__(self, port, password, database):
        self.connection = socket.create_connection(('127.0.0.1', port), timeout=10)
        self.stream = self.connection.makefile('rb')
        self.command('AUTH', password)
        self.command('SELECT', str(database))

    def command(self, *parts):
        payload = ('*' + str(len(parts)) + '\r\n').encode()
        for part in parts:
            encoded = str(part).encode()
            payload += b'$' + str(len(encoded)).encode() + b'\r\n' + encoded + b'\r\n'
        self.connection.sendall(payload)
        prefix = self.stream.read(1)
        line = self.stream.readline().rstrip(b'\r\n')
        if prefix == b'+':
            return line.decode()
        if prefix == b':':
            return int(line)
        if prefix == b'$':
            length = int(line)
            if length < 0:
                return None
            value = self.stream.read(length)
            self.stream.read(2)
            return value.decode()
        raise RuntimeError('Redis command failed without exposing server details')

    def close(self):
        self.stream.close()
        self.connection.close()


def verify(ssh):
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    phone = '133' + suffix
    base = 8_980_000_000 + int(suffix)
    shop_id, other_shop = base, base + 1
    account_id, product_id, order_id, voucher_id = base + 10, base + 20, base + 30, base + 40
    code = '7' + suffix + '901'
    code_hash = hashlib.sha256(code.encode()).hexdigest()
    token = None
    preview_key = None
    checks = []
    trade_openapi = product_openapi = None
    containers = {'merchant': 'roamly-cloud-merchant-1', 'product': 'roamly-cloud-product-1'}
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-redis-1'), 6379) as redis_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-trade-1'), 8080) as trade_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-product-1'), 8080) as product_port:
        merchant = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_merchant',
            password=core['MERCHANT_DB_PASSWORD'], database='roamly_merchant', autocommit=True)
        product = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_product',
            password=core['PRODUCT_DB_PASSWORD'], database='roamly_product', autocommit=True)
        trade = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_trade',
            password=core['TRADE_DB_PASSWORD'], database='roamly_trade', autocommit=True)
        finance = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_finance',
            password=core['FINANCE_DB_PASSWORD'], database='roamly_finance', autocommit=True)
        redis = RedisProtocol(redis_port, core['REDIS_PASSWORD'], 3)
        try:
            with merchant.cursor() as cursor:
                for value, name in ((shop_id, '核销预览门店'), (other_shop, '其他门店')):
                    cursor.execute('''INSERT INTO shop(id,name,type_id,address,x,y,sold,comments,score,status,
                        source_application_id,business_hours_json,activated_at)
                        VALUES(%s,%s,1,'测试路1号',120.1,30.2,0,0,50,'ACTIVE',%s,'{}',NOW())''',
                                   (value, name, value))
                cursor.execute('''INSERT INTO merchant_account(id,phone,password_hash,nickname,role,status,shop_id,version)
                    VALUES(%s,%s,%s,'核销预览验收','VERIFIER','ACTIVE',%s,0)''',
                               (account_id, phone, PASSWORD_HASH, shop_id))
            with product.cursor() as cursor:
                cursor.execute('''INSERT INTO voucher_product(id,shop_id,product_type,title,
                    detail_media_ids_json,price_amount,market_amount,face_value_amount,minimum_spend_amount,
                    merchant_subsidy_amount,platform_discount_amount,total_use_count,total_stock,
                    available_stock,sold_count,purchase_limit,validity_type,valid_days,usage_rules_json,
                    excluded_dates_json,reservation_required,reservation_notice,stackable,refund_anytime,
                    refund_expired,review_status,sale_status,version)
                    VALUES(%s,%s,'CASH','核销预览商品','[]',800,1200,1000,2500,0,0,1,20,0,20,3,
                    'DAYS_AFTER_PURCHASE',30,'[]','[]',1,'提前一天',0,1,0,'APPROVED','OFF_SALE',4)''',
                               (product_id, shop_id))
            with trade.cursor() as cursor:
                cursor.execute('''INSERT INTO voucher_order(id,user_id,product_id,shop_id,product_title,
                    unit_price,quantity,total_amount,pay_amount,status,idempotency_key,request_fingerprint)
                    VALUES(%s,1,%s,%s,'核销预览商品',800,1,800,800,'PAID',%s,%s)''',
                               (order_id, product_id, shop_id, 'preview-' + suffix, 'c' * 64))
                cursor.execute('''INSERT INTO user_voucher(id,user_id,order_id,sequence_no,product_id,shop_id,
                    voucher_code,voucher_code_hmac,voucher_code_last4,total_use_count,remaining_use_count,
                    sale_amount,customer_paid_amount,status,valid_begin_time,expire_time)
                    VALUES(%s,1,%s,1,%s,%s,%s,%s,%s,1,1,800,800,'UNUSED',
                    DATE_SUB(NOW(),INTERVAL 1 DAY),DATE_ADD(NOW(),INTERVAL 1 DAY))''',
                               (voucher_id, order_id, product_id, shop_id, code, code_hash, code[-4:]))

            token = request('POST', '/v1/merchant/auth/password-sessions',
                            {'phone': phone, 'password': PASSWORD})['data']['accessToken']
            path = '/v1/merchant/redemptions/previews/by-code'
            with trade.cursor() as cursor:
                cursor.execute('SELECT status,remaining_use_count,update_time FROM user_voucher WHERE id=%s',
                               (voucher_id,))
                voucher_before = cursor.fetchone()
                cursor.execute('SELECT COUNT(*) FROM voucher_redemption WHERE voucher_id=%s', (voucher_id,))
                redemptions_before = cursor.fetchone()[0]
                cursor.execute('SELECT COUNT(*) FROM event_outbox WHERE aggregate_id=%s', (str(voucher_id),))
                outbox_before = cursor.fetchone()[0]
            with finance.cursor() as cursor:
                cursor.execute("SELECT COUNT(*) FROM fund_ledger_entry WHERE business_event_id=%s",
                               ('REDEMPTION-' + str(voucher_id),))
                ledger_before = cursor.fetchone()[0]

            result = request('POST', path, {'code': code}, token=token)['data']
            if result['voucherId'] != str(voucher_id) or result['codeLast4'] != code[-4:] \
                    or result['productTitle'] != '核销预览商品' or result['productType'] != 'CASH' \
                    or result['productTypeLabel'] != '代金券' \
                    or result['benefitText'] != '面值 10.00 元，最低消费 25.00 元' \
                    or result['validityText'] != '购买后 30 天内有效' \
                    or result['remainingUseCount'] != 1:
                raise AssertionError('Redemption preview differs from monolith')
            preview_key = 'roamly:redemption:preview:' + result['previewToken']
            context = redis.command('GET', preview_key)
            ttl = redis.command('PTTL', preview_key)
            if context != f'{voucher_id}|{shop_id}|{account_id}|MANUAL_CODE' or not 1 <= ttl <= 300000:
                raise AssertionError('Preview context or TTL differs')
            if datetime.fromisoformat(result['expiresAt']) - datetime.now() > timedelta(minutes=5, seconds=5):
                raise AssertionError('Preview expiry exceeds five minutes')
            checks.append('real merchant session, hashed code, product presentation and five-minute context')

            with trade.cursor() as cursor:
                cursor.execute('SELECT status,remaining_use_count,update_time FROM user_voucher WHERE id=%s',
                               (voucher_id,))
                if cursor.fetchone() != voucher_before:
                    raise AssertionError('Preview changed voucher fact')
                cursor.execute('SELECT COUNT(*) FROM voucher_redemption WHERE voucher_id=%s', (voucher_id,))
                redemptions_after = cursor.fetchone()[0]
                cursor.execute('SELECT COUNT(*) FROM event_outbox WHERE aggregate_id=%s', (str(voucher_id),))
                outbox_after = cursor.fetchone()[0]
            with finance.cursor() as cursor:
                cursor.execute("SELECT COUNT(*) FROM fund_ledger_entry WHERE business_event_id=%s",
                               ('REDEMPTION-' + str(voucher_id),))
                ledger_after = cursor.fetchone()[0]
            if (redemptions_before, outbox_before, ledger_before) != \
                    (redemptions_after, outbox_after, ledger_after):
                raise AssertionError('Preview wrote redemption, ledger or event facts')
            checks.append('preview leaves voucher, redemption, ledger and Outbox unchanged')

            if request('POST', path, {'code': '123'}, token=token, expected=400)['code'] != 'VALIDATION_FAILED' \
                    or request('POST', path, {'code': code}, expected=401)['code'] != 'UNAUTHORIZED':
                raise AssertionError('Preview validation or authentication differs')
            with trade.cursor() as cursor:
                cursor.execute('UPDATE user_voucher SET shop_id=%s WHERE id=%s', (other_shop, voucher_id))
            if request('POST', path, {'code': code}, token=token, expected=404)['code'] != 'VOUCHER_NOT_FOUND':
                raise AssertionError('Other-shop voucher was not hidden')
            with trade.cursor() as cursor:
                cursor.execute("UPDATE user_voucher SET shop_id=%s,status='USED' WHERE id=%s", (shop_id, voucher_id))
            if request('POST', path, {'code': code}, token=token, expected=409)['code'] != 'VOUCHER_NOT_REDEEMABLE':
                raise AssertionError('Used voucher was accepted')
                
            with trade.cursor() as cursor:
                cursor.execute("UPDATE user_voucher SET status='UNUSED',valid_begin_time=DATE_ADD(NOW(),INTERVAL 1 DAY) WHERE id=%s", (voucher_id,))
            if request('POST', path, {'code': code}, token=token, expected=409)['code'] != 'VOUCHER_NOT_IN_VALIDITY':
                raise AssertionError('Future voucher was accepted')
            checks.append('400, 401, shop hiding, state and validity errors match')

            with trade.cursor() as cursor:
                cursor.execute("UPDATE user_voucher SET valid_begin_time=DATE_SUB(NOW(),INTERVAL 1 DAY) WHERE id=%s", (voucher_id,))
            with merchant.cursor() as cursor:
                cursor.execute("UPDATE merchant_account SET status='DISABLED',disabled_source='STAFF_MANAGEMENT',disabled_reason='验收',disabled_at=NOW() WHERE id=%s", (account_id,))
            if request('POST', path, {'code': code}, token=token, expected=403)['code'] != 'MERCHANT_ACTIVATION_REQUIRED':
                raise AssertionError('Disabled merchant was accepted')
            with merchant.cursor() as cursor:
                cursor.execute("UPDATE merchant_account SET status='ACTIVE',disabled_source=NULL,disabled_reason=NULL,disabled_at=NULL WHERE id=%s", (account_id,))
            checks.append('disabled merchant authority is rejected immediately')

            for name, expected_code in (('product', 'PRODUCT_AUTHORITY_UNAVAILABLE'),
                                        ('merchant', 'MERCHANT_AUTH_SERVICE_UNAVAILABLE')):
                container = containers[name]
                capture(ssh, 'docker stop ' + container)
                try:
                    error = request('POST', path, {'code': code}, token=token, expected=503, timeout=25)
                    if error['code'] != expected_code:
                        raise AssertionError(name + ' outage error differs')
                finally:
                    restart(ssh, container)
                for attempt in range(12):
                    try:
                        request('POST', path, {'code': code}, token=token)
                        break
                    except Exception:
                        if attempt == 11:
                            raise
                        time.sleep(2)
            checks.append('merchant and product outages fail closed and recover')

            trade_openapi, product_openapi = openapi(trade_port), openapi(product_port)
            operation = trade_openapi['paths'][path]['post']
            if operation.get('operationId') != 'previewMerchantRedemptionByCode' \
                    or operation.get('security') != [{'BearerAuth': []}] \
                    or not {'400', '401', '403', '404', '409', '503'} <= set(operation['responses']):
                raise AssertionError('Deployed preview OpenAPI differs')
            if '/internal/v1/products/{productId}/redemption-snapshot' not in product_openapi['paths']:
                raise AssertionError('Product redemption snapshot missing')
            blocked = request('GET', f'/internal/v1/products/{product_id}/redemption-snapshot', expected=404)
            if blocked is not None:
                raise AssertionError('Gateway exposed internal product snapshot')
            checks.append('actual OpenAPI and Gateway internal isolation')
        finally:
            for container in containers.values():
                try:
                    if capture(ssh, "docker inspect " + container + " --format '{{.State.Running}}'") != 'true':
                        restart(ssh, container)
                except Exception:
                    pass
            if preview_key:
                try:
                    redis.command('DEL', preview_key)
                except Exception:
                    pass
            if token:
                try:
                    request('DELETE', '/v1/merchant/auth/session', token=token, expected=204)
                except Exception:
                    pass
            with trade.cursor() as cursor:
                cursor.execute('DELETE FROM voucher_redemption WHERE voucher_id=%s', (voucher_id,))
                cursor.execute('DELETE FROM user_voucher WHERE id=%s', (voucher_id,))
                cursor.execute('DELETE FROM voucher_order WHERE id=%s', (order_id,))
            with product.cursor() as cursor:
                cursor.execute('DELETE FROM voucher_product WHERE id=%s', (product_id,))
            with merchant.cursor() as cursor:
                cursor.execute('DELETE FROM merchant_account WHERE id=%s', (account_id,))
                cursor.execute('DELETE FROM shop WHERE id IN (%s,%s)', (shop_id, other_shop))
            redis.close()
            for database in (merchant, product, trade, finance):
                database.close()
    checks.append('all cross-database and Redis fixtures cleaned')
    return {'checks': checks, 'tradeOpenapi': trade_openapi,
            'productOpenapi': product_openapi, 'fixtureRows': 7}
