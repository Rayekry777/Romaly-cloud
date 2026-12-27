"""Deploy private Prometheus and verify all currently runnable Roamly services are scraped."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import subprocess
import time
import urllib.error
import urllib.request
import urllib.parse

import yaml

from remote import connect, execute, HOST, REMOTE_ROOT


ROOT = Path(__file__).resolve().parents[1]
VERSION = '3.14.0'
IMAGE_TAG = f'prom/prometheus:v{VERSION}'
SERVICES = (
    'gateway', 'identity', 'merchant', 'platform', 'content',
    'product', 'trade', 'finance', 'support', 'discovery', 'voice',
)
INFRASTRUCTURE_JOBS = ('alertmanager', 'seata-server')
SOURCES = ['deploy/prometheus', 'scripts/deploy_prometheus.py']


def read_output(ssh, command, timeout=120):
    _, out, err = ssh.exec_command(command, timeout=timeout)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1200:] or 'Remote command failed')
    return value


def public_status(path):
    try:
        response = urllib.request.urlopen(f'http://{HOST}:18080{path}', timeout=15)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        return response.status


sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES], cwd=ROOT, text=True).strip():
    raise SystemExit('Commit Prometheus deployment sources before deployment')

with connect() as ssh:
    deployments = {}
    with ssh.open_sftp() as sftp:
        for service in SERVICES:
            with sftp.open(f'{REMOTE_ROOT}/{service}-verified.json') as stream:
                deployments[service] = json.loads(stream.read())
            service_sha = deployments[service].get('gitSha', '')
            if not re.fullmatch(r'[a-f0-9]{40}', service_sha):
                raise RuntimeError(f'{service} deployment has no valid Git SHA')
            if subprocess.run(['git', 'merge-base', '--is-ancestor', service_sha, sha], cwd=ROOT).returncode:
                raise RuntimeError(f'{service} deployment is not an ancestor of the current Git SHA')
            running_image = read_output(
                ssh, f"docker inspect roamly-cloud-{service}-1 --format '{{{{.Image}}}}'")
            if running_image != deployments[service].get('imageId'):
                raise RuntimeError(f'{service} runtime image differs from its verified deployment')
        with sftp.open(REMOTE_ROOT + '/seata-verified.json') as stream:
            seata = json.loads(stream.read())
        seata_sha = seata.get('gitSha', '')
        if not re.fullmatch(r'[a-f0-9]{40}', seata_sha) \
                or subprocess.run(['git', 'merge-base', '--is-ancestor', seata_sha, sha],
                                  cwd=ROOT).returncode:
            raise RuntimeError('Seata deployment is not an ancestor of the current Git SHA')
        seata_image = read_output(
            ssh, "docker inspect roamly-cloud-seata-server-1 --format '{{.Image}}'")
        if seata_image != seata.get('imageId'):
            raise RuntimeError('Seata runtime image differs from its verified deployment')
        if not seata.get('metrics', {}).get('transactionMetricVerified'):
            raise RuntimeError('Seata transaction metrics were not verified by the AT probe')
        try:
            with sftp.open(REMOTE_ROOT + '/prometheus-verified.json') as stream:
                previous = json.loads(stream.read())
        except FileNotFoundError:
            previous = None

    if execute(ssh, f'docker pull --quiet {IMAGE_TAG}'):
        raise RuntimeError('Prometheus image pull failed')
    digests = json.loads(read_output(ssh, f"docker image inspect {IMAGE_TAG} --format '{{{{json .RepoDigests}}}}'"))
    image = next((item for item in digests if re.fullmatch(r'prom/prometheus@sha256:[a-f0-9]{64}', item)), None)
    if image is None:
        raise RuntimeError('Prometheus immutable image digest was not available')
    image_user = read_output(ssh, f"docker image inspect {image} --format '{{{{.Config.User}}}}'")
    if not image_user or image_user in {'0', 'root', '0:0'}:
        raise RuntimeError('Prometheus image must define a non-root user')

    release = f'{REMOTE_ROOT}/releases/{sha}/prometheus'
    with ssh.open_sftp() as sftp:
        for directory in (f'{REMOTE_ROOT}/releases/{sha}', release):
            try:
                sftp.mkdir(directory, mode=0o700)
            except IOError:
                sftp.stat(directory)
        sftp.chmod(release, 0o755)
        for name in ('prometheus.yml', 'alert-rules.yml'):
            remote = f'{release}/{name}'
            sftp.put(str(ROOT / 'deploy/prometheus' / name), remote)
            sftp.chmod(remote, 0o644)
        compose = {
            'name': 'roamly-cloud',
            'services': {
                'prometheus': {
                    'image': image,
                    'pull_policy': 'never',
                    'command': [
                        '--config.file=/etc/prometheus/prometheus.yml',
                        '--storage.tsdb.path=/prometheus',
                        '--storage.tsdb.retention.time=7d'
                    ],
                    'mem_limit': '512m',
                    'read_only': True,
                    'tmpfs': ['/tmp:rw,noexec,nosuid,size=32m'],
                    'cap_drop': ['ALL'],
                    'security_opt': ['no-new-privileges:true'],
                    'volumes': [
                        f'{release}/prometheus.yml:/etc/prometheus/prometheus.yml:ro',
                        f'{release}/alert-rules.yml:/etc/prometheus/alert-rules.yml:ro',
                        'prometheus-data:/prometheus'
                    ],
                    'healthcheck': {
                        'test': ['CMD', 'wget', '-q', '--spider', 'http://127.0.0.1:9090/-/ready'],
                        'interval': '5s', 'timeout': '3s', 'retries': 30, 'start_period': '10s'
                    },
                    'restart': 'unless-stopped'
                }
            },
            'volumes': {'prometheus-data': {}},
            'networks': {'default': {'external': True, 'name': 'roamly-cloud_default'}}
        }
        with sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

    check = (f'docker run --rm --entrypoint /bin/promtool '
             f'-v {release}:/etc/prometheus:ro {image} '
             'check config /etc/prometheus/prometheus.yml')
    if execute(ssh, check):
        raise RuntimeError('Prometheus configuration validation failed')
    command = f'cd {release} && docker compose'
    try:
        if execute(ssh, command + ' config --quiet && ' + command
                   + ' up -d --no-deps --wait --wait-timeout 120 prometheus'):
            raise RuntimeError('Prometheus failed readiness')
        time.sleep(20)
        target_json = read_output(
            ssh,
            "docker exec roamly-cloud-prometheus-1 wget -qO- "
            "http://127.0.0.1:9090/api/v1/targets?state=active")
        targets = json.loads(target_json)['data']['activeTargets']
        target_health = {item['labels']['job']: item['health'] for item in targets}
        expected_jobs = {f'roamly-{service}' for service in SERVICES} | set(INFRASTRUCTURE_JOBS)
        if set(target_health) != expected_jobs or any(value != 'up' for value in target_health.values()):
            raise RuntimeError(f'Prometheus targets are not all healthy: {target_health}')

        jvm_query = urllib.parse.quote('count by (application) (jvm_info)', safe='')
        jvm_json = read_output(
            ssh,
            'docker exec roamly-cloud-prometheus-1 wget -qO- '
            f'http://127.0.0.1:9090/api/v1/query?query={jvm_query}')
        applications = {
            item['metric'].get('application')
            for item in json.loads(jvm_json)['data']['result']
        }
        metric_checks = {
            service: f'roamly-{service}' in applications
            for service in SERVICES
        }
        if not all(metric_checks.values()):
            raise RuntimeError(f'Collected JVM metrics lack application identity: {metric_checks}')

        query = urllib.parse.quote('count by (job) (up{job=~"roamly-.*"} == 1)', safe='')
        query_json = read_output(
            ssh,
            'docker exec roamly-cloud-prometheus-1 wget -qO- '
            f'http://127.0.0.1:9090/api/v1/query?query={query}')
        if len(json.loads(query_json)['data']['result']) != len(SERVICES):
            raise RuntimeError('Prometheus query did not return every service')

        seata_query = urllib.parse.quote('count(seata_transaction)', safe='')
        seata_json = read_output(
            ssh,
            'docker exec roamly-cloud-prometheus-1 wget -qO- '
            f'http://127.0.0.1:9090/api/v1/query?query={seata_query}')
        seata_result = json.loads(seata_json)['data']['result']
        if len(seata_result) != 1 or float(seata_result[0]['value'][1]) < 1:
            raise RuntimeError('Prometheus did not collect the verified Seata transaction metric')

        rules_json = read_output(
            ssh,
            'docker exec roamly-cloud-prometheus-1 wget -qO- '
            'http://127.0.0.1:9090/api/v1/rules?type=alert')
        loaded_rules = sorted(
            rule['name']
            for group in json.loads(rules_json)['data']['groups']
            for rule in group['rules']
        )
        expected_rules = ['RoamlyHighServerErrorRate', 'RoamlyServiceUnavailable']
        if loaded_rules != expected_rules:
            raise RuntimeError(f'Prometheus alert rules differ: {loaded_rules}')

        if public_status('/actuator/health/readiness') != 404:
            raise RuntimeError('Gateway management health endpoint is public')
        if public_status('/actuator/prometheus') != 404:
            raise RuntimeError('Gateway Prometheus endpoint is public')
        inspect = json.loads(read_output(
            ssh, "docker inspect roamly-cloud-prometheus-1 --format '{{json .HostConfig}}'"))
        if not inspect['ReadonlyRootfs'] or inspect['PortBindings']:
            raise RuntimeError('Prometheus runtime isolation differs')
        published = [line for line in read_output(
            ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
            if '0.0.0.0:' in line or '[::]:' in line]
        if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') or '18080' not in published[0]:
            raise RuntimeError('Published port isolation changed')
    except Exception:
        if previous:
            rollback = previous['release']
            if not re.fullmatch(REMOTE_ROOT + r'/releases/[a-f0-9]{40}/prometheus', rollback):
                raise RuntimeError('Invalid Prometheus rollback release')
            execute(ssh, f'cd {rollback} && docker compose up -d --no-deps --wait --wait-timeout 120 prometheus')
        else:
            execute(ssh, command + ' stop prometheus')
        raise

    evidence = {
        'gitSha': sha,
        'version': VERSION,
        'image': image,
        'imageUser': image_user,
        'release': release,
        'verifiedAt': datetime.now(timezone.utc).isoformat(),
        'targets': target_health,
        'serviceGitShas': {service: deployments[service]['gitSha'] for service in SERVICES},
        'seataGitSha': seata_sha,
        'seataTransactionMetricVerified': True,
        'metricChecks': metric_checks,
        'publicActuatorStatus': 404,
        'publicPrometheusStatus': 404,
        'publishedPorts': [18080],
        'retention': '7d',
        'lifecycleApiEnabled': False,
        'alertRulesValidated': loaded_rules,
        'alertmanagerRoutingImplemented': True,
        'alertNotificationDeliveryImplemented': False,
        'grafanaImplemented': True,
        'logAggregationImplemented': False,
        'distributedTracingImplemented': False
    }
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/prometheus-verified.json', 'w') as stream:
            stream.write(json.dumps(evidence, indent=2) + '\n')
    (ROOT / 'docs/verification/prometheus-deployment.json').write_text(
        json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
    print('PASS: Prometheus privately scrapes ten applications, Seata, and Alertmanager; public Actuator paths stay hidden.')
