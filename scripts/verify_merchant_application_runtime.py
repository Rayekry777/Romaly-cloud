"""Run the uncommitted merchant onboarding slice against real VM MySQL/Redis/platform without replacing containers."""
import contextlib
import json
import os
from pathlib import Path
import socket
import subprocess
import time
import urllib.error
import urllib.request

from merchant_application_scenarios import exercise
from merchant_platform_media_env import ensure_merchant_platform_media_env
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


if not JAR.is_file():
    raise SystemExit('Package roamly-merchant before runtime verification')

with connect() as ssh, contextlib.ExitStack() as stack:
    mysql_port = stack.enter_context(forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306))
    redis_port = stack.enter_context(forward(ssh, container_ip(ssh, 'roamly-cloud-redis-1'), 6379))
    platform_port = stack.enter_context(forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080))
    merchant_trust, _ = ensure_merchant_service_env(ssh)
    _, merchant_caller, _ = ensure_merchant_platform_media_env(ssh)
    with ssh.open_sftp() as sftp:
        core = read_env(sftp, '/home/ub001/roamly-cloud/core/.env')
        receiver = read_env(sftp, merchant_trust)
        caller = read_env(sftp, merchant_caller)

    with socket.socket() as free:
        free.bind(('127.0.0.1', 0))
        port = free.getsockname()[1]
    env = dict(os.environ,
        SPRING_PROFILES_ACTIVE='dev', SERVER_PORT=str(port), DB_HOST='127.0.0.1', DB_PORT=str(mysql_port),
        MERCHANT_DB_PASSWORD=core['MERCHANT_DB_PASSWORD'], REDIS_HOST='127.0.0.1', REDIS_PORT=str(redis_port),
        REDIS_PASSWORD=core['REDIS_PASSWORD'], INTERNAL_TRUSTED_KEYS_JSON=receiver['INTERNAL_TRUSTED_KEYS_JSON'],
        RAY_INTERNAL_CALLER=caller['RAY_INTERNAL_CALLER'], RAY_INTERNAL_KEY_ID=caller['RAY_INTERNAL_KEY_ID'],
        INTERNAL_PRIVATE_KEY=caller['INTERNAL_PRIVATE_KEY'], SMS_MODE='MOCK', SMS_MOCK_CODE='123456')
    log_path = ROOT / '.runtime/merchant-application-runtime.log'
    with log_path.open('w', encoding='utf-8') as log:
        process = subprocess.Popen([
            'java', '-jar', str(JAR),
            '--ray.platform.media-url=http://127.0.0.1:' + str(platform_port),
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
            operations = {
                '/v1/merchant/application': {
                    'get': 'MerchantApplicationController_current',
                    'put': 'MerchantApplicationController_save'
                },
                '/v1/merchant/application/submission': {
                    'post': 'MerchantApplicationController_submit'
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
    'publicOperations': 3,
    'platformMediaCommandIntegrated': True,
    'automaticCrashWindowRecoveryImplemented': False,
    'secretsStored': False
}
(ROOT / 'docs/verification/merchant-application-local.json').write_text(
    json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
print(f'PASS: {len(cases)} onboarding cases match the isolated monolith; OpenAPI and signed platform calls passed.')
