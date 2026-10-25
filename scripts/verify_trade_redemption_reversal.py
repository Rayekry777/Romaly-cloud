"""Verify redemption reversal, inverse ledger and Seata rollback on the authorized VM."""
from datetime import datetime
import json
import secrets
import time
import urllib.error
import urllib.request

import pymysql

from remote import HOST, REMOTE_ROOT
from vm_tunnel import container_ip, forward


PASSWORD = 'Roamly123'
PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'


def request(method, path, body=None, token=None, key=None, expected=200, timeout=45):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    if key:
        headers['Idempotency-Key'] = key
    payload = None if body is None else json.dumps(body, ensure_ascii=False).encode()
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
    base = 8_980_000_000 + int(suffix)
    shop_id, tenant_id, verifier_id = base, base + 1, base + 2
    order_id = base + 10
    voucher_ids = {name: base + 20 + index for index, name in enumerate(
        ('single', 'multi', 'settled', 'refund', 'rollback', 'outage'))}
    redemption_ids = {name: base + 40 + index for index, name in enumerate(
        ('single', 'multi_first', 'multi', 'settled', 'refund', 'rollback', 'outage'))}
    ledger_ids = {}
    next_ledger = base + 100
    for name in ('single', 'multi', 'settled', 'refund', 'rollback', 'outage'):
        ledger_ids[name] = (next_ledger, next_ledger + 1)
        next_ledger += 2
    refund_id, refund_item_id = base + 130, base + 131
    batch_id, settlement_item_id = base + 140, base + 141
    trigger = 'verify_reversal_outbox_' + suffix
    trigger_created = False
    tenant_token = verifier_token = None
    checks = []
    before_nonces = {}

    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-trade-1'), 8080) as trade_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-finance-1'), 8080) as finance_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True)
        merchant = pymysql.connect(**args, user='roamly_merchant',
            password=core['MERCHANT_DB_PASSWORD'], database='roamly_merchant')
        trade = pymysql.connect(**args, user='roamly_trade',
            password=core['TRADE_DB_PASSWORD'], database='roamly_trade')
        finance = pymysql.connect(**args, user='roamly_finance',
            password=core['FINANCE_DB_PASSWORD'], database='roamly_finance')
        root = pymysql.connect(**args, user='root', password=core['MYSQL_ROOT_PASSWORD'])
        try:
            for name, connection in (('merchant', merchant), ('finance', finance)):
                with connection.cursor() as cursor:
                    cursor.execute("SELECT idempotency_key FROM command_deduplication "
                                   "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                    before_nonces[name] = {row[0] for row in cursor.fetchall()}
            with merchant.cursor() as cursor:
                cursor.execute('''INSERT INTO shop(id,name,type_id,address,x,y,sold,comments,score,status,
                    source_application_id,business_hours_json,activated_at)
                    VALUES(%s,'核销撤销验收门店',1,'测试路4号',120.1,30.2,0,0,50,'ACTIVE',%s,'{}',NOW())''',
                    (shop_id, shop_id))
                cursor.execute('''INSERT INTO merchant_account(id,phone,password_hash,nickname,role,status,shop_id,version)
                    VALUES(%s,%s,%s,'店主小王','TENANT','ACTIVE',%s,0)''',
                    (tenant_id, '131' + suffix, PASSWORD_HASH, shop_id))
                cursor.execute('''INSERT INTO merchant_account(id,phone,password_hash,nickname,role,status,shop_id,version)
                    VALUES(%s,%s,%s,'核销员小李','VERIFIER','ACTIVE',%s,0)''',
                    (verifier_id, '132' + suffix, PASSWORD_HASH, shop_id))
            tenant_token = request('POST', '/v1/merchant/auth/password-sessions',
                {'phone': '131' + suffix, 'password': PASSWORD})['data']['accessToken']
            verifier_token = request('POST', '/v1/merchant/auth/password-sessions',
                {'phone': '132' + suffix, 'password': PASSWORD})['data']['accessToken']

            with trade.cursor() as cursor:
                cursor.execute('''INSERT INTO voucher_order(id,user_id,product_id,shop_id,product_title,
                    unit_price,quantity,total_amount,merchant_subsidy_amount,platform_discount_amount,
                    pay_amount,order_source,deal_channel,status,idempotency_key,request_fingerprint,pay_time)
                    VALUES(%s,1,%s,%s,'核销撤销验收商品',1000,6,6000,600,1200,4200,'ROAMLY','DIRECT',
                    'PAID',%s,%s,NOW())''', (order_id, base + 9, shop_id,
                    'reversal-order-' + suffix, 'e' * 64))
                for sequence, name in enumerate(voucher_ids, 1):
                    total = 3 if name == 'multi' else 1
                    remaining = 1 if name == 'multi' else 0
                    status = 'PARTIALLY_USED' if name == 'multi' else 'USED'
                    code = f'{sequence}{suffix}903'
                    cursor.execute('''INSERT INTO user_voucher(id,user_id,order_id,sequence_no,product_id,
                        shop_id,voucher_code,voucher_code_last4,total_use_count,remaining_use_count,
                        sale_amount,merchant_subsidy_amount,platform_discount_amount,customer_paid_amount,
                        status,valid_begin_time,expire_time,use_time)
                        VALUES(%s,1,%s,%s,%s,%s,%s,%s,%s,%s,1000,100,200,700,%s,
                        DATE_SUB(NOW(),INTERVAL 1 DAY),DATE_ADD(NOW(),INTERVAL 1 DAY),NOW())''',
                        (voucher_ids[name], order_id, sequence, base + 9, shop_id, code, code[-4:],
                         total, remaining, status))

                def redemption(redemption_id, voucher_id, key, amount=900, fee=45):
                    cursor.execute('''INSERT INTO voucher_redemption(id,voucher_id,order_id,product_id,
                        shop_id,merchant_account_id,product_title,shop_name,operator_name,
                        redemption_method,status,sale_amount,merchant_subsidy_amount,
                        platform_discount_amount,customer_paid_amount,service_fee_base_amount,
                        service_fee_rate_bps,service_fee_amount,estimated_income_amount,
                        idempotency_key,redeemed_time)
                        VALUES(%s,%s,%s,%s,%s,%s,'核销撤销验收商品','核销撤销验收门店','核销员小李',
                        'MANUAL_CODE','SUCCEEDED',1000,100,200,700,900,500,%s,%s,%s,NOW())''',
                        (redemption_id, voucher_id, order_id, base + 9, shop_id, verifier_id,
                         fee, amount - fee, key))

                redemption(redemption_ids['single'], voucher_ids['single'], 'seed-single-' + suffix)
                redemption(redemption_ids['multi_first'], voucher_ids['multi'], 'seed-multi-1-' + suffix,
                           299, 15)
                redemption(redemption_ids['multi'], voucher_ids['multi'], 'seed-multi-2-' + suffix,
                           299, 15)
                for name in ('settled', 'refund', 'rollback', 'outage'):
                    redemption(redemption_ids[name], voucher_ids[name], 'seed-' + name + '-' + suffix)

            with finance.cursor() as cursor:
                for name in ('single', 'multi', 'settled', 'refund', 'rollback', 'outage'):
                    redemption_id = redemption_ids[name]
                    voucher_id = voucher_ids[name]
                    recognized, fee = ledger_ids[name]
                    amount = 299 if name == 'multi' else 900
                    service_fee = 15 if name == 'multi' else 45
                    cursor.execute('''INSERT INTO fund_ledger_entry(id,shop_id,order_id,voucher_id,
                        business_event_id,entry_type,account_side,amount,commission_rate_bps,
                        service_fee_base_amount,occurred_time)
                        VALUES(%s,%s,%s,%s,%s,'REDEMPTION_RECOGNIZED','CREDIT',%s,500,900,NOW())''',
                        (recognized, shop_id, order_id, voucher_id,
                         'REDEMPTION-' + str(redemption_id), amount))
                    cursor.execute('''INSERT INTO fund_ledger_entry(id,shop_id,order_id,voucher_id,
                        business_event_id,entry_type,account_side,amount,commission_rate_bps,
                        service_fee_base_amount,occurred_time)
                        VALUES(%s,%s,%s,%s,%s,'SERVICE_FEE_RECOGNIZED','DEBIT',%s,500,900,NOW())''',
                        (fee, shop_id, order_id, voucher_id,
                         'REDEMPTION-' + str(redemption_id), service_fee))
                cursor.execute('''INSERT INTO settlement_batch(id,shop_id,settlement_date,status,total_amount)
                    VALUES(%s,%s,CURRENT_DATE,'SUCCEEDED',900)''', (batch_id, shop_id))
                cursor.execute('''INSERT INTO settlement_item(id,batch_id,ledger_entry_id,amount)
                    VALUES(%s,%s,%s,900)''',
                    (settlement_item_id, batch_id, ledger_ids['settled'][0]))
                cursor.execute('''INSERT INTO voucher_refund(id,voucher_id,order_id,user_id,shop_id,
                    source,amount,status,decision_status,execution_status,idempotency_key)
                    VALUES(%s,%s,%s,1,%s,'CONSUMER',700,'PROCESSING','AUTO_APPROVED',
                    'WAITING_EXECUTION',%s)''',
                    (refund_id, voucher_ids['refund'], order_id, shop_id, 'refund-' + suffix))
                cursor.execute('''INSERT INTO voucher_refund_item(id,refund_id,voucher_id,redeemed,
                    sale_amount,customer_paid_amount,platform_subsidy_amount,merchant_subsidy_amount,
                    service_fee_amount,refundable_amount,status)
                    VALUES(%s,%s,%s,1,1000,700,200,100,45,700,'PENDING')''',
                    (refund_item_id, refund_id, voucher_ids['refund']))

            def reverse(name, token=tenant_token, key_prefix='reverse', expected=200):
                return request('POST', f'/v1/merchant/redemptions/{redemption_ids[name]}/reversal',
                    {'reason': '顾客确认撤销'}, token, f'{key_prefix}-{name}-{suffix}', expected)

            denied = reverse('single', verifier_token, 'verifier', 403)
            if denied.get('code') != 'REDEMPTION_REVERSAL_FORBIDDEN':
                raise AssertionError('Verifier reversal permission differs')
            checks.append('verifier is forbidden before any business write')

            single = reverse('single')['data']
            if single['status'] != 'REVERSED' or single['statusLabel'] != '核销已撤销' \
                    or single['remainingUseCount'] != 1 \
                    or single['voucherCode'] != f'1{suffix}903' \
                    or single['canReverse']:
                raise AssertionError('Single-use reversal response differs')
            replay = reverse('single', key_prefix='different-key')['data']
            if replay != single:
                raise AssertionError('Reversed replay did not return the current immutable fact')
            with trade.cursor() as cursor:
                cursor.execute('SELECT status,remaining_use_count,use_time FROM user_voucher WHERE id=%s',
                               (voucher_ids['single'],))
                single_voucher = cursor.fetchone()
                cursor.execute('SELECT status,reversal_reason,reversed_by_account_id,reversed_time '
                               'FROM voucher_redemption WHERE id=%s', (redemption_ids['single'],))
                single_redemption = cursor.fetchone()
            with finance.cursor() as cursor:
                cursor.execute('''SELECT entry_type,account_side,amount FROM fund_ledger_entry
                    WHERE business_event_id=%s ORDER BY entry_type''',
                    ('REDEMPTION-REVERSAL-' + str(redemption_ids['single']),))
                inverse = cursor.fetchall()
            if single_voucher != ('UNUSED', 1, None) or single_redemption[0:3] != (
                    'REVERSED', '顾客确认撤销', tenant_id) or single_redemption[3] is None \
                    or inverse != (('REDEMPTION_REVERSED', 'DEBIT', -900),
                                   ('SERVICE_FEE_REVERSED', 'CREDIT', 45)):
                raise AssertionError('Single-use facts or inverse ledger differ')
            checks.append('single-use restore, immutable inverse ledger and replay')

            multi = reverse('multi')['data']
            with trade.cursor() as cursor:
                cursor.execute('SELECT status,remaining_use_count,use_time FROM user_voucher WHERE id=%s',
                               (voucher_ids['multi'],))
                multi_state = cursor.fetchone()
                cursor.execute("SELECT aggregate_version FROM event_outbox WHERE event_type="
                    "'VoucherRedemptionReversed' AND aggregate_id=%s", (str(voucher_ids['multi']),))
                multi_version = cursor.fetchone()
            if multi['remainingUseCount'] != 2 or multi_state != ('PARTIALLY_USED', 2, None) \
                    or multi_version != (3,):
                raise AssertionError('Multi-use restore or permanent-fact event version differs')
            checks.append('multi-use restores one count and emits aggregate version three')

            settled = reverse('settled', expected=409)
            refund = reverse('refund', expected=409)
            if settled.get('code') != 'REDEMPTION_ALREADY_SETTLED' \
                    or refund.get('code') != 'REDEMPTION_REFUND_CONFLICT':
                raise AssertionError('Settlement or refund reversal gate differs')
            checks.append('settled and refunding redemptions fail closed')

            with root.cursor() as cursor:
                cursor.execute('USE roamly_trade')
                cursor.execute(f'''CREATE TRIGGER `{trigger}` BEFORE INSERT ON event_outbox FOR EACH ROW
                    BEGIN IF NEW.aggregate_id='{voucher_ids['rollback']}'
                    AND NEW.event_type='VoucherRedemptionReversed' THEN
                    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='verification rollback'; END IF; END''')
                trigger_created = True
            rolled = reverse('rollback', expected=500)
            if rolled.get('code') != 'INTERNAL_ERROR':
                raise AssertionError('Injected final trade failure did not return controlled error')
            deadline = time.monotonic() + 35
            while True:
                with finance.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM fund_ledger_entry WHERE business_event_id=%s',
                        ('REDEMPTION-REVERSAL-' + str(redemption_ids['rollback']),))
                    rollback_ledger_count = cursor.fetchone()[0]
                if rollback_ledger_count == 0 or time.monotonic() >= deadline:
                    break
                time.sleep(1)
            with trade.cursor() as cursor:
                cursor.execute('SELECT status FROM voucher_redemption WHERE id=%s',
                               (redemption_ids['rollback'],))
                rollback_redemption = cursor.fetchone()
                cursor.execute('SELECT status,remaining_use_count FROM user_voucher WHERE id=%s',
                               (voucher_ids['rollback'],))
                rollback_voucher = cursor.fetchone()
            if rollback_ledger_count or rollback_redemption != ('SUCCEEDED',) \
                    or rollback_voucher != ('USED', 0):
                raise AssertionError('Injected reversal failure was not globally rolled back')
            with root.cursor() as cursor:
                cursor.execute(f'DROP TRIGGER IF EXISTS roamly_trade.`{trigger}`')
                trigger_created = False
            recovered = reverse('rollback')['data']
            if recovered['status'] != 'REVERSED':
                raise AssertionError('Rolled-back reversal did not recover with the same public key')
            checks.append('final trade failure rolls back finance/trade and same request recovers')

            capture(ssh, 'docker stop -t 20 roamly-cloud-finance-1')
            unavailable = reverse('outage', expected=503)
            if unavailable.get('code') != 'FINANCE_AUTHORITY_UNAVAILABLE':
                raise AssertionError('Finance outage did not fail closed')
            with trade.cursor() as cursor:
                cursor.execute('SELECT status FROM voucher_redemption WHERE id=%s',
                               (redemption_ids['outage'],))
                if cursor.fetchone() != ('SUCCEEDED',):
                    raise AssertionError('Finance outage changed trade state')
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
            if reverse('outage')['data']['status'] != 'REVERSED':
                raise AssertionError('Finance outage retry did not recover')
            checks.append('finance outage leaves trade unchanged and retry recovers')

            trade_api, finance_api = openapi(trade_port), openapi(finance_port)
            verify_refs(trade_api)
            verify_refs(finance_api)
            public_path = '/v1/merchant/redemptions/{id}/reversal'
            internal_path = '/internal/v1/redemptions/reversals'
            public = trade_api.get('paths', {}).get(public_path, {}).get('post', {})
            internal = finance_api.get('paths', {}).get(internal_path, {}).get('post', {})
            schemas = finance_api.get('components', {}).get('schemas', {})
            if public.get('operationId') != 'reverseMerchantRedemption' or not internal \
                    or 'RedemptionReversalCommand' not in schemas \
                    or 'RedemptionReversalReceipt' not in schemas:
                raise AssertionError('Deployed reversal OpenAPI differs')
            for port in (trade_port, finance_port):
                try:
                    urllib.request.urlopen(f'http://127.0.0.1:{port}/doc.html', timeout=20).read(64)
                except urllib.error.HTTPError as error:
                    raise AssertionError('Knife4j unavailable') from error
            request('POST', internal_path, {}, None, 'internal-denied-' + suffix, 404)
            checks.append('actual OpenAPI, Knife4j and Gateway internal isolation')

            with root.cursor() as cursor:
                cursor.execute("SELECT version FROM roamly_trade.flyway_schema_history "
                               "WHERE success=1 ORDER BY installed_rank DESC LIMIT 1")
                trade_version = cursor.fetchone()[0]
                cursor.execute("SELECT version FROM roamly_finance.flyway_schema_history "
                               "WHERE success=1 ORDER BY installed_rank DESC LIMIT 1")
                finance_version = cursor.fetchone()[0]
            if trade_version != '4' or finance_version != '3':
                raise AssertionError('Reversal unexpectedly changed Flyway versions')
            checks.append('trade V4 and finance V3 unchanged')

            def seata_counts():
                with root.cursor() as cursor:
                    counts = {}
                    for database in ('roamly_trade', 'roamly_finance'):
                        cursor.execute('SELECT COUNT(*) FROM ' + database + '.undo_log')
                        counts[database + '.undo_log'] = cursor.fetchone()[0]
                    for table in ('global_table', 'branch_table', 'lock_table'):
                        cursor.execute('SELECT COUNT(*) FROM roamly_seata.' + table)
                        counts['roamly_seata.' + table] = cursor.fetchone()[0]
                return counts

            deadline = time.monotonic() + 120
            counts = seata_counts()
            while any(counts.values()) and time.monotonic() < deadline:
                time.sleep(1)
                counts = seata_counts()
            if any(counts.values()):
                raise AssertionError('Seata retained reversal transaction rows: '
                                     + json.dumps(counts, sort_keys=True))
            checks.append('Seata undo and coordinator rows clean after commit and rollback')
        finally:
            try:
                if capture(ssh, "docker inspect roamly-cloud-finance-1 --format '{{.State.Running}}'") != 'true':
                    capture(ssh, 'docker start roamly-cloud-finance-1')
            except Exception:
                pass
            if trigger_created:
                try:
                    with root.cursor() as cursor:
                        cursor.execute(f'DROP TRIGGER IF EXISTS roamly_trade.`{trigger}`')
                except Exception:
                    pass
            for token in (tenant_token, verifier_token):
                if token:
                    try:
                        request('DELETE', '/v1/merchant/auth/session', token=token, expected=204)
                    except Exception:
                        pass
            with finance.cursor() as cursor:
                cursor.execute('DELETE FROM settlement_item WHERE id=%s', (settlement_item_id,))
                cursor.execute('DELETE FROM settlement_batch WHERE id=%s', (batch_id,))
                cursor.execute('DELETE FROM voucher_refund_item WHERE id=%s', (refund_item_id,))
                cursor.execute('DELETE FROM voucher_refund WHERE id=%s', (refund_id,))
                keys = tuple('reversal:' + str(value) for value in redemption_ids.values())
                placeholders = ','.join(['%s'] * len(keys))
                cursor.execute(f"DELETE FROM command_deduplication WHERE caller_service='roamly-trade' "
                    f"AND command_type='REDEMPTION_REVERSE' AND idempotency_key IN ({placeholders})", keys)
                cursor.execute('DELETE FROM fund_ledger_entry WHERE order_id=%s', (order_id,))
            with trade.cursor() as cursor:
                aggregate_ids = tuple(str(value) for value in (*voucher_ids.values(), *redemption_ids.values()))
                placeholders = ','.join(['%s'] * len(aggregate_ids))
                cursor.execute(f'DELETE FROM event_outbox WHERE aggregate_id IN ({placeholders})', aggregate_ids)
                cursor.execute('DELETE FROM voucher_redemption WHERE shop_id=%s', (shop_id,))
                cursor.execute('DELETE FROM user_voucher WHERE order_id=%s', (order_id,))
                cursor.execute('DELETE FROM voucher_order WHERE id=%s', (order_id,))
            with merchant.cursor() as cursor:
                cursor.execute('DELETE FROM merchant_account WHERE id IN (%s,%s)',
                               (tenant_id, verifier_id))
                cursor.execute('DELETE FROM shop WHERE id=%s', (shop_id,))
            for name, connection in (('merchant', merchant), ('finance', finance)):
                with connection.cursor() as cursor:
                    cursor.execute("SELECT idempotency_key FROM command_deduplication "
                                   "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                    added = {row[0] for row in cursor.fetchall()} - before_nonces.get(name, set())
                    if added:
                        placeholders = ','.join(['%s'] * len(added))
                        cursor.execute(f"DELETE FROM command_deduplication WHERE command_type="
                            f"'INTERNAL_REQUEST_NONCE' AND idempotency_key IN ({placeholders})", tuple(added))
            for connection in (merchant, trade, finance, root):
                connection.close()

    fixture_rows = {}
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True)
        for name, password, database, query, value in (
                ('merchant', core['MERCHANT_DB_PASSWORD'], 'roamly_merchant',
                 'SELECT COUNT(*) FROM merchant_account WHERE shop_id=%s', shop_id),
                ('trade', core['TRADE_DB_PASSWORD'], 'roamly_trade',
                 'SELECT COUNT(*) FROM voucher_order WHERE id=%s', order_id),
                ('finance', core['FINANCE_DB_PASSWORD'], 'roamly_finance',
                 'SELECT COUNT(*) FROM fund_ledger_entry WHERE order_id=%s', order_id)):
            connection = pymysql.connect(**args, user='roamly_' + name,
                password=password, database=database)
            with connection.cursor() as cursor:
                cursor.execute(query, (value,))
                fixture_rows[name] = cursor.fetchone()[0]
            connection.close()
    if any(fixture_rows.values()):
        raise AssertionError('Reversal verification fixtures remain')
    checks.append('business fixtures and generated service nonces cleaned')
    return {'checks': checks, 'fixtureRows': fixture_rows,
            'verifiedAt': datetime.utcnow().isoformat() + 'Z'}
