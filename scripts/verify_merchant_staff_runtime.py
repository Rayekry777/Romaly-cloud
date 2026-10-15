"""Run the uncommitted merchant staff slice against real VM MySQL and Redis."""
import contextlib
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import time
import urllib.error
import urllib.request

import pymysql

from merchant_service_env import ensure_merchant_service_env
from merchant_identity_env import ensure_merchant_identity_env
from merchant_platform_audit_env import ensure_merchant_platform_audit_env
from merchant_platform_media_env import ensure_merchant_platform_media_env
from merchant_staff_scenarios import exercise
from remote import connect
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / 'roamly-merchant/target/roamly-merchant-1.0.0-SNAPSHOT.jar'


def read_env(sftp, path):
    with sftp.open(path) as stream:
        return dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)


def request(base, method, path, body=None, token=None, expected=200, headers=None):
    request_headers = dict(headers or {})
    request_headers.setdefault('Content-Type', 'application/json')
    if token:
        request_headers['Authorization'] = 'Bearer ' + token
    value = urllib.request.Request(
        base + path,
        data=None if body is None else json.dumps(body).encode(),
        headers=request_headers,
        method=method)
    try:
        response = urllib.request.urlopen(value, timeout=30)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        if response.status != expected:
            code = json.loads(raw).get('code') if raw else None
            raise AssertionError(f'{method} {path}: expected {expected}, got {response.status}; code={code}')
        return json.loads(raw) if raw else None


def document(base, path, expected=200):
    try:
        response = urllib.request.urlopen(base + path, timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        if response.status != expected:
            raise AssertionError(f'{path}: expected {expected}, got {response.status}')
        return json.load(response) if path.endswith('api-docs') and expected == 200 else None


if not JAR.is_file():
    raise SystemExit('Package roamly-merchant before runtime verification')

with connect() as ssh, contextlib.ExitStack() as stack:
    mysql_port = stack.enter_context(forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306))
    redis_port = stack.enter_context(forward(ssh, container_ip(ssh, 'roamly-cloud-redis-1'), 6379))
    merchant_trust, _ = ensure_merchant_service_env(ssh)
    _, media_caller_path, _ = ensure_merchant_platform_media_env(ssh)
    _, identity_caller_path = ensure_merchant_identity_env(ssh)
    audit_caller_path, _, _ = ensure_merchant_platform_audit_env(ssh)
    with ssh.open_sftp() as sftp:
        core = read_env(sftp, '/home/ub001/roamly-cloud/core/.env')
        receiver = read_env(sftp, merchant_trust)
        media_caller = read_env(sftp, media_caller_path)
        identity_caller = read_env(sftp, identity_caller_path)
        audit_caller = read_env(sftp, audit_caller_path)

    with socket.socket() as free:
        free.bind(('127.0.0.1', 0))
        port = free.getsockname()[1]
    env = dict(
        os.environ,
        SPRING_PROFILES_ACTIVE='dev',
        SERVER_PORT=str(port),
        DB_HOST='127.0.0.1',
        DB_PORT=str(mysql_port),
        MERCHANT_DB_PASSWORD=core['MERCHANT_DB_PASSWORD'],
        REDIS_HOST='127.0.0.1',
        REDIS_PORT=str(redis_port),
        REDIS_PASSWORD=core['REDIS_PASSWORD'],
        INTERNAL_TRUSTED_KEYS_JSON=receiver['INTERNAL_TRUSTED_KEYS_JSON'],
        RAY_INTERNAL_MEDIA_CALLER=media_caller['RAY_INTERNAL_MEDIA_CALLER'],
        RAY_INTERNAL_MEDIA_KEY_ID=media_caller['RAY_INTERNAL_MEDIA_KEY_ID'],
        RAY_INTERNAL_MEDIA_PRIVATE_KEY=media_caller['RAY_INTERNAL_MEDIA_PRIVATE_KEY'],
        RAY_INTERNAL_IDENTITY_CALLER=identity_caller['RAY_INTERNAL_IDENTITY_CALLER'],
        RAY_INTERNAL_IDENTITY_KEY_ID=identity_caller['RAY_INTERNAL_IDENTITY_KEY_ID'],
        RAY_INTERNAL_IDENTITY_PRIVATE_KEY=identity_caller['RAY_INTERNAL_IDENTITY_PRIVATE_KEY'],
        RAY_INTERNAL_AUDIT_CALLER=audit_caller['RAY_INTERNAL_AUDIT_CALLER'],
        RAY_INTERNAL_AUDIT_KEY_ID=audit_caller['RAY_INTERNAL_AUDIT_KEY_ID'],
        RAY_INTERNAL_AUDIT_PRIVATE_KEY=audit_caller['RAY_INTERNAL_AUDIT_PRIVATE_KEY'],
        RAY_MERCHANT_INVITATION_HMAC_SECRET=secrets.token_hex(32),
        SMS_MODE='MOCK',
        SMS_MOCK_CODE='123456')
    log_path = ROOT / '.runtime/merchant-staff-runtime.log'
    with log_path.open('w', encoding='utf-8') as log:
        process = subprocess.Popen([
            'java', '-jar', str(JAR), '--spring.cloud.nacos.discovery.enabled=false'
        ], cwd=ROOT, env=env, stdout=log, stderr=subprocess.STDOUT)
        try:
            base = f'http://127.0.0.1:{port}'
            for _ in range(90):
                if process.poll() is not None:
                    raise RuntimeError('Merchant runtime startup failed; inspect restricted runtime log')
                try:
                    api = document(base, '/v3/api-docs')
                    break
                except (OSError, AssertionError):
                    time.sleep(1)
            else:
                raise RuntimeError('Merchant runtime startup timed out')

            with pymysql.connect(
                    host='127.0.0.1', port=mysql_port, user='roamly_merchant',
                    password=core['MERCHANT_DB_PASSWORD'], database='roamly_merchant',
                    charset='utf8mb4', autocommit=True) as database:
                cases = exercise(
                    lambda method, path, body=None, token=None, expected=200, headers=None:
                        request(base, method, path, body, token, expected, headers),
                    database,
                    activation_fixed=True)
                with database.cursor() as cursor:
                    cursor.execute("""SELECT COUNT(*) FROM merchant_staff_invitation
                                      WHERE CHAR_LENGTH(credential_digest)<>64
                                         OR credential_digest NOT REGEXP '^[0-9a-f]{64}$'""")
                    if cursor.fetchone()[0] != 0:
                        raise AssertionError('Invitation table contains a non-HMAC credential digest')

            baseline = json.loads(
                (ROOT / 'docs/baseline/merchant-staff-samples.json').read_text(encoding='utf-8'))
            ignored = {'activate-existing-monolith-null-update-defect', 'activate-staff'}
            comparable = [case for case in cases if case['name'] not in ignored]
            baseline_comparable = [case for case in baseline['cases'] if case['name'] not in ignored]
            if comparable != baseline_comparable:
                raise AssertionError('Merchant staff behavior differs outside the documented activation fix')
            activation = next(case for case in cases if case['name'] == 'activate-staff')
            if activation != {'name': 'activate-staff', 'status': 200, 'code': 'OK',
                              'fixedMonolithDefect': True}:
                raise AssertionError('Merchant staff activation fix is not explicit and successful')

            expected = {
                ('get', '/v1/merchant/staff'): 'MerchantStaffController_list',
                ('post', '/v1/merchant/staff-invitations'): 'MerchantStaffController_invite',
                ('post', '/v1/merchant/staff-invitations/acceptance'): 'MerchantStaffController_accept',
                ('post', '/v1/merchant/staff-invitations/{id}/revocation'): 'MerchantStaffController_revoke',
                ('post', '/v1/merchant/staff/{id}/disablement'): 'MerchantStaffController_disable',
                ('post', '/v1/merchant/staff/{id}/activation'): 'MerchantStaffController_activate'
            }
            source_operations = {
                (item['method'].lower(), item['path']): item for item in json.loads(
                    (ROOT / 'docs/baseline/operations.json').read_text(encoding='utf-8'))
            }
            for (method, path), operation_id in expected.items():
                operation = api['paths'][path][method]
                if operation['operationId'] != operation_id:
                    raise AssertionError(f'Unexpected operationId for {method} {path}')
                if operation.get('security') != [{'BearerAuth': []}]:
                    raise AssertionError(f'Missing merchant security for {method} {path}')
                if not set(source_operations[(method, path)]['responses']) <= set(operation['responses']):
                    raise AssertionError(f'Missing baseline responses for {method} {path}')
                if method == 'post':
                    parameters = operation.get('parameters', [])
                    key = next(item for item in parameters if item['name'] == 'Idempotency-Key')
                    if not key['required'] or key['schema']['pattern'] != '[A-Za-z0-9._:-]{8,128}':
                        raise AssertionError(f'Invalid idempotency contract for {path}')
            acceptance_schema = api['components']['schemas']['MerchantStaffAcceptanceDTO']
            if acceptance_schema['properties']['credentialCode']['pattern'] != r'\d{6}':
                raise AssertionError('Invitation credential schema lost its six-digit constraint')
            document(base, '/doc.html')
            document(base, '/swagger-ui.html', 404)
        finally:
            process.terminate()
            process.wait(timeout=30)

(ROOT / 'docs/openapi/merchant.json').write_text(
    json.dumps(api, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
evidence = {
    'transport': 'LOCAL_MERCHANT_VM_MYSQL_REDIS',
    'baselineSourceCommit': baseline['sourceCommit'],
    'cases': len(cases),
    'monolithMatchedCases': len(comparable),
    'activationPersistenceFixVerified': True,
    'credentialDigestOnlyVerified': True,
    'openApiOperations': [f'{method.upper()} {path}' for method, path in expected],
    'flywayChanged': False,
    'secretsStored': False
}
(ROOT / 'docs/verification/merchant-staff-local.json').write_text(
    json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
print(f'PASS: {len(comparable)} staff cases match the monolith and activation succeeds with explicit NULL updates.')
