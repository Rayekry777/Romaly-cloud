"""Verify real XXL-JOB handler spans without changing task business semantics."""
from datetime import datetime, timezone
import base64
import json
from pathlib import Path
import re
import shlex
import subprocess
import time
import urllib.error
import urllib.parse

import pymysql

from remote import connect, REMOTE_ROOT
from verify_platform_media_cleanup import (
    assert_cleaned, assert_objects_missing, capture, insert_media, put_objects)
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
SOURCE_PATHS = [
    'roamly-infrastructure/src/main/java/com/roamly/infrastructure/observability/XxlJobTrace.java',
    'roamly-identity/src/main/java/com/roamly/identity/job/IdentityAuditDeliveryJob.java',
    'roamly-platform/src/main/java/com/roamly/platform/job/PlatformMediaCleanupJob.java',
    'roamly-merchant/src/main/java/com/roamly/merchant/job/MerchantRealtimeDeliveryJob.java',
    'roamly-merchant/src/main/java/com/roamly/merchant/job/MerchantReviewMediaRecoveryJob.java',
    'roamly-merchant/src/main/java/com/roamly/merchant/job/MerchantApplicationSubmissionRecoveryJob.java'
]
JOBS = {
    'identityAuditDelivery': ('roamly-identity', 'http://identity:9998'),
    'platformMediaCleanup': ('roamly-platform', 'http://platform:9999'),
    'merchantRealtimeDelivery': ('roamly-merchant', 'http://merchant:9997'),
    'merchantReviewMediaRecovery': ('roamly-merchant', 'http://merchant:9997'),
    'merchantApplicationSubmissionRecovery': ('roamly-merchant', 'http://merchant:9997')
}
FORBIDDEN_ATTRIBUTE_PARTS = {
    'authorization', 'password', 'token', 'secret', 'phone', 'event.id', 'job.id',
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


def runtime_container_ip(ssh, service):
    return read_output(
        ssh, f"docker inspect roamly-cloud-{service}-1 --format "
        "'{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}'")


def search_traces(ssh, service, start_seconds):
    query = urllib.parse.urlencode({
        'tags': f'service.name={service}', 'limit': 200,
        'start': start_seconds, 'end': int(time.time()) + 5})
    return remote_json(
        ssh, f'http://{runtime_container_ip(ssh, "tempo")}:3200/api/search?{query}').get('traces', [])


def query_trace(ssh, trace_id):
    return remote_json(
        ssh, f'http://{runtime_container_ip(ssh, "tempo")}:3200/api/traces/{trace_id}')


def value_of(attribute):
    value = attribute.get('value', {})
    for key in ('stringValue', 'intValue', 'boolValue', 'doubleValue'):
        if key in value:
            return value[key]
    return None


def task_spans(trace):
    spans = []
    keys = set()
    for batch in trace.get('batches', []):
        service = None
        for attribute in batch.get('resource', {}).get('attributes', []):
            key = attribute.get('key', '')
            keys.add(key.lower())
            if key == 'service.name':
                service = value_of(attribute)
        for scope in batch.get('scopeSpans', []):
            for span in scope.get('spans', []):
                attributes = {attribute.get('key'): value_of(attribute)
                              for attribute in span.get('attributes', [])}
                keys.update(key.lower() for key in attributes if key)
                spans.append({
                    'service': service,
                    'name': span.get('name', ''),
                    'parentSpanId': span.get('parentSpanId', ''),
                    'status': span.get('status', {}).get('code', 'STATUS_CODE_UNSET'),
                    'attributes': attributes
                })
    return spans, keys


def wait_traces(ssh, start_seconds, fixture_values, timeout=150):
    found = {handler: [] for handler in JOBS}
    attribute_keys = set()
    checked = set()
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        for service in {value[0] for value in JOBS.values()}:
            try:
                candidates = search_traces(ssh, service, start_seconds)
            except (RuntimeError, json.JSONDecodeError, urllib.error.URLError):
                candidates = []
            for candidate in candidates:
                trace_id = candidate.get('traceID', '')
                if trace_id in checked or not re.fullmatch(r'[a-f0-9]{32}', trace_id):
                    continue
                try:
                    trace = query_trace(ssh, trace_id)
                except (RuntimeError, json.JSONDecodeError, urllib.error.URLError):
                    continue
                checked.add(trace_id)
                serialized = json.dumps(trace, ensure_ascii=False, separators=(',', ':'))
                if any(value and value in serialized for value in fixture_values):
                    raise RuntimeError('A verification fixture value was captured in an XXL-JOB trace')
                spans, keys = task_spans(trace)
                attribute_keys.update(keys)
                for handler, (expected_service, _) in JOBS.items():
                    for span in spans:
                        if span['service'] != expected_service or span['name'] != 'execute ' + handler:
                            continue
                        if span['parentSpanId'] and span['parentSpanId'].strip('0'):
                            raise RuntimeError(handler + ' is not an independent root span')
                        if span['attributes'].get('job.system') != 'xxl-job' \
                                or span['attributes'].get('job.name') != handler:
                            raise RuntimeError(handler + ' does not contain the bounded job attributes')
                        found[handler].append(span['status'])
        all_success = all(any(status not in ('STATUS_CODE_ERROR', 2, '2') for status in statuses)
                          for statuses in found.values())
        platform_error = any(status in ('STATUS_CODE_ERROR', 2, '2')
                             for status in found['platformMediaCleanup'])
        if all_success and platform_error:
            return found, attribute_keys
        time.sleep(3)
    raise RuntimeError('Tempo did not return all five successful job spans and the platform failure span')


def trigger(database, handler, expected_code, address, timeout=120):
    with database.cursor() as cursor:
        cursor.execute('SELECT id FROM xxl_job_info WHERE executor_handler=%s', (handler,))
        row = cursor.fetchone()
        if row is None:
            raise RuntimeError(handler + ' is absent from XXL-JOB')
        job_id = row[0]
        cursor.execute('SELECT COALESCE(MAX(id),0) FROM xxl_job_log WHERE job_id=%s', (job_id,))
        before = cursor.fetchone()[0]
        cursor.execute("""
            UPDATE xxl_job_info SET trigger_status=1,trigger_next_time=%s,update_time=NOW()
            WHERE id=%s AND executor_handler=%s
            """, (int(time.time() * 1000) + 1500, job_id, handler))
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        with database.cursor() as cursor:
            cursor.execute("""
                SELECT id,trigger_code,handle_code,executor_address FROM xxl_job_log
                WHERE job_id=%s AND id>%s AND handle_code=%s ORDER BY id LIMIT 1
                """, (job_id, before, expected_code))
            result = cursor.fetchone()
        if result:
            if result[1] != 200 or result[3] != address:
                raise RuntimeError(handler + ' used an unexpected trigger result or executor')
            return job_id
        time.sleep(1)
    raise RuntimeError(handler + ' did not produce the expected XXL-JOB result')


def main():
    source_sha = subprocess.check_output(
        ['git', 'log', '-1', '--format=%H', '--', *SOURCE_PATHS], cwd=ROOT, text=True).strip()
    if subprocess.check_output(
            ['git', 'status', '--porcelain', '--', *SOURCE_PATHS], cwd=ROOT, text=True).strip():
        raise SystemExit('Commit XXL-JOB tracing application sources before VM verification')
    verification_sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    cloud = parse_env(ROOT / '.runtime/cloud.env')
    xxl = parse_env(ROOT / '.runtime/xxl-job.env')
    start_seconds = int(time.time()) - 5

    with connect() as ssh:
        with ssh.open_sftp() as sftp:
            deployed = {}
            for service in ('identity', 'platform', 'merchant'):
                with sftp.open(REMOTE_ROOT + f'/{service}-verified.json') as stream:
                    deployed[service] = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + '/seaweedfs-verified.json') as stream:
                storage = json.loads(stream.read())
        if any(value.get('gitSha') != source_sha for value in deployed.values()):
            raise RuntimeError('Identity, platform and merchant must run the XXL-JOB tracing source SHA')

        mysql_ip = container_ip(ssh, 'roamly-cloud-mysql-1')
        with forward(ssh, mysql_ip, 3306) as port, \
                pymysql.connect(
                    host='127.0.0.1', port=port, user='roamly_xxl_job',
                    password=xxl['XXL_JOB_DB_PASSWORD'], database='roamly_xxl_job',
                    autocommit=True) as xxl_db, \
                pymysql.connect(
                    host='127.0.0.1', port=port, user='roamly_platform',
                    password=cloud['PLATFORM_DB_PASSWORD'], database='roamly_platform',
                    autocommit=True) as platform_db:
            for handler, (_, address) in JOBS.items():
                trigger(xxl_db, handler, 200, address)

            with platform_db.cursor() as cursor:
                cursor.execute("""
                    DELETE FROM business_media_asset
                    WHERE status='DELETED' AND object_key LIKE 'cleanup/business/trace-%'
                    """)
                cursor.execute("""
                    DELETE FROM media_asset
                    WHERE status=2 AND storage_path LIKE '/media/cleanup/consumer/trace-%'
                    """)

            suffix = 'trace-' + str(int(time.time() * 1000))
            fixture = insert_media(platform_db, suffix)
            put_objects(ssh, storage['platformEnv'], storage['image'], fixture[2:])
            storage_release = storage['release']
            if not storage_release.startswith(REMOTE_ROOT + '/releases/'):
                raise RuntimeError('Unsafe SeaweedFS release path')
            capture(ssh, 'docker stop roamly-cloud-seaweedfs-1 >/dev/null')
            try:
                trigger(xxl_db, 'platformMediaCleanup', 500, 'http://platform:9999', timeout=180)
                assert_cleaned(platform_db, fixture[0], fixture[1], False)
            finally:
                capture(ssh, 'cd ' + shlex.quote(storage_release)
                        + ' && docker compose up -d --no-deps --wait --wait-timeout 180 seaweedfs')
            trigger(xxl_db, 'platformMediaCleanup', 200, 'http://platform:9999', timeout=180)
            assert_cleaned(platform_db, fixture[0], fixture[1], True)
            assert_objects_missing(ssh, storage['platformEnv'], storage['image'], fixture[2:])

            try:
                found, attribute_keys = wait_traces(ssh, start_seconds, set(fixture[2:]))
            finally:
                with platform_db.cursor() as cursor:
                    cursor.execute('DELETE FROM business_media_asset WHERE id=%s AND status=%s',
                                   (fixture[0], 'DELETED'))
                    cursor.execute('DELETE FROM media_asset WHERE id=%s AND status=%s',
                                   (fixture[1], 2))

        forbidden = sorted(key for key in attribute_keys
                           if any(part in key for part in FORBIDDEN_ATTRIBUTE_PARTS))
        if forbidden:
            raise RuntimeError('A forbidden sensitive or high-cardinality job attribute was exported')
        inspected = json.loads(read_output(
            ssh, 'docker inspect roamly-cloud-identity-1 roamly-cloud-platform-1 '
                 'roamly-cloud-merchant-1 roamly-cloud-xxl-job-admin-1 '
                 'roamly-cloud-seaweedfs-1 roamly-cloud-tempo-1 roamly-cloud-alloy-1'))
        if any(not item['State'].get('Running') or (
                item['State'].get('Health')
                and item['State']['Health'].get('Status') != 'healthy') for item in inspected):
            raise RuntimeError('An XXL-JOB tracing participant is not healthy')
        published = [line for line in read_output(
            ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
            if '0.0.0.0:' in line or '[::]:' in line]
        if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
                or '18080' not in published[0]:
            raise RuntimeError('Published port isolation changed')
        targets = json.loads(read_output(
            ssh, 'docker exec roamly-cloud-prometheus-1 wget -qO- '
                 'http://127.0.0.1:9090/api/v1/targets?state=active'))['data']['activeTargets']
        target_health = {item['labels']['job']: item['health'] for item in targets}
        if any(value != 'up' for value in target_health.values()):
            raise RuntimeError('A Prometheus target became unhealthy')
        runtime_error_counts = {}
        for service in ('identity', 'platform', 'merchant', 'alloy', 'tempo'):
            logs = read_output(
                ssh, f'docker logs --since 8m --tail 1200 roamly-cloud-{service}-1 2>&1 || true')
            runtime_error_counts[service] = sum(
                1 for line in logs.splitlines()
                if re.search(r'(?i)(failed to export spans|level=error|\bfatal\b)', line))
        if any(runtime_error_counts.values()):
            raise RuntimeError('XXL-JOB tracing participants have recent runtime errors')

    evidence = {
        'sourceGitSha': source_sha,
        'verificationGitSha': verification_sha,
        'verifiedAt': datetime.now(timezone.utc).isoformat(),
        'xxlJobVersion': '3.4.2',
        'handlers': sorted(JOBS),
        'successfulRootSpanVerified': {handler: True for handler in JOBS},
        'reportedFailureStatusVerified': True,
        'failureHandler': 'platformMediaCleanup',
        'spanStatuses': {handler: sorted(set(statuses)) for handler, statuses in found.items()},
        'boundedAttributes': ['job.system', 'job.name'],
        'forbiddenAttributeKeys': forbidden,
        'fixtureOrCredentialCaptured': False,
        'adminToExecutorPropagationVerified': False,
        'handlerRootSpansVerified': True,
        'businessSemanticsChanged': False,
        'serviceGitShas': {service: value['gitSha'] for service, value in deployed.items()},
        'prometheusTargets': target_health,
        'runtimeErrorCounts': runtime_error_counts,
        'publishedPorts': [18080]
    }
    (ROOT / 'docs/verification/xxl-job-tracing.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print('PASS: five XXL-JOB root spans and one reported-failure status are queryable in Tempo.')


if __name__ == '__main__':
    main()
