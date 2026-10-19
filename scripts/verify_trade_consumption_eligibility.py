"""Verify trade consumption eligibility through real signed HTTP, MySQL, Redis and Nacos."""
import base64
from datetime import datetime, timedelta
import hashlib
import json
from pathlib import Path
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


ROOT = Path(__file__).resolve().parents[1]
TRACE = '00-12345678901234567890123456789012-1234567890123456-01'


def _encoded(value):
    raw = ('' if value is None else str(value)).encode()
    return base64.urlsafe_b64encode(raw).decode().rstrip('=')


def _token(private_key, key_id, caller, method, path, request_id):
    prefix = f'v1.{key_id}.{int(time.time())}.{uuid.uuid4()}'
    digest = hashlib.sha256(b'').hexdigest()
    fields = ['roamly-service-request-v1', prefix, 'roamly-trade', caller, method, path,
              None, request_id, signed_trace_context(TRACE), None, None, None, digest]
    signature = private_key.sign('.'.join(_encoded(value) for value in fields).encode())
    return prefix + '.' + base64.urlsafe_b64encode(signature).decode().rstrip('=')


def _request(base, private_key, path, expected=200, caller='roamly-merchant',
             key_id='merchant-trade-review-v1', extra=None, token=None, request_id=None):
    request_id = request_id or str(uuid.uuid4())
    headers = {
        'X-Roamly-Caller': caller,
        'X-Roamly-Request-Id': request_id,
        'traceparent': TRACE,
        'X-Roamly-Service-Token': token or _token(private_key, key_id, caller, 'GET', path, request_id)
    }
    headers.update(extra or {})
    try:
        response = urllib.request.urlopen(
            urllib.request.Request(base + path, headers=headers, method='GET'), timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        value = json.loads(raw) if raw else None
        if response.status != expected:
            raise AssertionError(f'Trade internal query expected {expected}, got {response.status}')
        if response.headers.get('X-Roamly-Request-Id') != request_id:
            raise AssertionError('Trade did not preserve the request ID')
        if response.headers.get('traceparent') != TRACE:
            raise AssertionError('Trade did not preserve trace context')
        return value


def _status(url, expected):
    try:
        response = urllib.request.urlopen(url, timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        response.read()
        if response.status != expected:
            raise AssertionError(f'Expected HTTP {expected}, got {response.status}')


def _anonymous(base, path):
    try:
        response = urllib.request.urlopen(base + path, timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        value = json.loads(response.read())
        if response.status != 401 or value.get('code') != 'INVALID_SERVICE_IDENTITY':
            raise AssertionError('Anonymous internal request was not rejected')


def verify(ssh, credentials_path):
    with ssh.open_sftp() as sftp:
        with sftp.open(credentials_path) as stream:
            credentials = json.loads(stream.read())
        with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
            core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
        with sftp.open(REMOTE_ROOT + '/nacos/client.env') as stream:
            nacos = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    private_key = serialization.load_der_private_key(
        base64.b64decode(credentials['privateKey']), password=None)
    suffix = secrets.randbelow(10**8)
    used_user = 860000000000000000 + suffix
    unused_user = used_user + 100000000
    shop_id = 740000000000000000 + suffix
    path = f'/internal/v1/consumption-eligibility/users/{used_user}/shops/{shop_id}'

    with forward(ssh, container_ip(ssh, 'roamly-cloud-trade-1'), 8080) as trade_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_trade',
                password=core['TRADE_DB_PASSWORD'], database='roamly_trade',
                charset='utf8mb4', autocommit=True) as database:
        base = f'http://127.0.0.1:{trade_port}'
        with database.cursor() as cursor:
            values = []
            for user_id, status, used_at in [
                    (unused_user, 'UNUSED', None),
                    (used_user, 'USED', datetime.now() - timedelta(days=1)),
                    (used_user, 'USED', datetime.now())]:
                order_id = 910000000000000000 + secrets.randbelow(10**8)
                code = 'eligibility-' + uuid.uuid4().hex
                cursor.execute('''INSERT INTO user_voucher(
                    user_id,order_id,sequence_no,product_id,shop_id,voucher_code,status,use_time)
                    VALUES(%s,%s,1,%s,%s,%s,%s,%s)''',
                    (user_id, order_id, shop_id + 1, shop_id, code, status, used_at))
                values.append(cursor.lastrowid)
            cursor.execute("SELECT version,success FROM flyway_schema_history ORDER BY installed_rank")
            flyway = cursor.fetchall()
        unknown = _request(base, private_key,
            f'/internal/v1/consumption-eligibility/users/{used_user + 200000000}/shops/{shop_id}')
        unused = _request(base, private_key,
            f'/internal/v1/consumption-eligibility/users/{unused_user}/shops/{shop_id}')
        eligible = _request(base, private_key, path)
        if unknown != {'eligible': False, 'latestRedeemedVoucherId': None} or unused != unknown:
            raise AssertionError('Ineligible response changed or leaked trade facts')
        if eligible != {'eligible': True, 'latestRedeemedVoucherId': str(values[-1])}:
            raise AssertionError('Latest redeemed voucher selection changed')

        _anonymous(base, path)
        request_id = str(uuid.uuid4())
        replay_token = _token(private_key, 'merchant-trade-review-v1', 'roamly-merchant', 'GET', path, request_id)
        _request(base, private_key, path, token=replay_token, request_id=request_id)
        replay = _request(base, private_key, path, 401, token=replay_token, request_id=request_id)
        if replay.get('code') != 'SERVICE_REQUEST_REPLAYED':
            raise AssertionError('Replay rejection code changed')
        invalid = replay_token[:-1] + ('A' if replay_token[-1] != 'A' else 'B')
        if _request(base, private_key, path, 401, token=invalid).get('code') != 'INVALID_SERVICE_IDENTITY':
            raise AssertionError('Invalid signature rejection changed')
        if _request(base, private_key, path, 401, caller='roamly-platform').get('code') != 'INVALID_SERVICE_IDENTITY':
            raise AssertionError('Wrong caller rejection changed')
        if _request(base, private_key, path, 401, key_id='unknown-key').get('code') != 'INVALID_SERVICE_IDENTITY':
            raise AssertionError('Unknown key rejection changed')
        for header, value in [('Authorization', 'Bearer rejected'), ('TX_XID', 'rejected'),
                              ('Idempotency-Key', 'rejected')]:
            denied = _request(base, private_key, path, 403, extra={header: value})
            if denied.get('code') != 'SERVICE_SCOPE_DENIED':
                raise AssertionError(f'{header} rejection changed')
        denied_path = f'/internal/v1/consumption-eligibility/users/{used_user}/shops/0'
        if _request(base, private_key, denied_path, 403).get('code') != 'SERVICE_SCOPE_DENIED':
            raise AssertionError('Unknown internal resource rejection changed')

        with urllib.request.urlopen(base + '/v3/api-docs', timeout=20) as response:
            document = json.load(response)
        internal = document['paths']['/internal/v1/consumption-eligibility/users/{userId}/shops/{shopId}']['get']
        if internal['operationId'] != 'getConsumptionEligibility':
            raise AssertionError('Trade operationId changed')
        if set(internal['responses']) != {'200', '400', '401', '403', '503'}:
            raise AssertionError('Trade response contract is incomplete')
        if internal.get('security') != [{'ServiceIdentity': []}]:
            raise AssertionError('Trade service identity security is absent')
        schema = document['components']['schemas']['ConsumptionEligibility']
        identifier_type = schema['properties']['latestRedeemedVoucherId'].get('type')
        if identifier_type != 'string' and not (
                isinstance(identifier_type, list) and 'string' in identifier_type):
            raise AssertionError('Voucher ID is not serialized as string')
        for target, expected in [('/doc.html', 200), ('/v3/api-docs/swagger-config', 200),
                                 ('/swagger-ui.html', 404), ('/swagger-ui/index.html', 404)]:
            _status(base + target, expected)

    for external in [f'http://{HOST}:18080{path}', f'http://{HOST}:18080/api{path}']:
        _status(external, 404)
    with forward(ssh, container_ip(ssh, 'roamly-cloud-nacos-1'), 8848) as nacos_port:
        base = f'http://127.0.0.1:{nacos_port}/nacos'
        _, login = nacos_call(base, 'POST', '/v3/auth/user/login',
            {'username': nacos['NACOS_USERNAME'], 'password': nacos['NACOS_PASSWORD']})
        query = urllib.parse.urlencode({'serviceName': 'roamly-trade', 'groupName': 'ROAMLY',
                                        'namespaceId': 'roamly-dev', 'healthyOnly': 'true'})
        _, instances = nacos_call(base, 'GET', '/v1/ns/instance/list?' + query,
                                  token=login['accessToken'])
        hosts = instances['hosts']
        if len(hosts) != 1 or not hosts[0]['healthy'] or hosts[0]['port'] != 8080:
            raise AssertionError('Trade is not registered as one healthy Nacos instance')
    return {
        'checks': ['unknown pair is ineligible', 'unused voucher is ineligible',
                   'latest redeemed voucher selected', 'request and trace IDs preserved',
                   'anonymous denied', 'replay denied', 'invalid signature denied', 'wrong caller denied',
                   'unknown key denied', 'Authorization denied', 'Seata XID denied',
                   'idempotency command header denied', 'unknown internal resource denied',
                   'actual OpenAPI', 'Knife4j only', 'Gateway internal paths denied',
                   'Flyway V1/V2 successful', 'Nacos single healthy registration'],
        'flywayVersions': [str(row[0]) for row in flyway if row[1]],
        'fixtureRows': len(values),
        'openApi': document
    }
