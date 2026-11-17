"""Verify merchant voucher off-sale against the real VM services and databases."""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import hashlib
import json
import secrets
import time
import urllib.error
import urllib.request

import pymysql

from remote import HOST, REMOTE_ROOT, execute
from vm_tunnel import container_ip, forward


def request(method, path, body=None, token=None, expected=200, timeout=25, headers=None):
    values = {'Content-Type': 'application/json'}
    if token:
        values['Authorization'] = 'Bearer ' + token
    if headers:
        values.update(headers)
    payload = None if body is None else json.dumps(body).encode()
    call = urllib.request.Request(f'http://{HOST}:18080/api{path}', data=payload,
                                  headers=values, method=method)
    try:
        response = urllib.request.urlopen(call, timeout=timeout)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw, status = response.read(), response.status
    value = json.loads(raw) if raw else None
    if status != expected:
        code = value.get('code') if isinstance(value, dict) else None
        raise AssertionError(f'{method} {path}: expected {expected}, got {status} ({code})')
    return value


def register(phone):
    request('POST', '/v1/merchant/auth/sms-codes',
            {'phone': phone, 'scene': 'REGISTRATION'}, expected=204)
    session = request('POST', '/v1/merchant/auth/registrations', {
        'phone': phone, 'code': '123456', 'password': 'Roamly123',
        'confirmPassword': 'Roamly123'})['data']
    current = request('GET', '/v1/merchant/auth/me', token=session['accessToken'])['data']
    return int(current['id']), session['accessToken']


def wait_for(query, predicate, label, timeout=90):
    deadline, last = time.monotonic() + timeout, None
    while time.monotonic() < deadline:
        last = query()
        if predicate(last):
            return last
        time.sleep(.5)
    raise AssertionError(f'{label}; last={last!r}')


def fingerprint(product_id, version, reason):
    base = hashlib.sha256(f'{product_id}:{version}'.encode()).hexdigest()
    return hashlib.sha256(f'{base}|OFF_SALE|{reason or ""}'.encode()).hexdigest()


def verify_refs(document):
    schemas = document.get('components', {}).get('schemas', {})
    missing = []

    def walk(value):
        if isinstance(value, dict):
            reference = value.get('$ref')
            if reference and reference.startswith('#/components/schemas/'):
                name = reference.rsplit('/', 1)[-1]
                if name not in schemas:
                    missing.append(name)
            for nested in value.values():
                walk(nested)
        elif isinstance(value, list):
            for nested in value:
                walk(nested)

    walk(document)
    if missing:
        raise AssertionError('Missing OpenAPI schema references: ' + ','.join(sorted(set(missing))))


def verify(ssh, release):
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        environment = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    shop_id = 8_760_000_000 + int(suffix)
    other_shop_id = shop_id + 1
    accounts, product_ids, event_ids = {}, [], []
    checks, product_openapi, platform_openapi = [], None, None
    merchant_stopped = platform_stopped = False
    command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port:
        merchant_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_merchant',
            password=environment['MERCHANT_DB_PASSWORD'], database='roamly_merchant', autocommit=True)
        product_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_product',
            password=environment['PRODUCT_DB_PASSWORD'], database='roamly_product', autocommit=True)
        platform_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_platform',
            password=environment['PLATFORM_DB_PASSWORD'], database='roamly_platform', autocommit=True)
        try:
            for name, prefix in {'tenant': '134', 'outsider': '135',
                                 'verifier': '136', 'inactive': '137'}.items():
                accounts[name] = register(prefix + suffix)
            with merchant_db.cursor() as cursor:
                for value, label in ((shop_id, '商品下架验收门店'), (other_shop_id, '下架隔离门店')):
                    cursor.execute('''INSERT INTO shop(id,name,type_id,city_code,images,address,x,y,sold,comments,
                        score,status,source_application_id,business_hours_json,activated_at)
                        VALUES(%s,%s,1,'330100','/shop.png','验收路',120.1,30.2,0,0,50,
                        'ACTIVE',%s,'[]',CURRENT_TIMESTAMP)''', (value, label, value + 100))
                roles = {'tenant': ('TENANT', 'ACTIVE', shop_id),
                         'outsider': ('TENANT', 'ACTIVE', other_shop_id),
                         'verifier': ('VERIFIER', 'ACTIVE', shop_id),
                         'inactive': ('TENANT', 'DISABLED', shop_id)}
                for name, (role, status, target_shop) in roles.items():
                    cursor.execute('''UPDATE merchant_account SET role=%s,status=%s,shop_id=%s,
                        disabled_source=IF(%s='DISABLED','ACCOUNT_GOVERNANCE',NULL),
                        disabled_reason=IF(%s='DISABLED','验收停用账号',NULL),
                        disabled_at=IF(%s='DISABLED',CURRENT_TIMESTAMP,NULL) WHERE id=%s''',
                        (role, status, target_shop, status, status, status, accounts[name][0]))
            tenant = accounts['tenant'][1]

            def merchant_authority_ready():
                try:
                    request('GET', '/v1/merchant/voucher-products?page=1&size=1', token=tenant)
                    return True
                except AssertionError as error:
                    if 'got 503 (MERCHANT_AUTH_SERVICE_UNAVAILABLE)' in str(error):
                        return False
                    raise

            wait_for(merchant_authority_ready, bool,
                     'Product did not discover the authoritative merchant service')

            def create(review='APPROVED', sale='ON_SALE', version=3, target_shop=shop_id):
                with product_db.cursor() as cursor:
                    cursor.execute('''INSERT INTO voucher_product(shop_id,product_type,title,
                        detail_media_ids_json,price_amount,market_amount,merchant_subsidy_amount,
                        platform_discount_amount,face_value_amount,minimum_spend_amount,total_stock,
                        available_stock,sold_count,purchase_limit,usage_rules_json,excluded_dates_json,
                        reservation_required,stackable,refund_anytime,refund_expired,
                        review_status,sale_status,version)
                        VALUES(%s,'CASH',%s,'[]',4200,5000,100,500,5000,5000,100,100,0,1,
                        '[]','[]',0,0,1,1,%s,%s,%s)''',
                        (target_shop, '商品下架验收' + suffix, review, sale, version))
                    product_ids.append(cursor.lastrowid)
                    return cursor.lastrowid

            auth_id = create()
            auth_path = f'/v1/merchant/voucher-products/{auth_id}/off-sale'
            body = {'version': 3, 'reason': '暂停销售'}
            for token, status, code in ((None, 401, 'UNAUTHORIZED'),
                    (accounts['verifier'][1], 403, 'MERCHANT_FORBIDDEN'),
                    (accounts['inactive'][1], 403, 'MERCHANT_ACTIVATION_REQUIRED'),
                    (accounts['outsider'][1], 404, 'VOUCHER_PRODUCT_NOT_FOUND')):
                value = request('POST', auth_path, body, token, status,
                                headers={'Idempotency-Key': 'off-sale-auth-01'})
                if value['code'] != code:
                    raise AssertionError('Off-sale authorization or isolation differs')
            checks.append('401/403 roles, account state and cross-shop 404 enforced')

            malformed = request('POST', '/v1/merchant/voucher-products/not-a-number/off-sale',
                body, tenant, 400, headers={'Idempotency-Key': 'off-sale-invalid'})
            short_key = request('POST', auth_path, body, tenant, 400,
                                headers={'Idempotency-Key': 'short'})
            missing_version = request('POST', auth_path, {'reason': '暂停销售'}, tenant, 400,
                                      headers={'Idempotency-Key': 'off-sale-invalid'})
            long_reason = request('POST', auth_path, {'version': 3, 'reason': '原' * 501}, tenant, 400,
                                  headers={'Idempotency-Key': 'off-sale-invalid'})
            missing = request('POST', '/v1/merchant/voucher-products/9223372036854775807/off-sale',
                {'version': 0}, tenant, 404, headers={'Idempotency-Key': 'off-sale-missing'})
            if malformed['code'] != 'INVALID_ID' or short_key['code'] != 'VALIDATION_FAILED' \
                    or missing_version['code'] != 'VALIDATION_FAILED' \
                    or long_reason['code'] != 'VALIDATION_FAILED' \
                    or missing['code'] != 'VOUCHER_PRODUCT_NOT_FOUND':
                raise AssertionError('Off-sale validation or missing-product errors differ')
            checks.append('ID, idempotency key, required version and 500-character reason validated')

            stale_id = create(sale='SCHEDULED')
            stale_path = f'/v1/merchant/voucher-products/{stale_id}/off-sale'
            stale = request('POST', stale_path, {'version': 2}, tenant, 409,
                            headers={'Idempotency-Key': 'off-sale-stale'})
            if stale['code'] != 'VOUCHER_PRODUCT_VERSION_CONFLICT':
                raise AssertionError('Off-sale version conflict differs')
            with product_db.cursor() as cursor:
                cursor.execute('SELECT sale_status,version FROM voucher_product WHERE id=%s', (stale_id,))
                if cursor.fetchone() != ('SCHEDULED', 3):
                    raise AssertionError('Stale off-sale changed product')
            checks.append('stale version rejected without product write')

            draft_id = create(review='DRAFT', sale=None, version=0)
            ended_id = create(sale='ENDED', version=0)
            for target in (draft_id, ended_id):
                value = request('POST', f'/v1/merchant/voucher-products/{target}/off-sale',
                    {'version': 0}, tenant, 409, headers={'Idempotency-Key': 'off-sale-state-' + suffix})
                if value['code'] != 'VOUCHER_PRODUCT_STATE_CONFLICT':
                    raise AssertionError('Off-sale state conflict differs')
            checks.append('non-approved and terminal sale states rejected')

            accepted = []
            for sale, reason in ((None, None), ('ON_SALE', '原' * 500), ('SCHEDULED', '   ')):
                target = create(sale=sale)
                key = 'off-sale-' + str(target)
                value = request('POST', f'/v1/merchant/voucher-products/{target}/off-sale',
                    {'version': 3, 'reason': reason}, tenant, 200,
                    headers={'Idempotency-Key': key})['data']
                normalized = None if reason is None else reason.strip()
                if value['id'] != str(target) or value['reviewStatus'] != 'APPROVED' \
                        or value['saleStatus'] != 'OFF_SALE' or value['version'] != 4:
                    raise AssertionError('Off-sale response differs')
                with product_db.cursor() as cursor:
                    cursor.execute('''SELECT sale_status,review_idempotency_key,
                        review_request_fingerprint,version FROM voucher_product WHERE id=%s''', (target,))
                    row = cursor.fetchone()
                    if row != ('OFF_SALE', key, fingerprint(target, 3, normalized), 4) \
                            or len(row[2]) != 64:
                        raise AssertionError('Off-sale database facts or bounded fingerprint differ')
                    cursor.execute('''SELECT event_id,JSON_TYPE(JSON_EXTRACT(payload,'$.reason')),
                        JSON_UNQUOTE(JSON_EXTRACT(payload,'$.reason'))
                        FROM event_outbox WHERE aggregate_type='VoucherProduct' AND aggregate_id=%s
                        AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.action'))='MERCHANT_VOUCHER_OFF_SALE' ''',
                        (str(target),))
                    events = cursor.fetchall()
                    expected_type = 'NULL' if normalized is None else 'STRING'
                    expected_value = 'null' if normalized is None else normalized
                    if len(events) != 1 or events[0][1:] != (expected_type, expected_value):
                        raise AssertionError('Off-sale audit reason differs')
                    event_ids.append(events[0][0])
                accepted.append((target, key, normalized))
            checks.append('null, ON_SALE and SCHEDULED states plus null, 500-character and blank reasons aligned')

            replay_id, replay_key, replay_reason = accepted[1]
            replay_path = f'/v1/merchant/voucher-products/{replay_id}/off-sale'
            replay = request('POST', replay_path, {'version': 3, 'reason': replay_reason}, tenant, 200,
                             headers={'Idempotency-Key': replay_key})['data']
            if replay['version'] != 4 or replay['saleStatus'] != 'OFF_SALE':
                raise AssertionError('Off-sale replay differs')
            for key, version, reason in ((replay_key, 3, '变更原因'),
                                         ('off-sale-other-' + suffix, 3, replay_reason),
                                         (replay_key, 4, replay_reason)):
                value = request('POST', replay_path, {'version': version, 'reason': reason}, tenant, 409,
                                headers={'Idempotency-Key': key})
                if value['code'] != 'VOUCHER_PRODUCT_IDEMPOTENCY_CONFLICT':
                    raise AssertionError('Off-sale idempotency conflict differs')
            checks.append('same command replays while key, reason or source version changes conflict')

            concurrent_id = create(sale='ON_SALE', version=0)
            concurrent_path = f'/v1/merchant/voucher-products/{concurrent_id}/off-sale'
            concurrent_key = 'off-sale-concurrent-' + suffix

            def off_sale_once(_):
                return request('POST', concurrent_path, {'version': 0, 'reason': '并发下架'}, tenant, 200,
                               headers={'Idempotency-Key': concurrent_key})['data']

            with ThreadPoolExecutor(max_workers=2) as pool:
                values = list(pool.map(off_sale_once, range(2)))
            if any(value['saleStatus'] != 'OFF_SALE' or value['version'] != 1 for value in values):
                raise AssertionError('Concurrent off-sale response differs')
            with product_db.cursor() as cursor:
                cursor.execute('''SELECT sale_status,version,review_idempotency_key
                    FROM voucher_product WHERE id=%s''', (concurrent_id,))
                if cursor.fetchone() != ('OFF_SALE', 1, concurrent_key):
                    raise AssertionError('Concurrent off-sale fact differs')
                cursor.execute('''SELECT event_id FROM event_outbox WHERE aggregate_type='VoucherProduct'
                    AND aggregate_id=%s AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.action'))=
                    'MERCHANT_VOUCHER_OFF_SALE' ''', (str(concurrent_id),))
                events = cursor.fetchall()
                if len(events) != 1:
                    raise AssertionError('Concurrent off-sale produced duplicate audit facts')
                event_ids.append(events[0][0])
            checks.append('same-key concurrency yields one OFF_SALE fact and one audit Outbox event')

            outage_id = create(sale='ON_SALE', version=0)
            if execute(ssh, 'docker stop --time 20 roamly-cloud-merchant-1'):
                raise RuntimeError('Could not stop merchant')
            merchant_stopped = True
            failed = request('POST', f'/v1/merchant/voucher-products/{outage_id}/off-sale',
                {'version': 0}, tenant, 503, timeout=35,
                headers={'Idempotency-Key': 'off-sale-merchant-outage'})
            if failed['code'] != 'MERCHANT_AUTH_SERVICE_UNAVAILABLE':
                raise AssertionError('Merchant outage error differs')
            with product_db.cursor() as cursor:
                cursor.execute('SELECT sale_status,version FROM voucher_product WHERE id=%s', (outage_id,))
                if cursor.fetchone() != ('ON_SALE', 0):
                    raise AssertionError('Merchant outage allowed off-sale write')
            if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 180 merchant'):
                raise RuntimeError('Could not restore merchant')
            merchant_stopped = False
            checks.append('merchant authority outage fails closed without product write')

            platform_outage_id = create(sale='ON_SALE', version=0)
            if execute(ssh, 'docker stop --time 20 roamly-cloud-platform-1'):
                raise RuntimeError('Could not stop platform')
            platform_stopped = True
            value = request('POST', f'/v1/merchant/voucher-products/{platform_outage_id}/off-sale',
                {'version': 0, 'reason': '平台离线'}, tenant, 200,
                headers={'Idempotency-Key': 'off-sale-platform-' + suffix})['data']
            if value['saleStatus'] != 'OFF_SALE' or value['version'] != 1:
                raise AssertionError('Platform outage changed off-sale result')
            with product_db.cursor() as cursor:
                cursor.execute('''SELECT event_id FROM event_outbox WHERE aggregate_type='VoucherProduct'
                    AND aggregate_id=%s AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.action'))=
                    'MERCHANT_VOUCHER_OFF_SALE' ''', (str(platform_outage_id),))
                rows = cursor.fetchall()
                if len(rows) != 1:
                    raise AssertionError('Platform outage audit Outbox differs')
                event_ids.append(rows[0][0])
            if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 180 platform'):
                raise RuntimeError('Could not restore platform')
            platform_stopped = False

            def audit_delivery(event_id, target_id):
                with platform_db.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM event_consumption WHERE consumer_name=%s AND event_id=%s',
                                   ('roamly-platform-audit', event_id))
                    inbox = cursor.fetchone()[0]
                    cursor.execute("SELECT reason FROM operation_audit_log WHERE action="
                                   "'MERCHANT_VOUCHER_OFF_SALE' AND object_type='VOUCHER_PRODUCT' "
                                   "AND object_id=%s", (str(target_id),))
                    return inbox, [row[0] for row in cursor.fetchall()]
            audited = [(value[0], value[2]) for value in accepted] \
                + [(concurrent_id, '并发下架'), (platform_outage_id, '平台离线')]
            for event_id, (target_id, reason) in zip(event_ids[-len(audited):], audited):
                wait_for(lambda e=event_id, p=target_id: audit_delivery(e, p),
                         lambda value, expected=reason: value == (1, [expected]),
                         'Off-sale audit did not reach platform with the original reason')
            checks.append('platform outage does not roll back product and RocketMQ audit recovers exactly once')

            with forward(ssh, container_ip(ssh, 'roamly-cloud-product-1'), 8080) as product_port:
                with urllib.request.urlopen(f'http://127.0.0.1:{product_port}/v3/api-docs',
                                            timeout=20) as response:
                    product_openapi = json.loads(response.read())
                with urllib.request.urlopen(f'http://127.0.0.1:{product_port}/doc.html',
                                            timeout=20) as response:
                    if response.status != 200:
                        raise AssertionError('Knife4j document is unavailable')
                try:
                    urllib.request.urlopen(f'http://127.0.0.1:{product_port}/swagger-ui.html', timeout=20)
                    raise AssertionError('Non-target Swagger UI remains enabled')
                except urllib.error.HTTPError as error:
                    if error.code != 404:
                        raise
            with forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080) as platform_port:
                with urllib.request.urlopen(f'http://127.0.0.1:{platform_port}/v3/api-docs',
                                            timeout=20) as response:
                    platform_openapi = json.loads(response.read())
            verify_refs(product_openapi)
            operation = product_openapi['paths'][
                '/v1/merchant/voucher-products/{productId}/off-sale']['post']
            if operation['operationId'] != 'offSaleMerchantVoucherProduct' \
                    or operation.get('security') != [{'BearerAuth': []}]:
                raise AssertionError('Off-sale OpenAPI operation differs')
            if any(code not in operation['responses']
                   for code in ('200', '400', '401', '403', '404', '409', '500', '503')):
                raise AssertionError('Off-sale OpenAPI responses differ')
            header = next((value for value in operation['parameters']
                           if value.get('name') == 'Idempotency-Key'), None)
            if header is None or not header.get('required') \
                    or header['schema'].get('pattern') != '[A-Za-z0-9._:-]{8,128}':
                raise AssertionError('Off-sale idempotency header OpenAPI differs')
            schema = product_openapi['components']['schemas']['MerchantVoucherProductOffSaleDTO']
            if 'version' not in schema.get('required', []) \
                    or schema['properties']['version'].get('minimum') != 0 \
                    or schema['properties']['reason'].get('maxLength') != 500:
                raise AssertionError('Off-sale request schema differs')
            request('POST', '/internal/v1/voucher-products/1/off-sale', {}, expected=404)
            checks.append('actual OpenAPI, Knife4j, disabled Swagger UI and Gateway internal isolation verified')

            with product_db.cursor() as cursor:
                cursor.execute('SELECT version,success FROM flyway_schema_history ORDER BY installed_rank')
                if [(str(v), bool(ok)) for v, ok in cursor.fetchall()] != [('1', True), ('2', True)]:
                    raise AssertionError('Product Flyway history differs')
            with platform_db.cursor() as cursor:
                cursor.execute('SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1')
                if cursor.fetchone()[0] != 6:
                    raise AssertionError('Platform Flyway history differs')
            checks.append('product V1/V2 and platform V6 remain unchanged')
        finally:
            if merchant_stopped:
                execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 180 merchant')
            if platform_stopped:
                execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 180 platform')
            for _, token in accounts.values():
                try:
                    request('POST', '/v1/merchant/auth/logout', token=token, expected=204)
                except Exception:
                    pass
            if product_ids:
                with product_db.cursor() as cursor:
                    cursor.execute("SELECT event_id FROM event_outbox WHERE aggregate_type='VoucherProduct' "
                                   "AND aggregate_id IN %s", (tuple(str(v) for v in product_ids),))
                    event_ids[:] = list(dict.fromkeys(event_ids + [row[0] for row in cursor.fetchall()]))
            with platform_db.cursor() as cursor:
                if event_ids:
                    cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-product' "
                                   "AND command_type='AUDIT_APPEND' AND idempotency_key IN %s", (tuple(event_ids),))
                    cursor.execute("DELETE FROM event_consumption WHERE consumer_name='roamly-platform-audit' "
                                   "AND event_id IN %s", (tuple(event_ids),))
                if product_ids:
                    cursor.execute("DELETE FROM operation_audit_log WHERE action IN "
                                   "('MERCHANT_VOUCHER_DRAFT_CREATED','MERCHANT_VOUCHER_OFF_SALE') "
                                   "AND object_type='VOUCHER_PRODUCT' AND object_id IN %s",
                                   (tuple(str(v) for v in product_ids),))
            with product_db.cursor() as cursor:
                if product_ids:
                    cursor.execute("DELETE FROM event_outbox WHERE aggregate_type='VoucherProduct' "
                                   "AND aggregate_id IN %s", (tuple(str(v) for v in product_ids),))
                    for table in ('voucher_package_item', 'voucher_product_detail', 'voucher_product_tag',
                                  'voucher_product_cash_rule', 'voucher_product_discount_rule',
                                  'voucher_product_multi_use_rule'):
                        cursor.execute(f'DELETE FROM {table} WHERE product_id IN %s', (tuple(product_ids),))
                    cursor.execute('DELETE FROM voucher_product WHERE id IN %s', (tuple(product_ids),))
            with merchant_db.cursor() as cursor:
                if accounts:
                    cursor.execute('DELETE FROM merchant_account WHERE id IN %s',
                                   (tuple(value[0] for value in accounts.values()),))
                cursor.execute('DELETE FROM shop WHERE id IN (%s,%s)', (shop_id, other_shop_id))
            merchant_db.close(); product_db.close(); platform_db.close()
    checks.append('merchant, product and platform fixtures cleaned')
    return {'checks': checks, 'openapi': product_openapi, 'platformOpenapi': platform_openapi,
            'productCount': len(product_ids), 'eventCount': len(event_ids),
            'verifiedAt': datetime.now(timezone.utc).isoformat()}
