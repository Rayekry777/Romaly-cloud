"""Verify merchant voucher copies against the real VM services, databases and object storage."""
from datetime import datetime, timezone
import base64
import hashlib
import json
import secrets
import shlex
import time
import urllib.error
import urllib.request
import uuid

import pymysql

from remote import HOST, REMOTE_ROOT, execute
from vm_tunnel import container_ip, forward


def request(method, path, body=None, token=None, expected=200, timeout=35):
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


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=180)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1600:] or 'Remote object check failed')
    return value


def s3_runner(storage, body):
    return ('docker run --rm --network roamly-cloud_default --read-only '
            '--tmpfs /tmp:rw,noexec,nosuid,size=8m --cap-drop ALL '
            '--security-opt no-new-privileges:true --env-file '
            + shlex.quote(storage['platformEnv']) + ' --entrypoint sh '
            + shlex.quote(storage['image']) + ' -c ' + shlex.quote(body))


def put_object(ssh, storage, key, content):
    encoded = base64.b64encode(content).decode()
    body = ("printf '%s' " + shlex.quote(encoded) + " | base64 -d >/tmp/object; "
            "curl -fsS --aws-sigv4 'aws:amz:${S3_REGION}:s3' "
            '--user "${S3_ACCESS_KEY}:${S3_SECRET_KEY}" -X PUT --data-binary @/tmp/object '
            '"${S3_ENDPOINT}/${S3_BUCKET}/' + key + '" >/dev/null')
    capture(ssh, s3_runner(storage, body))


def object_hash(ssh, storage, key):
    body = ("curl -fsS --aws-sigv4 'aws:amz:${S3_REGION}:s3' "
            '--user "${S3_ACCESS_KEY}:${S3_SECRET_KEY}" '
            '"${S3_ENDPOINT}/${S3_BUCKET}/' + key + '" | sha256sum | cut -d\' \' -f1')
    return capture(ssh, s3_runner(storage, body))


def delete_objects(ssh, storage, keys):
    for key in dict.fromkeys(keys):
        body = ("code=$(curl -sS -o /dev/null -w '%{http_code}' -X DELETE --aws-sigv4 "
                "'aws:amz:${S3_REGION}:s3' --user \"${S3_ACCESS_KEY}:${S3_SECRET_KEY}\" "
                '"${S3_ENDPOINT}/${S3_BUCKET}/' + key + '"); '
                'test "$code" = 204 -o "$code" = 404')
        capture(ssh, s3_runner(storage, body))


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
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
            environment = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
        with sftp.open(REMOTE_ROOT + '/seaweedfs-verified.json') as stream:
            storage = json.loads(stream.read())
    if storage.get('putGetDeleteVerified') is not True \
            or storage.get('bucket') != 'roamly-business' \
            or not storage.get('platformEnv', '').startswith(REMOTE_ROOT + '/'):
        raise RuntimeError('SeaweedFS baseline is not verified')
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    shop_id = 8_670_000_000 + int(suffix)
    other_shop_id = shop_id + 1
    accounts, product_ids, media_ids, event_ids, object_keys = {}, [], [], [], []
    checks, product_openapi, platform_openapi = [], None, None
    platform_stopped = False
    baseline_media_id = 0
    command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port:
        merchant_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_merchant',
            password=environment['MERCHANT_DB_PASSWORD'], database='roamly_merchant', autocommit=True)
        product_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_product',
            password=environment['PRODUCT_DB_PASSWORD'], database='roamly_product', autocommit=True)
        platform_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_platform',
            password=environment['PLATFORM_DB_PASSWORD'], database='roamly_platform', autocommit=True)
        try:
            with platform_db.cursor() as cursor:
                cursor.execute('SELECT COALESCE(MAX(id),0) FROM business_media_asset')
                baseline_media_id = cursor.fetchone()[0]
            for name, prefix in {'owner': '134', 'manager': '135', 'outsider': '136',
                                 'verifier': '137', 'inactive': '138'}.items():
                accounts[name] = register(prefix + suffix)
            with merchant_db.cursor() as cursor:
                for value, label in ((shop_id, '商品复制验收门店'), (other_shop_id, '复制隔离门店')):
                    cursor.execute('''INSERT INTO shop(id,name,type_id,city_code,images,address,x,y,sold,comments,
                        score,status,source_application_id,business_hours_json,activated_at)
                        VALUES(%s,%s,1,'330100','/shop.png','验收路',120.1,30.2,0,0,50,
                        'ACTIVE',%s,'[]',CURRENT_TIMESTAMP)''', (value, label, value + 100))
                roles = {'owner': ('TENANT', 'ACTIVE', shop_id),
                         'manager': ('MANAGER', 'ACTIVE', shop_id),
                         'outsider': ('TENANT', 'ACTIVE', other_shop_id),
                         'verifier': ('VERIFIER', 'ACTIVE', shop_id),
                         'inactive': ('MANAGER', 'DISABLED', shop_id)}
                for name, (role, status, target_shop) in roles.items():
                    cursor.execute('''UPDATE merchant_account SET role=%s,status=%s,shop_id=%s,
                        disabled_source=IF(%s='DISABLED','ACCOUNT_GOVERNANCE',NULL),
                        disabled_reason=IF(%s='DISABLED','验收停用账号',NULL),
                        disabled_at=IF(%s='DISABLED',CURRENT_TIMESTAMP,NULL),version=version+1 WHERE id=%s''',
                        (role, status, target_shop, status, status, status, accounts[name][0]))
            with product_db.cursor() as cursor:
                cursor.execute('''INSERT INTO voucher_product(shop_id,product_type,title,sub_title,
                    detail_media_ids_json,price_amount,market_amount,merchant_subsidy_amount,
                    platform_discount_amount,face_value_amount,minimum_spend_amount,total_use_count,
                    total_stock,available_stock,sold_count,purchase_limit,sale_begin_time,sale_end_time,
                    validity_type,valid_days,usage_rules_json,excluded_dates_json,reservation_required,
                    reservation_notice,stackable,refund_anytime,refund_expired,review_status,sale_status,
                    rejection_reason,submission_idempotency_key,submission_request_fingerprint,submitted_at,
                    review_decision,review_idempotency_key,review_request_fingerprint,reviewed_at,
                    reviewer_admin_id,version)
                    VALUES(%s,'MULTI_USE',%s,'跨员工完整快照','[]',4200,5000,100,500,5000,5000,8,
                    80,12,68,2,DATE_SUB(NOW(),INTERVAL 2 DAY),DATE_ADD(NOW(),INTERVAL 20 DAY),
                    'DAYS_AFTER_PURCHASE',30,%s,%s,1,'提前预约',1,1,0,'APPROVED','ON_SALE',
                    '历史驳回原因','submit-key',%s,DATE_SUB(NOW(),INTERVAL 3 DAY),'APPROVED',
                    'review-key',%s,DATE_SUB(NOW(),INTERVAL 2 DAY),99,4)''',
                    (shop_id, '长' * 118, json.dumps([{'dayOfWeek': 'MONDAY', 'closed': False,
                        'periods': [{'open': '09:00', 'close': '21:00'}]}]),
                     json.dumps(['2026-12-31']), '1' * 64, '2' * 64))
                source_id = cursor.lastrowid
                product_ids.append(source_id)
                cursor.execute("INSERT INTO voucher_package_item(product_id,name,quantity,unit,unit_price_amount,sort_order) VALUES(%s,'套餐项目',2,'份',2500,3)", (source_id,))
                cursor.execute("INSERT INTO voucher_product_detail(product_id,section_type,title,content,sort_order) VALUES(%s,'NOTICE','使用须知','到店核销',5)", (source_id,))
                cursor.execute("INSERT INTO voucher_product_tag(product_id,text,icon_key,color_token,sort_order) VALUES(%s,'热销','hot','red',7)", (source_id,))
                cursor.execute("INSERT INTO voucher_product_cash_rule(product_id,face_value_amount,minimum_spend_amount,description) VALUES(%s,5000,5000,'代金规则')", (source_id,))
                cursor.execute("INSERT INTO voucher_product_discount_rule(product_id,discount_text,applicable_scope,usage_period_text,description) VALUES(%s,'八折','全店','全天','折扣规则')", (source_id,))
                cursor.execute("INSERT INTO voucher_product_multi_use_rule(product_id,total_use_count,use_unit,description) VALUES(%s,8,'次','次卡规则')", (source_id,))
            source_contents = [b'copy-cover-' + suffix.encode(), b'copy-detail-a-' + suffix.encode(),
                               b'copy-detail-b-' + suffix.encode()]
            with platform_db.cursor() as cursor:
                for index, (purpose, content) in enumerate(zip(
                        ('VOUCHER_COVER', 'VOUCHER_DETAIL', 'VOUCHER_DETAIL'), source_contents)):
                    key = f'verification/product-copy-source-{suffix}-{index}.png'
                    object_keys.append(key)
                    put_object(ssh, storage, key, content)
                    cursor.execute('''INSERT INTO business_media_asset(
                        uploader_merchant_account_id,purpose,status,bucket_name,object_key,
                        original_filename,mime_type,byte_size,width,height,owner_type,owner_id,
                        sort_order,bound_at,expires_at)
                        VALUES(%s,%s,'BOUND','roamly-business',%s,%s,'image/png',%s,320,320,
                        'VOUCHER_PRODUCT',%s,%s,NOW(6),NULL)''',
                        (accounts['owner'][0], purpose, key, f'source-{index}.png', len(content),
                         source_id, 0 if index == 0 else index - 1))
                    media_ids.append(cursor.lastrowid)
            with product_db.cursor() as cursor:
                cursor.execute('UPDATE voucher_product SET cover_media_id=%s,detail_media_ids_json=%s WHERE id=%s',
                               (media_ids[0], json.dumps(media_ids[1:]), source_id))

            path = f'/v1/merchant/voucher-products/{source_id}/copies'
            for token, status, code in ((None, 401, 'UNAUTHORIZED'),
                    (accounts['verifier'][1], 403, 'MERCHANT_FORBIDDEN'),
                    (accounts['inactive'][1], 403, 'MERCHANT_ACTIVATION_REQUIRED'),
                    (accounts['outsider'][1], 404, 'VOUCHER_PRODUCT_NOT_FOUND')):
                value = request('POST', path, token=token, expected=status)
                if value['code'] != code:
                    raise AssertionError('Copy authorization or isolation differs')
            malformed = request('POST', '/v1/merchant/voucher-products/not-a-number/copies',
                                token=accounts['manager'][1], expected=400)
            if malformed['code'] != 'INVALID_ID':
                raise AssertionError('Copy ID validation differs')
            checks.append('401/403 role and account state, cross-shop 404 and invalid ID enforced')

            with product_db.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM voucher_product WHERE shop_id=%s', (shop_id,))
                before_outage = cursor.fetchone()[0]
            if execute(ssh, 'docker stop --time 20 roamly-cloud-platform-1'):
                raise RuntimeError('Could not stop platform')
            platform_stopped = True
            failed = request('POST', path, token=accounts['manager'][1], expected=503)
            if failed['code'] != 'PRODUCT_MEDIA_SERVICE_UNAVAILABLE':
                raise AssertionError('Platform outage error differs')
            with product_db.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM voucher_product WHERE shop_id=%s', (shop_id,))
                if cursor.fetchone()[0] != before_outage:
                    raise AssertionError('Platform outage created a product')
            if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 180 platform'):
                raise RuntimeError('Could not restore platform')
            platform_stopped = False
            wait_for(lambda: request('GET', f'/v1/merchant/voucher-products/{source_id}',
                                     token=accounts['manager'][1])['data']['id'],
                     lambda value: value == str(source_id), 'Product did not rediscover platform')
            checks.append('platform outage fails closed before product write and recovers')

            copied = request('POST', path, token=accounts['manager'][1], expected=201)['data']
            target_id = int(copied['id'])
            product_ids.append(target_id)
            expected_title = '长' * 116 + '（副本）'
            expected_response = {'shopId': str(shop_id), 'title': expected_title, 'reviewStatus': 'DRAFT',
                'saleStatus': None, 'platformDiscountAmount': 0, 'totalStock': 80,
                'availableStock': 80, 'soldCount': 0, 'version': 0}
            if target_id == source_id or any(copied.get(key) != value for key, value in expected_response.items()):
                raise AssertionError('Copy response or lifecycle reset differs')
            if copied['coverMediaId'] == str(media_ids[0]) or copied['detailMediaIds'] == [str(v) for v in media_ids[1:]]:
                raise AssertionError('Copy reused source media IDs')
            checks.append('approved on-sale source copied by another same-shop staff with reset lifecycle')

            with product_db.cursor() as cursor:
                cursor.execute('''SELECT title,sub_title,product_type,merchant_subsidy_amount,
                    platform_discount_amount,total_stock,available_stock,sold_count,purchase_limit,
                    review_status,sale_status,rejection_reason,submission_idempotency_key,submitted_at,
                    submission_request_fingerprint,review_decision,review_idempotency_key,
                    review_request_fingerprint,reviewed_at,reviewer_admin_id,version,
                    cover_media_id,detail_media_ids_json
                    FROM voucher_product WHERE id=%s''', (target_id,))
                row = cursor.fetchone()
                if row is None or row[:11] != (expected_title, '跨员工完整快照', 'MULTI_USE', 100,
                        0, 80, 80, 0, 2, 'DRAFT', None) or any(value is not None for value in row[11:20]) \
                        or row[20] != 0 or row[21] != int(copied['coverMediaId']) \
                        or json.loads(row[22]) != [int(value) for value in copied['detailMediaIds']]:
                    raise AssertionError('Persisted copied product facts differ')
                comparisons = (
                    ('voucher_package_item', 'name,quantity,unit,unit_price_amount,sort_order'),
                    ('voucher_product_detail', 'section_type,title,content,sort_order'),
                    ('voucher_product_tag', 'text,icon_key,color_token,sort_order'),
                    ('voucher_product_cash_rule', 'face_value_amount,minimum_spend_amount,description'),
                    ('voucher_product_discount_rule', 'discount_text,applicable_scope,usage_period_text,description'),
                    ('voucher_product_multi_use_rule', 'total_use_count,use_unit,description'))
                for table, columns in comparisons:
                    cursor.execute(f'SELECT {columns} FROM {table} WHERE product_id=%s ORDER BY product_id', (source_id,))
                    source_values = cursor.fetchall()
                    cursor.execute(f'SELECT {columns} FROM {table} WHERE product_id=%s ORDER BY product_id', (target_id,))
                    if cursor.fetchall() != source_values or not source_values:
                        raise AssertionError(f'{table} copy differs')
                cursor.execute('''SELECT event_id,payload FROM event_outbox
                    WHERE aggregate_type='VoucherProduct' AND aggregate_id=%s
                    AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.action'))='MERCHANT_VOUCHER_DRAFT_COPIED' ''',
                    (str(target_id),))
                events = cursor.fetchall()
                if len(events) != 1 or json.loads(events[0][1])['reason'] != f'sourceProductId={source_id}':
                    raise AssertionError('Copy audit Outbox differs')
                event_ids.append(events[0][0])
            checks.append('explicit target ID, seven product tables and copied audit Outbox verified')

            copied_media_ids = [int(copied['coverMediaId'])] + [int(value) for value in copied['detailMediaIds']]
            media_ids.extend(copied_media_ids)
            with platform_db.cursor() as cursor:
                cursor.execute('''SELECT id,uploader_merchant_account_id,purpose,status,object_key,owner_id,sort_order
                    FROM business_media_asset WHERE id IN %s ORDER BY purpose='VOUCHER_COVER' DESC,sort_order,id''',
                    (tuple(copied_media_ids),))
                media_rows = cursor.fetchall()
                if len(media_rows) != 3 or any(row[1] != accounts['manager'][0] or row[3] != 'BOUND'
                        or row[5] != target_id for row in media_rows):
                    raise AssertionError('Copied media ownership differs')
                target_keys = [row[4] for row in media_rows]
                object_keys.extend(target_keys)
                if set(target_keys) & set(object_keys[:3]):
                    raise AssertionError('Copied media object key was reused')
                cursor.execute('''SELECT state,merchant_account_id,target_cover_media_id,target_detail_media_ids
                    FROM business_media_voucher_binding_state WHERE product_id=%s''', (target_id,))
                binding = cursor.fetchone()
                if binding is None or binding[0] != 'COMMITTED' or binding[1] != accounts['manager'][0] \
                        or binding[2] != copied_media_ids[0] or json.loads(binding[3]) != copied_media_ids[1:]:
                    raise AssertionError('Copied media committed state differs')
            expected_hashes = [hashlib.sha256(value).hexdigest() for value in source_contents]
            actual_hashes = [object_hash(ssh, storage, key) for key in target_keys]
            if actual_hashes != expected_hashes:
                raise AssertionError('Copied media bytes differ from source')
            if [object_hash(ssh, storage, key) for key in object_keys[:3]] != expected_hashes:
                raise AssertionError('Source media bytes changed after copy')
            checks.append('new media IDs and object keys preserve bytes without changing source objects')

            def audit_count():
                with platform_db.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM event_consumption WHERE consumer_name=%s AND event_id=%s',
                                   ('roamly-platform-audit', event_ids[0]))
                    inbox = cursor.fetchone()[0]
                    cursor.execute("SELECT COUNT(*) FROM operation_audit_log WHERE action="
                                   "'MERCHANT_VOUCHER_DRAFT_COPIED' AND object_type='VOUCHER_PRODUCT' "
                                   "AND object_id=%s AND reason=%s",
                                   (str(target_id), f'sourceProductId={source_id}'))
                    return inbox, cursor.fetchone()[0]
            wait_for(audit_count, lambda value: value == (1, 1),
                     'Copy audit did not reach platform exactly once')
            checks.append('RocketMQ copy audit reaches platform Inbox exactly once')

            product_openapi = read_openapi(ssh, 'roamly-cloud-product-1')
            platform_openapi = read_openapi(ssh, 'roamly-cloud-platform-1')
            for document in (product_openapi, platform_openapi):
                verify_refs(document)
            operation = product_openapi['paths']['/v1/merchant/voucher-products/{productId}/copies']['post']
            if operation['operationId'] != 'copyMerchantVoucherProduct' \
                    or operation.get('security') != [{'BearerAuth': []}] \
                    or any(code not in operation['responses']
                           for code in ('201', '400', '401', '403', '404', '409', '503')):
                raise AssertionError('Copy OpenAPI operation differs')
            internal = platform_openapi['paths']['/internal/v1/voucher-media/copies']['post']
            if internal['operationId'] != 'InternalMediaController_copyVoucherMedia' \
                    or internal.get('security') != [{'ServiceIdentity': []}]:
                raise AssertionError('Platform media copy OpenAPI differs')
            request('POST', '/internal/v1/voucher-media/copies', {}, expected=404)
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
            checks.append('actual dual-service OpenAPI, Knife4j and Gateway internal isolation verified')

            with product_db.cursor() as cursor:
                cursor.execute('SELECT version,success FROM flyway_schema_history ORDER BY installed_rank')
                if [(str(v), bool(ok)) for v, ok in cursor.fetchall()] != [('1', True), ('2', True)]:
                    raise AssertionError('Product Flyway history differs')
            with platform_db.cursor() as cursor:
                cursor.execute('SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1')
                if cursor.fetchone()[0] != 6:
                    raise AssertionError('Platform Flyway history differs')
            checks.append('product V2 and platform V6 remain unchanged')
        finally:
            if platform_stopped:
                execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 180 platform')
            for _, token in accounts.values():
                try:
                    request('POST', '/v1/merchant/auth/logout', token=token, expected=204)
                except Exception:
                    pass
            with product_db.cursor() as cursor:
                cursor.execute('SELECT id FROM voucher_product WHERE shop_id IN (%s,%s)',
                               (shop_id, other_shop_id))
                product_ids[:] = list(dict.fromkeys(product_ids + [row[0] for row in cursor.fetchall()]))
            if accounts:
                with platform_db.cursor() as cursor:
                    cursor.execute('''SELECT id,object_key FROM business_media_asset
                        WHERE id>%s AND uploader_merchant_account_id IN %s
                          AND purpose IN ('VOUCHER_COVER','VOUCHER_DETAIL')''',
                                   (baseline_media_id, tuple(value[0] for value in accounts.values())))
                    leaked_media = cursor.fetchall()
                    media_ids[:] = list(dict.fromkeys(media_ids + [row[0] for row in leaked_media]))
                    object_keys[:] = list(dict.fromkeys(object_keys + [row[1] for row in leaked_media]))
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
                    cursor.execute("DELETE FROM operation_audit_log WHERE action='MERCHANT_VOUCHER_DRAFT_COPIED' "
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
            if object_keys:
                delete_objects(ssh, storage, object_keys)
            merchant_db.close(); product_db.close(); platform_db.close()
    checks.append('merchant, product, platform and private object fixtures cleaned')
    return {'checks': checks, 'productOpenapi': product_openapi, 'platformOpenapi': platform_openapi,
            'productCount': len(product_ids), 'mediaCount': len(media_ids),
            'objectCount': len(object_keys), 'eventCount': len(event_ids),
            'verifiedAt': datetime.now(timezone.utc).isoformat()}
