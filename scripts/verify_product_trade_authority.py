"""Verify product transaction authority against the VM's real MySQL and HTTP runtime."""
from concurrent.futures import ThreadPoolExecutor
import base64
import hashlib
import json
import secrets
import time
import urllib.error
import urllib.request
import uuid

from cryptography.hazmat.primitives import serialization
import pymysql

from remote import HOST, REMOTE_ROOT
from service_request_trace import signed_trace_context
from vm_tunnel import container_ip, forward


TRACE = '00-12345678901234567890123456789012-1234567890123456-01'
CALLER = 'roamly-trade'
KEY_ID = 'trade-product-v1'


def _field(value):
    raw = ('' if value is None else value).encode()
    return base64.urlsafe_b64encode(raw).decode().rstrip('=')


def token(private_key, method, path, request_id, idempotency_key, body):
    prefix = f'v1.{KEY_ID}.{int(time.time())}.{uuid.uuid4()}'
    digest = hashlib.sha256(body).hexdigest()
    values = ['roamly-service-request-v1', prefix, 'roamly-product', CALLER, method, path,
              None, request_id, signed_trace_context(TRACE), None, None, idempotency_key, digest]
    message = '.'.join(_field(value) for value in values).encode()
    signature = base64.urlsafe_b64encode(private_key.sign(message)).decode().rstrip('=')
    return prefix + '.' + signature


def call(base, private_key, method, path, body=None, key=None, expected=200,
         authorization=None, reuse_token=None):
    payload = b'' if body is None else json.dumps(body, separators=(',', ':')).encode()
    request_id = 'verify-product-trade-' + uuid.uuid4().hex
    proof = reuse_token or token(private_key, method, path, request_id, key, payload)
    headers = {'X-Roamly-Caller': CALLER, 'X-Roamly-Request-Id': request_id,
               'traceparent': TRACE, 'X-Roamly-Service-Token': proof}
    if body is not None:
        headers['Content-Type'] = 'application/json'
    if key is not None:
        headers['Idempotency-Key'] = key
    if authorization is not None:
        headers['Authorization'] = authorization
    request = urllib.request.Request(base + path, data=None if body is None else payload,
                                     headers=headers, method=method)
    try:
        response = urllib.request.urlopen(request, timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw, status = response.read(), response.status
    value = json.loads(raw) if raw else None
    accepted = expected if isinstance(expected, tuple) else (expected,)
    if status not in accepted:
        code = value.get('code') if isinstance(value, dict) else None
        raise AssertionError(f'{method} {path}: expected {expected}, got {status} ({code})')
    return value, proof, request_id


def gateway_internal_is_blocked(path):
    request = urllib.request.Request(f'http://{HOST}:18080/api{path}')
    try:
        response = urllib.request.urlopen(request, timeout=15)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        response.read()
        if response.status not in (403, 404):
            raise AssertionError(f'Gateway exposed internal path with status {response.status}')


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
        raise AssertionError('Missing OpenAPI schemas: ' + ','.join(sorted(set(missing))))


def verify(ssh, credentials_path):
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    product_id = 8_880_000_000 + int(suffix)
    exhausted_id = product_id + 1
    concurrent_id = product_id + 2
    keys = [f'{name}-{suffix}' for name in (
        'reserve', 'reserve-changed', 'reserve-unavailable', 'restore', 'sold',
        'concurrent-a', 'concurrent-b')]
    nonces = []
    checks = []
    product_openapi = None
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
            environment = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
        with sftp.open(credentials_path) as stream:
            credentials = json.loads(stream.read())
    private_key = serialization.load_der_private_key(
        base64.b64decode(credentials['privateKey']), password=None)
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-product-1'), 8080) as product_port:
        base = f'http://127.0.0.1:{product_port}'
        db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_product',
            password=environment['PRODUCT_DB_PASSWORD'], database='roamly_product', autocommit=True)
        try:
            with db.cursor() as cursor:
                for value, stock, status in ((product_id, 2, 'ON_SALE'),
                        (exhausted_id, 4, 'OFF_SALE'), (concurrent_id, 1, 'ON_SALE')):
                    cursor.execute('''INSERT INTO voucher_product(
                        id,shop_id,product_type,title,detail_media_ids_json,price_amount,market_amount,
                        merchant_subsidy_amount,platform_discount_amount,total_use_count,total_stock,
                        available_stock,sold_count,purchase_limit,sale_begin_time,sale_end_time,
                        validity_type,valid_days,usage_rules_json,excluded_dates_json,review_status,
                        sale_status,version)
                        VALUES(%s,77,'MULTI_USE','交易权威验收','[]',500,700,20,30,8,10,%s,5,3,
                        DATE_SUB(NOW(),INTERVAL 1 DAY),DATE_ADD(NOW(),INTERVAL 1 DAY),
                        'DAYS_AFTER_PURCHASE',30,'[]','[]','APPROVED',%s,4)''',
                        (value, stock, status))
                cursor.execute('''UPDATE voucher_product
                    SET refund_anytime=1,refund_expired=1 WHERE id=%s''', (product_id,))

            # Missing identity and forbidden contexts fail before controller execution.
            request = urllib.request.Request(base + f'/internal/v1/products/{product_id}/purchase-snapshot')
            try:
                anonymous = urllib.request.urlopen(request, timeout=10)
            except urllib.error.HTTPError as error:
                anonymous = error
            with anonymous:
                if anonymous.status != 401:
                    raise AssertionError('Anonymous internal request was not rejected')
            call(base, private_key, 'GET', f'/internal/v1/products/{product_id}/purchase-snapshot',
                 expected=403, authorization='Bearer external-token')
            checks.append('service identity, external bearer and method/path boundary')

            snapshot, proof, request_id = call(base, private_key, 'GET',
                f'/internal/v1/products/{product_id}/purchase-snapshot')
            nonces.append(proof.split('.')[3])
            if snapshot['productId'] != str(product_id) or snapshot['shopId'] != '77' \
                    or snapshot['priceAmount'] != 500 or snapshot['availableStock'] != 2 \
                    or snapshot['merchantSubsidyAmount'] != 20 \
                    or snapshot['platformDiscountAmount'] != 30 \
                    or snapshot.get('refundAnytime') is not True \
                    or snapshot.get('refundExpired') is not True:
                raise AssertionError('Purchase snapshot differs from product facts')
            # Reusing one signed token with its original request ID must be rejected.
            headers = {'X-Roamly-Caller': CALLER, 'X-Roamly-Request-Id': request_id,
                       'traceparent': TRACE, 'X-Roamly-Service-Token': proof}
            replay = urllib.request.Request(base + f'/internal/v1/products/{product_id}/purchase-snapshot',
                                            headers=headers)
            try:
                replay_response = urllib.request.urlopen(replay, timeout=10)
            except urllib.error.HTTPError as error:
                replay_response = error
            with replay_response:
                replay_body = json.loads(replay_response.read())
                if replay_response.status != 401 or replay_body.get('code') != 'SERVICE_REQUEST_REPLAYED':
                    raise AssertionError('Signed nonce replay was not rejected')
            checks.append('minimal purchase snapshot and database-backed nonce replay rejection')

            reserve, proof, _ = call(base, private_key, 'POST',
                f'/internal/v1/products/{product_id}/stock-reservations', {'quantity': 2}, keys[0])
            nonces.append(proof.split('.')[3])
            if reserve['availableStock'] != 0 or reserve['saleStatus'] != 'SOLD_OUT' or reserve['version'] != 5:
                raise AssertionError('Reserve did not preserve sold-out transition')
            repeated, proof, _ = call(base, private_key, 'POST',
                f'/internal/v1/products/{product_id}/stock-reservations', {'quantity': 2}, keys[0])
            nonces.append(proof.split('.')[3])
            if repeated != reserve:
                raise AssertionError('Idempotent reserve did not return original receipt')
            changed, proof, _ = call(base, private_key, 'POST',
                f'/internal/v1/products/{product_id}/stock-reservations', {'quantity': 1}, keys[0], 409)
            nonces.append(proof.split('.')[3])
            if changed.get('code') != 'PRODUCT_COMMAND_IDEMPOTENCY_CONFLICT':
                raise AssertionError('Changed replay did not preserve idempotency conflict')
            unavailable, proof, _ = call(base, private_key, 'POST',
                f'/internal/v1/products/{product_id}/stock-reservations', {'quantity': 1}, keys[2], 409)
            nonces.append(proof.split('.')[3])
            if unavailable.get('code') != 'VOUCHER_OUT_OF_STOCK':
                raise AssertionError('Unavailable reserve error differs')
            checks.append('conditional reserve, SOLD_OUT transition and business idempotency')

            restored, proof, _ = call(base, private_key, 'POST',
                f'/internal/v1/products/{product_id}/stock-restorations', {'quantity': 2}, keys[3])
            nonces.append(proof.split('.')[3])
            if restored['availableStock'] != 2 or restored['saleStatus'] != 'ON_SALE' or restored['version'] != 6:
                raise AssertionError('Restore did not preserve monolith state transition')
            sold, proof, _ = call(base, private_key, 'POST',
                f'/internal/v1/products/{product_id}/sales-confirmations', {'quantity': 2}, keys[4])
            nonces.append(proof.split('.')[3])
            if sold['soldCount'] != 7 or sold['version'] != 7:
                raise AssertionError('Sold confirmation differs')
            checks.append('idempotent stock restoration and sold-count confirmation')

            blocked, proof, _ = call(base, private_key, 'POST',
                f'/internal/v1/products/{exhausted_id}/stock-reservations', {'quantity': 1},
                keys[1], 409)
            nonces.append(proof.split('.')[3])
            if blocked.get('code') != 'VOUCHER_OUT_OF_STOCK':
                raise AssertionError('Off-sale product was not rejected')
            invalid, proof, _ = call(base, private_key, 'POST',
                f'/internal/v1/products/{product_id}/stock-restorations', {'quantity': 0},
                'invalid-' + suffix, 400)
            nonces.append(proof.split('.')[3])
            if invalid.get('code') != 'VALIDATION_FAILED':
                raise AssertionError('Quantity validation differs')
            missing, proof, _ = call(base, private_key, 'GET',
                f'/internal/v1/products/{product_id + 999}/purchase-snapshot', expected=404)
            nonces.append(proof.split('.')[3])
            if missing.get('code') != 'VOUCHER_PRODUCT_NOT_FOUND':
                raise AssertionError('Missing product error differs')
            checks.append('off-sale, validation and missing-product failures leave facts unchanged')

            def contender(index):
                value, proof_value, _ = call(base, private_key, 'POST',
                    f'/internal/v1/products/{concurrent_id}/stock-reservations', {'quantity': 1},
                    keys[5 + index], expected=(200, 409))
                return (200 if 'availableStock' in value else 409), value, proof_value
            with ThreadPoolExecutor(max_workers=2) as executor:
                results = list(executor.map(contender, range(2)))
            nonces.extend(item[2].split('.')[3] for item in results)
            if sorted(item[0] for item in results) != [200, 409]:
                raise AssertionError('Concurrent reserve did not produce one legal winner')
            checks.append('two-key concurrent reserve has one winner and no negative stock')

            with db.cursor() as cursor:
                cursor.execute('SELECT available_stock,sold_count,sale_status,version FROM voucher_product WHERE id=%s',
                               (product_id,))
                if cursor.fetchone() != (2, 7, 'ON_SALE', 7):
                    raise AssertionError('Final product facts differ')
                cursor.execute('SELECT available_stock,version FROM voucher_product WHERE id=%s', (concurrent_id,))
                if cursor.fetchone() != (0, 5):
                    raise AssertionError('Concurrent reserve facts differ')
                cursor.execute("""SELECT command_type,idempotency_key,response_json IS NOT NULL
                    FROM command_deduplication WHERE caller_service='roamly-trade'
                      AND idempotency_key IN (%s,%s,%s,%s,%s,%s,%s)""", tuple(keys))
                rows = cursor.fetchall()
                successful = {(row[0], row[1]) for row in rows if row[2] == 1}
                expected = {('PRODUCT_STOCK_RESERVE', keys[0]), ('PRODUCT_STOCK_RESTORE', keys[3]),
                            ('PRODUCT_SOLD_CONFIRM', keys[4])}
                if not expected.issubset(successful) or len([r for r in rows if r[1] == keys[0]]) != 1:
                    raise AssertionError('Command deduplication facts differ')
            checks.append('real MySQL facts and command receipts share product database')

            with urllib.request.urlopen(base + '/v3/api-docs', timeout=20) as response:
                product_openapi = json.loads(response.read())
            verify_refs(product_openapi)
            paths = product_openapi.get('paths', {})
            required = [f'/internal/v1/products/{{productId}}/{suffix}' for suffix in
                        ('purchase-snapshot', 'stock-reservations', 'stock-restorations', 'sales-confirmations')]
            if not all(path in paths for path in required):
                raise AssertionError('Deployed OpenAPI misses product trade routes')
            if 'ServiceIdentity' not in product_openapi.get('components', {}).get('securitySchemes', {}):
                raise AssertionError('Deployed OpenAPI misses service identity scheme')
            with urllib.request.urlopen(base + '/doc.html', timeout=15) as response:
                if response.status != 200:
                    raise AssertionError('Knife4j documentation unavailable')
            try:
                swagger = urllib.request.urlopen(base + '/swagger-ui.html', timeout=10)
            except urllib.error.HTTPError as error:
                swagger = error
            with swagger:
                if swagger.status != 404:
                    raise AssertionError('Swagger UI should remain disabled')
            gateway_internal_is_blocked(f'/internal/v1/products/{product_id}/purchase-snapshot')
            checks.append('actual OpenAPI, Knife4j policy and Gateway internal isolation')

            with db.cursor() as cursor:
                cursor.execute('SELECT version FROM flyway_schema_history ORDER BY installed_rank')
                if [row[0] for row in cursor.fetchall()] != ['1', '2']:
                    raise AssertionError('Product Flyway history changed')
            checks.append('product V2 schema unchanged')
        finally:
            with db.cursor() as cursor:
                if keys:
                    cursor.execute("""DELETE FROM command_deduplication
                        WHERE caller_service='roamly-trade' AND idempotency_key IN (%s,%s,%s,%s,%s,%s,%s)""",
                        tuple(keys))
                if nonces:
                    placeholders = ','.join(['%s'] * len(nonces))
                    cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-trade' "
                                   "AND command_type='INTERNAL_REQUEST_NONCE' AND idempotency_key IN ("
                                   + placeholders + ')', tuple(nonces))
                cursor.execute('DELETE FROM voucher_product WHERE id IN (%s,%s,%s)',
                               (product_id, exhausted_id, concurrent_id))
                cursor.execute('SELECT COUNT(*) FROM voucher_product WHERE id IN (%s,%s,%s)',
                               (product_id, exhausted_id, concurrent_id))
                if cursor.fetchone()[0] != 0:
                    raise AssertionError('Product trade fixtures were not cleaned')
            db.close()
    checks.append('all product and command fixtures cleaned')
    return {'checks': checks, 'productOpenapi': product_openapi, 'fixtureCount': 3,
            'commandKeyCount': len(keys)}
