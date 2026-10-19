"""Verify one authenticated Gateway -> content -> identity trace without changing section data."""
from datetime import datetime, timezone
import base64
import ipaddress
import json
from pathlib import Path
import re
import secrets
import subprocess
import time
import urllib.error
import urllib.request

import pymysql
import yaml

from remote import connect, HOST, REMOTE_ROOT
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'
SOURCES = [
    'roamly-content', 'roamly-api', 'roamly-infrastructure', 'roamly-clients', 'pom.xml',
    'scripts/verify_content_tracing.py'
]
FORBIDDEN_ATTRIBUTE_PARTS = {
    'authorization', 'password', 'token', 'secret', 'phone',
    'request.body', 'response.body', 'idempotency'
}


def parse_env(path):
    return dict(line.split('=', 1) for line in path.read_text(encoding='utf-8').splitlines()
                if line and not line.startswith('#'))


def read_output(ssh, command, timeout=120):
    _, out, err = ssh.exec_command(command, timeout=timeout)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1600:] or 'Remote command failed')
    return value


def remote_json(ssh, url):
    encoded = base64.b64encode(url.encode()).decode()
    program = (
        'import base64,urllib.request\n'
        f'url=base64.b64decode("{encoded}").decode()\n'
        'print(urllib.request.urlopen(url,timeout=15).read().decode())\n')
    return json.loads(read_output(
        ssh, "python3 - <<'ROAMLY_PY'\n" + program + 'ROAMLY_PY'))


def tempo_ip(ssh):
    value = read_output(
        ssh,
        "docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' "
        'roamly-cloud-tempo-1')
    ipaddress.ip_address(value)
    return value


def request(method, path, body=None, token=None, traceparent=None, expected=200):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    if traceparent:
        headers['traceparent'] = traceparent
    raw = None if body is None else json.dumps(body).encode()
    try:
        response = urllib.request.urlopen(urllib.request.Request(
            f'http://{HOST}:18080/api{path}', data=raw, headers=headers, method=method), timeout=30)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        payload = response.read()
        if response.status != expected:
            raise RuntimeError(f'{method} {path}: expected {expected}, got {response.status}')
        return json.loads(payload) if payload else None


def value_of(attribute):
    value = attribute.get('value', {})
    for key in ('stringValue', 'intValue', 'boolValue', 'doubleValue'):
        if key in value:
            return value[key]
    return None


def flatten(trace):
    spans = []
    attribute_keys = set()
    for batch in trace.get('batches', []):
        service = None
        for attribute in batch.get('resource', {}).get('attributes', []):
            key = attribute.get('key', '')
            attribute_keys.add(key.lower())
            if key == 'service.name':
                service = value_of(attribute)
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


def wait_trace(ssh, trace_id, timeout=120):
    address = f'http://{tempo_ip(ssh)}:3200/api/traces/{trace_id}'
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        try:
            trace = remote_json(ssh, address)
            spans, keys = flatten(trace)
            services = {span['service'] for span in spans}
            if {'roamly-gateway', 'roamly-content', 'roamly-identity'} <= services:
                return trace, spans, keys
        except (RuntimeError, json.JSONDecodeError, urllib.error.URLError):
            pass
        time.sleep(3)
    raise RuntimeError('Tempo did not return the Gateway, content and identity trace')


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(
            ['git', 'status', '--porcelain', '--', *SOURCES], cwd=ROOT, text=True).strip():
        raise SystemExit('Commit content tracing sources before VM verification')
    environment = parse_env(ROOT / '.runtime/cloud.env')
    phone = '134' + f'{secrets.randbelow(100_000_000):08d}'
    nickname = '内容链路' + secrets.token_hex(3)
    trace_id = secrets.token_hex(16)
    traceparent = f'00-{trace_id}-{secrets.token_hex(8)}-01'
    token = None
    user_id = None

    with connect() as ssh:
        with ssh.open_sftp() as sftp:
            deployed = {}
            for service in ('gateway', 'identity', 'content'):
                with sftp.open(REMOTE_ROOT + f'/{service}-verified.json') as stream:
                    deployed[service] = json.loads(stream.read())
        content_sha = deployed['content'].get('gitSha', '')
        if not re.fullmatch(r'[a-f0-9]{40}', content_sha):
            raise RuntimeError('Content deployment has no valid Git SHA')
        if subprocess.run(['git', 'merge-base', '--is-ancestor', content_sha, sha], cwd=ROOT).returncode:
            raise RuntimeError('Content deployment is not an ancestor of the verification source')
        if subprocess.run(['git', 'diff', '--quiet', content_sha, sha, '--',
                           'roamly-content', 'roamly-api', 'roamly-infrastructure',
                           'roamly-clients', 'pom.xml'], cwd=ROOT).returncode:
            raise RuntimeError('Deploy content after the latest service source changes')
        release = deployed['content'].get('release', '')
        if not re.fullmatch(REMOTE_ROOT + r'/releases/[a-f0-9]{40}/content', release):
            raise RuntimeError('Content verified release path is invalid')
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml') as stream:
            compose = yaml.safe_load(stream.read())
        trace_environment = compose['services']['content']['environment']
        expected_environment = {
            'OTEL_SERVICE_NAME': 'roamly-content',
            'OTEL_RESOURCE_ATTRIBUTES': 'deployment.environment=test',
            'MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT': 'http://alloy:4318/v1/traces',
            'MANAGEMENT_TRACING_EXPORT_ENABLED': 'true',
            'MANAGEMENT_TRACING_EXPORT_OTLP_ENABLED': 'true',
            'MANAGEMENT_TRACING_SAMPLING_PROBABILITY': '1.0',
            'MANAGEMENT_TRACING_PROPAGATION_TYPE': 'W3C'
        }
        if any(trace_environment.get(key) != value for key, value in expected_environment.items()):
            raise RuntimeError('Content tracing environment differs from the deployment contract')

        mysql_ip = container_ip(ssh, 'roamly-cloud-mysql-1')
        with forward(ssh, mysql_ip, 3306) as port, pymysql.connect(
                host='127.0.0.1', port=port, user='roamly_identity',
                password=environment['IDENTITY_DB_PASSWORD'], database='roamly_identity',
                charset='utf8mb4', autocommit=True) as identity_db:
            try:
                with identity_db.cursor() as cursor:
                    cursor.execute("""
                        INSERT INTO user(phone,password_hash,nick_name,icon)
                        VALUES(%s,%s,%s,'')
                        """, (phone, PASSWORD_HASH, nickname))
                    user_id = cursor.lastrowid
                login = request('POST', '/v1/auth/password-sessions', {
                    'phone': phone, 'password': 'Roamly123'})
                token = login['data']['accessToken']
                catalog = request('GET', '/v1/sections?followedOnly=true',
                                  token=token, traceparent=traceparent)
                if catalog.get('code') != 'SUCCESS' or catalog.get('data') != []:
                    raise RuntimeError('Authenticated empty followed-section result changed')
                trace, spans, attribute_keys = wait_trace(ssh, trace_id)
            finally:
                if token:
                    try:
                        request('DELETE', '/v1/auth/session', token=token, expected=204)
                    except Exception:
                        pass
                if user_id:
                    with identity_db.cursor() as cursor:
                        cursor.execute('DELETE FROM user_profile WHERE user_id=%s', (user_id,))
                        cursor.execute('DELETE FROM user WHERE id=%s', (user_id,))

        serialized = json.dumps(trace, ensure_ascii=False, separators=(',', ':'))
        if any(value in serialized for value in (phone, nickname, token or '') if value):
            raise RuntimeError('A verification credential or profile value was captured in the trace')
        forbidden = sorted(key for key in attribute_keys
                           if any(part in key for part in FORBIDDEN_ATTRIBUTE_PARTS))
        if forbidden:
            raise RuntimeError('A forbidden sensitive or high-cardinality trace attribute was exported')
        by_id = {span['spanId']: span for span in spans if span['spanId']}
        edges = {(by_id[span['parentSpanId']]['service'], span['service'])
                 for span in spans if span['parentSpanId'] in by_id
                 and by_id[span['parentSpanId']]['service'] != span['service']}
        for edge in (('roamly-gateway', 'roamly-content'), ('roamly-content', 'roamly-identity')):
            if edge not in edges:
                raise RuntimeError(f'Trace is missing the {edge[0]} to {edge[1]} service edge')

        targets = json.loads(read_output(
            ssh, 'docker exec roamly-cloud-prometheus-1 wget -qO- '
                 'http://127.0.0.1:9090/api/v1/targets?state=active'))['data']['activeTargets']
        target_health = {item['labels']['job']: item['health'] for item in targets}
        if len(target_health) != 7 or any(value != 'up' for value in target_health.values()):
            raise RuntimeError('The seven Prometheus targets are not all healthy')
        published = [line for line in read_output(
            ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
            if '0.0.0.0:' in line or '[::]:' in line]
        if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
                or '18080' not in published[0]:
            raise RuntimeError('Published port isolation changed')
        runtime_error_counts = {}
        for service in ('gateway', 'content', 'identity', 'alloy', 'tempo'):
            logs = read_output(
                ssh, f'docker logs --since 4m --tail 900 roamly-cloud-{service}-1 2>&1 || true')
            runtime_error_counts[service] = sum(
                1 for line in logs.splitlines()
                if re.search(r'(?i)(failed to export spans|level=error|\bfatal\b)', line))
        if any(runtime_error_counts.values()):
            raise RuntimeError('Content trace participants have recent runtime errors')

        tracing_verified_at = datetime.now(timezone.utc).isoformat()
        content_deployment = dict(deployed['content'])
        content_deployment.update({
            'contentTracingVerified': True,
            'contentTracingVerifiedAt': tracing_verified_at,
            'contentTracingEvidence': 'docs/verification/content-tracing.json'
        })
        remote_evidence = REMOTE_ROOT + '/content-verified.json'
        remote_temporary = remote_evidence + '.tmp'
        with ssh.open_sftp() as sftp:
            with sftp.open(remote_temporary, 'w') as stream:
                stream.write(json.dumps(content_deployment, ensure_ascii=False, indent=2))
            sftp.chmod(remote_temporary, 0o600)
            sftp.posix_rename(remote_temporary, remote_evidence)

    evidence = {
        'sourceGitSha': sha,
        'contentDeploymentGitSha': content_sha,
        'verifiedAt': tracing_verified_at,
        'businessTrigger': 'GET /api/v1/sections?followedOnly=true',
        'businessResult': {'status': 200, 'code': 'SUCCESS', 'data': []},
        'businessFactWritten': False,
        'traceIdPreserved': True,
        'services': sorted({span['service'] for span in spans}),
        'spanCount': len(spans),
        'spanNames': sorted({span['name'] for span in spans}),
        'serviceEdges': sorted([list(edge) for edge in edges]),
        'gatewayToContentPropagationVerified': True,
        'contentToIdentityPropagationVerified': True,
        'forbiddenAttributeKeys': forbidden,
        'credentialOrProfileCaptured': False,
        'serviceGitShas': {service: value['gitSha'] for service, value in deployed.items()},
        'prometheusTargets': target_health,
        'runtimeErrorCounts': runtime_error_counts,
        'publishedPorts': [18080]
    }
    (ROOT / 'docs/verification/content-tracing.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/content-sections.json').write_text(
        json.dumps(content_deployment, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print('PASS: Gateway, content and identity share one trace with the original empty catalog result.')


if __name__ == '__main__':
    main()
