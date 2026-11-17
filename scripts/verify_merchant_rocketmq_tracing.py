"""Verify merchant producer -> platform consumer propagation through RocketMQ."""
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re
import secrets
import subprocess
import time
import urllib.error
import urllib.request

import pymysql

from remote import connect, HOST, REMOTE_ROOT
from vm_tunnel import container_ip, forward
from verify_rocketmq_tracing import search_traces, query_trace, flatten_trace, read_output


ROOT = Path(__file__).resolve().parents[1]
PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'
SOURCES = [
    'roamly-infrastructure/src/main/java/com/roamly/infrastructure/event/RocketMqEventTransport.java',
    'roamly-infrastructure/src/main/java/com/roamly/infrastructure/event/RocketMqTraceContext.java',
    'roamly-merchant/src/main/java/com/roamly/merchant/event/MerchantRealtimePublisher.java',
    'roamly-platform/src/main/java/com/roamly/platform/event/PlatformRealtimeEventConsumer.java',
    'scripts/deploy_merchant_reference.py', 'scripts/deploy_platform.py',
    'scripts/verify_merchant_rocketmq_tracing.py'
]
SERVICE_RUNTIME_SOURCES = {
    'merchant': [
        'roamly-infrastructure/src/main/java/com/roamly/infrastructure/event/RocketMqEventTransport.java',
        'roamly-infrastructure/src/main/java/com/roamly/infrastructure/event/RocketMqTraceContext.java',
        'roamly-merchant/src/main/java/com/roamly/merchant/event/MerchantRealtimePublisher.java',
    ],
    'platform': [
        'roamly-infrastructure/src/main/java/com/roamly/infrastructure/event/RocketMqEventTransport.java',
        'roamly-infrastructure/src/main/java/com/roamly/infrastructure/event/RocketMqTraceContext.java',
        'roamly-platform/src/main/java/com/roamly/platform/event/PlatformRealtimeEventConsumer.java',
    ],
}
FORBIDDEN_ATTRIBUTE_PARTS = {
    'authorization', 'password', 'token', 'secret', 'phone',
    'request.body', 'response.body', 'idempotency'
}


def request(method, path, body=None, token=None, headers=None, expected=200):
    values = {'Content-Type': 'application/json', **(headers or {})}
    if token:
        values['Authorization'] = 'Bearer ' + token
    call = urllib.request.Request(
        f'http://{HOST}:18080/api{path}',
        data=None if body is None else json.dumps(body).encode(),
        headers=values, method=method)
    try:
        response = urllib.request.urlopen(call, timeout=30)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        payload = response.read()
        value = json.loads(payload) if payload else None
        if response.status != expected:
            raise RuntimeError(f'{method} {path}: expected {expected}, got {response.status}')
        return value


def event_id(application_id, idempotency_key):
    source = f'MERCHANT_REVIEWED\nMerchantApplication\n{application_id}\n{idempotency_key}'
    return hashlib.sha256(source.encode()).hexdigest()


def wait_business_fact(merchant_db, platform_db, application_id, expected_event, timeout=60):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        with merchant_db.cursor() as cursor:
            cursor.execute('SELECT status,version FROM merchant_application WHERE id=%s', (application_id,))
            application = cursor.fetchone()
            cursor.execute(
                'SELECT delivery_state,attempts FROM event_outbox WHERE event_id=%s',
                (expected_event,))
            outbox = cursor.fetchone()
        with platform_db.cursor() as cursor:
            cursor.execute(
                "SELECT COUNT(*) FROM event_consumption "
                "WHERE consumer_name='roamly-platform-realtime' AND event_id=%s",
                (expected_event,))
            consumed = cursor.fetchone()[0]
        if application == ('REJECTED', 2) and outbox and outbox[0] == 'CONFIRMED' and consumed == 1:
            return {'applicationStatus': application[0], 'applicationVersion': application[1],
                    'outboxState': outbox[0], 'outboxAttempts': outbox[1], 'inboxCount': consumed}
        time.sleep(.5)
    raise RuntimeError('Merchant realtime event did not reach a confirmed Outbox and one platform Inbox row')


def wait_message_trace(ssh, start_seconds, fixture_values, timeout=90):
    deadline = time.monotonic() + timeout
    producer_name = 'publish roamly-realtime-event'
    consumer_name = 'process roamly-realtime-event'
    while time.monotonic() < deadline:
        try:
            candidates = search_traces(ssh, 'roamly-merchant', start_seconds)
        except Exception:
            candidates = []
        for candidate in candidates:
            trace_id = candidate.get('traceID', '')
            if not re.fullmatch(r'[a-f0-9]{32}', trace_id):
                continue
            try:
                trace = query_trace(ssh, trace_id)
            except Exception:
                continue
            spans, attribute_keys = flatten_trace(trace)
            producers = [span for span in spans
                         if span['service'] == 'roamly-merchant' and span['name'] == producer_name]
            consumers = [span for span in spans
                         if span['service'] == 'roamly-platform' and span['name'] == consumer_name]
            producer_ids = {span['spanId'] for span in producers}
            if not producers or not any(span['parentSpanId'] in producer_ids for span in consumers):
                continue
            serialized = json.dumps(trace, ensure_ascii=False, separators=(',', ':'))
            if any(value and value in serialized for value in fixture_values):
                raise RuntimeError('A verification credential or fixture value was captured in the trace')
            return spans, attribute_keys
        time.sleep(3)
    raise RuntimeError('Tempo did not return the merchant-to-platform RocketMQ parent-child trace')


def write_remote_evidence(ssh, name, updates):
    path = f'{REMOTE_ROOT}/{name}'
    with ssh.open_sftp() as sftp, sftp.open(path) as source:
        value = json.loads(source.read())
    value.update(updates)
    temporary = path + '.merchant-mq-tracing.tmp'
    with ssh.open_sftp() as sftp:
        with sftp.open(temporary, 'w') as target:
            target.write(json.dumps(value, ensure_ascii=False, indent=2))
        sftp.chmod(temporary, 0o600)
        sftp.posix_rename(temporary, path)
    return value


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(
            ['git', 'status', '--porcelain', '--', *SOURCES], cwd=ROOT, text=True).strip():
        raise SystemExit('Commit merchant RocketMQ tracing sources before VM verification')
    environment = dict(
        line.split('=', 1) for line in (ROOT / '.runtime/cloud.env').read_text().splitlines()
        if '=' in line)
    suffix = secrets.token_hex(6)
    username = 'merchant-mq-trace-' + suffix
    display_name = '商户消息链路-' + suffix
    phone = '136' + f'{secrets.randbelow(100_000_000):08d}'
    idempotency_key = 'merchant-mq-trace-' + suffix
    reason = '消息链路验收-' + suffix
    admin_id = account_id = application_id = None
    expected_event = token = None
    start_seconds = int(time.time()) - 5

    with connect() as ssh:
        with ssh.open_sftp() as sftp:
            deployed = {}
            for service in ('merchant', 'platform'):
                with sftp.open(f'{REMOTE_ROOT}/{service}-verified.json') as source:
                    deployed[service] = json.loads(source.read())
        for service, paths in SERVICE_RUNTIME_SOURCES.items():
            deployed_sha = deployed[service].get('gitSha', '')
            if not re.fullmatch(r'[a-f0-9]{40}', deployed_sha):
                raise RuntimeError(f'{service} deployment record lacks a valid Git SHA')
            for path in paths:
                deployed_source = subprocess.check_output(
                    ['git', 'show', f'{deployed_sha}:{path}'], cwd=ROOT)
                current_source = subprocess.check_output(
                    ['git', 'show', f'HEAD:{path}'], cwd=ROOT)
                if deployed_source != current_source:
                    raise RuntimeError(
                        f'{service} deployed tracing source differs from the current verifier: {path}')

        with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port, \
                pymysql.connect(host='127.0.0.1', port=port, user='roamly_identity',
                    password=environment['IDENTITY_DB_PASSWORD'], database='roamly_identity',
                    charset='utf8mb4', autocommit=True) as identity_db, \
                pymysql.connect(host='127.0.0.1', port=port, user='roamly_merchant',
                    password=environment['MERCHANT_DB_PASSWORD'], database='roamly_merchant',
                    charset='utf8mb4', autocommit=True) as merchant_db, \
                pymysql.connect(host='127.0.0.1', port=port, user='roamly_platform',
                    password=environment['PLATFORM_DB_PASSWORD'], database='roamly_platform',
                    charset='utf8mb4', autocommit=True) as platform_db:
            try:
                with identity_db.cursor() as cursor:
                    cursor.execute(
                        'INSERT INTO admin_user(username,password_hash,display_name,role,status,'
                        'force_password_change,version) VALUES(%s,%s,%s,%s,%s,0,0)',
                        (username, PASSWORD_HASH, display_name, 'MERCHANT_REVIEWER', 'ACTIVE'))
                    admin_id = cursor.lastrowid
                with merchant_db.cursor() as cursor:
                    cursor.execute(
                        "INSERT INTO merchant_account(phone,password_hash,nickname,role,status,version) "
                        "VALUES(%s,%s,'消息链路商户','VISITOR','PENDING',1)",
                        (phone, PASSWORD_HASH))
                    account_id = cursor.lastrowid
                    cursor.execute(
                        "INSERT INTO merchant_application(merchant_account_id,status,"
                        "submission_idempotency_key,submitted_at,version) "
                        "VALUES(%s,'PENDING',%s,CURRENT_TIMESTAMP,1)",
                        (account_id, 'submit-' + suffix))
                    application_id = cursor.lastrowid
                expected_event = event_id(application_id, idempotency_key)
                token = request('POST', '/v1/admin/auth/login',
                    {'username': username, 'password': 'Roamly123'})['data']['token']
                response = request('POST',
                    f'/v1/admin/merchant-applications/{application_id}/rejection',
                    {'version': 1, 'reason': reason}, token,
                    {'Idempotency-Key': idempotency_key})
                if response.get('data', {}).get('status') != 'REJECTED':
                    raise RuntimeError('Merchant rejection business result changed')
                facts = wait_business_fact(merchant_db, platform_db, application_id, expected_event)
                spans, attribute_keys = wait_message_trace(
                    ssh, start_seconds,
                    {username, display_name, phone, idempotency_key, reason, token, expected_event})
            finally:
                if token:
                    try:
                        request('POST', '/v1/admin/auth/logout', token=token, expected=204)
                    except Exception:
                        pass
                if expected_event:
                    with platform_db.cursor() as cursor:
                        cursor.execute("DELETE FROM event_consumption WHERE consumer_name='roamly-platform-realtime' AND event_id=%s", (expected_event,))
                        if admin_id and application_id:
                            cursor.execute('DELETE FROM operation_audit_log WHERE actor_id=%s AND object_id=%s',
                                (admin_id, application_id))
                    with merchant_db.cursor() as cursor:
                        cursor.execute('DELETE FROM event_outbox WHERE event_id=%s', (expected_event,))
                if application_id:
                    with merchant_db.cursor() as cursor:
                        cursor.execute('DELETE FROM merchant_application WHERE id=%s', (application_id,))
                if account_id:
                    with merchant_db.cursor() as cursor:
                        cursor.execute('DELETE FROM merchant_account WHERE id=%s', (account_id,))
                if admin_id:
                    with identity_db.cursor() as cursor:
                        cursor.execute('DELETE FROM admin_user WHERE id=%s AND username=%s', (admin_id, username))

        forbidden = sorted(key for key in attribute_keys
                           if any(part in key for part in FORBIDDEN_ATTRIBUTE_PARTS))
        if forbidden:
            raise RuntimeError('A forbidden sensitive or high-cardinality trace attribute was exported')
        by_id = {span['spanId']: span for span in spans if span['spanId']}
        edges = {(by_id[span['parentSpanId']]['service'], span['service'])
                 for span in spans if span['parentSpanId'] in by_id
                 and by_id[span['parentSpanId']]['service'] != span['service']}
        if ('roamly-merchant', 'roamly-platform') not in edges:
            raise RuntimeError('RocketMQ trace lacks the merchant-to-platform service edge')

        published = [line for line in read_output(
            ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
            if '0.0.0.0:' in line or '[::]:' in line]
        if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') or '18080' not in published[0]:
            raise RuntimeError('Published port isolation changed')
        targets = json.loads(read_output(
            ssh, 'docker exec roamly-cloud-prometheus-1 wget -qO- '
                 'http://127.0.0.1:9090/api/v1/targets?state=active'))['data']['activeTargets']
        target_health = {item['labels']['job']: item['health'] for item in targets}
        if any(value != 'up' for value in target_health.values()):
            raise RuntimeError('A Prometheus target became unhealthy')
        runtime_error_counts = {}
        for service in ('merchant', 'platform', 'alloy', 'tempo'):
            logs = read_output(ssh, f'docker logs --since 3m --tail 700 roamly-cloud-{service}-1 2>&1 || true')
            runtime_error_counts[service] = sum(
                1 for line in logs.splitlines()
                if re.search(r'(?i)(failed to export spans|level=error|\bfatal\b)', line))
        if any(runtime_error_counts.values()):
            raise RuntimeError('Merchant RocketMQ tracing participants have recent runtime errors')

        verified_at = datetime.now(timezone.utc).isoformat()
        updates = {
            'merchantRealtimeTracingVerified': True,
            'merchantRealtimeTracingVerifiedAt': verified_at,
            'merchantRealtimeTracingEvidence': 'docs/verification/merchant-rocketmq-tracing.json'
        }
        merchant = write_remote_evidence(ssh, 'merchant-verified.json', updates)
        platform = write_remote_evidence(ssh, 'platform-verified.json', updates)

    evidence = {
        'sourceGitSha': sha, 'verifiedAt': verified_at,
        'businessTrigger': 'POST /api/v1/admin/merchant-applications/{applicationId}/rejection',
        'businessResult': {'status': 'REJECTED', 'version': 2},
        'businessFacts': facts,
        'propagation': 'W3C traceparent in RocketMQ user properties',
        'topic': 'roamly-realtime-event',
        'services': sorted({span['service'] for span in spans}),
        'spanCount': len(spans), 'spanNames': sorted({span['name'] for span in spans}),
        'serviceEdges': sorted([list(edge) for edge in edges]),
        'forbiddenAttributeKeys': forbidden, 'fixtureOrCredentialCaptured': False,
        'serviceGitShas': {service: value['gitSha'] for service, value in deployed.items()},
        'prometheusTargets': target_health, 'runtimeErrorCounts': runtime_error_counts,
        'publishedPorts': [18080], 'messageProducerConsumerPropagationVerified': True,
        'httpToOutboxContinuationVerified': False
    }
    (ROOT / 'docs/verification/merchant-rocketmq-tracing.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/merchant-reference.json').write_text(
        json.dumps(merchant, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/platform-deployment.json').write_text(
        json.dumps(platform, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print('PASS: merchant producer and platform consumer form one RocketMQ parent-child trace.')


if __name__ == '__main__':
    main()
