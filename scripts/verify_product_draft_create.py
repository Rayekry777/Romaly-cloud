"""Verify merchant empty-draft creation, reliable audit delivery and recovery on the test VM."""
from datetime import datetime, timezone
import json
import time
import urllib.error
import urllib.request

import pymysql

from deploy_rocketmq import admin, compose_command, wait_registered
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
        raise AssertionError(f'{method} {path}: expected {expected}, got {status}')
    return json.loads(raw) if raw else None


def register(phone):
    request('POST', '/v1/merchant/auth/sms-codes',
            {'phone': phone, 'scene': 'REGISTRATION'}, expected=204)
    session = request('POST', '/v1/merchant/auth/registrations', {
        'phone': phone, 'code': '123456', 'password': 'Roamly123',
        'confirmPassword': 'Roamly123'})['data']
    current = request('GET', '/v1/merchant/auth/me', token=session['accessToken'])['data']
    return int(current['id']), session['accessToken']


def wait_for(query, predicate, label, timeout=60):
    deadline = time.monotonic() + timeout
    last = None
    while time.monotonic() < deadline:
        last = query()
        if predicate(last):
            return last
        time.sleep(.5)
    raise AssertionError(f'{label}; last={last!r}')


def verify(ssh, service_release, broker_release):
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    suffix = str(time.time_ns())[-8:]
    fixture = 8_500_000_000 + int(suffix)
    shop_id = fixture
    accounts = {}
    product_ids, event_ids, audit_ids = [], [], []
    checks = []
    openapi = platform_openapi = None
    broker_stopped = platform_stopped = False
    service_command = f'cd {service_release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    broker_command = compose_command(broker_release)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-product-1'), 8080) as product_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080) as platform_port:
        merchant_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_merchant',
            password=core['MERCHANT_DB_PASSWORD'], database='roamly_merchant', autocommit=True)
        product_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_product',
            password=core['PRODUCT_DB_PASSWORD'], database='roamly_product', autocommit=True)
        platform_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_platform',
            password=core['PLATFORM_DB_PASSWORD'], database='roamly_platform', autocommit=True)
        try:
            for name, prefix in {'tenant': '134', 'manager': '135', 'verifier': '136',
                                 'inactive': '137'}.items():
                accounts[name] = register(prefix + suffix)
            with merchant_db.cursor() as cursor:
                cursor.execute('''INSERT INTO shop(id,name,type_id,city_code,images,address,x,y,sold,comments,
                    score,status,source_application_id,business_hours_json,activated_at)
                    VALUES(%s,'商品草稿验收门店',1,'330100','/shop.png','草稿验收路',120.1,30.2,0,0,50,
                    'ACTIVE',%s,'[]',CURRENT_TIMESTAMP)''', (shop_id, fixture + 100))
                for name, role, status in (
                        ('tenant', 'TENANT', 'ACTIVE'), ('manager', 'MANAGER', 'ACTIVE'),
                        ('verifier', 'VERIFIER', 'ACTIVE'), ('inactive', 'TENANT', 'DISABLED')):
                    cursor.execute('''UPDATE merchant_account SET role=%s,status=%s,shop_id=%s,
                        disabled_source=IF(%s='DISABLED','ACCOUNT_GOVERNANCE',NULL),
                        disabled_reason=IF(%s='DISABLED','验收停用账号',NULL),
                        disabled_at=IF(%s='DISABLED',CURRENT_TIMESTAMP,NULL),version=version+1 WHERE id=%s''',
                        (role, status, shop_id, status, status, status, accounts[name][0]))

            unauth = request('POST', '/v1/merchant/voucher-products',
                             {'productType': 'PACKAGE'}, expected=401)
            verifier = request('POST', '/v1/merchant/voucher-products',
                               {'productType': 'PACKAGE'}, accounts['verifier'][1], 403)
            inactive = request('POST', '/v1/merchant/voucher-products',
                               {'productType': 'PACKAGE'}, accounts['inactive'][1], 403)
            if unauth['code'] != 'UNAUTHORIZED' or verifier['code'] != 'MERCHANT_FORBIDDEN' \
                    or inactive['code'] != 'MERCHANT_ACTIVATION_REQUIRED':
                raise AssertionError('Create authorization differs from the monolith')
            checks.append('401/403 merchant authorization and account state')
            tenant, manager = accounts['tenant'][1], accounts['manager'][1]
            for body in ({}, {'productType': 'UNKNOWN'}):
                invalid = request('POST', '/v1/merchant/voucher-products', body, tenant, 400)
                if invalid['code'] not in {'VALIDATION_FAILED', 'INVALID_REQUEST_BODY'}:
                    raise AssertionError('Create validation error code differs')
            checks.append('missing and unknown product type validation')

            def create(kind, token=tenant):
                result = request('POST', '/v1/merchant/voucher-products',
                                 {'productType': kind}, token, 201)['data']
                product_ids.append(int(result['id']))
                if not isinstance(result['id'], str) or result['shopId'] != str(shop_id):
                    raise AssertionError('Created IDs are not string encoded')
                expected = dict(productType=kind, title=None, subTitle=None, coverMediaId=None,
                    detailMediaIds=[], detailMedia=[], priceAmount=None, marketAmount=None,
                    merchantSubsidyAmount=0, platformDiscountAmount=0, totalStock=0,
                    availableStock=0, soldCount=0, purchaseLimit=0, usageRules=[], excludedDates=[],
                    reservationRequired=False, reservationNotice=None, stackable=False,
                    refundAnytime=False, refundExpired=False, packageItems=[], reviewStatus='DRAFT',
                    saleStatus=None, rejectionReason=None, submittedAt=None, version=0,
                    details=[], tags=[], cashRule=None, discountRule=None, multiUseRule=None)
                for key, value in expected.items():
                    if result.get(key) != value:
                        raise AssertionError(f'Empty draft response default differs: {key}')
                return result

            # No media is involved, so platform unavailability must not turn a committed draft into 503.
            if execute(ssh, 'docker stop --time 20 roamly-cloud-platform-1'):
                raise RuntimeError('Could not stop platform for isolation check')
            platform_stopped = True
            isolated = create('PACKAGE')
            if execute(ssh, service_command + ' up -d --no-deps --wait --wait-timeout 180 platform'):
                raise RuntimeError('Could not restore platform')
            platform_stopped = False
            time.sleep(3)
            created = [isolated, create('CASH'), create('DISCOUNT', manager), create('MULTI_USE'),
                       create('PACKAGE')]
            if created[0]['id'] == created[-1]['id']:
                raise AssertionError('Repeated public create unexpectedly reused a draft')
            checks.append('four immutable product types, exact defaults and non-idempotent repeated create')
            checks.append('platform outage does not affect empty draft creation')

            with product_db.cursor() as cursor:
                cursor.execute('''SELECT id,shop_id,product_type,title,detail_media_ids_json,
                    merchant_subsidy_amount,platform_discount_amount,total_stock,available_stock,sold_count,
                    purchase_limit,usage_rules_json,excluded_dates_json,reservation_required,stackable,
                    refund_anytime,refund_expired,review_status,sale_status,version FROM voucher_product
                    WHERE id IN %s ORDER BY id''', (tuple(product_ids),))
                rows = cursor.fetchall()
                if len(rows) != len(product_ids):
                    raise AssertionError('Created product rows are missing')
                for row in rows:
                    if row[1] != shop_id or row[3] is not None or json.loads(row[4]) != [] \
                            or tuple(row[5:11]) != (0, 0, 0, 0, 0, 0) \
                            or json.loads(row[11]) != [] or json.loads(row[12]) != [] \
                            or tuple(bool(v) for v in row[13:17]) != (False, False, False, False) \
                            or row[17:] != ('DRAFT', None, 0):
                        raise AssertionError('Persisted empty draft defaults differ')
                cursor.execute('''SELECT event_id,aggregate_id,aggregate_version,producer_service,topic,
                    event_type,delivery_state,attempts,payload FROM event_outbox
                    WHERE aggregate_type='VoucherProduct' AND aggregate_id IN %s
                      AND event_type='OperationAuditRecorded' ORDER BY aggregate_id''',
                    (tuple(str(value) for value in product_ids),))
                events = cursor.fetchall()
            if len(events) != len(product_ids):
                raise AssertionError('Product and Outbox were not atomically persisted')
            for event in events:
                event_ids.append(event[0])
                payload = json.loads(event[8]) if isinstance(event[8], str) else event[8]
                if event[2] != 0 or event[3:6] != ('roamly-product', 'roamly.domain-event',
                        'OperationAuditRecorded') or payload['actorType'] != 'MERCHANT' \
                        or payload['action'] != 'MERCHANT_VOUCHER_DRAFT_CREATED' \
                        or payload['objectType'] != 'VOUCHER_PRODUCT' \
                        or payload['objectId'] != event[1]:
                    raise AssertionError('Product audit Outbox envelope differs')
            checks.append('product row and same-transaction audit Outbox persistence')

            def platform_counts(event_id, product_id):
                with platform_db.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM event_consumption WHERE consumer_name=%s AND event_id=%s',
                                   ('roamly-platform-audit', event_id))
                    inbox = cursor.fetchone()[0]
                    cursor.execute('''SELECT id FROM operation_audit_log WHERE actor_type='MERCHANT'
                        AND action='MERCHANT_VOUCHER_DRAFT_CREATED' AND object_type='VOUCHER_PRODUCT'
                        AND object_id=%s AND result='SUCCEEDED' ''', (str(product_id),))
                    found = [row[0] for row in cursor.fetchall()]
                return inbox, found

            for product_id, event_id in zip(sorted(product_ids),
                    [row[0] for row in sorted(events, key=lambda row: int(row[1]))]):
                result = wait_for(lambda eid=event_id, pid=product_id: platform_counts(eid, pid),
                                  lambda value: value[0] == 1 and len(value[1]) == 1,
                                  'Platform Inbox/audit fact missing')
                audit_ids.extend(result[1])
            checks.append('Outbox to Broker to platform Inbox and audit fact')

            duplicate_id, duplicate_product = event_ids[1], product_ids[1]
            before = platform_counts(duplicate_id, duplicate_product)
            with product_db.cursor() as cursor:
                cursor.execute("""UPDATE event_outbox SET delivery_state='PENDING',available_at=NOW(6),
                    lease_token=NULL,lease_until=NULL,confirmed_at=NULL WHERE event_id=%s""", (duplicate_id,))
            wait_for(lambda: _outbox(product_db, duplicate_id), lambda row: row and row[0] == 'CONFIRMED',
                     'Duplicate event was not republished')
            time.sleep(2)
            after = platform_counts(duplicate_id, duplicate_product)
            if before != after or after[0] != 1 or len(after[1]) != 1:
                raise AssertionError('Duplicate event created a duplicate platform fact')
            checks.append('same eventId duplicate delivery is suppressed by platform Inbox')

            if execute(ssh, broker_command + ' stop rocketmq-broker rocketmq-nameserver'):
                raise RuntimeError('Could not stop RocketMQ pair')
            broker_stopped = True
            outage = create('DISCOUNT')
            outage_id = int(outage['id'])
            with product_db.cursor() as cursor:
                cursor.execute("""SELECT event_id FROM event_outbox
                    WHERE aggregate_type='VoucherProduct' AND aggregate_id=%s
                      AND event_type='OperationAuditRecorded'""",
                               (str(outage_id),))
                outage_event = cursor.fetchone()[0]
            event_ids.append(outage_event)
            pending = wait_for(lambda: _outbox(product_db, outage_event),
                               lambda row: row and row[0] != 'CONFIRMED' and row[1] >= 1,
                               'Broker outage did not retain a retryable Outbox')
            if execute(ssh, broker_command + ' up -d --wait --wait-timeout 180 rocketmq-nameserver rocketmq-broker'):
                raise RuntimeError('Could not restore RocketMQ pair')
            wait_registered(ssh)
            broker_stopped = False
            recovered = wait_for(lambda: _outbox(product_db, outage_event),
                                 lambda row: row and row[0] == 'CONFIRMED' and row[1] > pending[1],
                                 'Broker recovery did not confirm the original Outbox', 90)
            wait_for(lambda: platform_counts(outage_event, outage_id),
                     lambda value: value[0] == 1 and len(value[1]) == 1,
                     'Recovered event did not reach platform', 90)
            queried = admin(ssh, ['queryMsgByKey', '-n', 'rocketmq-nameserver:9876',
                                  '-t', 'roamly-domain-event', '-k', outage_event])
            if '#Message ID' not in queried or '#Offset' not in queried:
                raise AssertionError('Recovered event could not be queried from Broker')
            checks.append('Broker outage retains business success and original event recovers once')

            request('GET', '/internal/v1/audits', expected=404)
            with urllib.request.urlopen(f'http://127.0.0.1:{product_port}/v3/api-docs', timeout=20) as response:
                openapi = json.loads(response.read())
            with urllib.request.urlopen(f'http://127.0.0.1:{platform_port}/v3/api-docs', timeout=20) as response:
                platform_openapi = json.loads(response.read())
            operation = openapi['paths']['/v1/merchant/voucher-products']['post']
            if operation['operationId'] != 'createMerchantVoucherProduct' \
                    or operation.get('security') != [{'BearerAuth': []}]:
                raise AssertionError('Create OpenAPI operation or security differs')
            for status in ('201', '400', '401', '403', '500'):
                if status not in operation['responses']:
                    raise AssertionError(f'Create OpenAPI response {status} missing')
            schema = openapi['components']['schemas']['MerchantVoucherProductCreateDTO']
            product_type_schema = schema['properties']['productType']
            if '$ref' in product_type_schema:
                product_type_schema = openapi['components']['schemas'][product_type_schema['$ref'].rsplit('/', 1)[1]]
            enum_values = product_type_schema['enum']
            if schema.get('required') != ['productType'] or enum_values != ['PACKAGE', 'CASH', 'DISCOUNT', 'MULTI_USE']:
                raise AssertionError('Create OpenAPI request schema differs')
            checks.append('deployed OpenAPI, Bearer security and Gateway internal isolation')
            with product_db.cursor() as cursor:
                cursor.execute('SELECT version,success FROM flyway_schema_history ORDER BY installed_rank')
                if [(str(v), bool(ok)) for v, ok in cursor.fetchall()] != [('1', True), ('2', True)]:
                    raise AssertionError('Product Flyway history differs')
            checks.append('product Flyway V1/V2 unchanged')
        finally:
            if broker_stopped:
                execute(ssh, broker_command + ' up -d --wait --wait-timeout 180 rocketmq-nameserver rocketmq-broker')
                try:
                    wait_registered(ssh)
                except Exception:
                    pass
            if platform_stopped:
                execute(ssh, service_command + ' up -d --no-deps --wait --wait-timeout 180 platform')
            for _, token in accounts.values():
                try:
                    request('POST', '/v1/merchant/auth/logout', token=token, expected=204)
                except Exception:
                    pass
            if event_ids or product_ids:
                with platform_db.cursor() as cursor:
                    if event_ids:
                        cursor.execute('DELETE FROM command_deduplication WHERE caller_service=%s AND command_type=%s AND idempotency_key IN %s',
                                       ('roamly-product', 'AUDIT_APPEND', tuple(event_ids)))
                        cursor.execute('DELETE FROM event_consumption WHERE consumer_name=%s AND event_id IN %s',
                                       ('roamly-platform-audit', tuple(event_ids)))
                    if product_ids:
                        cursor.execute("DELETE FROM operation_audit_log WHERE action='MERCHANT_VOUCHER_DRAFT_CREATED' AND object_type='VOUCHER_PRODUCT' AND object_id IN %s",
                                       (tuple(str(value) for value in product_ids),))
                with product_db.cursor() as cursor:
                    cursor.execute('DELETE FROM event_outbox WHERE aggregate_type=%s AND aggregate_id IN %s',
                                   ('VoucherProduct', tuple(str(value) for value in product_ids)))
                    cursor.execute('DELETE FROM voucher_product WHERE id IN %s', (tuple(product_ids),))
            with merchant_db.cursor() as cursor:
                if accounts:
                    cursor.execute('DELETE FROM merchant_account WHERE id IN %s',
                                   (tuple(value[0] for value in accounts.values()),))
                cursor.execute('DELETE FROM shop WHERE id=%s', (shop_id,))
            merchant_db.close(); product_db.close(); platform_db.close()
    checks.append('merchant, product and platform fixtures cleaned')
    return {'checks': checks, 'openapi': openapi, 'platformOpenapi': platform_openapi,
            'productCount': len(product_ids), 'eventCount': len(event_ids),
            'verifiedAt': datetime.now(timezone.utc).isoformat()}


def _outbox(db, event_id):
    with db.cursor() as cursor:
        cursor.execute('SELECT delivery_state,attempts FROM event_outbox WHERE event_id=%s', (event_id,))
        return cursor.fetchone()
