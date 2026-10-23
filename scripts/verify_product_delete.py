"""Verify merchant voucher draft deletion against the real VM services and databases."""
from datetime import datetime, timezone
import json
import secrets
import time
import urllib.error
import urllib.request

import pymysql

from remote import HOST, REMOTE_ROOT, execute
from vm_tunnel import container_ip, forward


def request(method, path, body=None, token=None, expected=200, timeout=25):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    payload = None if body is None else json.dumps(body).encode()
    call = urllib.request.Request(f'http://{HOST}:18080/api{path}', data=payload,
                                  headers=headers, method=method)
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


def read_openapi(ssh, container):
    with forward(ssh, container_ip(ssh, container), 8080) as port:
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
        raise AssertionError('Missing OpenAPI schema references: ' + ','.join(sorted(set(missing))))


def verify(ssh, release):
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        environment = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    shop_id = 8_790_000_000 + int(suffix)
    other_shop_id = shop_id + 1
    accounts, product_ids, order_ids, event_ids = {}, [], [], []
    checks = []
    product_openapi = trade_openapi = platform_openapi = None
    trade_stopped = platform_stopped = False
    command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port:
        merchant_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_merchant',
            password=environment['MERCHANT_DB_PASSWORD'], database='roamly_merchant', autocommit=True)
        product_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_product',
            password=environment['PRODUCT_DB_PASSWORD'], database='roamly_product', autocommit=True)
        trade_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_trade',
            password=environment['TRADE_DB_PASSWORD'], database='roamly_trade', autocommit=True)
        platform_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_platform',
            password=environment['PLATFORM_DB_PASSWORD'], database='roamly_platform', autocommit=True)
        try:
            for name, prefix in {'tenant': '134', 'outsider': '135',
                                 'verifier': '136', 'inactive': '137'}.items():
                accounts[name] = register(prefix + suffix)
            with merchant_db.cursor() as cursor:
                for value, label in ((shop_id, '商品删除验收门店'), (other_shop_id, '删除隔离门店')):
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

            def authority_ready():
                try:
                    request('GET', '/v1/merchant/voucher-products?page=1&size=1', token=tenant)
                    return True
                except AssertionError as error:
                    if 'got 503 (MERCHANT_AUTH_SERVICE_UNAVAILABLE)' in str(error):
                        return False
                    raise

            wait_for(authority_ready, bool, 'Product did not discover merchant authority')

            def create(review='DRAFT', submitted=False, target_shop=shop_id, children=False):
                with product_db.cursor() as cursor:
                    cursor.execute('''INSERT INTO voucher_product(shop_id,product_type,title,
                        detail_media_ids_json,price_amount,market_amount,merchant_subsidy_amount,
                        platform_discount_amount,face_value_amount,minimum_spend_amount,total_stock,
                        available_stock,sold_count,purchase_limit,usage_rules_json,excluded_dates_json,
                        reservation_required,stackable,refund_anytime,refund_expired,review_status,
                        sale_status,submitted_at,version)
                        VALUES(%s,'CASH',%s,'[]',4200,5000,100,500,5000,5000,100,100,0,1,
                        '[]','[]',0,0,1,1,%s,NULL,IF(%s,CURRENT_TIMESTAMP,NULL),0)''',
                        (target_shop, '商品删除验收' + suffix, review, submitted))
                    product_id = cursor.lastrowid
                    product_ids.append(product_id)
                    if children:
                        cursor.execute("INSERT INTO voucher_package_item(product_id,name,quantity,unit,sort_order) VALUES(%s,'项目',1,'份',0)", (product_id,))
                        cursor.execute("INSERT INTO voucher_product_detail(product_id,section_type,title,content,sort_order) VALUES(%s,'NOTICE','须知','内容',0)", (product_id,))
                        cursor.execute("INSERT INTO voucher_product_tag(product_id,text,icon_key,sort_order) VALUES(%s,'标签','info',0)", (product_id,))
                        cursor.execute("INSERT INTO voucher_product_cash_rule(product_id,face_value_amount,minimum_spend_amount) VALUES(%s,5000,5000)", (product_id,))
                        cursor.execute("INSERT INTO voucher_product_discount_rule(product_id,discount_text) VALUES(%s,'八折')", (product_id,))
                        cursor.execute("INSERT INTO voucher_product_multi_use_rule(product_id,total_use_count,use_unit) VALUES(%s,3,'次')", (product_id,))
                    return product_id

            auth_id = create()
            path = f'/v1/merchant/voucher-products/{auth_id}'
            for token, status, code in ((None, 401, 'UNAUTHORIZED'),
                    (accounts['verifier'][1], 403, 'MERCHANT_FORBIDDEN'),
                    (accounts['inactive'][1], 403, 'MERCHANT_ACTIVATION_REQUIRED'),
                    (accounts['outsider'][1], 404, 'VOUCHER_PRODUCT_NOT_FOUND')):
                value = request('DELETE', path, token=token, expected=status)
                if value['code'] != code:
                    raise AssertionError('Delete authorization or isolation differs')
            malformed = request('DELETE', '/v1/merchant/voucher-products/not-a-number',
                                token=tenant, expected=400)
            missing = request('DELETE', '/v1/merchant/voucher-products/9223372036854775807',
                              token=tenant, expected=404)
            if malformed['code'] != 'INVALID_ID' or missing['code'] != 'VOUCHER_PRODUCT_NOT_FOUND':
                raise AssertionError('Delete ID validation or missing error differs')
            checks.append('401/403 role and account state, cross-shop 404 and invalid ID enforced')

            for target in (create(review='REJECTED'), create(submitted=True)):
                value = request('DELETE', f'/v1/merchant/voucher-products/{target}',
                                token=tenant, expected=409)
                if value['code'] != 'VOUCHER_PRODUCT_STATE_CONFLICT':
                    raise AssertionError('Delete state conflict differs')
            checks.append('only never-submitted DRAFT products can be deleted')

            ordered_id = create()
            order_id = 7_900_000_000_000 + int(suffix)
            order_ids.append(order_id)
            with trade_db.cursor() as cursor:
                cursor.execute('''INSERT INTO voucher_order(id,user_id,product_id,shop_id,product_title,
                    unit_price,quantity,total_amount,pay_amount,idempotency_key,request_fingerprint)
                    VALUES(%s,1,%s,%s,'已有订单商品',4200,1,4200,4200,%s,%s)''',
                    (order_id, ordered_id, shop_id, 'delete-check-' + suffix, '0' * 64))
            def order_check():
                try:
                    return request('DELETE', f'/v1/merchant/voucher-products/{ordered_id}',
                                   token=tenant, expected=409)
                except AssertionError as error:
                    if 'got 503 (TRADE_SERVICE_UNAVAILABLE)' in str(error):
                        return None
                    raise

            ordered = wait_for(order_check, bool, 'Product did not discover trade order authority')
            if ordered['code'] != 'VOUCHER_PRODUCT_HAS_ORDERS':
                raise AssertionError('Existing-order rejection differs')
            with product_db.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM voucher_product WHERE id=%s', (ordered_id,))
                if cursor.fetchone()[0] != 1:
                    raise AssertionError('Existing-order rejection deleted product')
            checks.append('trade authority blocks deletion whenever an order fact exists')

            outage_id = create()
            if execute(ssh, 'docker stop --time 20 roamly-cloud-trade-1'):
                raise RuntimeError('Could not stop trade')
            trade_stopped = True
            failed = request('DELETE', f'/v1/merchant/voucher-products/{outage_id}',
                             token=tenant, expected=503, timeout=35)
            if failed['code'] != 'TRADE_SERVICE_UNAVAILABLE':
                raise AssertionError('Trade outage error differs')
            with product_db.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM voucher_product WHERE id=%s', (outage_id,))
                if cursor.fetchone()[0] != 1:
                    raise AssertionError('Trade outage allowed delete')
            if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 180 trade'):
                raise RuntimeError('Could not restore trade')
            trade_stopped = False
            checks.append('trade outage fails closed before product and media writes')

            platform_outage_id = create()
            if execute(ssh, 'docker stop --time 20 roamly-cloud-platform-1'):
                raise RuntimeError('Could not stop platform')
            platform_stopped = True
            failed = request('DELETE', f'/v1/merchant/voucher-products/{platform_outage_id}',
                             token=tenant, expected=503, timeout=35)
            if failed['code'] != 'PRODUCT_MEDIA_SERVICE_UNAVAILABLE':
                raise AssertionError('Platform outage error differs')
            with product_db.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM voucher_product WHERE id=%s', (platform_outage_id,))
                if cursor.fetchone()[0] != 1:
                    raise AssertionError('Platform outage allowed delete')
            if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 180 platform'):
                raise RuntimeError('Could not restore platform')
            platform_stopped = False
            if execute(ssh, 'docker restart --timeout 20 roamly-cloud-product-1'):
                raise RuntimeError('Could not restart product after platform recovery')
            if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 180 product'):
                raise RuntimeError('Product did not become healthy after platform recovery')
            checks.append('platform prepare outage fails before product write; product restart refreshes discovery')

            deleted_id = create(children=True)
            def delete_when_platform_ready():
                try:
                    request('DELETE', f'/v1/merchant/voucher-products/{deleted_id}',
                            token=tenant, expected=204)
                    return True
                except AssertionError as error:
                    if 'got 503 (PRODUCT_MEDIA_SERVICE_UNAVAILABLE)' in str(error) \
                            or 'got 503 (PRODUCT_MEDIA_RECOVERY_REQUIRED)' in str(error):
                        return False
                    raise

            wait_for(delete_when_platform_ready, bool,
                     'Product did not rediscover platform media authority')
            with product_db.cursor() as cursor:
                counts = []
                for table in ('voucher_product', 'voucher_package_item', 'voucher_product_detail',
                              'voucher_product_tag', 'voucher_product_cash_rule',
                              'voucher_product_discount_rule', 'voucher_product_multi_use_rule'):
                    cursor.execute(f'SELECT COUNT(*) FROM {table} WHERE '
                                   + ('id=%s' if table == 'voucher_product' else 'product_id=%s'),
                                   (deleted_id,))
                    counts.append(cursor.fetchone()[0])
                if counts != [0, 0, 0, 0, 0, 0, 0]:
                    raise AssertionError(f'Delete table facts differ: {counts}')
                cursor.execute('''SELECT event_id FROM event_outbox WHERE aggregate_type='VoucherProduct'
                    AND aggregate_id=%s AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.action'))=
                    'MERCHANT_VOUCHER_DRAFT_DELETED' ''', (str(deleted_id),))
                events = cursor.fetchall()
                if len(events) != 1:
                    raise AssertionError('Delete audit Outbox differs')
                event_ids.append(events[0][0])
                cursor.execute("SELECT COUNT(*) FROM command_deduplication WHERE caller_service='roamly-product' "
                               "AND command_type='VoucherProductDraftDelete' AND idempotency_key=%s",
                               ('voucher-delete:' + str(deleted_id),))
                if cursor.fetchone()[0] != 0:
                    raise AssertionError('Completed delete retained recovery row')
            with platform_db.cursor() as cursor:
                cursor.execute('''SELECT state,target_cover_media_id,target_detail_media_ids
                    FROM business_media_voucher_binding_state WHERE product_id=%s''', (deleted_id,))
                binding = cursor.fetchone()
                if binding is None or binding[0] != 'COMMITTED' or binding[1] is not None \
                        or json.loads(binding[2]) != []:
                    raise AssertionError('Delete media binding differs')
            replay = request('DELETE', f'/v1/merchant/voucher-products/{deleted_id}',
                             token=tenant, expected=404)
            if replay['code'] != 'VOUCHER_PRODUCT_NOT_FOUND':
                raise AssertionError('Completed delete replay differs')
            checks.append('seven product tables deleted atomically, media committed and normal replay returns 404')

            def audit_count():
                with platform_db.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM event_consumption WHERE consumer_name=%s AND event_id=%s',
                                   ('roamly-platform-audit', event_ids[0]))
                    inbox = cursor.fetchone()[0]
                    cursor.execute("SELECT COUNT(*) FROM operation_audit_log WHERE action="
                                   "'MERCHANT_VOUCHER_DRAFT_DELETED' AND object_type='VOUCHER_PRODUCT' "
                                   "AND object_id=%s", (str(deleted_id),))
                    return inbox, cursor.fetchone()[0]
            wait_for(audit_count, lambda value: value == (1, 1),
                     'Delete audit did not reach platform exactly once')
            checks.append('RocketMQ delete audit reaches platform Inbox exactly once')

            product_openapi = read_openapi(ssh, 'roamly-cloud-product-1')
            trade_openapi = read_openapi(ssh, 'roamly-cloud-trade-1')
            platform_openapi = read_openapi(ssh, 'roamly-cloud-platform-1')
            for document in (product_openapi, trade_openapi, platform_openapi):
                verify_refs(document)
            operation = product_openapi['paths']['/v1/merchant/voucher-products/{productId}']['delete']
            if operation['operationId'] != 'deleteMerchantVoucherProduct' \
                    or operation.get('security') != [{'BearerAuth': []}] \
                    or any(code not in operation['responses']
                           for code in ('204', '400', '401', '403', '404', '409', '500', '503')):
                raise AssertionError('Delete OpenAPI operation differs')
            internal = trade_openapi['paths']['/internal/v1/products/{productId}/order-existence']['get']
            if internal['operationId'] != 'getProductOrderExistence':
                raise AssertionError('Trade order authority OpenAPI differs')
            request('GET', '/internal/v1/products/1/order-existence', expected=404)
            with forward(ssh, container_ip(ssh, 'roamly-cloud-product-1'), 8080) as port:
                with urllib.request.urlopen(f'http://127.0.0.1:{port}/doc.html', timeout=20) as response:
                    if response.status != 200:
                        raise AssertionError('Knife4j unavailable')
                try:
                    urllib.request.urlopen(f'http://127.0.0.1:{port}/swagger-ui.html', timeout=20)
                    raise AssertionError('Swagger UI remains enabled')
                except urllib.error.HTTPError as error:
                    if error.code != 404:
                        raise
            checks.append('actual product/trade/platform OpenAPI, Knife4j and Gateway internal isolation verified')

            for database, expected in ((product_db, [('1', True), ('2', True)]),
                                       (trade_db, [('1', True), ('2', True)])):
                with database.cursor() as cursor:
                    cursor.execute('SELECT version,success FROM flyway_schema_history ORDER BY installed_rank')
                    if [(str(v), bool(ok)) for v, ok in cursor.fetchall()] != expected:
                        raise AssertionError('Flyway history differs')
            with platform_db.cursor() as cursor:
                cursor.execute('SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1')
                if cursor.fetchone()[0] != 6:
                    raise AssertionError('Platform Flyway history differs')
            checks.append('product V2, trade V2 and platform V6 remain unchanged')
        finally:
            if trade_stopped:
                execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 180 trade')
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
                    cursor.execute("DELETE FROM operation_audit_log WHERE action='MERCHANT_VOUCHER_DRAFT_DELETED' "
                                   "AND object_type='VOUCHER_PRODUCT' AND object_id IN %s",
                                   (tuple(str(v) for v in product_ids),))
                    cursor.execute('DELETE FROM business_media_voucher_binding_state WHERE product_id IN %s',
                                   (tuple(product_ids),))
            with trade_db.cursor() as cursor:
                if order_ids:
                    cursor.execute('DELETE FROM voucher_order WHERE id IN %s', (tuple(order_ids),))
            with product_db.cursor() as cursor:
                if product_ids:
                    cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-product' "
                                   "AND command_type='VoucherProductDraftDelete' AND idempotency_key IN %s",
                                   (tuple('voucher-delete:' + str(v) for v in product_ids),))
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
            merchant_db.close(); product_db.close(); trade_db.close(); platform_db.close()
    checks.append('merchant, product, trade and platform fixtures cleaned')
    return {'checks': checks, 'productOpenapi': product_openapi, 'tradeOpenapi': trade_openapi,
            'platformOpenapi': platform_openapi, 'productCount': len(product_ids),
            'orderCount': len(order_ids), 'eventCount': len(event_ids),
            'verifiedAt': datetime.now(timezone.utc).isoformat()}
