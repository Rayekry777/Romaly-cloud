"""Verify redemption confirmation, multi-use amounts and Seata rollback on the test VM."""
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
from verify_trade_qr_preview import RedisProtocol


PASSWORD = 'Roamly123'
PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'
PREVIEW_PREFIX = 'roamly:redemption:preview:'


def request(method, path, body=None, token=None, key=None, expected=200, timeout=45):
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
        raise RuntimeError(err.read().decode().strip()[-1800:] or 'Remote verification failed')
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


def verify(ssh):
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    base = 8_970_000_000 + int(suffix)
    shop_id, account_id, product_id = base, base + 1, base + 2
    order_id = base + 10
    vouchers = {'single': base + 20, 'multi': base + 21,
                'rollback': base + 22, 'outage': base + 23}
    codes = {name: str(index + 1) + suffix + '902' for index, name in enumerate(vouchers)}
    phone = '130' + suffix
    rule_id = base + 30
    trigger = 'verify_redemption_outbox_' + suffix
    trigger_created = False
    token = None
    preview_tokens = []
    checks = []
    before_nonces = {}

    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-redis-1'), 6379) as redis_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-trade-1'), 8080) as trade_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-finance-1'), 8080) as finance_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True)
        merchant = pymysql.connect(**args, user='roamly_merchant',
            password=core['MERCHANT_DB_PASSWORD'], database='roamly_merchant')
        product = pymysql.connect(**args, user='roamly_product',
            password=core['PRODUCT_DB_PASSWORD'], database='roamly_product')
        trade = pymysql.connect(**args, user='roamly_trade',
            password=core['TRADE_DB_PASSWORD'], database='roamly_trade')
        finance = pymysql.connect(**args, user='roamly_finance',
            password=core['FINANCE_DB_PASSWORD'], database='roamly_finance')
        root = pymysql.connect(**args, user='root', password=core['MYSQL_ROOT_PASSWORD'])
        redis = RedisProtocol(redis_port, core['REDIS_PASSWORD'], 3)
        try:
            for name, connection in (('merchant', merchant), ('product', product), ('finance', finance)):
                with connection.cursor() as cursor:
                    cursor.execute("SELECT idempotency_key FROM command_deduplication "
                        "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                    before_nonces[name] = {row[0] for row in cursor.fetchall()}
            with merchant.cursor() as cursor:
                cursor.execute('''INSERT INTO shop(id,name,type_id,address,x,y,sold,comments,score,status,
                    source_application_id,business_hours_json,activated_at)
                    VALUES(%s,'核销确认验收门店',1,'测试路3号',120.1,30.2,0,0,50,'ACTIVE',%s,'{}',NOW())''',
                    (shop_id, shop_id))
                cursor.execute('''INSERT INTO merchant_account(id,phone,password_hash,nickname,role,status,shop_id,version)
                    VALUES(%s,%s,%s,'核销员小王','VERIFIER','ACTIVE',%s,0)''',
                    (account_id, phone, PASSWORD_HASH, shop_id))
            token = request('POST', '/v1/merchant/auth/password-sessions',
                            {'phone': phone, 'password': PASSWORD})['data']['accessToken']
            with product.cursor() as cursor:
                cursor.execute('''INSERT INTO voucher_product(id,shop_id,product_type,title,cover_media_id,
                    detail_media_ids_json,price_amount,market_amount,merchant_subsidy_amount,
                    platform_discount_amount,total_use_count,total_stock,available_stock,sold_count,
                    purchase_limit,validity_type,valid_days,usage_rules_json,excluded_dates_json,
                    reservation_required,stackable,refund_anytime,refund_expired,review_status,sale_status,version)
                    VALUES(%s,%s,'MULTI_USE','核销确认三次卡',%s,'[]',1001,1200,101,200,3,20,0,20,
                    3,'DAYS_AFTER_PURCHASE',30,'[]','[]',0,0,1,0,'APPROVED','OFF_SALE',4)''',
                    (product_id, shop_id, product_id + 100))
            with trade.cursor() as cursor:
                cursor.execute('''INSERT INTO voucher_order(id,user_id,product_id,shop_id,product_title,
                    unit_price,quantity,total_amount,merchant_subsidy_amount,platform_discount_amount,
                    pay_amount,order_source,deal_channel,status,idempotency_key,request_fingerprint,pay_time)
                    VALUES(%s,1,%s,%s,'核销确认三次卡',1001,1,1001,101,200,700,'ROAMLY','DIRECT',
                    'PAID',%s,%s,NOW())''', (order_id, product_id, shop_id,
                    'redemption-order-' + suffix, 'd' * 64))
                for sequence, (name, voucher_id) in enumerate(vouchers.items(), 1):
                    uses = 3 if name == 'multi' else 1
                    code = codes[name]
                    cursor.execute('''INSERT INTO user_voucher(id,user_id,order_id,sequence_no,product_id,
                        shop_id,voucher_code,voucher_code_hmac,voucher_code_last4,total_use_count,
                        remaining_use_count,sale_amount,merchant_subsidy_amount,platform_discount_amount,
                        customer_paid_amount,status,valid_begin_time,expire_time)
                        VALUES(%s,1,%s,%s,%s,%s,%s,%s,%s,%s,%s,1001,101,200,700,'UNUSED',
                        DATE_SUB(NOW(),INTERVAL 1 DAY),DATE_ADD(NOW(),INTERVAL 1 DAY))''',
                        (voucher_id, order_id, sequence, product_id, shop_id, code,
                         hashlib.sha256(code.encode()).hexdigest(), code[-4:], uses, uses))

            def preview(name):
                value = request('POST', '/v1/merchant/redemptions/previews/by-code',
                    {'code': codes[name]}, token)['data']['previewToken']
                preview_tokens.append(value)
                return value

            first_preview = preview('single')
            first_key = 'redeem-default-' + suffix
            first = request('POST', '/v1/merchant/redemptions',
                {'previewToken': first_preview}, token, first_key)['data']
            income = first['income']
            if first['voucherCode'] != codes['single'] or first['shopName'] != '核销确认验收门店' \
                    or first['operatorName'] != '核销员小王' or first['statusLabel'] != '可撤销核销' \
                    or not first['productCover'].endswith(f'/{product_id + 100}/content') \
                    or (income['saleAmount'], income['merchantSubsidyAmount'],
                        income['platformDiscountAmount'], income['customerPaidAmount'],
                        income['serviceFeeRateBps'], income['serviceFeeAmount'],
                        income['estimatedIncomeAmount']) != (1001, 101, 200, 700, 500, 45, 855):
                raise AssertionError('Single-use confirmation response differs from monolith amounts')
            replay = request('POST', '/v1/merchant/redemptions',
                {'previewToken': 'already-consumed'}, token, first_key)['data']
            if replay != first:
                raise AssertionError('Same-key replay did not return the original redemption')
            checks.append('single-use confirmation, snapshots, default fee and same-key replay')

            # Restore the consumed Redis authorization: durable hash must still reject a different key.
            if redis.command('SET', PREVIEW_PREFIX + first_preview,
                    f'{vouchers["single"]}|{shop_id}|{account_id}|MANUAL_CODE', 'EX', '300') != 'OK':
                raise AssertionError('Redis preview setup failed')
            conflict = request('POST', '/v1/merchant/redemptions', {'previewToken': first_preview},
                               token, 'redeem-reuse-' + suffix, 409)
            if conflict.get('code') != 'REDEMPTION_PREVIEW_EXPIRED':
                raise AssertionError('Durable preview reuse boundary differs')
            checks.append('preview hash prevents cross-key reuse even when Redis key reappears')

            with finance.cursor() as cursor:
                cursor.execute('''INSERT INTO commission_rule(id,shop_id,rate_bps,effective_from)
                    VALUES(%s,%s,650,DATE_SUB(NOW(),INTERVAL 1 DAY))''', (rule_id, shop_id))
            multi = []
            for index in range(1, 4):
                current_preview = preview('multi')
                current = request('POST', '/v1/merchant/redemptions',
                    {'previewToken': current_preview}, token, f'redeem-multi-{index}-' + suffix)['data']
                multi.append(current)
            parts = [(item['income']['saleAmount'], item['income']['merchantSubsidyAmount'],
                      item['income']['platformDiscountAmount'], item['income']['customerPaidAmount'],
                      item['income']['serviceFeeAmount'], item['income']['estimatedIncomeAmount'],
                      item['remainingUseCount']) for item in multi]
            if parts != [(333, 33, 66, 233, 19, 280, 2),
                         (333, 33, 66, 233, 19, 280, 1),
                         (335, 35, 68, 234, 20, 282, 0)]:
                raise AssertionError('Multi-use remainder allocation differs from monolith')
            with trade.cursor() as cursor:
                cursor.execute('SELECT status,remaining_use_count,use_time FROM user_voucher WHERE id=%s',
                               (vouchers['multi'],))
                voucher_state = cursor.fetchone()
                cursor.execute("SELECT aggregate_version FROM event_outbox WHERE event_type='VoucherRedeemed' "
                               "AND aggregate_id=%s ORDER BY aggregate_version", (str(vouchers['multi']),))
                versions = [row[0] for row in cursor.fetchall()]
            if voucher_state[0:2] != ('USED', 0) or voucher_state[2] is None or versions != [1, 2, 3]:
                raise AssertionError('Multi-use state or event versions differ')
            checks.append('three-use decrement, last-use remainder and monotonic event versions')

            rollback_preview = preview('rollback')
            rollback_key = 'redeem-rollback-' + suffix
            with root.cursor() as cursor:
                cursor.execute('USE roamly_trade')
                cursor.execute(f'''CREATE TRIGGER `{trigger}` BEFORE INSERT ON event_outbox FOR EACH ROW
                    BEGIN IF NEW.aggregate_id='{vouchers['rollback']}' AND NEW.event_type='VoucherRedeemed' THEN
                    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='verification rollback'; END IF; END''')
                trigger_created = True
            rolled = request('POST', '/v1/merchant/redemptions', {'previewToken': rollback_preview},
                             token, rollback_key, 500)
            if rolled.get('code') != 'INTERNAL_ERROR':
                raise AssertionError('Injected trade branch failure did not return controlled error')
            deadline = time.monotonic() + 30
            while True:
                with finance.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM fund_ledger_entry WHERE voucher_id=%s',
                                   (vouchers['rollback'],))
                    rollback_ledgers = cursor.fetchone()[0]
                if rollback_ledgers == 0 or time.monotonic() >= deadline:
                    break
                time.sleep(1)
            with trade.cursor() as cursor:
                cursor.execute('SELECT status,remaining_use_count FROM user_voucher WHERE id=%s',
                               (vouchers['rollback'],))
                rollback_state = cursor.fetchone()
                cursor.execute('SELECT COUNT(*) FROM voucher_redemption WHERE voucher_id=%s',
                               (vouchers['rollback'],))
                rollback_rows = cursor.fetchone()[0]
            if rollback_state != ('UNUSED', 1) or rollback_rows or rollback_ledgers:
                raise AssertionError('Final trade branch failure was not globally rolled back')
            with root.cursor() as cursor:
                cursor.execute(f'DROP TRIGGER IF EXISTS roamly_trade.`{trigger}`')
                trigger_created = False
            recovered = request('POST', '/v1/merchant/redemptions',
                {'previewToken': rollback_preview}, token, rollback_key)['data']
            if recovered['remainingUseCount'] != 0:
                raise AssertionError('Rolled-back preview did not recover with the same key')
            checks.append('final trade branch failure rolls back finance/trade and same preview recovers')

            outage_preview = preview('outage')
            capture(ssh, 'docker stop -t 20 roamly-cloud-finance-1')
            unavailable = request('POST', '/v1/merchant/redemptions', {'previewToken': outage_preview},
                                  token, 'redeem-outage-' + suffix, 503)
            if unavailable.get('code') != 'FINANCE_AUTHORITY_UNAVAILABLE':
                raise AssertionError('Finance outage did not fail closed')
            capture(ssh, 'docker start roamly-cloud-finance-1')
            for _ in range(80):
                health = capture(ssh, "docker inspect roamly-cloud-finance-1 --format "
                                 "'{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}'")
                if health == 'healthy':
                    time.sleep(6)
                    break
                time.sleep(2)
            else:
                raise RuntimeError('finance did not recover')
            outage = request('POST', '/v1/merchant/redemptions', {'previewToken': outage_preview},
                             token, 'redeem-outage-' + suffix)['data']
            if outage['remainingUseCount'] != 0:
                raise AssertionError('Finance outage retry did not retain preview authorization')
            checks.append('finance outage leaves voucher/preview retryable and recovery succeeds')

            trade_api, finance_api = openapi(trade_port), openapi(finance_port)
            verify_refs(trade_api); verify_refs(finance_api)
            public = trade_api.get('paths', {}).get('/v1/merchant/redemptions', {}).get('post', {})
            internal = finance_api.get('paths', {}).get('/internal/v1/redemptions/recognitions', {}).get('post', {})
            if public.get('operationId') != 'confirmMerchantRedemption' or not internal \
                    or 'VoucherRedemptionVO' not in trade_api.get('components', {}).get('schemas', {}) \
                    or 'RedemptionRecognitionCommand' not in finance_api.get('components', {}).get('schemas', {}):
                raise AssertionError('Deployed redemption OpenAPI differs')
            try:
                urllib.request.urlopen(f'http://127.0.0.1:{trade_port}/doc.html', timeout=20).read(64)
                urllib.request.urlopen(f'http://127.0.0.1:{finance_port}/doc.html', timeout=20).read(64)
            except urllib.error.HTTPError as error:
                raise AssertionError('Knife4j unavailable') from error
            internal_gateway = request('POST', '/internal/v1/redemptions/recognitions', {}, None,
                                       'internal-denied-' + suffix, 404)
            checks.append('actual trade/finance OpenAPI, Knife4j and Gateway internal isolation')

            with root.cursor() as cursor:
                cursor.execute("SELECT version FROM roamly_trade.flyway_schema_history "
                               "WHERE success=1 ORDER BY installed_rank DESC LIMIT 1")
                if cursor.fetchone()[0] != '4':
                    raise AssertionError('trade Flyway V4 not applied')
                cursor.execute("SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema='roamly_trade' "
                    "AND table_name='voucher_redemption' AND index_name='uk_voucher_redemption_preview_token'")
                if cursor.fetchone()[0] != 1:
                    raise AssertionError('preview token unique index missing')
            checks.append('trade Flyway V4 and durable preview unique index')

            with finance.cursor() as cursor:
                cursor.execute('''SELECT voucher_id,entry_type,account_side,amount FROM fund_ledger_entry
                    WHERE order_id=%s ORDER BY voucher_id,id''', (order_id,))
                ledger_rows = cursor.fetchall()
            success_count = 1 + 3 + 1 + 1
            if len(ledger_rows) != success_count * 2:
                raise AssertionError('Each successful redemption must append exactly two ledger rows')
            checks.append('two immutable finance ledger entries per successful redemption')
        finally:
            try:
                if capture(ssh, "docker inspect roamly-cloud-finance-1 --format '{{.State.Running}}'") != 'true':
                    capture(ssh, 'docker start roamly-cloud-finance-1')
            except Exception:
                pass
            if trigger_created:
                with root.cursor() as cursor:
                    cursor.execute(f'DROP TRIGGER IF EXISTS roamly_trade.`{trigger}`')
            if token:
                try:
                    request('DELETE', '/v1/merchant/auth/session', token=token, expected=204)
                except Exception:
                    pass
            with trade.cursor() as cursor:
                cursor.execute('SELECT id FROM voucher_redemption WHERE shop_id=%s', (shop_id,))
                redemption_ids = [row[0] for row in cursor.fetchall()]
            with finance.cursor() as cursor:
                if redemption_ids:
                    placeholders = ','.join(['%s'] * len(redemption_ids))
                    cursor.execute(f"DELETE FROM command_deduplication WHERE caller_service='roamly-trade' "
                        f"AND command_type='REDEMPTION_RECOGNIZE' AND idempotency_key IN ({placeholders})",
                        tuple('redemption:' + str(value) for value in redemption_ids))
                cursor.execute('DELETE FROM fund_ledger_entry WHERE order_id=%s', (order_id,))
                cursor.execute('DELETE FROM commission_rule WHERE id=%s', (rule_id,))
            with trade.cursor() as cursor:
                ids = [str(value) for value in [*vouchers.values(), *redemption_ids]]
                if ids:
                    placeholders = ','.join(['%s'] * len(ids))
                    cursor.execute(f'DELETE FROM event_outbox WHERE aggregate_id IN ({placeholders})', tuple(ids))
                cursor.execute('DELETE FROM voucher_redemption WHERE shop_id=%s', (shop_id,))
                cursor.execute('DELETE FROM user_voucher WHERE order_id=%s', (order_id,))
                cursor.execute('DELETE FROM voucher_order WHERE id=%s', (order_id,))
            with product.cursor() as cursor:
                cursor.execute('DELETE FROM voucher_product WHERE id=%s', (product_id,))
            with merchant.cursor() as cursor:
                cursor.execute('DELETE FROM merchant_account WHERE id=%s', (account_id,))
                cursor.execute('DELETE FROM shop WHERE id=%s', (shop_id,))
            for name, connection in (('merchant', merchant), ('product', product), ('finance', finance)):
                with connection.cursor() as cursor:
                    cursor.execute("SELECT idempotency_key FROM command_deduplication "
                                   "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                    added = {row[0] for row in cursor.fetchall()} - before_nonces.get(name, set())
                    if added:
                        placeholders = ','.join(['%s'] * len(added))
                        cursor.execute(f"DELETE FROM command_deduplication WHERE command_type="
                            f"'INTERNAL_REQUEST_NONCE' AND idempotency_key IN ({placeholders})", tuple(added))
            if preview_tokens:
                redis.command('DEL', *(PREVIEW_PREFIX + value for value in preview_tokens))
            redis.close()
            for connection in (merchant, product, trade, finance, root):
                connection.close()

    fixture_rows = {}
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True)
        for name, password, database, query in (
                ('merchant', core['MERCHANT_DB_PASSWORD'], 'roamly_merchant',
                 'SELECT COUNT(*) FROM merchant_account WHERE id=%s'),
                ('product', core['PRODUCT_DB_PASSWORD'], 'roamly_product',
                 'SELECT COUNT(*) FROM voucher_product WHERE id=%s'),
                ('trade', core['TRADE_DB_PASSWORD'], 'roamly_trade',
                 'SELECT COUNT(*) FROM voucher_order WHERE id=%s'),
                ('finance', core['FINANCE_DB_PASSWORD'], 'roamly_finance',
                 'SELECT COUNT(*) FROM fund_ledger_entry WHERE order_id=%s')):
            connection = pymysql.connect(**args, user='roamly_' + name, password=password, database=database)
            with connection.cursor() as cursor:
                cursor.execute(query, (shop_id if name == 'merchant' else product_id if name == 'product' else order_id,))
                fixture_rows[name] = cursor.fetchone()[0]
            connection.close()
    if any(fixture_rows.values()):
        raise AssertionError('Redemption verification fixtures remain')
    checks.append('business fixtures and generated service nonces cleaned')
    return {'checks': checks, 'fixtureRows': fixture_rows}
