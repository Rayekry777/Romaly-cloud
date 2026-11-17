"""Verify Gateway -> platform -> identity W3C propagation through OpenFeign."""
from datetime import datetime, timezone
import base64
import json
from pathlib import Path
import re
import secrets
import subprocess
import time
import urllib.error
import urllib.request

import pymysql

from remote import connect, REMOTE_ROOT
from vm_tunnel import container_ip as tunnel_container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
GATEWAY = 'http://192.168.126.129:18080'
SOURCES = [
    'pom.xml',
    'roamly-clients/pom.xml',
    'roamly-identity/pom.xml',
    'roamly-identity/src/main/resources/application.yml',
    'roamly-platform/pom.xml',
    'roamly-platform/src/main/resources/application.yml',
    'scripts/deploy_identity_auth.py',
    'scripts/deploy_platform.py',
    'scripts/verify_feign_tracing.py'
]
FORBIDDEN_ATTRIBUTE_PARTS = {
    'authorization', 'password', 'token', 'secret', 'phone',
    'request.body', 'response.body', 'idempotency'
}
PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'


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


def http_json(method, path, body=None, token=None, traceparent=None, expected=200):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    if traceparent:
        headers['traceparent'] = traceparent
    request = urllib.request.Request(
        GATEWAY + '/api' + path,
        data=None if body is None else json.dumps(body).encode(),
        headers=headers,
        method=method)
    try:
        response = urllib.request.urlopen(request, timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        if response.status != expected:
            raise RuntimeError(f'{method} {path}: expected {expected}, got {response.status}')
    return json.loads(raw) if raw else None


def query_trace(ssh, trace_id):
    address = f'http://{container_ip(ssh, "tempo")}:3200/api/traces/{trace_id}'
    encoded = base64.b64encode(address.encode()).decode()
    script = (
        'import base64,urllib.request\n'
        f'url=base64.b64decode("{encoded}").decode()\n'
        'print(urllib.request.urlopen(url,timeout=15).read().decode())\n')
    return json.loads(read_output(
        ssh, "python3 - <<'ROAMLY_PY'\n" + script + 'ROAMLY_PY'))


def flatten_trace(trace):
    spans = []
    attribute_keys = set()
    for batch in trace.get('batches', []):
        service = None
        for attribute in batch.get('resource', {}).get('attributes', []):
            key = attribute.get('key', '')
            attribute_keys.add(key.lower())
            if key == 'service.name':
                service = attribute.get('value', {}).get('stringValue')
        for scope in batch.get('scopeSpans', []):
            for span in scope.get('spans', []):
                for attribute in span.get('attributes', []):
                    attribute_keys.add(attribute.get('key', '').lower())
                spans.append({
                    'service': service,
                    'name': span.get('name', ''),
                    'spanId': span.get('spanId', ''),
                    'parentSpanId': span.get('parentSpanId', '')
                })
    return spans, attribute_keys


def wait_trace(ssh, trace_id, timeout=90):
    deadline = time.time() + timeout
    required = {'roamly-gateway', 'roamly-platform', 'roamly-identity'}
    while time.time() < deadline:
        try:
            trace = query_trace(ssh, trace_id)
            spans, attribute_keys = flatten_trace(trace)
            services = {span['service'] for span in spans}
            if required <= services:
                return trace, spans, attribute_keys
        except (RuntimeError, json.JSONDecodeError):
            pass
        time.sleep(3)
    raise RuntimeError('Tempo did not return Gateway, platform and identity spans for one trace ID')


sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
if subprocess.check_output(
        ['git', 'status', '--porcelain', '--', *SOURCES],
        cwd=ROOT, text=True).strip():
    raise SystemExit('Commit Feign tracing sources before VM verification')

environment = dict(
    line.split('=', 1) for line in (ROOT / '.runtime/cloud.env').read_text().splitlines()
    if '=' in line)
username = 'trace-' + secrets.token_hex(8)
trace_id = secrets.token_hex(16)
parent_span_id = secrets.token_hex(8)
traceparent = f'00-{trace_id}-{parent_span_id}-01'

with connect() as ssh:
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/tempo-verified.json') as stream:
            tempo = json.loads(stream.read())
        deployed = {}
        for service in ('gateway', 'identity', 'platform'):
            with sftp.open(REMOTE_ROOT + f'/{service}-verified.json') as stream:
                deployed[service] = json.loads(stream.read())
    if not tempo.get('grafanaDatasourceVerified'):
        raise RuntimeError('Tempo/Grafana receiver baseline is not verified')
    if deployed['identity']['gitSha'] != sha or deployed['platform']['gitSha'] != sha:
        raise RuntimeError('Identity and platform must be deployed from the current tracing source SHA')

    with forward(ssh, tunnel_container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port, \
            pymysql.connect(
                host='127.0.0.1', port=port, user='roamly_identity',
                password=environment['IDENTITY_DB_PASSWORD'], database='roamly_identity',
                charset='utf8mb4', autocommit=True) as database:
        with database.cursor() as cursor:
            cursor.execute(
                'INSERT INTO admin_user(username,password_hash,display_name,role,status,'
                'force_password_change,version) VALUES(%s,%s,%s,%s,%s,0,0)',
                (username, PASSWORD_HASH, '链路验收', 'PLATFORM_ADMIN', 'ACTIVE'))

    login = http_json(
        'POST', '/v1/admin/auth/login',
        {'username': username, 'password': 'Roamly123'})
    token = login['data']['token']
    response = http_json(
        'GET', '/v1/admin/audit-logs?size=1', token=token,
        traceparent=traceparent)
    if response.get('code') != 'OK' or response.get('message') != '操作成功':
        raise RuntimeError('Audit query response envelope differs from the verified baseline')
    page = response.get('data', {})
    if (page.get('page') != 1 or page.get('size') != 1
            or not isinstance(page.get('total'), int)
            or not isinstance(page.get('items'), list)):
        raise RuntimeError('Audit query page contract differs from the verified baseline')

    trace, spans, attribute_keys = wait_trace(ssh, trace_id)
    forbidden = sorted(
        key for key in attribute_keys
        if any(part in key for part in FORBIDDEN_ATTRIBUTE_PARTS))
    if forbidden:
        raise RuntimeError('A forbidden sensitive or high-cardinality trace attribute was exported')

    by_id = {span['spanId']: span for span in spans if span['spanId']}
    edges = {
        (by_id[span['parentSpanId']]['service'], span['service'])
        for span in spans
        if span['parentSpanId'] in by_id
        and by_id[span['parentSpanId']]['service'] != span['service']
    }
    required_edges = {
        ('roamly-gateway', 'roamly-platform'),
        ('roamly-platform', 'roamly-identity')
    }
    if not required_edges <= edges:
        raise RuntimeError('Trace does not prove the Gateway/HTTP and platform/OpenFeign parent-child chain')

    serialized = json.dumps(trace, ensure_ascii=False, separators=(',', ':'))
    if username in serialized or token in serialized or '链路验收' in serialized:
        raise RuntimeError('A verification credential or fixture value was captured in the trace')

    expected_environment = {
        'OTEL_SERVICE_NAME': None,
        'OTEL_RESOURCE_ATTRIBUTES': 'deployment.environment=test',
        'MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT': 'http://alloy:4318/v1/traces',
        'MANAGEMENT_TRACING_EXPORT_ENABLED': 'true',
        'MANAGEMENT_TRACING_EXPORT_OTLP_ENABLED': 'true',
        'MANAGEMENT_TRACING_SAMPLING_PROBABILITY': '1.0',
        'MANAGEMENT_TRACING_PROPAGATION_TYPE': 'W3C'
    }
    for service in ('gateway', 'platform', 'identity'):
        values = dict(
            item.split('=', 1) for item in json.loads(read_output(
                ssh, f"docker inspect roamly-cloud-{service}-1 --format '{{{{json .Config.Env}}}}'"))
            if '=' in item)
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
    for service in ('gateway', 'identity', 'platform', 'alloy', 'tempo'):
        logs = read_output(
            ssh, f'docker logs --since 2m --tail 500 roamly-cloud-{service}-1 2>&1 || true')
        runtime_error_counts[service] = sum(
            1 for line in logs.splitlines()
            if re.search(r'(?i)(failed to export spans|level=error|\bfatal\b)', line))
    if any(runtime_error_counts.values()):
        raise RuntimeError('Tracing participants have recent runtime errors')

evidence = {
    'sourceGitSha': sha,
    'verifiedAt': datetime.now(timezone.utc).isoformat(),
    'route': 'GET /api/v1/admin/audit-logs?size=1',
    'businessResponseBaselineMatched': True,
    'propagation': 'W3C traceparent',
    'samplingProbability': 1.0,
    'export': 'OTLP/HTTP -> Alloy -> OTLP/gRPC -> Tempo',
    'traceIdPreserved': True,
    'services': sorted({span['service'] for span in spans}),
    'spanCount': len(spans),
    'spanNames': sorted({span['name'] for span in spans}),
    'serviceEdges': sorted([list(edge) for edge in edges]),
    'forbiddenAttributeKeys': forbidden,
    'fixtureOrCredentialCaptured': False,
    'serviceGitShas': {service: data['gitSha'] for service, data in deployed.items()},
    'prometheusTargets': target_health,
    'runtimeErrorCounts': runtime_error_counts,
    'publishedPorts': [18080],
    'openFeignPropagationVerified': True,
    'rocketMqPropagationVerified': False,
    'xxlJobPropagationVerified': False
}
(ROOT / 'docs/verification/feign-tracing.json').write_text(
    json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
print('PASS: one W3C trace preserved Gateway, platform and identity OpenFeign parent-child edges.')
