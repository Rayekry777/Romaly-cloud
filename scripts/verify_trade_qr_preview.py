"""Verify consumer fixed-QR issue and merchant QR preview on real VM services."""
from datetime import datetime, timedelta, timezone
import base64
import hashlib
import hmac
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


def request(method, path, body=None, token=None, expected=200, timeout=30):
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
        data = json.loads(raw) if raw else None
        if response.status != expected:
            code = data.get('code') if isinstance(data, dict) else None
            raise AssertionError(f'{method} {path}: expected {expected}, got {response.status}, code={code}')
        return data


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


def sign(secret, token_key, voucher_id, user_id, version, expiry):
    epoch = int(expiry.replace(tzinfo=timezone.utc).timestamp()) if expiry else 0
    payload = f'{token_key}|{voucher_id}|{user_id}|{version}|{epoch}'.encode()
    signature = base64.urlsafe_b64encode(hmac.new(secret.encode(), payload, hashlib.sha256).digest()) \
        .decode().rstrip('=')
    return f'rq1.{token_key}.{signature}'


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


def verify(ssh, qr_secret):
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    base = 8_990_000_000 + int(suffix)
    shop_id, other_shop = base, base + 1
    account_id, product_id, order_id = base + 10, base + 20, base + 30
    voucher_id, expired_id, mismatch_id = base + 40, base + 41, base + 42
    user_ids = []
    phones = ('132' + suffix, '131' + suffix)
    merchant_phone = '130' + suffix
    preview_keys = []
    consumer_tokens = []
    merchant_token = None
    checks = []
    trade_openapi = None
    containers = {'identity': 'roamly-cloud-identity-1', 'merchant': 'roamly-cloud-merchant-1',
                  'product': 'roamly-cloud-product-1'}
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-redis-1'), 6379) as redis_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-trade-1'), 8080) as trade_port:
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
        redis = RedisProtocol(redis_port, core['REDIS_PASSWORD'], 3)
        try:
            with identity.cursor() as cursor:
                for index, phone in enumerate(phones, 1):
                    cursor.execute("INSERT INTO user(phone,password_hash,nick_name,icon) VALUES(%s,%s,%s,'')",
                                   (phone, PASSWORD_HASH, '二维码验收用户' + str(index)))
                    user_ids.append(cursor.lastrowid)
            for phone in phones:
                consumer_tokens.append(request('POST', '/v1/auth/password-sessions',
                    {'phone': phone, 'password': PASSWORD})['data']['accessToken'])
            with merchant.cursor() as cursor:
                for value, name in ((shop_id, '二维码验收门店'), (other_shop, '二维码其他门店')):
                    cursor.execute('''INSERT INTO shop(id,name,type_id,address,x,y,sold,comments,score,status,
                        source_application_id,business_hours_json,activated_at)
                        VALUES(%s,%s,1,'测试路2号',120.1,30.2,0,0,50,'ACTIVE',%s,'{}',NOW())''',
                                   (value, name, value))
                cursor.execute('''INSERT INTO merchant_account(id,phone,password_hash,nickname,role,status,shop_id,version)
                    VALUES(%s,%s,%s,'二维码验收商户','VERIFIER','ACTIVE',%s,0)''',
                               (account_id, merchant_phone, PASSWORD_HASH, shop_id))
            merchant_token = request('POST', '/v1/merchant/auth/password-sessions',
                {'phone': merchant_phone, 'password': PASSWORD})['data']['accessToken']
            with product.cursor() as cursor:
                cursor.execute('''INSERT INTO voucher_product(id,shop_id,product_type,title,
                    detail_media_ids_json,price_amount,market_amount,face_value_amount,minimum_spend_amount,
                    merchant_subsidy_amount,platform_discount_amount,total_use_count,total_stock,
                    available_stock,sold_count,purchase_limit,validity_type,valid_days,usage_rules_json,
                    excluded_dates_json,reservation_required,reservation_notice,stackable,refund_anytime,
                    refund_expired,review_status,sale_status,version)
                    VALUES(%s,%s,'CASH','二维码验收商品','[]',800,1200,1000,2500,0,0,1,20,0,20,3,
                    'DAYS_AFTER_PURCHASE',30,'[]','[]',1,'提前一天',0,1,0,'APPROVED','OFF_SALE',4)''',
                               (product_id, shop_id))
            future = datetime.now() + timedelta(days=1)
            past = datetime.now() - timedelta(days=1)
            codes = {
                voucher_id: '1' + suffix + '902',
                expired_id: '2' + suffix + '902',
                mismatch_id: '3' + suffix + '902',
            }
            with trade.cursor() as cursor:
                cursor.execute('''INSERT INTO voucher_order(id,user_id,product_id,shop_id,product_title,
                    unit_price,quantity,total_amount,pay_amount,status,idempotency_key,request_fingerprint)
                    VALUES(%s,%s,%s,%s,'二维码验收商品',800,3,2400,2400,'PAID',%s,%s)''',
                    (order_id, user_ids[0], product_id, shop_id, 'qr-' + suffix, 'd' * 64))
                for sequence, current_id, expiry in ((1, voucher_id, future),
                                                     (2, expired_id, past),
                                                     (3, mismatch_id, future)):
                    code = codes[current_id]
                    cursor.execute('''INSERT INTO user_voucher(id,user_id,order_id,sequence_no,product_id,shop_id,
                        voucher_code,voucher_code_hmac,voucher_code_last4,total_use_count,remaining_use_count,
                        sale_amount,customer_paid_amount,status,valid_begin_time,expire_time)
                        VALUES(%s,%s,%s,%s,%s,%s,%s,%s,%s,1,1,800,800,'UNUSED',
                        DATE_SUB(NOW(),INTERVAL 2 DAY),%s)''',
                        (current_id, user_ids[0], order_id, sequence, product_id, shop_id, code,
                         hashlib.sha256(code.encode()).hexdigest(), code[-4:], expiry))
                expired_key = secrets.token_hex(16)
                mismatch_key = secrets.token_hex(16)
                cursor.execute('''INSERT INTO user_voucher_qr_code(voucher_id,user_id,token_key,token_version,expire_time)
                    VALUES(%s,%s,%s,1,%s),(%s,%s,%s,1,%s)''',
                    (expired_id, user_ids[0], expired_key, past,
                     mismatch_id, user_ids[1], mismatch_key, future))
                cursor.execute('SELECT voucher_id,expire_time FROM user_voucher_qr_code '
                               'WHERE voucher_id IN (%s,%s)', (expired_id, mismatch_id))
                stored_expiry = dict(cursor.fetchall())

            issue_path = f'/v1/users/me/vouchers/{voucher_id}/qr-tokens'
            issued = request('POST', issue_path, token=consumer_tokens[0])['data']
            repeated = request('POST', issue_path, token=consumer_tokens[0])['data']
            parts = issued['token'].split('.')
            if issued != repeated or len(parts) != 3 or parts[0] != 'rq1' \
                    or str(voucher_id) in issued['token'] or len(parts[1]) != 32:
                raise AssertionError('Fixed QR response differs from contract')
            with trade.cursor() as cursor:
                cursor.execute('SELECT COUNT(*),MIN(user_id),MIN(token_key) FROM user_voucher_qr_code WHERE voucher_id=%s',
                               (voucher_id,))
                qr_count, qr_user, qr_key = cursor.fetchone()
            if qr_count != 1 or qr_user != user_ids[0] or qr_key != parts[1]:
                raise AssertionError('Fixed QR persistence or idempotency differs')
            checks.append('consumer lazily creates one fixed signed QR and repeated issue is stable')

            if request('POST', issue_path, token=consumer_tokens[1], expected=404)['code'] != 'USER_VOUCHER_NOT_FOUND' \
                    or request('POST', issue_path, expected=401)['code'] != 'UNAUTHORIZED':
                raise AssertionError('Consumer QR ownership or authentication differs')
            with trade.cursor() as cursor:
                cursor.execute("UPDATE user_voucher SET status='USED' WHERE id=%s", (voucher_id,))
            if request('POST', issue_path, token=consumer_tokens[0], expected=409)['code'] != 'VOUCHER_NOT_USABLE':
                raise AssertionError('Used voucher received a QR')
            with trade.cursor() as cursor:
                cursor.execute("UPDATE user_voucher SET status='UNUSED',valid_begin_time=DATE_ADD(NOW(),INTERVAL 1 DAY) WHERE id=%s",
                               (voucher_id,))
            if request('POST', issue_path, token=consumer_tokens[0], expected=409)['code'] != 'VOUCHER_NOT_IN_VALIDITY':
                raise AssertionError('Future voucher received a QR')
            with trade.cursor() as cursor:
                cursor.execute("UPDATE user_voucher SET valid_begin_time=DATE_SUB(NOW(),INTERVAL 1 DAY) WHERE id=%s",
                               (voucher_id,))
            checks.append('consumer authentication, ownership, state and validity checks match')

            preview_path = '/v1/merchant/redemptions/previews/by-qr-token'
            with trade.cursor() as cursor:
                cursor.execute('SELECT status,remaining_use_count,update_time FROM user_voucher WHERE id=%s',
                               (voucher_id,))
                voucher_before = cursor.fetchone()
                cursor.execute('SELECT token_key,token_version,expire_time,update_time FROM user_voucher_qr_code WHERE voucher_id=%s',
                               (voucher_id,))
                qr_before = cursor.fetchone()
                cursor.execute('SELECT COUNT(*) FROM voucher_redemption WHERE voucher_id=%s', (voucher_id,))
                redemption_before = cursor.fetchone()[0]
                cursor.execute('SELECT COUNT(*) FROM event_outbox WHERE aggregate_id=%s', (str(voucher_id),))
                outbox_before = cursor.fetchone()[0]
            with finance.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM fund_ledger_entry WHERE business_event_id=%s',
                               ('REDEMPTION-' + str(voucher_id),))
                ledger_before = cursor.fetchone()[0]
            preview = request('POST', preview_path, {'token': issued['token']}, merchant_token)['data']
            if preview['voucherId'] != str(voucher_id) or preview['productTitle'] != '二维码验收商品' \
                    or preview['productType'] != 'CASH' or preview['codeLast4'] != codes[voucher_id][-4:]:
                raise AssertionError('QR redemption preview differs from monolith')
            preview_key = 'roamly:redemption:preview:' + preview['previewToken']
            preview_keys.append(preview_key)
            context = redis.command('GET', preview_key)
            ttl = redis.command('PTTL', preview_key)
            if context != f'{voucher_id}|{shop_id}|{account_id}|QR_CODE' or not 1 <= ttl <= 300000:
                raise AssertionError('QR preview context or TTL differs')
            with trade.cursor() as cursor:
                cursor.execute('SELECT status,remaining_use_count,update_time FROM user_voucher WHERE id=%s',
                               (voucher_id,))
                voucher_after = cursor.fetchone()
                cursor.execute('SELECT token_key,token_version,expire_time,update_time FROM user_voucher_qr_code WHERE voucher_id=%s',
                               (voucher_id,))
                qr_after = cursor.fetchone()
                cursor.execute('SELECT COUNT(*) FROM voucher_redemption WHERE voucher_id=%s', (voucher_id,))
                redemption_after = cursor.fetchone()[0]
                cursor.execute('SELECT COUNT(*) FROM event_outbox WHERE aggregate_id=%s', (str(voucher_id),))
                outbox_after = cursor.fetchone()[0]
            with finance.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM fund_ledger_entry WHERE business_event_id=%s',
                               ('REDEMPTION-' + str(voucher_id),))
                ledger_after = cursor.fetchone()[0]
            if (voucher_before, qr_before, redemption_before, outbox_before, ledger_before) != \
                    (voucher_after, qr_after, redemption_after, outbox_after, ledger_after):
                raise AssertionError('QR preview changed business facts')
            checks.append('merchant QR preview writes only five-minute QR_CODE context')

            tampered = issued['token'][:-1] + ('A' if issued['token'][-1] != 'A' else 'B')
            expired = sign(qr_secret, expired_key, expired_id, user_ids[0], 1,
                           stored_expiry[expired_id])
            mismatch = sign(qr_secret, mismatch_key, mismatch_id, user_ids[1], 1,
                            stored_expiry[mismatch_id])
            error_codes = {
                'malformed': request('POST', preview_path, {'token': 'invalid'}, merchant_token,
                                     expected=400)['code'],
                'tampered': request('POST', preview_path, {'token': tampered}, merchant_token,
                                    expected=409)['code'],
                'expired': request('POST', preview_path, {'token': expired}, merchant_token,
                                   expected=409)['code'],
                'mismatch': request('POST', preview_path, {'token': mismatch}, merchant_token,
                                    expected=409)['code'],
            }
            expected_codes = {'malformed': 'QR_TOKEN_INVALID', 'tampered': 'QR_TOKEN_INVALID',
                              'expired': 'QR_TOKEN_EXPIRED', 'mismatch': 'QR_TOKEN_INVALID'}
            if error_codes != expected_codes:
                raise AssertionError('QR validation codes differ: ' + json.dumps(error_codes, sort_keys=True))
            with trade.cursor() as cursor:
                cursor.execute('UPDATE user_voucher SET shop_id=%s WHERE id=%s', (other_shop, voucher_id))
            if request('POST', preview_path, {'token': issued['token']}, merchant_token, expected=404)['code'] != 'VOUCHER_NOT_FOUND':
                raise AssertionError('Other-shop QR voucher was not hidden')
            with trade.cursor() as cursor:
                cursor.execute('UPDATE user_voucher SET shop_id=%s WHERE id=%s', (shop_id, voucher_id))
            checks.append('malformed, tampered, expired, mismatched and cross-shop QR values are rejected')

            capture(ssh, 'docker stop ' + containers['identity'])
            try:
                failure = request('POST', issue_path, token=consumer_tokens[0], expected=503, timeout=25)
                if failure['code'] != 'CONSUMER_AUTH_SERVICE_UNAVAILABLE':
                    raise AssertionError('Identity outage error differs')
            finally:
                restart(ssh, containers['identity'])
            for _ in range(12):
                try:
                    request('POST', issue_path, token=consumer_tokens[0])
                    break
                except Exception:
                    time.sleep(2)
            else:
                raise AssertionError('QR issue did not recover after identity restart')
            for name, expected_code in (('merchant', 'MERCHANT_AUTH_SERVICE_UNAVAILABLE'),
                                        ('product', 'PRODUCT_AUTHORITY_UNAVAILABLE')):
                capture(ssh, 'docker stop ' + containers[name])
                try:
                    failure = request('POST', preview_path, {'token': issued['token']}, merchant_token,
                                      expected=503, timeout=25)
                    if failure['code'] != expected_code:
                        raise AssertionError(name + ' outage error differs')
                finally:
                    restart(ssh, containers[name])
                for _ in range(12):
                    try:
                        recovered = request('POST', preview_path, {'token': issued['token']}, merchant_token)
                        preview_keys.append('roamly:redemption:preview:' + recovered['data']['previewToken'])
                        break
                    except Exception:
                        time.sleep(2)
                else:
                    raise AssertionError(name + ' did not recover')
            checks.append('identity, merchant and product outages fail closed and recover')

            trade_openapi = openapi(trade_port)
            issue_operation = trade_openapi['paths']['/v1/users/me/vouchers/{voucherId}/qr-tokens']['post']
            preview_operation = trade_openapi['paths'][preview_path]['post']
            if issue_operation.get('operationId') != 'issueVoucherQrToken' \
                    or preview_operation.get('operationId') != 'previewMerchantRedemptionByQrToken' \
                    or issue_operation.get('security') != [{'BearerAuth': []}] \
                    or preview_operation.get('security') != [{'BearerAuth': []}] \
                    or not {'400', '401', '404', '409', '503'} <= set(issue_operation['responses']) \
                    or not {'400', '401', '403', '404', '409', '503'} <= set(preview_operation['responses']):
                raise AssertionError('Deployed QR OpenAPI differs')
            with urllib.request.urlopen(f'http://127.0.0.1:{trade_port}/doc.html', timeout=20) as response:
                if response.status != 200:
                    raise AssertionError('Knife4j document is unavailable')
            blocked = request('GET', f'/internal/v1/trade/vouchers/{voucher_id}', expected=404)
            if blocked is not None:
                raise AssertionError('Gateway exposed an internal path')
            checks.append('actual OpenAPI, Knife4j and Gateway internal isolation')
        finally:
            for container in containers.values():
                try:
                    if capture(ssh, "docker inspect " + container + " --format '{{.State.Running}}'") != 'true':
                        restart(ssh, container)
                except Exception:
                    pass
            for key in preview_keys:
                try:
                    redis.command('DEL', key)
                except Exception:
                    pass
            for token, path in [(merchant_token, '/v1/merchant/auth/session')] \
                    + [(value, '/v1/auth/session') for value in consumer_tokens]:
                if token:
                    try:
                        request('DELETE', path, token=token, expected=204)
                    except Exception:
                        pass
            with trade.cursor() as cursor:
                cursor.execute('DELETE FROM voucher_redemption WHERE voucher_id IN (%s,%s,%s)',
                               (voucher_id, expired_id, mismatch_id))
                cursor.execute('DELETE FROM user_voucher_qr_code WHERE voucher_id IN (%s,%s,%s)',
                               (voucher_id, expired_id, mismatch_id))
                cursor.execute('DELETE FROM user_voucher WHERE id IN (%s,%s,%s)',
                               (voucher_id, expired_id, mismatch_id))
                cursor.execute('DELETE FROM voucher_order WHERE id=%s', (order_id,))
            with product.cursor() as cursor:
                cursor.execute('DELETE FROM voucher_product WHERE id=%s', (product_id,))
            with merchant.cursor() as cursor:
                cursor.execute('DELETE FROM merchant_account WHERE id=%s', (account_id,))
                cursor.execute('DELETE FROM shop WHERE id IN (%s,%s)', (shop_id, other_shop))
            with identity.cursor() as cursor:
                if user_ids:
                    cursor.execute('DELETE FROM user WHERE id IN (%s,%s)', tuple(user_ids))
            redis.close()
            for database in (identity, merchant, product, trade, finance):
                database.close()
    checks.append('all database and Redis fixtures cleaned')
    return {'checks': checks, 'tradeOpenapi': trade_openapi, 'fixtureRows': 11}
