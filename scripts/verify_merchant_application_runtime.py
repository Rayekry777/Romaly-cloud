"""Run the uncommitted merchant onboarding slice against real VM MySQL/Redis/platform without replacing containers."""
import contextlib
import json
import os
from pathlib import Path
import socket
import secrets
import subprocess
import time
import urllib.error
import urllib.request
import pymysql

from merchant_application_scenarios import exercise
from merchant_application_admin_query_scenarios import exercise as exercise_admin
from merchant_application_review_scenarios import exercise as exercise_review
from merchant_platform_media_env import ensure_merchant_platform_media_env
from merchant_platform_audit_env import ensure_merchant_platform_audit_env
from merchant_identity_env import ensure_merchant_identity_env
from merchant_service_env import ensure_merchant_service_env
from remote import connect, HOST
from vm_tunnel import container_ip, forward

ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / 'roamly-merchant/target/roamly-merchant-1.0.0-SNAPSHOT.jar'


def read_env(sftp, path):
    with sftp.open(path) as stream:
        content = stream.read().decode()
    return dict(line.split('=', 1) for line in content.splitlines() if '=' in line)


def request_json(base, path, expected=200):
    try:
        response = urllib.request.urlopen(base + path, timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        if response.status != expected:
            raise AssertionError(f'{path}: expected {expected}, got {response.status}')
        return json.load(response) if response.status == 200 and path.endswith('api-docs') else None


def api_request(base, method, path, body=None, token=None, expected=200, headers=None):
    request_headers = dict(headers or {})
    request_headers.setdefault('Content-Type', 'application/json')
    if token:
        request_headers['Authorization'] = 'Bearer ' + token
    request = urllib.request.Request(base + path,
        data=None if body is None else json.dumps(body).encode(), headers=request_headers, method=method)
    try:
        response = urllib.request.urlopen(request, timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        if response.status != expected:
            raise AssertionError(f'{method} {path}: expected {expected}, got {response.status}')
        raw = response.read()
        return json.loads(raw) if raw else None


def api_content_request(base, method, path, token=None, expected=200):
    headers = {'Authorization': 'Bearer ' + token} if token else {}
    try:
        response = urllib.request.urlopen(
            urllib.request.Request(base + path, headers=headers, method=method), timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        status = response.status
        response_headers = {key.lower(): value for key, value in response.headers.items()}
    if status != expected:
        raise AssertionError(f'{method} {path}: expected {expected}, got {status}')
    value = json.loads(raw) if response_headers.get('content-type', '').startswith('application/json') else raw
    return value, response_headers


if not JAR.is_file():
    raise SystemExit('Package roamly-merchant before runtime verification')

with connect() as ssh, contextlib.ExitStack() as stack:
    mysql_port = stack.enter_context(forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306))
    redis_port = stack.enter_context(forward(ssh, container_ip(ssh, 'roamly-cloud-redis-1'), 6379))
    platform_port = stack.enter_context(forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080))
    identity_port = stack.enter_context(forward(ssh, container_ip(ssh, 'roamly-cloud-identity-1'), 8080))
    merchant_trust, _ = ensure_merchant_service_env(ssh)
    _, merchant_media_caller, _ = ensure_merchant_platform_media_env(ssh)
    _, merchant_identity_caller = ensure_merchant_identity_env(ssh)
    merchant_audit_caller, _, _ = ensure_merchant_platform_audit_env(ssh)
    with ssh.open_sftp() as sftp:
        core = read_env(sftp, '/home/ub001/roamly-cloud/core/.env')
        receiver = read_env(sftp, merchant_trust)
        media_caller = read_env(sftp, merchant_media_caller)
        identity_caller = read_env(sftp, merchant_identity_caller)
        audit_caller = read_env(sftp, merchant_audit_caller)

    with socket.socket() as free:
        free.bind(('127.0.0.1', 0))
        port = free.getsockname()[1]
    env = dict(os.environ,
        SPRING_PROFILES_ACTIVE='dev', SERVER_PORT=str(port), DB_HOST='127.0.0.1', DB_PORT=str(mysql_port),
        MERCHANT_DB_PASSWORD=core['MERCHANT_DB_PASSWORD'], REDIS_HOST='127.0.0.1', REDIS_PORT=str(redis_port),
        REDIS_PASSWORD=core['REDIS_PASSWORD'], INTERNAL_TRUSTED_KEYS_JSON=receiver['INTERNAL_TRUSTED_KEYS_JSON'],
        RAY_INTERNAL_MEDIA_CALLER=media_caller['RAY_INTERNAL_MEDIA_CALLER'],
        RAY_INTERNAL_MEDIA_KEY_ID=media_caller['RAY_INTERNAL_MEDIA_KEY_ID'],
        RAY_INTERNAL_MEDIA_PRIVATE_KEY=media_caller['RAY_INTERNAL_MEDIA_PRIVATE_KEY'],
        RAY_INTERNAL_IDENTITY_CALLER=identity_caller['RAY_INTERNAL_IDENTITY_CALLER'],
        RAY_INTERNAL_IDENTITY_KEY_ID=identity_caller['RAY_INTERNAL_IDENTITY_KEY_ID'],
        RAY_INTERNAL_IDENTITY_PRIVATE_KEY=identity_caller['RAY_INTERNAL_IDENTITY_PRIVATE_KEY'],
        RAY_INTERNAL_AUDIT_CALLER=audit_caller['RAY_INTERNAL_AUDIT_CALLER'],
        RAY_INTERNAL_AUDIT_KEY_ID=audit_caller['RAY_INTERNAL_AUDIT_KEY_ID'],
        RAY_INTERNAL_AUDIT_PRIVATE_KEY=audit_caller['RAY_INTERNAL_AUDIT_PRIVATE_KEY'],
        SMS_MODE='MOCK', SMS_MOCK_CODE='123456')
    log_path = ROOT / '.runtime/merchant-application-runtime.log'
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
                    raise RuntimeError('Merchant runtime startup failed; inspect ignored restricted log')
                try:
                    api = request_json(base, '/v3/api-docs')
                    break
                except (OSError, AssertionError):
                    time.sleep(1)
            else:
                raise RuntimeError('Merchant runtime startup timed out')

            cases = exercise(base, f'http://{HOST}:18080/api')
            baseline = json.loads(
                (ROOT / 'docs/baseline/merchant-application-samples.json').read_text(encoding='utf-8'))
            if cases != baseline['cases']:
                raise AssertionError('Merchant onboarding differs from isolated monolith baseline')
            with pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_merchant',
                    password=core['MERCHANT_DB_PASSWORD'], database='roamly_merchant',
                    charset='utf8mb4', autocommit=True) as merchant_db, \
                    pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_platform',
                    password=core['PLATFORM_DB_PASSWORD'], database='roamly_platform',
                    charset='utf8mb4', autocommit=True) as platform_db, \
                    pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_identity',
                    password=core['IDENTITY_DB_PASSWORD'], database='roamly_identity',
                    charset='utf8mb4', autocommit=True) as identity_db:
                prefix='mr-'+secrets.token_hex(4)
                with identity_db.cursor() as cursor:
                    cursor.execute("INSERT INTO admin_user(username,password_hash,display_name,role,status,force_password_change,version) VALUES(%s,%s,%s,'FINANCE','ACTIVE',0,0)",
                        (prefix+'-finance','$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO','入驻查询财务'))
                    cursor.execute("INSERT INTO admin_user(username,password_hash,display_name,role,status,force_password_change,version) VALUES(%s,%s,%s,'MERCHANT_REVIEWER','ACTIVE',0,0)",
                        (prefix+'-reviewer','$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO','入驻查询审核员'))
                with merchant_db.cursor() as cursor:
                    cursor.execute("""
                        SELECT CAST(a.id AS CHAR),a.contact_phone,CAST(a.license_media_id AS CHAR),
                               a.city_code,a.version,CONCAT(p.name,' / ',t.name),c.name,
                               JSON_LENGTH(a.gallery_media_ids_json)
                        FROM merchant_application a JOIN shop_type t ON t.id=a.shop_type_id
                        JOIN shop_type p ON p.id=t.parent_id JOIN city c ON c.code=a.city_code
                        WHERE a.status='PENDING' ORDER BY a.id DESC LIMIT 1
                        """)
                    fixture=cursor.fetchone()
                    cursor.execute("SELECT CAST(id AS CHAR) FROM merchant_application WHERE id<>%s ORDER BY id LIMIT 1",
                                   (fixture[0],))
                    other_application_id=cursor.fetchone()[0]
                with platform_db.cursor() as cursor:
                    cursor.execute("SELECT byte_size FROM business_media_asset WHERE id=%s", (fixture[2],))
                    expected_license_bytes=cursor.fetchone()[0]
                def routed(method,path,body=None,token=None,expected=200,headers=None):
                    target=base if path.startswith('/v1/admin/merchant-applications') else f'http://{HOST}:18080/api'
                    return api_request(target,method,path,body,token,expected,headers)
                def routed_content(method,path,token=None,expected=200):
                    return api_content_request(base,method,path,token,expected)
                admin_cases=exercise_admin(routed,merchant_db,platform_db,
                    application_id=fixture[0],phone=fixture[1],license_media_id=fixture[2],
                    shop_type_id='1',city_code=fixture[3],expected_shop_type_name=fixture[5],
                    expected_city_name=fixture[6],expected_version=fixture[4],expected_gallery_count=fixture[7],
                    finance_username=prefix+'-finance',reviewer_username=prefix+'-reviewer',
                    evidence_masked_phone='139****0003',request_content=routed_content,
                    other_application_id=other_application_id,
                    expected_license_bytes=expected_license_bytes)
                review_cases=exercise_review(routed,merchant_db,platform_db,
                    finance_username=prefix+'-finance',reviewer_username=prefix+'-reviewer')
            admin_baseline=json.loads((ROOT/'docs/baseline/merchant-application-admin-query-samples.json').read_text(encoding='utf-8'))
            if admin_cases!=admin_baseline['cases']:
                raise AssertionError('Admin merchant application queries differ from isolated monolith baseline')
            review_baseline=json.loads((ROOT/'docs/baseline/merchant-application-review-samples.json').read_text(encoding='utf-8'))
            if review_cases!=review_baseline['cases']:
                raise AssertionError('Admin merchant application review differs from isolated monolith baseline')
            operations = {
                '/v1/merchant/application': {
                    'get': 'MerchantApplicationController_current',
                    'put': 'MerchantApplicationController_save'
                },
                '/v1/merchant/application/submission': {
                    'post': 'MerchantApplicationController_submit'
                },
                '/v1/admin/merchant-applications': {
                    'get': 'AdminMerchantApplicationController_list'
                },
                '/v1/admin/merchant-applications/{applicationId}': {
                    'get': 'AdminMerchantApplicationController_get'
                },
                '/v1/admin/merchant-applications/{applicationId}/media/{mediaId}/content': {
                    'get': 'AdminMerchantApplicationController_content'
                },
                '/v1/admin/merchant-applications/{applicationId}/approval': {
                    'post': 'AdminMerchantApplicationController_approve'
                },
                '/v1/admin/merchant-applications/{applicationId}/rejection': {
                    'post': 'AdminMerchantApplicationController_reject'
                }
            }
            baseline_operations = json.loads((ROOT / 'docs/baseline/operations.json').read_text(encoding='utf-8'))
            by_key = {(item['method'].lower(), item['path']): item for item in baseline_operations}
            for path, methods in operations.items():
                for method, operation_id in methods.items():
                    operation = api['paths'][path][method]
                    assert operation['operationId'] == operation_id
                    assert operation.get('security') == [{'BearerAuth': []}]
                    assert set(by_key[(method, path)]['responses']) <= set(operation['responses'])
            submit_parameters = api['paths']['/v1/merchant/application/submission']['post']['parameters']
            assert any(item['name'] == 'Idempotency-Key' and item['required'] for item in submit_parameters)
            for path in ('/v1/admin/merchant-applications/{applicationId}/approval',
                         '/v1/admin/merchant-applications/{applicationId}/rejection'):
                parameters=api['paths'][path]['post']['parameters']
                key=next(item for item in parameters if item['name']=='Idempotency-Key')
                assert key['required'] and key['schema']['pattern']=='[A-Za-z0-9._:-]{8,128}'
            request_json(base, '/doc.html')
            request_json(base, '/swagger-ui.html', 404)
        finally:
            process.terminate()
            process.wait(timeout=30)

(ROOT / 'docs/openapi/merchant.json').write_text(
    json.dumps(api, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
evidence = {
    'transport': 'LOCAL_MERCHANT_VM_MYSQL_REDIS_PLATFORM_GATEWAY',
    'baselineCases': len(cases),
    'allPassed': True,
    'publicOperations': 8,
    'adminQueryBaselineCases': len(admin_cases),
    'adminReviewBaselineCases': len(review_cases),
    'platformMediaCommandIntegrated': True,
    'automaticCrashWindowRecoveryImplemented': False,
    'secretsStored': False
}
(ROOT / 'docs/verification/merchant-application-local.json').write_text(
    json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
admin_evidence = {
    'transport': 'LOCAL_MERCHANT_VM_MYSQL_REDIS_PLATFORM_IDENTITY',
    'baselineSourceCommit': admin_baseline['sourceCommit'],
    'cases': admin_cases,
    'allMatched': True,
    'openApiOperations': [
        'GET /v1/admin/merchant-applications',
        'GET /v1/admin/merchant-applications/{applicationId}',
        'GET /v1/admin/merchant-applications/{applicationId}/media/{mediaId}/content'
    ],
    'secretsStored': False,
    'reviewImplementedLocally': True
}
(ROOT / 'docs/verification/merchant-admin-application-query-local.json').write_text(
    json.dumps(admin_evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
review_evidence = {
    'transport': 'LOCAL_MERCHANT_VM_MYSQL_REDIS_PLATFORM_IDENTITY',
    'baselineSourceCommit': review_baseline['sourceCommit'],
    'cases': review_cases,
    'allMatched': True,
    'openApiOperations': [
        'POST /v1/admin/merchant-applications/{applicationId}/approval',
        'POST /v1/admin/merchant-applications/{applicationId}/rejection'
    ],
    'databaseMigration': 'V3',
    'platformAuditIntegrated': True,
    'secretsStored': False
}
(ROOT / 'docs/verification/merchant-application-review-local.json').write_text(
    json.dumps(review_evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
print(f'PASS: {len(cases)} onboarding, {len(admin_cases)} admin query and {len(review_cases)} review cases match the monolith.')
