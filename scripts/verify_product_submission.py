"""Verify merchant voucher submission against the real VM services and databases."""
from concurrent.futures import ThreadPoolExecutor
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
    if status != expected:
        code = None
        try:
            code = json.loads(raw).get('code')
        except (json.JSONDecodeError, AttributeError):
            pass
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


def complete_body(version, cover):
    now = datetime.now().replace(microsecond=0)
    rules = []
    for day in ('MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY', 'SUNDAY'):
        open_day = day == 'MONDAY'
        rules.append({'dayOfWeek': day, 'closed': not open_day,
                      'periods': [{'open': '09:00', 'close': '21:00'}] if open_day else []})
    return {
        'version': version, 'title': '完整代金券', 'subTitle': '提交审核验收',
        'coverMediaId': str(cover), 'detailMediaIds': [],
        'priceAmount': 4200, 'marketAmount': 5000, 'merchantSubsidyAmount': 100,
        'faceValueAmount': 5000, 'minimumSpendAmount': 5000, 'totalUseCount': None,
        'totalStock': 100, 'purchaseLimit': 2,
        'saleBeginTime': (now + timedelta(days=1)).isoformat(),
        'saleEndTime': (now + timedelta(days=31)).isoformat(),
        'validityType': 'DAYS_AFTER_PURCHASE', 'validBeginTime': None, 'validEndTime': None,
        'validDays': 30, 'usageRules': rules,
        'excludedDates': [(now.date() + timedelta(days=8)).isoformat()],
        'reservationRequired': True, 'reservationNotice': '提前一天预约',
        'stackable': False, 'refundAnytime': True, 'refundExpired': True,
        'packageItems': [], 'details': [], 'tags': [],
        'cashRule': {'faceValueAmount': 5000, 'minimumSpendAmount': 5000,
                     'description': '满50元可用'},
        'discountRule': None, 'multiUseRule': None}


def verify(ssh, release):
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        environment = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    shop_id = 8_620_000_000 + int(suffix)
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
                for value, label in ((shop_id, '商品提交验收门店'), (other_shop_id, '隔离门店')):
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

            with platform_db.cursor() as cursor:
                for _ in range(4):
                    cursor.execute('''INSERT INTO business_media_asset(
                        uploader_merchant_account_id,purpose,status,bucket_name,object_key,
                        original_filename,mime_type,byte_size,width,height,expires_at)
                        VALUES(%s,'VOUCHER_COVER','TEMPORARY','roamly-business',%s,
                               'submission-cover.png','image/png',2,320,320,
                               DATE_ADD(NOW(6),INTERVAL 7 DAY))''',
                        (accounts['tenant'][0], f'verification/product-submission-{uuid.uuid4()}.png'))
                    media_ids.append(cursor.lastrowid)

            def create(product_type='CASH'):
                value = request('POST', '/v1/merchant/voucher-products',
                                {'productType': product_type}, tenant, 201)['data']
                product_ids.append(int(value['id']))
                return int(value['id'])

            incomplete_id = create()
            incomplete_path = f'/v1/merchant/voucher-products/{incomplete_id}/submission'
            incomplete = request('POST', incomplete_path, {'version': 0}, tenant, 400,
                                 headers={'Idempotency-Key': 'submit-incomplete'})
            if incomplete['code'] != 'VOUCHER_PRODUCT_INCOMPLETE':
                raise AssertionError('Incomplete submission error differs')
            with product_db.cursor() as cursor:
                cursor.execute('SELECT review_status,version,submitted_at FROM voucher_product WHERE id=%s',
                               (incomplete_id,))
                if cursor.fetchone() != ('DRAFT', 0, None):
                    raise AssertionError('Incomplete submission changed product')
            checks.append('incomplete draft rejected without state change')

            product_id = create()
            path = f'/v1/merchant/voucher-products/{product_id}'
            updated = request('PUT', path, complete_body(0, media_ids[0]), tenant, 200)['data']
            if updated['version'] != 1 or updated['reviewStatus'] != 'DRAFT':
                raise AssertionError('Complete fixture update differs')
            submit_path = path + '/submission'
            body = {'version': 1}
            for token, status, code in ((None, 401, 'UNAUTHORIZED'),
                    (accounts['verifier'][1], 403, 'MERCHANT_FORBIDDEN'),
                    (accounts['inactive'][1], 403, 'MERCHANT_ACTIVATION_REQUIRED'),
                    (accounts['outsider'][1], 404, 'VOUCHER_PRODUCT_NOT_FOUND')):
                value = request('POST', submit_path, body, token, status,
                                headers={'Idempotency-Key': 'submit-auth-check'})
                if value['code'] != code:
                    raise AssertionError('Submission authorization or isolation differs')
            invalid_key = request('POST', submit_path, body, tenant, 400,
                                  headers={'Idempotency-Key': 'short'})
            if invalid_key['code'] != 'VALIDATION_FAILED':
                raise AssertionError('Submission idempotency validation differs')
            checks.append('401/403 roles, account state, cross-shop 404 and header validation')

            stale_id = create()
            request('PUT', f'/v1/merchant/voucher-products/{stale_id}',
                    complete_body(0, media_ids[1]), tenant, 200)
            stale = request('POST', f'/v1/merchant/voucher-products/{stale_id}/submission',
                            {'version': 0}, tenant, 409,
                            headers={'Idempotency-Key': 'submit-stale-version'})
            if stale['code'] != 'VOUCHER_PRODUCT_VERSION_CONFLICT':
                raise AssertionError('Submission version conflict differs')
            checks.append('stale version rejected without submission')

            key = 'submit-concurrent-' + suffix
            def concurrent_submit():
                return request('POST', submit_path, body, tenant, 200,
                               headers={'Idempotency-Key': key})['data']
            with ThreadPoolExecutor(max_workers=2) as pool:
                values = list(pool.map(lambda _: concurrent_submit(), range(2)))
            if any(value['reviewStatus'] != 'PENDING' or value['version'] != 2
                   or value['availableStock'] != 100 or value['saleStatus'] is not None
                   or value['submittedAt'] is None for value in values):
                raise AssertionError('Concurrent submission response differs')
            with product_db.cursor() as cursor:
                cursor.execute('''SELECT review_status,sale_status,available_stock,version,
                    submission_idempotency_key,submitted_at FROM voucher_product WHERE id=%s''', (product_id,))
                row = cursor.fetchone()
                if row[:5] != ('PENDING', None, 100, 2, key) or row[5] is None:
                    raise AssertionError('Persisted submission fact differs')
                cursor.execute('''SELECT event_id FROM event_outbox WHERE aggregate_type='VoucherProduct'
                    AND aggregate_id=%s AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.action'))=
                    'MERCHANT_VOUCHER_SUBMITTED' ''', (str(product_id),))
                events = cursor.fetchall()
                if len(events) != 1:
                    raise AssertionError('Concurrent submission produced duplicate audit facts')
                event_ids.append(events[0][0])
            checks.append('same-key concurrency yields one PENDING fact and one audit Outbox event')

            replay = request('POST', submit_path, body, tenant, 200,
                             headers={'Idempotency-Key': key})['data']
            if replay['reviewStatus'] != 'PENDING' or replay['version'] != 2:
                raise AssertionError('Submission replay differs')
            other_key = request('POST', submit_path, body, tenant, 409,
                                headers={'Idempotency-Key': 'submit-other-' + suffix})
            if other_key['code'] != 'VOUCHER_PRODUCT_IDEMPOTENCY_CONFLICT':
                raise AssertionError('Submission different-key conflict differs')
            other_fingerprint = request('POST', submit_path, {'version': 2}, tenant, 409,
                headers={'Idempotency-Key': key})
            if other_fingerprint['code'] != 'VOUCHER_PRODUCT_IDEMPOTENCY_CONFLICT':
                raise AssertionError('Submission fingerprint conflict differs')
            checks.append('same request replays and different key or fingerprint conflicts')

            recovery_id = create()
            request('PUT', f'/v1/merchant/voucher-products/{recovery_id}',
                    complete_body(0, media_ids[2]), tenant, 200)
            recovery_path = f'/v1/merchant/voucher-products/{recovery_id}/submission'
            recovery_key = 'submit-recovery-' + suffix
            if execute(ssh, 'docker stop --time 20 roamly-cloud-platform-1'):
                raise RuntimeError('Could not stop platform')
            platform_stopped = True
            outage = request('POST', recovery_path, {'version': 1}, tenant, 503, timeout=35,
                             headers={'Idempotency-Key': recovery_key})
            if outage['code'] != 'PRODUCT_MEDIA_SERVICE_UNAVAILABLE':
                raise AssertionError('Post-commit platform outage error differs')
            with product_db.cursor() as cursor:
                cursor.execute('SELECT review_status,version,submission_idempotency_key '
                               'FROM voucher_product WHERE id=%s', (recovery_id,))
                if cursor.fetchone() != ('PENDING', 2, recovery_key):
                    raise AssertionError('Submission did not persist before response outage')
                cursor.execute('''SELECT event_id FROM event_outbox WHERE aggregate_type='VoucherProduct'
                    AND aggregate_id=%s AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.action'))=
                    'MERCHANT_VOUCHER_SUBMITTED' ''', (str(recovery_id),))
                rows = cursor.fetchall()
                if len(rows) != 1:
                    raise AssertionError('Recovery submission audit fact differs')
                event_ids.append(rows[0][0])
            if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 180 platform'):
                raise RuntimeError('Could not restore platform')
            platform_stopped = False
            recovered = request('POST', recovery_path, {'version': 1}, tenant, 200,
                                headers={'Idempotency-Key': recovery_key})['data']
            if recovered['reviewStatus'] != 'PENDING' or recovered['version'] != 2:
                raise AssertionError('Submission response recovery differs')
            checks.append('committed submission survives response outage and same-key retry recovers')

            def audit_count(event_id, target_id):
                with platform_db.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM event_consumption WHERE consumer_name=%s AND event_id=%s',
                                   ('roamly-platform-audit', event_id))
                    inbox = cursor.fetchone()[0]
                    cursor.execute("SELECT COUNT(*) FROM operation_audit_log WHERE action="
                                   "'MERCHANT_VOUCHER_SUBMITTED' AND object_type='VOUCHER_PRODUCT' "
                                   "AND object_id=%s", (str(target_id),))
                    return inbox, cursor.fetchone()[0]
            for event_id, target_id in zip(event_ids[-2:], (product_id, recovery_id)):
                wait_for(lambda e=event_id, p=target_id: audit_count(e, p),
                         lambda value: value == (1, 1), 'Submission audit did not reach platform')
            checks.append('RocketMQ submission audit reaches platform Inbox exactly once')

            with forward(ssh, container_ip(ssh, 'roamly-cloud-product-1'), 8080) as product_port:
                with urllib.request.urlopen(f'http://127.0.0.1:{product_port}/v3/api-docs',
                                            timeout=20) as response:
                    product_openapi = json.loads(response.read())
            with forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080) as platform_port:
                with urllib.request.urlopen(f'http://127.0.0.1:{platform_port}/v3/api-docs',
                                            timeout=20) as response:
                    platform_openapi = json.loads(response.read())
            operation = product_openapi['paths'][
                '/v1/merchant/voucher-products/{productId}/submission']['post']
            if operation['operationId'] != 'submitMerchantVoucherProduct' \
                    or operation.get('security') != [{'BearerAuth': []}]:
                raise AssertionError('Submission OpenAPI operation differs')
            if any(code not in operation['responses']
                   for code in ('200', '400', '401', '403', '404', '409', '503')):
                raise AssertionError('Submission OpenAPI responses differ')
            header = next((value for value in operation['parameters']
                           if value.get('name') == 'Idempotency-Key'), None)
            if header is None or not header.get('required') \
                    or header['schema'].get('pattern') != '[A-Za-z0-9._:-]{8,128}':
                raise AssertionError('Submission idempotency header OpenAPI differs')
            schema = product_openapi['components']['schemas']['MerchantVoucherProductSubmitDTO']
            if 'version' not in schema.get('required', []):
                raise AssertionError('Submission request schema differs')
            request('POST', '/internal/v1/voucher-media/binding-snapshots', {}, expected=404)
            checks.append('deployed submission OpenAPI and Gateway internal route isolation')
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
                                   "('MERCHANT_VOUCHER_DRAFT_CREATED','MERCHANT_VOUCHER_DRAFT_UPDATED',"
                                   "'MERCHANT_VOUCHER_SUBMITTED') AND object_type='VOUCHER_PRODUCT' "
                                   "AND object_id IN %s", (tuple(str(v) for v in product_ids),))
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
                                   "AND command_type='VoucherProductDraftUpdate' AND "
                                   "JSON_UNQUOTE(JSON_EXTRACT(response_json,'$.productId')) IN %s",
                                   (tuple(str(v) for v in product_ids),))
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
