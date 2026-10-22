"""Verify platform subsidy governance through the real VM Gateway and databases."""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import json
import secrets
import time
import urllib.error
import urllib.request

import pymysql

from remote import HOST, REMOTE_ROOT, execute
from vm_tunnel import container_ip, forward


PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'


def request(method, path, body=None, token=None, expected=200, timeout=25):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    call = urllib.request.Request(
        f'http://{HOST}:18080/api{path}',
        data=None if body is None else json.dumps(body).encode(), headers=headers, method=method)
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


def wait_for(query, expected, label, timeout=90):
    deadline, last = time.monotonic() + timeout, None
    while time.monotonic() < deadline:
        last = query()
        if last == expected:
            return last
        time.sleep(.5)
    raise AssertionError(f'{label}; last={last!r}')


def verify(ssh, release):
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        environment = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    suffix = secrets.token_hex(5)
    admin_names = {'reviewer': 'ps-review-' + suffix, 'finance': 'ps-finance-' + suffix}
    admin_ids, product_ids, event_ids = [], [], []
    checks, product_openapi, platform_openapi = [], None, None
    identity_stopped = False
    command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port:
        identity_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_identity',
            password=environment['IDENTITY_DB_PASSWORD'], database='roamly_identity', autocommit=True)
        product_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_product',
            password=environment['PRODUCT_DB_PASSWORD'], database='roamly_product', autocommit=True)
        platform_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_platform',
            password=environment['PLATFORM_DB_PASSWORD'], database='roamly_platform', autocommit=True)
        try:
            with identity_db.cursor() as cursor:
                for key, role in (('reviewer', 'MERCHANT_REVIEWER'), ('finance', 'FINANCE')):
                    cursor.execute('''INSERT INTO admin_user(username,password_hash,display_name,role,status,
                        force_password_change,version) VALUES(%s,%s,%s,%s,'ACTIVE',0,0)''',
                        (admin_names[key], PASSWORD_HASH, '补贴验收' + key, role))
                    admin_ids.append(cursor.lastrowid)
            tokens = {key: request('POST', '/v1/admin/auth/login',
                {'username': name, 'password': 'Roamly123'})['data']['token']
                for key, name in admin_names.items()}

            def create(price=10000, merchant=1000, platform=500,
                       review='PENDING', sale=None, version=3):
                with product_db.cursor() as cursor:
                    cursor.execute('''INSERT INTO voucher_product(shop_id,product_type,title,
                        detail_media_ids_json,price_amount,merchant_subsidy_amount,
                        platform_discount_amount,total_stock,available_stock,purchase_limit,
                        usage_rules_json,excluded_dates_json,review_status,sale_status,version)
                        VALUES(%s,'CASH',%s,'[]',%s,%s,%s,10,10,1,'[]','[]',%s,%s,%s)''',
                        (8_710_000_000 + secrets.randbelow(100_000_000), '平台补贴验收' + suffix,
                         price, merchant, platform, review, sale, version))
                    product_ids.append(cursor.lastrowid)
                    return cursor.lastrowid

            primary = create(review='APPROVED', sale='ON_SALE')
            path = f'/v1/admin/voucher-reviews/{primary}/platform-subsidy'
            if request('PUT', path, {'version': 3, 'platformDiscountAmount': 800},
                       expected=401)['code'] != 'UNAUTHORIZED':
                raise AssertionError('Unauthenticated subsidy error differs')
            if request('PUT', path, {'version': 3, 'platformDiscountAmount': 800},
                       tokens['finance'], 403)['code'] != 'ADMIN_FORBIDDEN':
                raise AssertionError('Permission-denied subsidy error differs')
            checks.append('administrator authentication and VOUCHER_REVIEW permission enforced')

            malformed = request('PUT', '/v1/admin/voucher-reviews/not-a-number/platform-subsidy',
                {'version': 3, 'platformDiscountAmount': 800}, tokens['reviewer'], 400)
            invalid = request('PUT', path, {'version': -1, 'platformDiscountAmount': -1},
                              tokens['reviewer'], 400)
            missing = request('PUT', '/v1/admin/voucher-reviews/9223372036854775807/platform-subsidy',
                {'version': 0, 'platformDiscountAmount': 0}, tokens['reviewer'], 404)
            if (malformed['code'], invalid['code'], missing['code']) != (
                    'INVALID_ID', 'VALIDATION_FAILED', 'VOUCHER_PRODUCT_NOT_FOUND'):
                raise AssertionError('Subsidy validation or missing-product errors differ')
            checks.append('malformed ID, invalid body and missing product rejected')

            no_price = create(price=None, merchant=0, platform=0, version=0)
            if request('PUT', f'/v1/admin/voucher-reviews/{no_price}/platform-subsidy',
                       {'version': 0, 'platformDiscountAmount': 0}, tokens['reviewer'], 400
                       )['code'] != 'INVALID_SUBSIDY_AMOUNT':
                raise AssertionError('Missing price subsidy rule differs')
            overflow = create(price=10000, merchant=3000, platform=0, version=0)
            if request('PUT', f'/v1/admin/voucher-reviews/{overflow}/platform-subsidy',
                       {'version': 0, 'platformDiscountAmount': 7001}, tokens['reviewer'], 400
                       )['code'] != 'INVALID_SUBSIDY_AMOUNT':
                raise AssertionError('Combined subsidy rule differs')
            if request('PUT', path, {'version': 2, 'platformDiscountAmount': 800},
                       tokens['reviewer'], 409)['code'] != 'VOUCHER_REVIEW_VERSION_CONFLICT':
                raise AssertionError('Subsidy version conflict differs')
            checks.append('price, combined-subsidy and exact-version constraints enforced')

            request('PUT', path, {'version': 3, 'platformDiscountAmount': 800}, tokens['reviewer'])
            request('PUT', path, {'version': 4, 'platformDiscountAmount': 0}, tokens['reviewer'])
            with product_db.cursor() as cursor:
                cursor.execute('SELECT platform_discount_amount,merchant_subsidy_amount,price_amount,'
                               'review_status,sale_status,version FROM voucher_product WHERE id=%s', (primary,))
                if cursor.fetchone() != (0, 1000, 10000, 'APPROVED', 'ON_SALE', 5):
                    raise AssertionError('Subsidy success/cancellation changed unrelated facts')
                cursor.execute("""SELECT event_id FROM event_outbox WHERE aggregate_type='VoucherProduct'
                    AND aggregate_id=%s AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.action'))=
                    'VOUCHER_PLATFORM_SUBSIDY_UPDATED' ORDER BY created_at""", (str(primary),))
                rows = cursor.fetchall()
                if len(rows) != 2:
                    raise AssertionError('Subsidy success/cancellation audit facts differ')
                event_ids.extend(row[0] for row in rows)
            checks.append('success and zero cancellation update only platform subsidy and version')

            concurrent = create(price=10000, merchant=1000, platform=0, version=0)
            concurrent_path = f'/v1/admin/voucher-reviews/{concurrent}/platform-subsidy'
            def update_once():
                try:
                    request('PUT', concurrent_path, {'version': 0, 'platformDiscountAmount': 600},
                            tokens['reviewer'], 200)
                    return 200
                except AssertionError as error:
                    if 'got 409' in str(error):
                        return 409
                    raise
            with ThreadPoolExecutor(max_workers=2) as pool:
                results = sorted(pool.map(lambda _: update_once(), range(2)))
            if results != [200, 409]:
                raise AssertionError('Concurrent subsidy update did not fence stale version')
            with product_db.cursor() as cursor:
                cursor.execute('SELECT platform_discount_amount,version FROM voucher_product WHERE id=%s',
                               (concurrent,))
                if cursor.fetchone() != (600, 1):
                    raise AssertionError('Concurrent subsidy facts differ')
                cursor.execute("""SELECT event_id FROM event_outbox WHERE aggregate_type='VoucherProduct'
                    AND aggregate_id=%s AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.action'))=
                    'VOUCHER_PLATFORM_SUBSIDY_UPDATED'""", (str(concurrent),))
                rows = cursor.fetchall()
                if len(rows) != 1:
                    raise AssertionError('Concurrent subsidy produced duplicate audit facts')
                event_ids.append(rows[0][0])
            checks.append('same-version concurrency yields one update and one audit fact')

            outage = create(price=10000, merchant=0, platform=0, version=0)
            if execute(ssh, 'docker stop --time 20 roamly-cloud-identity-1'):
                raise RuntimeError('Could not stop identity')
            identity_stopped = True
            failed = request('PUT', f'/v1/admin/voucher-reviews/{outage}/platform-subsidy',
                {'version': 0, 'platformDiscountAmount': 100}, tokens['reviewer'], 503, timeout=35)
            if failed['code'] != 'ADMIN_AUTH_SERVICE_UNAVAILABLE':
                raise AssertionError('Identity outage error differs')
            with product_db.cursor() as cursor:
                cursor.execute('SELECT platform_discount_amount,version FROM voucher_product WHERE id=%s',
                               (outage,))
                if cursor.fetchone() != (0, 0):
                    raise AssertionError('Identity outage allowed product write')
            if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 180 identity'):
                raise RuntimeError('Could not restore identity')
            identity_stopped = False
            checks.append('identity outage fails closed before product write')

            def audit_counts():
                with platform_db.cursor() as cursor:
                    cursor.execute("SELECT COUNT(*) FROM event_consumption WHERE consumer_name="
                                   "'roamly-platform-audit' AND event_id IN %s", (tuple(event_ids),))
                    inbox = cursor.fetchone()[0]
                    cursor.execute("SELECT COUNT(*) FROM operation_audit_log WHERE action="
                                   "'VOUCHER_PLATFORM_SUBSIDY_UPDATED' AND object_type='VOUCHER_PRODUCT' "
                                   "AND object_id IN %s", (tuple(str(value) for value in (primary, concurrent)),))
                    return inbox, cursor.fetchone()[0]
            wait_for(audit_counts, (3, 3), 'Subsidy audit did not reach platform exactly once')
            checks.append('RocketMQ audit reaches platform Inbox and log exactly once')

            with forward(ssh, container_ip(ssh, 'roamly-cloud-product-1'), 8080) as port:
                with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
                    product_openapi = json.loads(response.read())
            with forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080) as port:
                with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
                    platform_openapi = json.loads(response.read())
            operation = product_openapi['paths'][
                '/v1/admin/voucher-reviews/{productId}/platform-subsidy']['put']
            if operation['operationId'] != 'updateAdminVoucherPlatformSubsidy' \
                    or operation.get('security') != [{'BearerAuth': []}] \
                    or any(code not in operation['responses']
                           for code in ('200', '400', '401', '403', '404', '409', '503')):
                raise AssertionError('Subsidy OpenAPI operation differs')
            schema = product_openapi['components']['schemas']['PlatformSubsidyUpdateDTO']
            if set(schema.get('required', [])) != {'version', 'platformDiscountAmount'} \
                    or schema['properties']['platformDiscountAmount'].get('maximum') != 100000000:
                raise AssertionError('Subsidy OpenAPI schema differs')
            request('PUT', '/internal/v1/admin/voucher-reviews/1/platform-subsidy', {}, expected=404)
            checks.append('deployed OpenAPI and Gateway internal-path isolation verified')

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
            if identity_stopped:
                execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 180 identity')
            for token in locals().get('tokens', {}).values():
                try:
                    request('POST', '/v1/admin/auth/logout', token=token, expected=204)
                except Exception:
                    pass
            with platform_db.cursor() as cursor:
                if event_ids:
                    cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-product' "
                                   "AND command_type='AUDIT_APPEND' AND idempotency_key IN %s",
                                   (tuple(event_ids),))
                    cursor.execute("DELETE FROM event_consumption WHERE consumer_name='roamly-platform-audit' "
                                   "AND event_id IN %s", (tuple(event_ids),))
                if product_ids:
                    cursor.execute("DELETE FROM operation_audit_log WHERE action="
                                   "'VOUCHER_PLATFORM_SUBSIDY_UPDATED' AND object_type='VOUCHER_PRODUCT' "
                                   "AND object_id IN %s", (tuple(str(value) for value in product_ids),))
            with product_db.cursor() as cursor:
                if product_ids:
                    cursor.execute("DELETE FROM event_outbox WHERE aggregate_type='VoucherProduct' "
                                   "AND aggregate_id IN %s", (tuple(str(value) for value in product_ids),))
                    cursor.execute('DELETE FROM voucher_product WHERE id IN %s', (tuple(product_ids),))
            with identity_db.cursor() as cursor:
                if admin_ids:
                    cursor.execute('DELETE FROM admin_user WHERE id IN %s', (tuple(admin_ids),))
            identity_db.close(); product_db.close(); platform_db.close()
    checks.append('identity, product and platform fixtures cleaned')
    return {'checks': checks, 'openapi': product_openapi, 'platformOpenapi': platform_openapi,
            'productCount': len(product_ids), 'eventCount': len(event_ids),
            'verifiedAt': datetime.now(timezone.utc).isoformat()}
