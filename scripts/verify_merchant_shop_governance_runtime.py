"""Run the uncommitted shop-governance slice against real VM dependencies."""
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

from merchant_identity_env import ensure_merchant_identity_env
from merchant_platform_audit_env import ensure_merchant_platform_audit_env
from merchant_platform_media_env import ensure_merchant_platform_media_env
from merchant_service_env import ensure_merchant_service_env
from merchant_shop_governance_scenarios import exercise
from remote import connect, HOST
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
    platform_port = stack.enter_context(forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080))
    identity_port = stack.enter_context(forward(ssh, container_ip(ssh, 'roamly-cloud-identity-1'), 8080))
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
    log_path = ROOT / '.runtime/merchant-shop-governance-runtime.log'
    with log_path.open('w', encoding='utf-8') as log:
        process = subprocess.Popen([
            'java', '-jar', str(JAR),
            '--ray.platform.media-url=http://127.0.0.1:' + str(platform_port),
            '--spring.cloud.openfeign.client.config.identityClient.url=http://127.0.0.1:' + str(identity_port),
            '--spring.cloud.openfeign.client.config.platformAuditClient.url=http://127.0.0.1:' + str(platform_port),
            '--spring.cloud.nacos.discovery.enabled=false'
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
                    charset='utf8mb4', autocommit=True) as merchant_db, pymysql.connect(
                    host='127.0.0.1', port=mysql_port, user='roamly_platform',
                    password=core['PLATFORM_DB_PASSWORD'], database='roamly_platform',
                    charset='utf8mb4', autocommit=True) as platform_db, pymysql.connect(
                    host='127.0.0.1', port=mysql_port, user='roamly_identity',
                    password=core['IDENTITY_DB_PASSWORD'], database='roamly_identity',
                    charset='utf8mb4', autocommit=True) as identity_db:
                prefix = 'sg-' + secrets.token_hex(4)
                password_hash = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'
                with identity_db.cursor() as cursor:
                    cursor.execute("""INSERT INTO admin_user(username,password_hash,display_name,role,status,
                                      force_password_change,version) VALUES(%s,%s,%s,'FINANCE','ACTIVE',0,0)""",
                                   (prefix + '-finance', password_hash, '门店治理财务'))
                    cursor.execute("""INSERT INTO admin_user(username,password_hash,display_name,role,status,
                                      force_password_change,version) VALUES(%s,%s,%s,'MERCHANT_REVIEWER','ACTIVE',0,0)""",
                                   (prefix + '-reviewer', password_hash, '门店治理审核员'))

                def routed(method, path, body=None, token=None, expected=200, headers=None):
                    target = base if path.startswith('/v1/admin/shops') else f'http://{HOST}:18080/api'
                    return request(target, method, path, body, token, expected, headers)

                cases = exercise(
                    routed, merchant_db,
                    reviewer_username=prefix + '-reviewer',
                    finance_username=prefix + '-finance',
                    audit_database=platform_db)

            baseline = json.loads(
                (ROOT / 'docs/baseline/merchant-shop-governance-samples.json').read_text(encoding='utf-8'))
            if cases != baseline['cases']:
                raise AssertionError('Shop governance behavior differs from isolated monolith baseline')

            expected = {
                ('get', '/v1/admin/shops'): 'AdminShopGovernanceController_list',
                ('get', '/v1/admin/shops/{shopId}'): 'AdminShopGovernanceController_get',
                ('post', '/v1/admin/shops/{shopId}/suspension'): 'AdminShopGovernanceController_suspend',
                ('post', '/v1/admin/shops/{shopId}/activation'): 'AdminShopGovernanceController_activate'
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
                    raise AssertionError(f'Missing admin security for {method} {path}')
                if not set(source_operations[(method, path)]['responses']) <= set(operation['responses']):
                    raise AssertionError(f'Missing baseline responses for {method} {path}')
                if method == 'post':
                    key = next(item for item in operation.get('parameters', [])
                               if item['name'] == 'Idempotency-Key')
                    if not key['required'] or key['schema']['pattern'] != '[A-Za-z0-9._:-]{8,128}':
                        raise AssertionError(f'Invalid idempotency contract for {path}')
            document(base, '/doc.html')
            document(base, '/swagger-ui.html', 404)
        finally:
            process.terminate()
            process.wait(timeout=30)

(ROOT / 'docs/openapi/merchant.json').write_text(
    json.dumps(api, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
evidence = {
    'transport': 'LOCAL_MERCHANT_VM_MYSQL_REDIS_PLATFORM_IDENTITY',
    'baselineSourceCommit': baseline['sourceCommit'],
    'cases': len(cases),
    'allMatched': True,
    'openApiOperations': [f'{method.upper()} {path}' for method, path in expected],
    'platformAuditIntegrated': True,
    'sessionInvalidationVerified': True,
    'selectiveAccountRestorationVerified': True,
    'flywayChanged': False,
    'secretsStored': False
}
(ROOT / 'docs/verification/merchant-shop-governance-local.json').write_text(
    json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
print(f'PASS: {len(cases)} shop-governance cases match the monolith.')
