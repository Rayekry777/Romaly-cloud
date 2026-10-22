"""Verify product administrator review decisions through the real VM Gateway."""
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


PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'


def request(method, path, body=None, token=None, idempotency_key=None, expected=200, timeout=25):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    if idempotency_key:
        headers['Idempotency-Key'] = idempotency_key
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


def fingerprint(product_id, version, decision, reason=''):
    return hashlib.sha256(f'{product_id}|{version}|{decision}|{reason}'.encode()).hexdigest()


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
    suffix = secrets.token_hex(5)
    admin_names = {
        'reviewer': 'vrd-review-' + suffix,
        'other': 'vrd-other-' + suffix,
        'finance': 'vrd-finance-' + suffix,
    }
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
                for key, role in (('reviewer', 'MERCHANT_REVIEWER'),
                                  ('other', 'MERCHANT_REVIEWER'), ('finance', 'FINANCE')):
                    cursor.execute('''INSERT INTO admin_user(username,password_hash,display_name,role,status,
                        force_password_change,version) VALUES(%s,%s,%s,%s,'ACTIVE',0,0)''',
                        (admin_names[key], PASSWORD_HASH, '审核验收' + key, role))
                    admin_ids.append(cursor.lastrowid)
            tokens = {key: request('POST', '/v1/admin/auth/login',
                {'username': name, 'password': 'Roamly123'})['data']['token']
                for key, name in admin_names.items()}

            def create(version=3):
                with product_db.cursor() as cursor:
                    cursor.execute('''INSERT INTO voucher_product(shop_id,product_type,title,
                        detail_media_ids_json,price_amount,merchant_subsidy_amount,
                        platform_discount_amount,total_stock,available_stock,purchase_limit,
                        usage_rules_json,excluded_dates_json,review_status,sale_status,submitted_at,version)
                        VALUES(%s,'CASH',%s,'[]',10000,1000,500,10,10,1,'[]','[]',
                        'PENDING','OFF_SALE',CURRENT_TIMESTAMP,%s)''',
                        (8_720_000_000 + secrets.randbelow(100_000_000),
                         '审核决策验收' + suffix, version))
                    product_ids.append(cursor.lastrowid)
                    return cursor.lastrowid

            primary = create()
            approval_path = f'/v1/admin/voucher-reviews/{primary}/approval'
            if request('POST', approval_path, {'version': 3},
                       idempotency_key='approval-key-0001', expected=401)['code'] != 'UNAUTHORIZED':
                raise AssertionError('Unauthenticated approval error differs')
            if request('POST', approval_path, {'version': 3}, tokens['finance'],
                       'approval-key-0001', 403)['code'] != 'ADMIN_FORBIDDEN':
                raise AssertionError('Permission-denied approval error differs')
            checks.append('administrator authentication and VOUCHER_REVIEW permission enforced')

            malformed = request('POST', '/v1/admin/voucher-reviews/not-a-number/approval',
                {'version': 3}, tokens['reviewer'], 'approval-key-0001', 400)
            short_key = request('POST', approval_path, {'version': 3}, tokens['reviewer'], 'short', 400)
            invalid = request('POST', approval_path, {'version': -1},
                              tokens['reviewer'], 'approval-key-0002', 400)
            blank = request('POST', f'/v1/admin/voucher-reviews/{primary}/rejection',
                {'version': 3, 'reason': '  '}, tokens['reviewer'], 'rejection-key-001', 400)
            missing = request('POST', '/v1/admin/voucher-reviews/9223372036854775807/approval',
                {'version': 0}, tokens['reviewer'], 'approval-key-0003', 404)
            if malformed['code'] != 'INVALID_ID' or short_key['code'] != 'VALIDATION_FAILED' \
                    or invalid['code'] != 'VALIDATION_FAILED' or blank['code'] != 'VALIDATION_FAILED' \
                    or missing['code'] != 'VOUCHER_PRODUCT_NOT_FOUND':
                raise AssertionError('Review validation or missing-product errors differ')
            checks.append('ID, idempotency key, DTO and rejection reason validation enforced')

            stale = create()
            stale_path = f'/v1/admin/voucher-reviews/{stale}/approval'
            if request('POST', stale_path, {'version': 2}, tokens['reviewer'],
                       'approval-key-stale', 409)['code'] != 'VOUCHER_REVIEW_VERSION_CONFLICT':
                raise AssertionError('Review version conflict differs')
            with product_db.cursor() as cursor:
                cursor.execute('SELECT review_status,sale_status,version FROM voucher_product WHERE id=%s',
                               (stale,))
                if cursor.fetchone() != ('PENDING', 'OFF_SALE', 3):
                    raise AssertionError('Stale review changed product facts')
            checks.append('stale version rejected without product write')

            approval_key = 'approval-key-' + suffix
            approved = request('POST', approval_path, {'version': 3},
                               tokens['reviewer'], approval_key)['data']
            reviewer_id = str(admin_ids[0])
            if approved.get('productId') != str(primary) or approved.get('reviewStatus') != 'APPROVED' \
                    or approved.get('saleStatus') is not None or approved.get('reviewerAdminId') != reviewer_id \
                    or approved.get('reviewerDisplayName') != '审核验收reviewer' \
                    or approved.get('version') != 4 or not approved.get('reviewedAt'):
                raise AssertionError('Approval response differs from monolith baseline')
            with product_db.cursor() as cursor:
                cursor.execute('''SELECT review_status,sale_status,rejection_reason,review_decision,
                    review_idempotency_key,review_request_fingerprint,reviewer_admin_id,version
                    FROM voucher_product WHERE id=%s''', (primary,))
                if cursor.fetchone() != ('APPROVED', None, None, 'APPROVED', approval_key,
                        fingerprint(primary, 3, 'APPROVED'), admin_ids[0], 4):
                    raise AssertionError('Approval database facts differ')
            replay = request('POST', approval_path, {'version': 3},
                             tokens['other'], approval_key)['data']
            if replay.get('reviewerAdminId') != reviewer_id \
                    or replay.get('reviewerDisplayName') != '审核验收reviewer' \
                    or replay.get('reviewedAt') != approved.get('reviewedAt'):
                raise AssertionError('Approval replay did not preserve original reviewer')
            for key, body, endpoint in (
                    ('different-key-' + suffix, {'version': 3}, approval_path),
                    (approval_key, {'version': 4}, approval_path),
                    (approval_key, {'version': 3, 'reason': '反向决策'},
                     f'/v1/admin/voucher-reviews/{primary}/rejection')):
                if request('POST', endpoint, body, tokens['other'], key, 409
                           )['code'] != 'VOUCHER_REVIEW_ALREADY_DECIDED':
                    raise AssertionError('Decided-product idempotency conflict differs')
            checks.append('approval facts, null sale status, deterministic replay and conflicts aligned')

            rejected_id = create()
            rejection_key = 'rejection-key-' + suffix
            rejection_path = f'/v1/admin/voucher-reviews/{rejected_id}/rejection'
            rejected = request('POST', rejection_path,
                {'version': 3, 'reason': '  资料不完整  '}, tokens['reviewer'], rejection_key)['data']
            if rejected.get('reviewStatus') != 'REJECTED' or rejected.get('saleStatus') is not None \
                    or rejected.get('version') != 4:
                raise AssertionError('Rejection response differs')
            with product_db.cursor() as cursor:
                cursor.execute('''SELECT review_status,sale_status,rejection_reason,review_decision,
                    review_idempotency_key,review_request_fingerprint,reviewer_admin_id,version
                    FROM voucher_product WHERE id=%s''', (rejected_id,))
                if cursor.fetchone() != ('REJECTED', None, '资料不完整', 'REJECTED', rejection_key,
                        fingerprint(rejected_id, 3, 'REJECTED', '资料不完整'), admin_ids[0], 4):
                    raise AssertionError('Rejection database facts differ')
            replay_rejected = request('POST', rejection_path,
                {'version': 3, 'reason': '资料不完整'}, tokens['other'], rejection_key)['data']
            if replay_rejected.get('reviewerAdminId') != reviewer_id \
                    or replay_rejected.get('reviewerDisplayName') != '审核验收reviewer':
                raise AssertionError('Rejection replay did not preserve original reviewer')
            checks.append('rejection reason normalization, facts and historical reviewer aligned')

            concurrent = create(version=0)
            concurrent_approval = f'/v1/admin/voucher-reviews/{concurrent}/approval'
            concurrent_rejection = f'/v1/admin/voucher-reviews/{concurrent}/rejection'

            def decide_once(kind):
                path = concurrent_approval if kind == 'approval' else concurrent_rejection
                body = {'version': 0} if kind == 'approval' else {'version': 0, 'reason': '并发驳回'}
                try:
                    request('POST', path, body, tokens['reviewer'], f'concurrent-{kind}-{suffix}', 200)
                    return 200
                except AssertionError as error:
                    if 'got 409' in str(error):
                        return 409
                    raise

            with ThreadPoolExecutor(max_workers=2) as pool:
                results = sorted(pool.map(decide_once, ('approval', 'rejection')))
            if results != [200, 409]:
                raise AssertionError('Concurrent opposite decisions did not produce one winner')
            with product_db.cursor() as cursor:
                cursor.execute('SELECT review_status,version FROM voucher_product WHERE id=%s', (concurrent,))
                status, version = cursor.fetchone()
                if status not in ('APPROVED', 'REJECTED') or version != 1:
                    raise AssertionError('Concurrent review facts differ')
                cursor.execute("""SELECT COUNT(*) FROM event_outbox WHERE aggregate_type='VoucherProduct'
                    AND aggregate_id=%s AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.action'))
                    IN ('VOUCHER_APPROVED','VOUCHER_REJECTED')""", (str(concurrent),))
                if cursor.fetchone()[0] != 1:
                    raise AssertionError('Concurrent review produced duplicate audit facts')
            checks.append('opposite-decision concurrency yields one state transition and one audit fact')

            outage = create(version=0)
            if execute(ssh, 'docker stop --time 20 roamly-cloud-identity-1'):
                raise RuntimeError('Could not stop identity')
            identity_stopped = True
            failed = request('POST', f'/v1/admin/voucher-reviews/{outage}/approval', {'version': 0},
                tokens['reviewer'], 'approval-outage-' + suffix, 503, timeout=35)
            if failed['code'] != 'ADMIN_AUTH_SERVICE_UNAVAILABLE':
                raise AssertionError('Identity outage error differs')
            with product_db.cursor() as cursor:
                cursor.execute('SELECT review_status,sale_status,version FROM voucher_product WHERE id=%s',
                               (outage,))
                if cursor.fetchone() != ('PENDING', 'OFF_SALE', 0):
                    raise AssertionError('Identity outage allowed review write')
            if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 180 identity'):
                raise RuntimeError('Could not restore identity')
            identity_stopped = False
            checks.append('identity outage fails closed before product write')

            with product_db.cursor() as cursor:
                cursor.execute("""SELECT event_id FROM event_outbox WHERE aggregate_type='VoucherProduct'
                    AND aggregate_id IN %s AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.action'))
                    IN ('VOUCHER_APPROVED','VOUCHER_REJECTED') ORDER BY created_at""",
                    (tuple(str(value) for value in product_ids),))
                event_ids.extend(row[0] for row in cursor.fetchall())
            if len(event_ids) != 3:
                raise AssertionError('Review audit Outbox count differs')

            def audit_counts():
                with platform_db.cursor() as cursor:
                    cursor.execute("SELECT COUNT(*) FROM event_consumption WHERE consumer_name="
                                   "'roamly-platform-audit' AND event_id IN %s", (tuple(event_ids),))
                    inbox = cursor.fetchone()[0]
                    cursor.execute("""SELECT COUNT(*) FROM operation_audit_log WHERE actor_type='ADMIN'
                        AND action IN ('VOUCHER_APPROVED','VOUCHER_REJECTED')
                        AND object_type='VOUCHER_PRODUCT' AND object_id IN %s""",
                        (tuple(str(value) for value in product_ids),))
                    return inbox, cursor.fetchone()[0]

            wait_for(audit_counts, (3, 3), 'Review audit did not reach platform exactly once')
            checks.append('RocketMQ audit reaches platform Inbox and log exactly once')

            with forward(ssh, container_ip(ssh, 'roamly-cloud-product-1'), 8080) as port:
                with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
                    product_openapi = json.loads(response.read())
                with urllib.request.urlopen(f'http://127.0.0.1:{port}/doc.html', timeout=20) as response:
                    if response.status != 200:
                        raise AssertionError('Knife4j document unavailable')
                try:
                    urllib.request.urlopen(f'http://127.0.0.1:{port}/swagger-ui.html', timeout=20)
                    raise AssertionError('Non-target Swagger UI unexpectedly enabled')
                except urllib.error.HTTPError as error:
                    if error.code != 404:
                        raise
            with forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080) as port:
                with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
                    platform_openapi = json.loads(response.read())
            operation_ids = []
            for path in ('/v1/admin/voucher-reviews/{productId}/approval',
                         '/v1/admin/voucher-reviews/{productId}/rejection'):
                operation = product_openapi['paths'][path]['post']
                operation_ids.append(operation['operationId'])
                if operation.get('security') != [{'BearerAuth': []}] \
                        or any(code not in operation['responses']
                               for code in ('200', '400', '401', '403', '404', '409', '503')):
                    raise AssertionError('Review decision OpenAPI operation differs')
                header = next(parameter for parameter in operation['parameters']
                              if parameter['name'] == 'Idempotency-Key')
                if not header.get('required') or header['schema'].get('pattern') != '[A-Za-z0-9._:-]{8,128}':
                    raise AssertionError('Review idempotency header schema differs')
            if operation_ids != ['approveAdminVoucherReview', 'rejectAdminVoucherReview']:
                raise AssertionError('Review decision operation IDs differ')
            for schema_name, required in (
                    ('VoucherReviewApprovalDTO', {'version'}),
                    ('VoucherReviewRejectionDTO', {'version', 'reason'})):
                if set(product_openapi['components']['schemas'][schema_name].get('required', [])) != required:
                    raise AssertionError(f'{schema_name} required fields differ')
            verify_refs(product_openapi)
            request('POST', '/internal/v1/admin/voucher-reviews/1/approval', {},
                    tokens['reviewer'], 'internal-key-0001', 404)
            checks.append('deployed OpenAPI, Knife4j and Gateway internal-path isolation verified')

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
            if product_ids:
                with product_db.cursor() as cursor:
                    cursor.execute("SELECT event_id FROM event_outbox WHERE aggregate_type='VoucherProduct' "
                                   "AND aggregate_id IN %s", (tuple(str(value) for value in product_ids),))
                    event_ids = list(dict.fromkeys(event_ids + [row[0] for row in cursor.fetchall()]))
            with platform_db.cursor() as cursor:
                if event_ids:
                    cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-product' "
                                   "AND command_type='AUDIT_APPEND' AND idempotency_key IN %s",
                                   (tuple(event_ids),))
                    cursor.execute("DELETE FROM event_consumption WHERE consumer_name='roamly-platform-audit' "
                                   "AND event_id IN %s", (tuple(event_ids),))
                if product_ids:
                    cursor.execute("""DELETE FROM operation_audit_log WHERE actor_type='ADMIN'
                        AND action IN ('VOUCHER_APPROVED','VOUCHER_REJECTED')
                        AND object_type='VOUCHER_PRODUCT' AND object_id IN %s""",
                        (tuple(str(value) for value in product_ids),))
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
    return {'checks': checks, 'productOpenapi': product_openapi,
            'platformOpenapi': platform_openapi, 'productCount': len(product_ids),
            'eventCount': len(event_ids), 'verifiedAt': datetime.now(timezone.utc).isoformat()}
