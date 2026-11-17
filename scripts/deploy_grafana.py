"""Deploy private Grafana and verify the provisioned Prometheus runtime dashboard."""
from datetime import datetime, timezone
import base64
import hashlib
import json
from pathlib import Path
import re
import secrets
import shlex
import subprocess
import time

import yaml

from remote import connect, execute, REMOTE_ROOT


ROOT = Path(__file__).resolve().parents[1]
VERSION = '13.2.2'
IMAGE_TAG = f'grafana/grafana:{VERSION}'
SOURCES = ['deploy/grafana', 'scripts/deploy_grafana.py']
DASHBOARD_UID = 'roamly-runtime-overview'
DATASOURCE_UID = 'roamly-prometheus'
LOKI_DATASOURCE_UID = 'roamly-loki'
TEMPO_DATASOURCE_UID = 'roamly-tempo'
EXPECTED_PANELS = {
    'Healthy services', 'Firing Roamly alerts', 'Scrape duration',
    'HTTP request rate', 'HTTP 5xx ratio', 'HTTP p95 latency',
    'JVM heap usage', 'Service target state', 'Seata transaction outcomes',
    'Message delivery retry/backlog signals', 'XXL-JOB task failure signals'
}
LOKI_PANELS = {
    'Message delivery retry/backlog signals', 'XXL-JOB task failure signals'
}


def read_output(ssh, command, timeout=120):
    _, out, err = ssh.exec_command(command, timeout=timeout)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1200:] or 'Remote command failed')
    return value


def authenticated_curl(path, method='GET', body=None):
    args = ['curl', '--fail', '--silent', '--show-error', '--user',
            '"$GF_SECURITY_ADMIN_USER:$GF_SECURITY_ADMIN_PASSWORD"']
    if method != 'GET':
        args += ['--request', method]
    if body is not None:
        args += ['--header', "'Content-Type: application/json'", '--data', shlex.quote(body)]
    args.append('"http://$grafana_ip:3000' + path + '"')
    return ' '.join(args)


def post_synthetic_trace(ssh, trace_id, span_id):
    """Send one credential-free trace through the existing private Alloy path."""
    started = time.time_ns()
    payload = json.dumps({
        'resourceSpans': [{
            'resource': {'attributes': [
                {'key': 'service.name',
                 'value': {'stringValue': 'roamly-grafana-verification'}},
                {'key': 'deployment.environment', 'value': {'stringValue': 'test'}},
            ]},
            'scopeSpans': [{
                'scope': {'name': 'roamly.grafana.verification', 'version': '1'},
                'spans': [{
                    'traceId': trace_id, 'spanId': span_id,
                    'name': 'verify-grafana-tempo', 'kind': 2,
                    'startTimeUnixNano': str(started),
                    'endTimeUnixNano': str(started + 5_000_000),
                    'attributes': [{'key': 'roamly.synthetic',
                                    'value': {'boolValue': True}}],
                    'status': {'code': 1},
                }],
            }],
        }],
    }, separators=(',', ':')).encode()
    encoded = base64.b64encode(payload).decode()
    alloy_ip = read_output(
        ssh, "docker inspect roamly-cloud-alloy-1 --format "
             "'{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}'")
    script = (
        'import base64,urllib.request\n'
        f'data=base64.b64decode("{encoded}")\n'
        f'request=urllib.request.Request("http://{alloy_ip}:4318/v1/traces",data=data,'
        'headers={"Content-Type":"application/json"},method="POST")\n'
        'print(urllib.request.urlopen(request,timeout=15).status)\n')
    status = read_output(ssh, "python3 - <<'ROAMLY_PY'\n" + script + 'ROAMLY_PY')
    if status not in {'200', '202'}:
        raise RuntimeError('Alloy did not accept the Grafana synthetic trace')


sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES], cwd=ROOT, text=True).strip():
    raise SystemExit('Commit Grafana deployment sources before deployment')

dashboard_path = ROOT / 'deploy/grafana/dashboards/roamly-runtime-overview.json'
dashboard_source = json.loads(dashboard_path.read_text(encoding='utf-8'))
if dashboard_source.get('uid') != DASHBOARD_UID:
    raise RuntimeError('Dashboard UID differs from the deployment contract')
if {panel.get('title') for panel in dashboard_source['panels']} != EXPECTED_PANELS:
    raise RuntimeError('Dashboard panels differ from the deployment contract')

with connect() as ssh:
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/prometheus-verified.json') as stream:
            prometheus = json.loads(stream.read())
        if any(value != 'up' for value in prometheus.get('targets', {}).values()):
            raise RuntimeError('The verified Prometheus deployment has unhealthy targets')
        with sftp.open(REMOTE_ROOT + '/loki-verified.json') as stream:
            loki = json.loads(stream.read())
        if not loki.get('markerIngestion') or not loki.get('sensitiveValueRedaction'):
            raise RuntimeError('The verified logging deployment is incomplete')
        with sftp.open(REMOTE_ROOT + '/tempo-verified.json') as stream:
            tempo = json.loads(stream.read())
        if (not tempo.get('syntheticTraceStoredAndQueried')
                or not tempo.get('tracePersistenceAfterRecreate')):
            raise RuntimeError('The verified tracing receiver deployment is incomplete')
        try:
            with sftp.open(REMOTE_ROOT + '/grafana-verified.json') as stream:
                previous = json.loads(stream.read())
        except FileNotFoundError:
            previous = None

    if execute(ssh, f'docker pull --quiet {IMAGE_TAG}'):
        raise RuntimeError('Grafana image pull failed')
    digests = json.loads(read_output(ssh, f"docker image inspect {IMAGE_TAG} --format '{{{{json .RepoDigests}}}}'"))
    image = next((item for item in digests if re.fullmatch(r'grafana/grafana@sha256:[a-f0-9]{64}', item)), None)
    if image is None:
        raise RuntimeError('Grafana immutable image digest was not available')
    image_user = read_output(ssh, f"docker image inspect {image} --format '{{{{.Config.User}}}}'")
    if not image_user or image_user in {'0', 'root', '0:0'}:
        raise RuntimeError('Grafana image must define a non-root user')
    health_tool = read_output(
        ssh, f"docker run --rm --entrypoint sh {image} -c 'command -v wget || command -v curl'")
    if not health_tool:
        raise RuntimeError('Grafana image lacks an HTTP healthcheck client')

    release = f'{REMOTE_ROOT}/releases/{sha}/grafana'
    secret_directory = f'{REMOTE_ROOT}/grafana'
    secret_file = secret_directory + '/admin.env'
    with ssh.open_sftp() as sftp:
        for directory, mode in (
                (f'{REMOTE_ROOT}/releases/{sha}', 0o700),
                (release, 0o755),
                (release + '/provisioning', 0o755),
                (release + '/provisioning/datasources', 0o755),
                (release + '/provisioning/dashboards', 0o755),
                (release + '/dashboards', 0o755),
                (secret_directory, 0o700)):
            try:
                sftp.mkdir(directory, mode=mode)
            except IOError:
                sftp.stat(directory)
            sftp.chmod(directory, mode)
        entries = {}
        password = None
        try:
            secret_stat = sftp.stat(secret_file)
            with sftp.open(secret_file) as stream:
                entries = dict(
                    line.split('=', 1)
                    for line in stream.read().decode().splitlines()
                    if '=' in line
                )
            password = (entries.get('GF_SECURITY_ADMIN_PASSWORD')
                        or entries.get('GRAFANA_ADMIN_PASSWORD'))
        except FileNotFoundError:
            secret_stat = None
        if not password:
            password = secrets.token_urlsafe(36)
        if (secret_stat is None
                or entries.get('GF_SECURITY_ADMIN_USER') != 'admin'
                or entries.get('GF_SECURITY_ADMIN_PASSWORD') != password
                or set(entries) != {'GF_SECURITY_ADMIN_USER', 'GF_SECURITY_ADMIN_PASSWORD'}):
            next_secret_file = secret_file + '.next'
            with sftp.open(next_secret_file, 'w') as stream:
                stream.write('GF_SECURITY_ADMIN_USER=admin\n')
                stream.write(f'GF_SECURITY_ADMIN_PASSWORD={password}\n')
            sftp.chmod(next_secret_file, 0o600)
            sftp.posix_rename(next_secret_file, secret_file)
            secret_stat = sftp.stat(secret_file)
        if secret_stat.st_mode & 0o077:
            raise RuntimeError('Grafana admin environment file is not private')

        copies = {
            ROOT / 'deploy/grafana/provisioning/datasources/prometheus.yml': release + '/provisioning/datasources/prometheus.yml',
            ROOT / 'deploy/grafana/provisioning/datasources/loki.yml': release + '/provisioning/datasources/loki.yml',
            ROOT / 'deploy/grafana/provisioning/datasources/tempo.yml': release + '/provisioning/datasources/tempo.yml',
            ROOT / 'deploy/grafana/provisioning/dashboards/roamly.yml': release + '/provisioning/dashboards/roamly.yml',
            dashboard_path: release + '/dashboards/roamly-runtime-overview.json'
        }
        for local, remote in copies.items():
            sftp.put(str(local), remote)
            sftp.chmod(remote, 0o644)

        healthcheck = (['CMD', 'wget', '-q', '--spider', 'http://127.0.0.1:3000/api/health']
                       if health_tool.endswith('wget') else
                       ['CMD', 'curl', '--fail', '--silent', 'http://127.0.0.1:3000/api/health'])
        compose = {
            'name': 'roamly-cloud',
            'services': {
                'grafana': {
                    'image': image,
                    'pull_policy': 'never',
                    'env_file': [secret_file],
                    'environment': {
                        'GF_ANALYTICS_CHECK_FOR_UPDATES': 'false',
                        'GF_ANALYTICS_CHECK_FOR_PLUGIN_UPDATES': 'false',
                        'GF_ANALYTICS_REPORTING_ENABLED': 'false',
                        'GF_AUTH_ANONYMOUS_ENABLED': 'false',
                        'GF_PATHS_LOGS': '/tmp/grafana-logs',
                        'GF_PLUGINS_PREINSTALL_DISABLED': 'true',
                        'GF_SECURITY_DISABLE_GRAVATAR': 'true',
                        'GF_USERS_ALLOW_SIGN_UP': 'false'
                    },
                    'mem_limit': '512m',
                    'read_only': True,
                    'tmpfs': ['/tmp:rw,noexec,nosuid,size=64m'],
                    'cap_drop': ['ALL'],
                    'security_opt': ['no-new-privileges:true'],
                    'volumes': [
                        f'{release}/provisioning/datasources/prometheus.yml:/etc/grafana/provisioning/datasources/prometheus.yml:ro',
                        f'{release}/provisioning/datasources/loki.yml:/etc/grafana/provisioning/datasources/loki.yml:ro',
                        f'{release}/provisioning/datasources/tempo.yml:/etc/grafana/provisioning/datasources/tempo.yml:ro',
                        f'{release}/provisioning/dashboards/roamly.yml:/etc/grafana/provisioning/dashboards/roamly.yml:ro',
                        f'{release}/dashboards:/etc/grafana/dashboards:ro',
                        'grafana-data:/var/lib/grafana'
                    ],
                    'healthcheck': {
                        'test': healthcheck,
                        'interval': '5s', 'timeout': '3s', 'retries': 30, 'start_period': '15s'
                    },
                    'restart': 'unless-stopped'
                }
            },
            'volumes': {'grafana-data': {}},
            'networks': {'default': {'external': True, 'name': 'roamly-cloud_default'}}
        }
        with sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))
        sftp.chmod(release + '/compose.yaml', 0o644)

    command = f'cd {release} && docker compose'
    auth_prefix = (f"set -a; . {secret_file}; set +a; "
                   "grafana_ip=$(docker inspect roamly-cloud-grafana-1 "
                   "--format '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}'); ")
    try:
        if execute(ssh, command + ' config --quiet && ' + command
                   + ' up -d --no-deps --wait --wait-timeout 150 grafana'):
            raise RuntimeError('Grafana failed readiness')
        try:
            read_output(ssh, auth_prefix + authenticated_curl('/api/user'))
        except RuntimeError:
            if execute(ssh, command + ' stop grafana'):
                raise RuntimeError('Grafana could not stop for credential recovery')
            reset = (command + " run --rm --no-deps --entrypoint sh grafana -c "
                     "'grafana cli --homepath /usr/share/grafana admin reset-admin-password "
                     '"$GF_SECURITY_ADMIN_PASSWORD" >/dev/null\'')
            if execute(ssh, reset):
                raise RuntimeError('Grafana administrator credential recovery failed')
            if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 150 grafana'):
                raise RuntimeError('Grafana failed after credential recovery')
        time.sleep(8)

        health = json.loads(read_output(ssh, auth_prefix + authenticated_curl('/api/health')))
        if health.get('database') != 'ok' or not health.get('version', '').startswith(VERSION):
            raise RuntimeError('Grafana API health differs')
        datasource = json.loads(read_output(
            ssh, auth_prefix + authenticated_curl(f'/api/datasources/uid/{DATASOURCE_UID}')))
        if (datasource.get('type'), datasource.get('url'), datasource.get('isDefault'), datasource.get('access')) != (
                'prometheus', 'http://prometheus:9090', True, 'proxy'):
            raise RuntimeError('Provisioned Grafana datasource differs')
        loki_datasource = json.loads(read_output(
            ssh, auth_prefix + authenticated_curl(f'/api/datasources/uid/{LOKI_DATASOURCE_UID}')))
        if (loki_datasource.get('type'), loki_datasource.get('url'),
                loki_datasource.get('isDefault'), loki_datasource.get('access')) != (
                'loki', 'http://loki:3100', False, 'proxy'):
            raise RuntimeError('Provisioned Loki datasource differs')
        tempo_datasource = json.loads(read_output(
            ssh, auth_prefix + authenticated_curl(f'/api/datasources/uid/{TEMPO_DATASOURCE_UID}')))
        if (tempo_datasource.get('type'), tempo_datasource.get('url'),
                tempo_datasource.get('isDefault'), tempo_datasource.get('access')) != (
                'tempo', 'http://tempo:3200', False, 'proxy'):
            raise RuntimeError('Provisioned Tempo datasource differs')
        dashboard_response = json.loads(read_output(
            ssh, auth_prefix + authenticated_curl(f'/api/dashboards/uid/{DASHBOARD_UID}')))
        dashboard = dashboard_response.get('dashboard', {})
        panel_titles = {panel.get('title') for panel in dashboard.get('panels', [])}
        query_expressions = [target.get('expr', '') for panel in dashboard.get('panels', [])
                             for target in panel.get('targets', [])]
        if dashboard.get('title') != 'Roamly Runtime Overview' or panel_titles != EXPECTED_PANELS:
            raise RuntimeError('Provisioned Grafana dashboard differs')
        for panel in dashboard.get('panels', []):
            expected_uid = (LOKI_DATASOURCE_UID if panel.get('title') in LOKI_PANELS
                            else DATASOURCE_UID)
            if panel.get('datasource', {}).get('uid') != expected_uid:
                raise RuntimeError('A dashboard panel does not use its provisioned datasource')

        now_millis = int(time.time() * 1000)
        query_body = json.dumps({
            'from': str(now_millis - 300_000),
            'to': str(now_millis),
            'queries': [{
                'refId': 'A',
                'datasource': {'uid': DATASOURCE_UID},
                'expr': 'sum(up{job=~"roamly-.*"})',
                'instant': True,
                'range': False
            }]
        }, separators=(',', ':'))
        query_response = json.loads(read_output(
            ssh, auth_prefix + authenticated_curl('/api/ds/query', 'POST', query_body)))
        frames = query_response.get('results', {}).get('A', {}).get('frames', [])
        values = frames[0].get('data', {}).get('values', []) if frames else []
        healthy_service_count = int(values[1][0]) if len(values) > 1 and values[1] else 0
        if query_response.get('results', {}).get('A', {}).get('status') != 200 or healthy_service_count < 5:
            raise RuntimeError('Grafana datasource proxy query did not see five healthy services')

        panel_by_title = {panel['title']: panel for panel in dashboard.get('panels', [])}
        seata_expression = panel_by_title['Seata transaction outcomes']['targets'][0]['expr']
        seata_body = json.dumps({
            'from': str(now_millis - 300_000), 'to': str(now_millis),
            'queries': [{'refId': 'S', 'datasource': {'uid': DATASOURCE_UID},
                         'expr': seata_expression, 'instant': True, 'range': False}]
        }, separators=(',', ':'))
        seata_response = json.loads(read_output(
            ssh, auth_prefix + authenticated_curl('/api/ds/query', 'POST', seata_body)))
        seata_frames = seata_response.get('results', {}).get('S', {}).get('frames', [])
        if seata_response.get('results', {}).get('S', {}).get('status') != 200 or not seata_frames:
            raise RuntimeError('Grafana Seata transaction panel query returned no series')

        signal_queries = []
        for index, title in enumerate(sorted(LOKI_PANELS)):
            signal_queries.append({
                'refId': f'G{index}',
                'datasource': {'type': 'loki', 'uid': LOKI_DATASOURCE_UID},
                'expr': panel_by_title[title]['targets'][0]['expr'],
                'queryType': 'range', 'direction': 'backward', 'maxLines': 20,
            })
        signal_body = json.dumps({
            'from': str(now_millis - 300_000), 'to': str(now_millis),
            'queries': signal_queries,
        }, separators=(',', ':'))
        signal_response = json.loads(read_output(
            ssh, auth_prefix + authenticated_curl('/api/ds/query', 'POST', signal_body)))
        if any(signal_response.get('results', {}).get(query['refId'], {}).get('status') != 200
               for query in signal_queries):
            raise RuntimeError('A Grafana Loki operational signal panel query failed')

        log_query_body = json.dumps({
            'from': str(now_millis - 3_600_000),
            'to': str(now_millis),
            'queries': [{
                'refId': 'L',
                'datasource': {'type': 'loki', 'uid': LOKI_DATASOURCE_UID},
                'expr': '{environment="test"}',
                'queryType': 'range',
                'direction': 'backward',
                'maxLines': 20
            }]
        }, separators=(',', ':'))
        log_query_response = json.loads(read_output(
            ssh, auth_prefix + authenticated_curl('/api/ds/query', 'POST', log_query_body)))
        log_result = log_query_response.get('results', {}).get('L', {})
        if log_result.get('status') != 200 or not log_result.get('frames'):
            raise RuntimeError('Grafana Loki datasource query returned no log frames')

        trace_id = secrets.token_hex(16)
        post_synthetic_trace(ssh, trace_id, secrets.token_hex(8))
        trace_payload = None
        deadline = time.monotonic() + 120
        while time.monotonic() < deadline:
            try:
                trace_payload = json.loads(read_output(
                    ssh, auth_prefix + authenticated_curl(
                        f'/api/datasources/proxy/uid/{TEMPO_DATASOURCE_UID}'
                        f'/api/traces/{trace_id}')))
                serialized_trace = json.dumps(trace_payload, separators=(',', ':'))
                if ('roamly-grafana-verification' in serialized_trace
                        and 'verify-grafana-tempo' in serialized_trace):
                    break
            except RuntimeError:
                trace_payload = None
            time.sleep(3)
        else:
            raise RuntimeError('Grafana Tempo datasource proxy returned no current synthetic trace')

        marker = f'grafana-volume-{sha}'
        annotation_body = json.dumps({
            'dashboardUID': DASHBOARD_UID,
            'panelId': 1,
            'time': int(time.time() * 1000),
            'tags': ['roamly-deployment-verification'],
            'text': marker
        }, separators=(',', ':'))
        read_output(ssh, auth_prefix + authenticated_curl('/api/annotations', 'POST', annotation_body))
        if execute(ssh, command + ' up -d --no-deps --force-recreate --wait --wait-timeout 150 grafana'):
            raise RuntimeError('Grafana failed after container recreation')
        time.sleep(5)
        annotations = json.loads(read_output(
            ssh, auth_prefix + authenticated_curl(
                '/api/annotations?tags=roamly-deployment-verification&limit=100')))
        if not any(item.get('text') == marker for item in annotations):
            raise RuntimeError('Grafana SQLite data did not survive container recreation')

        host_config = json.loads(read_output(
            ssh, "docker inspect roamly-cloud-grafana-1 --format '{{json .HostConfig}}'"))
        runtime_user = read_output(
            ssh, "docker inspect roamly-cloud-grafana-1 --format '{{.Config.User}}'")
        if (not host_config['ReadonlyRootfs'] or host_config['PortBindings']
                or not runtime_user or runtime_user in {'0', 'root', '0:0'}):
            raise RuntimeError('Grafana runtime isolation differs')
        published = [line for line in read_output(
            ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
            if '0.0.0.0:' in line or '[::]:' in line]
        if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') or '18080' not in published[0]:
            raise RuntimeError('Published port isolation changed')
        prometheus_targets = json.loads(read_output(
            ssh, 'docker exec roamly-cloud-prometheus-1 wget -qO- '
                 'http://127.0.0.1:9090/api/v1/targets?state=active'))['data']['activeTargets']
        target_health = {item['labels']['job']: item['health'] for item in prometheus_targets}
        if target_health != prometheus.get('targets'):
            raise RuntimeError('Prometheus targets changed during Grafana deployment')
    except Exception:
        if previous:
            rollback = previous['release']
            if not re.fullmatch(REMOTE_ROOT + r'/releases/[a-f0-9]{40}/grafana', rollback):
                raise RuntimeError('Invalid Grafana rollback release')
            execute(ssh, f'cd {rollback} && docker compose up -d --no-deps --wait --wait-timeout 150 grafana')
        else:
            execute(ssh, command + ' stop grafana')
        raise

    evidence = {
        'gitSha': sha,
        'version': VERSION,
        'image': image,
        'imageUser': image_user,
        'runtimeUser': runtime_user,
        'release': release,
        'verifiedAt': datetime.now(timezone.utc).isoformat(),
        'health': {'database': health.get('database'), 'version': health.get('version')},
        'datasource': {
            'uid': DATASOURCE_UID, 'type': datasource.get('type'),
            'url': datasource.get('url'), 'default': datasource.get('isDefault'),
            'proxyQuery': 'SUCCESS'
        },
        'lokiDatasource': {
            'uid': LOKI_DATASOURCE_UID, 'type': loki_datasource.get('type'),
            'url': loki_datasource.get('url'), 'default': loki_datasource.get('isDefault'),
            'proxyQuery': 'SUCCESS'
        },
        'tempoDatasource': {
            'uid': TEMPO_DATASOURCE_UID, 'type': tempo_datasource.get('type'),
            'url': tempo_datasource.get('url'), 'default': tempo_datasource.get('isDefault'),
            'proxySearch': 'SUCCESS',
            'currentSyntheticTraceSha256': hashlib.sha256(trace_id.encode()).hexdigest()
        },
        'dashboard': {
            'uid': DASHBOARD_UID, 'title': dashboard.get('title'),
            'panelTitles': sorted(panel_titles), 'queryCount': len(query_expressions),
            'provisioned': dashboard_response.get('meta', {}).get('provisioned', False)
        },
        'prometheusQueryHealthyServiceCount': healthy_service_count,
        'operationalPanels': {
            'seataTransactionSeries': True,
            'messageDeliverySignalQuery': True,
            'xxlJobFailureSignalQuery': True,
            'messagePanelIsExactQueueDepth': False,
        },
        'prometheusTargets': target_health,
        'sqlitePersistenceAfterRecreate': True,
        'anonymousAccessEnabled': False,
        'signUpEnabled': False,
        'publishedPorts': [18080],
        'alertNotificationDeliveryImplemented': False,
        'logAggregationImplemented': True,
        'traceReceiverImplemented': True,
        'distributedTracingImplemented': False
    }
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/grafana-verified.json', 'w') as stream:
            stream.write(json.dumps(evidence, indent=2) + '\n')
        loki['grafanaDatasourceVerified'] = True
        loki['grafanaGitSha'] = sha
        with sftp.open(REMOTE_ROOT + '/loki-verified.json', 'w') as stream:
            stream.write(json.dumps(loki, indent=2) + '\n')
        tempo['grafanaDatasourceVerified'] = True
        tempo['grafanaGitSha'] = sha
        with sftp.open(REMOTE_ROOT + '/tempo-verified.json', 'w') as stream:
            stream.write(json.dumps(tempo, indent=2) + '\n')
    (ROOT / 'docs/verification/grafana-deployment.json').write_text(
        json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/loki-deployment.json').write_text(
        json.dumps(loki, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/tempo-deployment.json').write_text(
        json.dumps(tempo, indent=2) + '\n', encoding='utf-8')
    print('PASS: Grafana serves the dashboard and queries metrics, logs, and traces privately.')
