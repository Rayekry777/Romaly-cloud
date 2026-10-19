"""Verify a real Gateway-to-merchant W3C trace without changing business data."""
from datetime import datetime, timezone
import base64
import json
from pathlib import Path
import re
import secrets
import subprocess
import time
import urllib.request

from remote import connect, REMOTE_ROOT


ROOT = Path(__file__).resolve().parents[1]
GATEWAY = 'http://192.168.126.129:18080'
SOURCES = [
    'roamly-gateway/pom.xml',
    'roamly-gateway/src/main/resources/application.yml',
    'roamly-merchant/pom.xml',
    'roamly-merchant/src/main/resources/application.yml',
    'scripts/deploy_gateway.py',
    'scripts/deploy_merchant_reference.py',
    'scripts/verify_http_tracing.py'
]
EXPECTED_CITIES = {
    'code': 'OK',
    'message': '操作成功',
    'data': [
        {'code': '330100', 'name': '杭州'},
        {'code': '630100', 'name': '西宁'}
    ]
}
FORBIDDEN_ATTRIBUTE_PARTS = {
    'authorization', 'password', 'token', 'secret', 'phone',
    'request.body', 'response.body', 'idempotency'
}


def read_output(ssh, command, timeout=120):
    _, out, err = ssh.exec_command(command, timeout=timeout)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1200:] or 'Remote command failed')
    return value


def container_ip(ssh, service):
    return read_output(
        ssh, f"docker inspect roamly-cloud-{service}-1 --format "
        "'{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}'")


def request_cities(trace_id, parent_span_id):
    request = urllib.request.Request(
        GATEWAY + '/api/v1/cities',
        headers={'traceparent': f'00-{trace_id}-{parent_span_id}-01'})
    with urllib.request.urlopen(request, timeout=20) as response:
        if response.status != 200:
            raise RuntimeError('Gateway city request did not return 200')
        payload = json.load(response)
    if payload != EXPECTED_CITIES:
        raise RuntimeError('Gateway city response differs from the verified business baseline')


def query_trace(ssh, trace_id):
    tempo_ip = container_ip(ssh, 'tempo')
    address = f'http://{tempo_ip}:3200/api/traces/{trace_id}'
    encoded = base64.b64encode(address.encode()).decode()
    script = (
        'import base64,urllib.request\n'
        f'url=base64.b64decode("{encoded}").decode()\n'
        'print(urllib.request.urlopen(url,timeout=15).read().decode())\n')
    return json.loads(read_output(
        ssh, "python3 - <<'ROAMLY_PY'\n" + script + 'ROAMLY_PY'))


def wait_trace(ssh, trace_id, timeout=90):
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            trace = query_trace(ssh, trace_id)
            services = set()
            span_names = []
            attribute_keys = set()
            for batch in trace.get('batches', []):
                resource = batch.get('resource', {})
                for attribute in resource.get('attributes', []):
                    key = attribute.get('key', '')
                    attribute_keys.add(key.lower())
                    if key == 'service.name':
                        services.add(attribute.get('value', {}).get('stringValue'))
                for scope in batch.get('scopeSpans', []):
                    for span in scope.get('spans', []):
                        span_names.append(span.get('name', ''))
                        for attribute in span.get('attributes', []):
                            attribute_keys.add(attribute.get('key', '').lower())
            if {'roamly-gateway', 'roamly-merchant'} <= services:
                return trace, services, span_names, attribute_keys
        except (RuntimeError, json.JSONDecodeError):
            pass
        time.sleep(3)
    raise RuntimeError('Tempo did not return Gateway and merchant spans for the supplied trace ID')


sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
if subprocess.check_output(
        ['git', 'status', '--porcelain', '--', *SOURCES],
        cwd=ROOT, text=True).strip():
    raise SystemExit('Commit HTTP tracing sources before VM verification')

trace_id = secrets.token_hex(16)
parent_span_id = secrets.token_hex(8)
request_cities(trace_id, parent_span_id)

with connect() as ssh:
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/tempo-verified.json') as stream:
            tempo = json.loads(stream.read())
    if not tempo.get('grafanaDatasourceVerified'):
        raise RuntimeError('Tempo/Grafana receiver baseline is not verified')

    trace, services, span_names, attribute_keys = wait_trace(ssh, trace_id)
    forbidden = sorted(
        key for key in attribute_keys
        if any(part in key for part in FORBIDDEN_ATTRIBUTE_PARTS))
    if forbidden:
        raise RuntimeError('A forbidden sensitive or high-cardinality trace attribute was exported')

    serialized = json.dumps(trace, ensure_ascii=False, separators=(',', ':'))
    if any(value in serialized for value in ('杭州', '西宁', '操作成功')):
        raise RuntimeError('The business response body was captured in the trace')

    expected_environment = {
        'OTEL_SERVICE_NAME': None,
        'OTEL_RESOURCE_ATTRIBUTES': 'deployment.environment=test',
        'MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT': 'http://alloy:4318/v1/traces',
        'MANAGEMENT_TRACING_EXPORT_ENABLED': 'true',
        'MANAGEMENT_TRACING_EXPORT_OTLP_ENABLED': 'true',
        'MANAGEMENT_TRACING_SAMPLING_PROBABILITY': '1.0',
        'MANAGEMENT_TRACING_PROPAGATION_TYPE': 'W3C'
    }
    for service in ('gateway', 'merchant'):
        environment = json.loads(read_output(
            ssh, f"docker inspect roamly-cloud-{service}-1 --format '{{{{json .Config.Env}}}}'"))
        values = dict(item.split('=', 1) for item in environment if '=' in item)
        expected_environment['OTEL_SERVICE_NAME'] = f'roamly-{service}'
        if any(values.get(key) != value for key, value in expected_environment.items()):
            raise RuntimeError(f'{service} trace environment differs from the deployment contract')

    published = [line for line in read_output(
        ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
        if '0.0.0.0:' in line or '[::]:' in line]
    if (len(published) != 1
            or not published[0].startswith('roamly-cloud-gateway-1|')
            or '18080' not in published[0]):
        raise RuntimeError('Published port isolation changed')

    targets = json.loads(read_output(
        ssh, 'docker exec roamly-cloud-prometheus-1 wget -qO- '
             'http://127.0.0.1:9090/api/v1/targets?state=active'))['data']['activeTargets']
    target_health = {item['labels']['job']: item['health'] for item in targets}
    if any(value != 'up' for value in target_health.values()):
        raise RuntimeError('A Prometheus target became unhealthy')

    runtime_error_counts = {}
    for service in ('gateway', 'merchant', 'alloy', 'tempo'):
        logs = read_output(
            ssh, f'docker logs --since 2m --tail 500 roamly-cloud-{service}-1 2>&1 || true')
        runtime_error_counts[service] = sum(
            1 for line in logs.splitlines()
            if re.search(r'(?i)(failed to export spans|level=error|\bfatal\b)', line))
    if any(runtime_error_counts.values()):
        raise RuntimeError('Tracing participants have recent runtime errors')

evidence = {
    'gitSha': sha,
    'verifiedAt': datetime.now(timezone.utc).isoformat(),
    'route': 'GET /api/v1/cities',
    'businessResponseBaselineMatched': True,
    'propagation': 'W3C traceparent',
    'samplingProbability': 1.0,
    'export': 'OTLP/HTTP -> Alloy -> OTLP/gRPC -> Tempo',
    'traceIdPreserved': True,
    'services': sorted(services),
    'spanCount': len(span_names),
    'spanNames': sorted(set(span_names)),
    'forbiddenAttributeKeys': forbidden,
    'businessResponseBodyCaptured': False,
    'prometheusTargets': target_health,
    'runtimeErrorCounts': runtime_error_counts,
    'publishedPorts': [18080],
    'identityPlatformTradeInstrumented': False,
    'feignPropagationVerified': False,
    'rocketMqPropagationVerified': False,
    'xxlJobPropagationVerified': False
}
(ROOT / 'docs/verification/http-tracing.json').write_text(
    json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
print('PASS: Gateway and merchant exported one W3C HTTP trace without changing the response.')
