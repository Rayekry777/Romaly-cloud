"""Verify identity producer -> platform consumer W3C propagation through RocketMQ."""
from datetime import datetime, timezone
import base64
import json
from pathlib import Path
import re
import secrets
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request

import pymysql

from remote import connect, REMOTE_ROOT
from vm_tunnel import container_ip as tunnel_container_ip, forward
from verify_identity_profile_runtime import request


ROOT = Path(__file__).resolve().parents[1]
SOURCES = [
    'pom.xml',
    'roamly-infrastructure/pom.xml',
    'roamly-infrastructure/src/main/java/com/roamly/infrastructure/event/RocketMqEventTransport.java',
    'roamly-infrastructure/src/main/java/com/roamly/infrastructure/event/RocketMqTraceContext.java',
    'roamly-identity/src/main/java/com/roamly/identity/event/IdentityAuditPublisher.java',
    'roamly-platform/src/main/java/com/roamly/platform/event/PlatformAuditEventConsumer.java',
    'scripts/deploy_identity_auth.py',
    'scripts/deploy_platform.py',
    'scripts/verify_rocketmq_tracing.py'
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


def runtime_container_ip(ssh, service):
    return read_output(
        ssh, f"docker inspect roamly-cloud-{service}-1 --format "
        "'{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}'")


def remote_json(ssh, url):
    encoded = base64.b64encode(url.encode()).decode()
    script = (
        'import base64,urllib.request\n'
        f'url=base64.b64decode("{encoded}").decode()\n'
        'print(urllib.request.urlopen(url,timeout=15).read().decode())\n')
    return json.loads(read_output(
        ssh, "python3 - <<'ROAMLY_PY'\n" + script + 'ROAMLY_PY'))


def search_traces(ssh, service, start_seconds):
    query = urllib.parse.urlencode({
        'tags': f'service.name={service}',
        'limit': 100,
        'start': start_seconds,
        'end': int(time.time()) + 5
    })
    address = f'http://{runtime_container_ip(ssh, "tempo")}:3200/api/search?{query}'
    return remote_json(ssh, address).get('traces', [])


def query_trace(ssh, trace_id):
    address = f'http://{runtime_container_ip(ssh, "tempo")}:3200/api/traces/{trace_id}'
    return remote_json(ssh, address)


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


def wait_business_fact(identity_db, platform_db, admin_id, timeout=60):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        with identity_db.cursor() as cursor:
            cursor.execute(
                "SELECT event_id,delivery_state FROM event_outbox "
                "WHERE event_type='AdminAuditRecorded' AND payload->>'$.objectId'=%s",
                (admin_id,))
            event = cursor.fetchone()
        if event:
            with platform_db.cursor() as cursor:
                cursor.execute(
                    "SELECT COUNT(*) FROM event_consumption "
                    "WHERE consumer_name='roamly-platform-audit' AND event_id=%s",
                    (event[0],))
                consumed = cursor.fetchone()[0]
                cursor.execute(
                    "SELECT COUNT(*) FROM operation_audit_log "
                    "WHERE object_type='ADMIN_USER' AND object_id=%s AND action='ADMIN_LOGIN'",
                    (admin_id,))
                facts = cursor.fetchone()[0]
            if event[1] == 'CONFIRMED' and consumed == 1 and facts == 1:
                return event[0]
        time.sleep(.5)
    raise RuntimeError('RocketMQ audit event did not reach the platform Inbox and audit fact')


def wait_message_trace(ssh, start_seconds, fixture_values, timeout=90):
    deadline = time.monotonic() + timeout
    producer_name = 'publish roamly-domain-event'
    consumer_name = 'process roamly-domain-event'
    while time.monotonic() < deadline:
        try:
            candidates = search_traces(ssh, 'roamly-identity', start_seconds)
        except (RuntimeError, json.JSONDecodeError, urllib.error.URLError):
            candidates = []
        for candidate in candidates:
            trace_id = candidate.get('traceID', '')
            if not re.fullmatch(r'[a-f0-9]{32}', trace_id):
                continue
            try:
                trace = query_trace(ssh, trace_id)
            except (RuntimeError, json.JSONDecodeError, urllib.error.URLError):
                continue
            spans, attribute_keys = flatten_trace(trace)
            producers = [span for span in spans
                         if span['service'] == 'roamly-identity' and span['name'] == producer_name]
            consumers = [span for span in spans
                         if span['service'] == 'roamly-platform' and span['name'] == consumer_name]
            if not producers or not consumers:
                continue
            producer_ids = {span['spanId'] for span in producers}
            if not any(span['parentSpanId'] in producer_ids for span in consumers):
                continue
            serialized = json.dumps(trace, ensure_ascii=False, separators=(',', ':'))
            if any(value and value in serialized for value in fixture_values):
                raise RuntimeError('A verification credential or fixture value was captured in the trace')
            return trace, spans, attribute_keys
        time.sleep(3)
    raise RuntimeError('Tempo did not return the RocketMQ producer-consumer parent-child trace')


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(
            ['git', 'status', '--porcelain', '--', *SOURCES],
            cwd=ROOT, text=True).strip():
        raise SystemExit('Commit RocketMQ tracing sources before VM verification')
    environment = dict(
        line.split('=', 1) for line in (ROOT / '.runtime/cloud.env').read_text().splitlines()
        if '=' in line)
    username = 'mq-trace-' + secrets.token_hex(8)
    display_name = '消息链路验收-' + secrets.token_hex(4)
    admin_id = None
    token = None
    start_seconds = int(time.time()) - 5

    with connect() as ssh:
        with ssh.open_sftp() as sftp:
            deployed = {}
            for service in ('identity', 'platform'):
                with sftp.open(REMOTE_ROOT + f'/{service}-verified.json') as stream:
                    deployed[service] = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + '/tempo-verified.json') as stream:
                tempo = json.loads(stream.read())
        if any(data.get('gitSha') != sha for data in deployed.values()):
            raise RuntimeError('Identity and platform must be deployed from the current tracing source SHA')
        if not tempo.get('grafanaDatasourceVerified'):
            raise RuntimeError('Tempo/Grafana receiver baseline is not verified')

        with forward(ssh, tunnel_container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port, \
                pymysql.connect(
                    host='127.0.0.1', port=port, user='roamly_identity',
                    password=environment['IDENTITY_DB_PASSWORD'], database='roamly_identity',
                    charset='utf8mb4', autocommit=True) as identity_db, \
                pymysql.connect(
                    host='127.0.0.1', port=port, user='roamly_platform',
                    password=environment['PLATFORM_DB_PASSWORD'], database='roamly_platform',
                    charset='utf8mb4', autocommit=True) as platform_db:
            try:
                with identity_db.cursor() as cursor:
                    cursor.execute(
                        'INSERT INTO admin_user(username,password_hash,display_name,role,status,'
                        'force_password_change,version) VALUES(%s,%s,%s,%s,%s,0,0)',
                        (username, PASSWORD_HASH, display_name, 'PLATFORM_ADMIN', 'ACTIVE'))
                    admin_id = str(cursor.lastrowid)
                login = request(
                    'POST', '/v1/admin/auth/login',
                    {'username': username, 'password': 'Roamly123'})
                token = login['data']['token']
                event_id = wait_business_fact(identity_db, platform_db, admin_id)
                trace, spans, attribute_keys = wait_message_trace(
                    ssh, start_seconds, {username, display_name, token, event_id})
            finally:
                if token:
                    try:
                        request('POST', '/v1/admin/auth/logout', token=token, expected=204)
                    except Exception:
                        pass
                if admin_id:
                    with identity_db.cursor() as cursor:
                        cursor.execute(
                            'DELETE FROM admin_user WHERE id=%s AND username=%s',
                            (admin_id, username))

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
        if ('roamly-identity', 'roamly-platform') not in edges:
            raise RuntimeError('RocketMQ trace does not contain the identity to platform service edge')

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
        for service in ('identity', 'platform', 'alloy', 'tempo'):
            logs = read_output(
                ssh, f'docker logs --since 3m --tail 700 roamly-cloud-{service}-1 2>&1 || true')
            runtime_error_counts[service] = sum(
                1 for line in logs.splitlines()
                if re.search(r'(?i)(failed to export spans|level=error|\\bfatal\\b)', line))
        if any(runtime_error_counts.values()):
            raise RuntimeError('RocketMQ tracing participants have recent runtime errors')

    evidence = {
        'sourceGitSha': sha,
        'verifiedAt': datetime.now(timezone.utc).isoformat(),
        'businessTrigger': 'POST /api/v1/admin/auth/login',
        'businessFactVerified': True,
        'propagation': 'W3C traceparent in RocketMQ user properties',
        'topic': 'roamly-domain-event',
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
        'messageProducerConsumerPropagationVerified': True,
        'httpToOutboxContinuationVerified': False,
        'rocketMqPropagationVerified': True,
        'xxlJobPropagationVerified': False
    }
    (ROOT / 'docs/verification/rocketmq-tracing.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print('PASS: identity producer and platform consumer form one RocketMQ parent-child trace.')


if __name__ == '__main__':
    main()
