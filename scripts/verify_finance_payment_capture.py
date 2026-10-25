"""Verify finance's signed payment-fact command on the VM without completing a real payment."""
import base64
import hashlib
import json
import secrets
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

from cryptography.hazmat.primitives import serialization
import pymysql

from remote import HOST, REMOTE_ROOT
from service_request_trace import signed_trace_context
from verify_nacos import call as nacos_call
from vm_tunnel import container_ip, forward


TRACE = '00-12345678901234567890123456789012-1234567890123456-01'
CALLER = 'roamly-trade'
KEY_ID = 'trade-finance-v1'
PATH = '/internal/v1/payments/captures'


def _field(value):
    raw = ('' if value is None else value).encode()
    return base64.urlsafe_b64encode(raw).decode().rstrip('=')


def token(private_key, request_id, idempotency_key, body, xid=None):
    prefix = f'v1.{KEY_ID}.{int(time.time())}.{uuid.uuid4()}'
    digest = hashlib.sha256(body).hexdigest()
    values = ['roamly-service-request-v1', prefix, 'roamly-finance', CALLER, 'POST',
              PATH, None, request_id, signed_trace_context(TRACE), None, xid,
              idempotency_key, digest]
    message = '.'.join(_field(value) for value in values).encode()
    signature = base64.urlsafe_b64encode(private_key.sign(message)).decode().rstrip('=')
    return prefix + '.' + signature


def call(base, private_key, body, key, expected=200, authorization=None,
         proof=None, request_id=None, xid=None):
    payload = json.dumps(body, separators=(',', ':')).encode()
    request_id = request_id or 'verify-finance-payment-' + uuid.uuid4().hex
    proof = proof or token(private_key, request_id, key, payload, xid)
    headers = {'Content-Type': 'application/json', 'X-Roamly-Caller': CALLER,
               'X-Roamly-Request-Id': request_id, 'traceparent': TRACE,
               'Idempotency-Key': key, 'X-Roamly-Service-Token': proof}
    if authorization:
        headers['Authorization'] = authorization
    if xid:
        headers['TX_XID'] = xid
    request = urllib.request.Request(base + PATH, data=payload, headers=headers, method='POST')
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
        raise AssertionError(f'Expected {expected}, got {status} ({code})')
    return value, proof, request_id


def request_status(url, expected):
    request = urllib.request.Request(url)
    try:
        response = urllib.request.urlopen(request, timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw, status = response.read(), response.status
        content_type = response.headers.get_content_type()
    if status != expected:
        raise AssertionError(f'Expected HTTP {expected}, got {status}')
    return json.loads(raw) if raw and (content_type == 'application/json'
                                       or content_type.endswith('+json')) else raw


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
    order_id = 9_610_000_000 + int(suffix)
    user_id = 9_620_000_000 + int(suffix)
    shop_id = 9_630_000_000 + int(suffix)
    unique_order = order_id + 1
    failed_key = 'finance-failed-' + suffix
    success_key = 'finance-success-' + suffix
    direct_keys = ('direct-success-' + suffix, 'direct-refund-' + suffix)
    nonces = []
    transaction_ids = []
    direct_ids = (9_640_000_000 + int(suffix), 9_650_000_000 + int(suffix))
    checks = []
    document = None
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
            environment = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                               if '=' in line)
        with sftp.open(REMOTE_ROOT + '/nacos/client.env') as stream:
            nacos = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                         if '=' in line)
        with sftp.open(credentials_path) as stream:
            credentials = json.loads(stream.read())
    private_key = serialization.load_der_private_key(
        base64.b64decode(credentials['privateKey']), password=None)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-finance-1'), 8080) as finance_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-finance-1'), 9090) as management_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port:
        base = f'http://127.0.0.1:{finance_port}'
        health = request_status(
            f'http://127.0.0.1:{management_port}/actuator/health/readiness', 200)
        if health.get('status') != 'UP':
            raise AssertionError('Finance readiness is not UP')
        db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_finance',
            password=environment['FINANCE_DB_PASSWORD'], database='roamly_finance',
            charset='utf8mb4', autocommit=True)
        try:
            anonymous = urllib.request.Request(base + PATH, data=b'{}', method='POST',
                                               headers={'Content-Type': 'application/json'})
            try:
                response = urllib.request.urlopen(anonymous, timeout=10)
            except urllib.error.HTTPError as error:
                response = error
            with response:
                response.read()
                if response.status != 401:
                    raise AssertionError('Anonymous payment command was not rejected')
            body = {'orderId': str(order_id), 'userId': str(user_id), 'shopId': str(shop_id),
                    'amount': 9900, 'provider': 'MOCK', 'scenario': 'MOCK_FAILURE',
                    'occurredAt': '2026-10-25T10:30:15'}
            failed, proof, request_id = call(base, private_key, body, failed_key)
            nonces.append(proof.split('.')[3])
            transaction_ids.append(int(failed['transactionId']))
            if failed['orderId'] != str(order_id) or failed['status'] != 'FAILED' \
                    or failed['amount'] != 9900 or failed['failureReason'] != '模拟支付失败':
                raise AssertionError('Failed payment fact differs')
            repeated, proof, _ = call(base, private_key, body, failed_key)
            nonces.append(proof.split('.')[3])
            if repeated != failed:
                raise AssertionError('Idempotent failed payment did not return the original receipt')
            changed = dict(body, amount=9901)
            conflict, proof, _ = call(base, private_key, changed, failed_key, 409)
            nonces.append(proof.split('.')[3])
            if conflict.get('code') != 'PAYMENT_IDEMPOTENCY_CONFLICT':
                raise AssertionError('Changed replay did not preserve payment idempotency conflict')
            checks.append('failed payment fact, deterministic replay and changed-request conflict')

            payload = json.dumps(body, separators=(',', ':')).encode()
            replay_request = urllib.request.Request(base + PATH, data=payload, method='POST', headers={
                'Content-Type': 'application/json', 'X-Roamly-Caller': CALLER,
                'X-Roamly-Request-Id': request_id, 'traceparent': TRACE,
                'Idempotency-Key': failed_key, 'X-Roamly-Service-Token': proof})
            try:
                replay_response = urllib.request.urlopen(replay_request, timeout=10)
            except urllib.error.HTTPError as error:
                replay_response = error
            with replay_response:
                replay_value = json.loads(replay_response.read())
                if replay_response.status != 401 or replay_value.get('code') != 'INVALID_SERVICE_IDENTITY':
                    raise AssertionError('Mismatched signed replay was not rejected')
            external, proof, _ = call(base, private_key, body, 'finance-external-' + suffix,
                                      403, authorization='Bearer external-token')
            if external.get('code') != 'SERVICE_SCOPE_DENIED':
                raise AssertionError('External Authorization was not rejected')
            checks.append('anonymous, signed context and external bearer boundaries')

            success_body = dict(body, orderId=str(order_id + 2), scenario='MOCK_SUCCESS')
            blocked, proof, _ = call(base, private_key, success_body, success_key, 409)
            nonces.append(proof.split('.')[3])
            if blocked.get('code') != 'PAYMENT_GLOBAL_TRANSACTION_REQUIRED':
                raise AssertionError('Successful payment without XID was not rejected')
            with db.cursor() as cursor:
                cursor.execute("SELECT COUNT(*) FROM payment_transaction WHERE order_id=%s",
                               (order_id + 2,))
                if cursor.fetchone()[0] != 0:
                    raise AssertionError('Blocked success created a payment fact')
                cursor.execute("SELECT COUNT(*) FROM fund_ledger_entry WHERE order_id=%s",
                               (order_id + 2,))
                if cursor.fetchone()[0] != 0:
                    raise AssertionError('Blocked success created a ledger fact')
            checks.append('successful payment is closed unless an inbound Seata XID is active')

            with db.cursor() as cursor:
                cursor.execute("""SELECT status,amount,failure_reason FROM payment_transaction
                    WHERE order_id=%s AND idempotency_key=%s""", (order_id, failed_key))
                if cursor.fetchone() != ('FAILED', 9900, '模拟支付失败'):
                    raise AssertionError('Stored failed payment differs')
                cursor.execute("SELECT COUNT(*) FROM fund_ledger_entry WHERE order_id=%s", (order_id,))
                if cursor.fetchone()[0] != 0:
                    raise AssertionError('Failed payment unexpectedly created a ledger entry')
                cursor.execute("""SELECT COUNT(*) FROM command_deduplication
                    WHERE caller_service=%s AND command_type='PAYMENT_CAPTURE'
                      AND idempotency_key=%s AND response_json IS NOT NULL""", (CALLER, failed_key))
                if cursor.fetchone()[0] != 1:
                    raise AssertionError('Payment command receipt differs')
            checks.append('payment and command receipt share finance local transaction')

            with db.cursor() as cursor:
                cursor.execute("""INSERT INTO payment_transaction
                    (id,order_id,user_id,idempotency_key,provider,status,amount,created_time,updated_time)
                    VALUES(%s,%s,%s,%s,'MOCK','SUCCEEDED',9900,NOW(),NOW())""",
                    (direct_ids[0], unique_order, user_id, direct_keys[0]))
                try:
                    cursor.execute("""INSERT INTO payment_transaction
                        (id,order_id,user_id,idempotency_key,provider,status,amount,created_time,updated_time)
                        VALUES(%s,%s,%s,%s,'MOCK','PARTIALLY_REFUNDED',9900,NOW(),NOW())""",
                        (direct_ids[1], unique_order, user_id, direct_keys[1]))
                except pymysql.IntegrityError as error:
                    if error.args[0] != 1062:
                        raise
                else:
                    raise AssertionError('Completed payment uniqueness did not reject a second lifecycle')
            checks.append('V3 database uniqueness covers success and refund-completed statuses')

            document = request_status(base + '/v3/api-docs', 200)
            verify_refs(document)
            operation = document.get('paths', {}).get(PATH, {}).get('post')
            if not operation or operation.get('operationId') != 'capturePaymentFact' \
                    or operation.get('security') != [{'ServiceIdentity': []}]:
                raise AssertionError('Finance deployed OpenAPI operation differs')
            schemas = document.get('components', {}).get('schemas', {})
            receipt = schemas.get('PaymentCaptureReceipt', {})
            if receipt.get('properties', {}).get('transactionId', {}).get('type') != 'string' \
                    or receipt.get('properties', {}).get('orderId', {}).get('type') != 'string':
                raise AssertionError('Finance receipt IDs are not documented as strings')
            request_status(base + '/doc.html', 200)
            request_status(base + '/swagger-ui.html', 404)
            checks.append('actual OpenAPI schemas, service security and Knife4j-only policy')

            with db.cursor() as cursor:
                cursor.execute('SELECT version,success FROM flyway_schema_history ORDER BY installed_rank')
                flyway = [str(row[0]) for row in cursor.fetchall() if row[1]]
                if flyway != ['1', '2', '3']:
                    raise AssertionError('Finance Flyway history differs')
                cursor.execute("""SELECT EXTRA FROM information_schema.columns
                    WHERE table_schema='roamly_finance' AND table_name='payment_transaction'
                      AND column_name='completed_order_id'""")
                if 'STORED GENERATED' not in (cursor.fetchone() or ('',))[0].upper():
                    raise AssertionError('Completed-order generated column differs')
                cursor.execute("""SELECT COUNT(*) FROM information_schema.statistics
                    WHERE table_schema='roamly_finance' AND table_name='payment_transaction'
                      AND index_name='uk_payment_transaction_completed_order' AND non_unique=0""")
                if cursor.fetchone()[0] != 1:
                    raise AssertionError('Completed-order unique index differs')
                try:
                    cursor.execute('SELECT COUNT(*) FROM roamly_trade.voucher_order')
                except pymysql.MySQLError as error:
                    if error.args[0] != 1142:
                        raise
                else:
                    raise AssertionError('Finance account can read trade database')
            checks.append('Flyway V1/V2/V3, generated uniqueness and cross-database denial')
        finally:
            with db.cursor() as cursor:
                cursor.execute("DELETE FROM fund_ledger_entry WHERE order_id IN (%s,%s,%s)",
                               (order_id, order_id + 2, unique_order))
                cursor.execute("DELETE FROM payment_transaction WHERE order_id IN (%s,%s,%s)",
                               (order_id, order_id + 2, unique_order))
                cursor.execute("""DELETE FROM command_deduplication
                    WHERE caller_service=%s AND command_type='PAYMENT_CAPTURE'
                      AND idempotency_key IN (%s,%s)""", (CALLER, failed_key, success_key))
                if nonces:
                    placeholders = ','.join(['%s'] * len(nonces))
                    cursor.execute("DELETE FROM command_deduplication WHERE caller_service=%s "
                                   "AND command_type='INTERNAL_REQUEST_NONCE' AND idempotency_key IN ("
                                   + placeholders + ')', (CALLER, *nonces))
                cursor.execute("SELECT COUNT(*) FROM payment_transaction WHERE order_id IN (%s,%s,%s)",
                               (order_id, order_id + 2, unique_order))
                if cursor.fetchone()[0] != 0:
                    raise AssertionError('Finance payment fixtures were not cleaned')
            db.close()
    checks.append('all payment, command and nonce fixtures cleaned')

    for path in (PATH, '/api' + PATH):
        request_status(f'http://{HOST}:18080{path}', 404)
    checks.append('Gateway rejects finance internal payment paths')

    with forward(ssh, container_ip(ssh, 'roamly-cloud-nacos-1'), 8848) as nacos_port:
        base = f'http://127.0.0.1:{nacos_port}/nacos'
        _, login = nacos_call(base, 'POST', '/v3/auth/user/login',
            {'username': nacos['NACOS_USERNAME'], 'password': nacos['NACOS_PASSWORD']})
        query = urllib.parse.urlencode({'serviceName': 'roamly-finance', 'groupName': 'ROAMLY',
                                        'namespaceId': 'roamly-dev', 'healthyOnly': 'true'})
        _, instances = nacos_call(base, 'GET', '/v1/ns/instance/list?' + query,
                                  token=login['accessToken'])
        hosts = instances['hosts']
        if len(hosts) != 1 or not hosts[0]['healthy'] or hosts[0]['port'] != 8080:
            raise AssertionError('Finance is not registered as one healthy Nacos instance')
    checks.append('Nacos has one healthy finance instance')
    return {'checks': checks, 'openApi': document, 'flywayVersions': ['1', '2', '3'],
            'fixtureRows': 0}
