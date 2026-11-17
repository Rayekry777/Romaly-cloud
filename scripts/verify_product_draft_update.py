"""Verify merchant voucher full-snapshot updates against the real VM services and databases."""
from datetime import datetime, timedelta, timezone
import json
import secrets
import time
import urllib.error
import urllib.request
import uuid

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
    if status != expected:
        code = None
        try: code = json.loads(raw).get('code')
        except (json.JSONDecodeError, AttributeError): pass
        raise AssertionError(f'{method} {path}: expected {expected}, got {status} ({code})')
    return json.loads(raw) if raw else None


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


def update_body(version, cover=None, details=None, title='完整套餐券'):
    now = datetime.now().replace(microsecond=0)
    return {
        'version': version, 'title': title, 'subTitle': '双人套餐',
        'coverMediaId': None if cover is None else str(cover),
        'detailMediaIds': [str(value) for value in (details or [])],
        'priceAmount': 8000, 'marketAmount': 10000, 'merchantSubsidyAmount': 500,
        'faceValueAmount': None, 'minimumSpendAmount': None, 'totalUseCount': None,
        'totalStock': 50, 'purchaseLimit': 5,
        'saleBeginTime': (now + timedelta(days=1)).isoformat(),
        'saleEndTime': (now + timedelta(days=31)).isoformat(),
        'validityType': 'DAYS_AFTER_PURCHASE', 'validBeginTime': None, 'validEndTime': None,
        'validDays': 30,
        'usageRules': [{'dayOfWeek': 'MONDAY', 'closed': False,
                        'periods': [{'open': '09:00', 'close': '21:00'}]}],
        'excludedDates': [(now.date() + timedelta(days=8)).isoformat()],
        'reservationRequired': True, 'reservationNotice': '提前一天预约',
        'stackable': False, 'refundAnytime': True, 'refundExpired': True,
        'packageItems': [
            {'name': '主餐', 'quantity': 2, 'unit': '份', 'unitPriceAmount': 4000},
            {'name': '饮品', 'quantity': 2, 'unit': '杯', 'unitPriceAmount': 1000}],
        'details': [
            {'sectionType': 'INCLUDES', 'title': '套餐内容', 'content': '主餐与饮品'},
            {'sectionType': 'NOTICE', 'title': '使用须知', 'content': '到店核销', 'sortOrder': 9}],
        'tags': [
            {'text': '随时退', 'iconKey': 'refresh', 'colorToken': 'green'},
            {'text': '验收标签', 'iconKey': 'unknown-icon', 'sortOrder': 8}],
        'cashRule': None, 'discountRule': None, 'multiUseRule': None}


def verify(ssh, release):
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        environment = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    shop_id = 8_610_000_000 + int(suffix)
    other_shop_id = shop_id + 1
    accounts, product_ids, media_ids, event_ids = {}, [], [], []
    checks, product_openapi, platform_openapi = [], None, None
    platform_stopped = False
    command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port:
        merchant_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_merchant',
            password=environment['MERCHANT_DB_PASSWORD'], database='roamly_merchant', autocommit=True)
        product_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_product',
            password=environment['PRODUCT_DB_PASSWORD'], database='roamly_product', autocommit=True)
        platform_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_platform',
            password=environment['PLATFORM_DB_PASSWORD'], database='roamly_platform', autocommit=True)
        try:
            for name, prefix in {'tenant': '134', 'outsider': '135', 'verifier': '136', 'inactive': '137'}.items():
                accounts[name] = register(prefix + suffix)
            with merchant_db.cursor() as cursor:
                for value, label in ((shop_id, '商品编辑验收门店'), (other_shop_id, '隔离门店')):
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
                        disabled_at=IF(%s='DISABLED',CURRENT_TIMESTAMP,NULL),version=version+1 WHERE id=%s''',
                        (role, status, target_shop, status, status, status, accounts[name][0]))
            tenant = accounts['tenant'][1]
            created = request('POST', '/v1/merchant/voucher-products',
                              {'productType': 'PACKAGE'}, tenant, 201)['data']
            product_id = int(created['id']); product_ids.append(product_id)
            with product_db.cursor() as cursor:
                cursor.execute("UPDATE voucher_product SET review_status='REJECTED',rejection_reason='补充资料',"
                               "platform_discount_amount=300 WHERE id=%s", (product_id,))
            with platform_db.cursor() as cursor:
                for purpose in ('VOUCHER_COVER', 'VOUCHER_DETAIL', 'VOUCHER_DETAIL'):
                    cursor.execute('''INSERT INTO business_media_asset(
                        uploader_merchant_account_id,purpose,status,bucket_name,object_key,
                        original_filename,mime_type,byte_size,width,height,expires_at)
                        VALUES(%s,%s,'TEMPORARY','roamly-business',%s,%s,'image/png',2,320,320,
                               DATE_ADD(NOW(6),INTERVAL 7 DAY))''',
                        (accounts['tenant'][0], purpose, f'verification/product-update-{uuid.uuid4()}.png',
                         purpose.lower() + '.png'))
                    media_ids.append(cursor.lastrowid)

            path = f'/v1/merchant/voucher-products/{product_id}'
            body = update_body(0, media_ids[0], media_ids[1:])
            for token, status, code in ((None, 401, 'UNAUTHORIZED'),
                    (accounts['verifier'][1], 403, 'MERCHANT_FORBIDDEN'),
                    (accounts['inactive'][1], 403, 'MERCHANT_ACTIVATION_REQUIRED'),
                    (accounts['outsider'][1], 404, 'VOUCHER_PRODUCT_NOT_FOUND')):
                result = request('PUT', path, body, token, status)
                if result['code'] != code: raise AssertionError('Update authorization or isolation differs')
            checks.append('401/403 role and account state plus cross-shop 404')

            updated = request('PUT', path, body, tenant, 200)['data']
            expected = {'version': 1, 'reviewStatus': 'DRAFT', 'saleStatus': None,
                        'availableStock': 50, 'platformDiscountAmount': 300,
                        'coverMediaId': str(media_ids[0]), 'detailMediaIds': [str(v) for v in media_ids[1:]]}
            if any(updated.get(key) != value for key, value in expected.items()):
                raise AssertionError('Updated product response differs from the monolith')
            if updated['tags'][1]['iconKey'] != 'info' or len(updated['packageItems']) != 2 \
                    or len(updated['details']) != 2:
                raise AssertionError('Structured product response differs')
            checks.append('REJECTED to DRAFT full snapshot and platform discount preservation')

            with product_db.cursor() as cursor:
                cursor.execute('''SELECT title,merchant_subsidy_amount,platform_discount_amount,total_stock,
                    available_stock,purchase_limit,review_status,sale_status,version,detail_media_ids_json
                    FROM voucher_product WHERE id=%s''', (product_id,))
                row = cursor.fetchone()
                if row[:9] != ('完整套餐券', 500, 300, 50, 50, 5, 'DRAFT', None, 1) \
                        or json.loads(row[9]) != media_ids[1:]:
                    raise AssertionError('Persisted voucher product snapshot differs')
                counts = []
                for table in ('voucher_package_item', 'voucher_product_detail', 'voucher_product_tag',
                              'voucher_product_cash_rule', 'voucher_product_discount_rule',
                              'voucher_product_multi_use_rule'):
                    cursor.execute(f'SELECT COUNT(*) FROM {table} WHERE product_id=%s', (product_id,))
                    counts.append(cursor.fetchone()[0])
                if counts != [2, 2, 2, 0, 0, 0]:
                    raise AssertionError(f'Child table replacement differs: {counts}')
                cursor.execute('''SELECT event_id,payload FROM event_outbox
                    WHERE aggregate_type='VoucherProduct' AND aggregate_id=%s
                    AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.action'))='MERCHANT_VOUCHER_DRAFT_UPDATED' ''',
                    (str(product_id),))
                update_events = cursor.fetchall()
                if len(update_events) != 1: raise AssertionError('Update audit Outbox differs')
                event_ids.append(update_events[0][0])
                cursor.execute('''SELECT completed_at,response_json FROM command_deduplication
                    WHERE caller_service='roamly-product' AND command_type='VoucherProductDraftUpdate'
                    AND idempotency_key=%s''', (f'voucher-update:{product_id}:0',))
                recovery = cursor.fetchone()
                if recovery is None or recovery[0] is None or not json.loads(recovery[1])['mediaCommitted']:
                    raise AssertionError('Product media recovery receipt differs')
            with platform_db.cursor() as cursor:
                cursor.execute('SELECT state,target_cover_media_id,target_detail_media_ids '
                               'FROM business_media_voucher_binding_state WHERE product_id=%s', (product_id,))
                binding = cursor.fetchone()
                if binding is None or binding[0] != 'COMMITTED' or binding[1] != media_ids[0] \
                        or json.loads(binding[2]) != media_ids[1:]:
                    raise AssertionError('Platform committed media snapshot differs')
            checks.append('seven product tables, audit Outbox and committed media recovery receipt')

            replay = request('PUT', path, body, tenant, 409)
            if replay['code'] != 'VOUCHER_PRODUCT_VERSION_CONFLICT':
                raise AssertionError('Completed old-version replay differs')
            invalid = dict(update_body(1), faceValueAmount=100)
            if request('PUT', path, invalid, tenant, 400)['code'] != 'VOUCHER_PRODUCT_TYPE_CONFLICT':
                raise AssertionError('Voucher type field rejection differs')
            missing_media = update_body(1, 9223372036854775000, [])
            if request('PUT', path, missing_media, tenant, 404)['code'] != 'VOUCHER_MEDIA_NOT_FOUND':
                raise AssertionError('Missing media rejection differs')
            with product_db.cursor() as cursor:
                cursor.execute('SELECT version FROM voucher_product WHERE id=%s', (product_id,))
                if cursor.fetchone()[0] != 1: raise AssertionError('Rejected updates changed product version')
            checks.append('completed replay, type conflict and missing media preserve version')

            if execute(ssh, 'docker stop --time 20 roamly-cloud-platform-1'):
                raise RuntimeError('Could not stop platform')
            platform_stopped = True
            outage = request('PUT', path, update_body(1), tenant, 503)
            if outage['code'] != 'PRODUCT_MEDIA_SERVICE_UNAVAILABLE':
                raise AssertionError('Platform outage error differs')
            with product_db.cursor() as cursor:
                cursor.execute('SELECT version FROM voucher_product WHERE id=%s', (product_id,))
                if cursor.fetchone()[0] != 1: raise AssertionError('Platform outage changed product')
            if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 180 platform'):
                raise RuntimeError('Could not restore platform')
            platform_stopped = False
            checks.append('platform prepare outage fails before product write and recovers')

            def audit_count(event_id):
                with platform_db.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM event_consumption WHERE consumer_name=%s AND event_id=%s',
                                   ('roamly-platform-audit', event_id))
                    inbox = cursor.fetchone()[0]
                    cursor.execute("SELECT COUNT(*) FROM operation_audit_log WHERE action="
                                   "'MERCHANT_VOUCHER_DRAFT_UPDATED' AND object_type='VOUCHER_PRODUCT' "
                                   "AND object_id=%s", (str(product_id),))
                    return inbox, cursor.fetchone()[0]
            wait_for(lambda: audit_count(event_ids[0]), lambda value: value == (1, 1),
                     'Updated audit event did not reach platform')
            checks.append('RocketMQ update audit reaches platform Inbox exactly once')

            with forward(ssh, container_ip(ssh, 'roamly-cloud-product-1'), 8080) as product_port:
                with urllib.request.urlopen(
                        f'http://127.0.0.1:{product_port}/v3/api-docs', timeout=20) as response:
                    product_openapi = json.loads(response.read())
            with forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080) as platform_port:
                with urllib.request.urlopen(
                        f'http://127.0.0.1:{platform_port}/v3/api-docs', timeout=20) as response:
                    platform_openapi = json.loads(response.read())
            operation = product_openapi['paths']['/v1/merchant/voucher-products/{productId}']['put']
            if operation['operationId'] != 'updateMerchantVoucherProduct' \
                    or operation.get('security') != [{'BearerAuth': []}]:
                raise AssertionError('Update OpenAPI operation differs')
            if any(code not in operation['responses'] for code in ('200', '400', '401', '403', '404', '409', '503')):
                raise AssertionError('Update OpenAPI responses differ')
            schema = product_openapi['components']['schemas']['MerchantVoucherProductUpdateDTO']
            required = set(schema.get('required', []))
            if not {'version', 'detailMediaIds', 'totalStock', 'purchaseLimit', 'usageRules',
                    'excludedDates', 'reservationRequired', 'stackable', 'refundAnytime',
                    'refundExpired', 'packageItems', 'details', 'tags'} <= required:
                raise AssertionError('Update OpenAPI required fields differ')
            request('POST', '/internal/v1/voucher-media/binding-snapshots', {}, expected=404)
            checks.append('deployed OpenAPI and Gateway internal route isolation')
            with product_db.cursor() as cursor:
                cursor.execute('SELECT version,success FROM flyway_schema_history ORDER BY installed_rank')
                if [(str(v), bool(ok)) for v, ok in cursor.fetchall()] != [('1', True), ('2', True)]:
                    raise AssertionError('Product Flyway history differs')
            with platform_db.cursor() as cursor:
                cursor.execute('SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1')
                if cursor.fetchone()[0] != 6: raise AssertionError('Platform Flyway history differs')
            checks.append('product V1/V2 and platform V6 remain unchanged')
        finally:
            if platform_stopped:
                execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 180 platform')
            for _, token in accounts.values():
                try: request('POST', '/v1/merchant/auth/logout', token=token, expected=204)
                except Exception: pass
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
                                   "('MERCHANT_VOUCHER_DRAFT_CREATED','MERCHANT_VOUCHER_DRAFT_UPDATED') "
                                   "AND object_type='VOUCHER_PRODUCT' AND object_id IN %s",
                                   (tuple(str(v) for v in product_ids),))
                    cursor.execute('DELETE FROM business_media_voucher_binding_state WHERE product_id IN %s',
                                   (tuple(product_ids),))
                    cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-product' "
                                   "AND command_type LIKE 'MEDIA_VOUCHER_%%' AND "
                                   "JSON_UNQUOTE(JSON_EXTRACT(response_json,'$.productId')) IN %s",
                                   (tuple(str(v) for v in product_ids),))
                if media_ids:
                    cursor.execute('DELETE FROM business_media_asset WHERE id IN %s', (tuple(media_ids),))
            with product_db.cursor() as cursor:
                if product_ids:
                    cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-product' "
                                   "AND command_type='VoucherProductDraftUpdate' AND idempotency_key LIKE %s",
                                   (f'voucher-update:{product_ids[0]}:%',))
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
            'productCount': len(product_ids), 'mediaCount': len(media_ids),
            'eventCount': len(event_ids), 'verifiedAt': datetime.now(timezone.utc).isoformat()}


