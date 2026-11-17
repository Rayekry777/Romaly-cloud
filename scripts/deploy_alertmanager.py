"""Deploy private Alertmanager, refresh Prometheus, and verify alert routing state."""
from datetime import datetime, timedelta, timezone
import json
from pathlib import Path
import re
import subprocess
import sys
import time

import yaml

from remote import connect, execute, REMOTE_ROOT


ROOT = Path(__file__).resolve().parents[1]
VERSION = '0.34.1'
IMAGE_TAG = f'prom/alertmanager:v{VERSION}'
SOURCES = [
    'deploy/alertmanager', 'deploy/prometheus',
    'scripts/deploy_alertmanager.py', 'scripts/deploy_prometheus.py'
]


def read_output(ssh, command, timeout=120):
    _, out, err = ssh.exec_command(command, timeout=timeout)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1200:] or 'Remote command failed')
    return value


def internal_curl(path, method='GET', body=None):
    args = ['curl', '--fail', '--silent', '--show-error']
    if method != 'GET':
        args += ['--request', method]
    if body is not None:
        args += ['--header', "'Content-Type: application/json'", '--data-binary', "@-"]
    args.append('"http://$alertmanager_ip:9093' + path + '"')
    command = ' '.join(args)
    if body is not None:
        command = "cat <<'ROAMLY_JSON' | " + command + '\n' + body + '\nROAMLY_JSON'
    return command


sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES], cwd=ROOT, text=True).strip():
    raise SystemExit('Commit Alertmanager and Prometheus deployment sources before deployment')

with connect() as ssh:
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/prometheus-verified.json') as stream:
            previous_prometheus = json.loads(stream.read())
        try:
            with sftp.open(REMOTE_ROOT + '/alertmanager-verified.json') as stream:
                previous = json.loads(stream.read())
        except FileNotFoundError:
            previous = None

    if execute(ssh, f'docker pull --quiet {IMAGE_TAG}'):
        raise RuntimeError('Alertmanager image pull failed')
    digests = json.loads(read_output(ssh, f"docker image inspect {IMAGE_TAG} --format '{{{{json .RepoDigests}}}}'"))
    image = next((item for item in digests if re.fullmatch(r'prom/alertmanager@sha256:[a-f0-9]{64}', item)), None)
    if image is None:
        raise RuntimeError('Alertmanager immutable image digest was not available')
    image_user = read_output(ssh, f"docker image inspect {image} --format '{{{{.Config.User}}}}'")
    if not image_user or image_user in {'0', 'root', '0:0'}:
        raise RuntimeError('Alertmanager image must define a non-root user')
    health_tool = read_output(
        ssh, f"docker run --rm --entrypoint sh {image} -c 'command -v wget || command -v curl'")
    if not health_tool:
        raise RuntimeError('Alertmanager image lacks an HTTP healthcheck client')

    release = f'{REMOTE_ROOT}/releases/{sha}/alertmanager'
    with ssh.open_sftp() as sftp:
        for directory, mode in ((f'{REMOTE_ROOT}/releases/{sha}', 0o700), (release, 0o755)):
            try:
                sftp.mkdir(directory, mode=mode)
            except IOError:
                sftp.stat(directory)
            sftp.chmod(directory, mode)
        config_file = release + '/alertmanager.yml'
        sftp.put(str(ROOT / 'deploy/alertmanager/alertmanager.yml'), config_file)
        sftp.chmod(config_file, 0o644)
        healthcheck = (['CMD', 'wget', '-q', '--spider', 'http://127.0.0.1:9093/-/ready']
                       if health_tool.endswith('wget') else
                       ['CMD', 'curl', '--fail', '--silent', 'http://127.0.0.1:9093/-/ready'])
        compose = {
            'name': 'roamly-cloud',
            'services': {
                'alertmanager': {
                    'image': image,
                    'pull_policy': 'never',
                    'command': [
                        '--config.file=/etc/alertmanager/alertmanager.yml',
                        '--storage.path=/alertmanager',
                        '--data.retention=120h',
                        '--cluster.listen-address='
                    ],
                    'mem_limit': '256m',
                    'read_only': True,
                    'tmpfs': ['/tmp:rw,noexec,nosuid,size=16m'],
                    'cap_drop': ['ALL'],
                    'security_opt': ['no-new-privileges:true'],
                    'volumes': [
                        f'{config_file}:/etc/alertmanager/alertmanager.yml:ro',
                        'alertmanager-data:/alertmanager'
                    ],
                    'healthcheck': {
                        'test': healthcheck,
                        'interval': '5s', 'timeout': '3s', 'retries': 30, 'start_period': '10s'
                    },
                    'restart': 'unless-stopped'
                }
            },
            'volumes': {'alertmanager-data': {}},
            'networks': {'default': {'external': True, 'name': 'roamly-cloud_default'}}
        }
        with sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))
        sftp.chmod(release + '/compose.yaml', 0o644)

    check = (f'docker run --rm --entrypoint amtool -v {release}:/etc/alertmanager:ro '
             f'{image} check-config /etc/alertmanager/alertmanager.yml')
    if execute(ssh, check):
        raise RuntimeError('Alertmanager configuration validation failed')
    command = f'cd {release} && docker compose'
    try:
        if execute(ssh, command + ' config --quiet && ' + command
                   + ' up -d --no-deps --wait --wait-timeout 120 alertmanager'):
            raise RuntimeError('Alertmanager failed readiness')
    except Exception:
        if previous:
            rollback = previous['release']
            if not re.fullmatch(REMOTE_ROOT + r'/releases/[a-f0-9]{40}/alertmanager', rollback):
                raise RuntimeError('Invalid Alertmanager rollback release')
            execute(ssh, f'cd {rollback} && docker compose up -d --no-deps --wait --wait-timeout 120 alertmanager')
        else:
            execute(ssh, command + ' stop alertmanager')
        raise

# Prometheus can only validate the active Alertmanager after Alertmanager is healthy.
subprocess.run([sys.executable, str(ROOT / 'scripts/deploy_prometheus.py')], cwd=ROOT, check=True)

with connect() as ssh:
    alert_prefix = ("alertmanager_ip=$(docker inspect roamly-cloud-alertmanager-1 "
                    "--format '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}'); ")
    try:
        status = json.loads(read_output(ssh, alert_prefix + internal_curl('/api/v2/status')))
        config_text = status.get('config', {}).get('original', '')
        if ('receiver: roamly-unconfigured-notification' not in config_text
                or 'repeat_interval: 4h' not in config_text):
            raise RuntimeError('Alertmanager runtime routing config differs')

        prometheus_alertmanagers = json.loads(read_output(
            ssh, 'docker exec roamly-cloud-prometheus-1 wget -qO- '
                 'http://127.0.0.1:9090/api/v1/alertmanagers'))['data']
        active_urls = sorted(item['url'] for item in prometheus_alertmanagers['activeAlertmanagers'])
        if active_urls != ['http://alertmanager:9093/api/v2/alerts']:
            raise RuntimeError(f'Prometheus active Alertmanager differs: {active_urls}')

        now = datetime.now(timezone.utc)
        alert_body = json.dumps([{
            'labels': {
                'alertname': 'RoamlyVerificationAlert',
                'job': 'verification',
                'severity': 'warning'
            },
            'annotations': {'summary': 'Roamly Alertmanager routing verification'},
            'startsAt': now.isoformat(),
            'endsAt': (now + timedelta(minutes=10)).isoformat(),
            'generatorURL': 'http://prometheus:9090/graph'
        }], separators=(',', ':'))
        read_output(ssh, alert_prefix + internal_curl('/api/v2/alerts', 'POST', alert_body))
        time.sleep(2)
        alerts = json.loads(read_output(
            ssh, alert_prefix + internal_curl(
                '/api/v2/alerts?filter=alertname%3DRoamlyVerificationAlert')))
        if len(alerts) != 1 or alerts[0].get('status', {}).get('state') != 'active':
            raise RuntimeError('Synthetic alert did not enter active routing state')

        silence_body = json.dumps({
            'matchers': [{'name': 'alertname', 'value': 'RoamlyVerificationAlert', 'isRegex': False}],
            'startsAt': now.isoformat(),
            'endsAt': (now + timedelta(minutes=15)).isoformat(),
            'createdBy': 'roamly-deployment-verification',
            'comment': f'volume persistence {sha}'
        }, separators=(',', ':'))
        silence_id = json.loads(read_output(
            ssh, alert_prefix + internal_curl('/api/v2/silences', 'POST', silence_body)))['silenceID']
        if not re.fullmatch(r'[0-9a-f-]{36}', silence_id):
            raise RuntimeError('Alertmanager did not return a valid silence ID')
        if execute(ssh, command + ' up -d --no-deps --force-recreate --wait --wait-timeout 120 alertmanager'):
            raise RuntimeError('Alertmanager failed after container recreation')
        time.sleep(3)
        silence = json.loads(read_output(
            ssh, alert_prefix + internal_curl(f'/api/v2/silence/{silence_id}')))
        if silence.get('status', {}).get('state') != 'active':
            raise RuntimeError('Alertmanager silence did not survive container recreation')
        read_output(ssh, alert_prefix + internal_curl(f'/api/v2/silence/{silence_id}', 'DELETE'))

        resolved_body = json.dumps([{
            'labels': {
                'alertname': 'RoamlyVerificationAlert',
                'job': 'verification',
                'severity': 'warning'
            },
            'annotations': {'summary': 'Roamly Alertmanager routing verification'},
            'startsAt': now.isoformat(),
            'endsAt': datetime.now(timezone.utc).isoformat(),
            'generatorURL': 'http://prometheus:9090/graph'
        }], separators=(',', ':'))
        read_output(ssh, alert_prefix + internal_curl('/api/v2/alerts', 'POST', resolved_body))

        host_config = json.loads(read_output(
            ssh, "docker inspect roamly-cloud-alertmanager-1 --format '{{json .HostConfig}}'"))
        runtime_user = read_output(
            ssh, "docker inspect roamly-cloud-alertmanager-1 --format '{{.Config.User}}'")
        if (not host_config['ReadonlyRootfs'] or host_config['PortBindings']
                or not runtime_user or runtime_user in {'0', 'root', '0:0'}):
            raise RuntimeError('Alertmanager runtime isolation differs')
        published = [line for line in read_output(
            ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
            if '0.0.0.0:' in line or '[::]:' in line]
        if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') or '18080' not in published[0]:
            raise RuntimeError('Published port isolation changed')
    except Exception:
        if previous:
            rollback = previous['release']
            if not re.fullmatch(REMOTE_ROOT + r'/releases/[a-f0-9]{40}/alertmanager', rollback):
                raise RuntimeError('Invalid Alertmanager rollback release')
            execute(ssh, f'cd {rollback} && docker compose up -d --no-deps --wait --wait-timeout 120 alertmanager')
        else:
            execute(ssh, command + ' stop alertmanager')
        raise

    evidence = {
        'gitSha': sha,
        'version': VERSION,
        'image': image,
        'imageUser': image_user,
        'runtimeUser': runtime_user,
        'release': release,
        'verifiedAt': datetime.now(timezone.utc).isoformat(),
        'prometheusGitShaBeforeRefresh': previous_prometheus.get('gitSha'),
        'prometheusActiveAlertmanagers': active_urls,
        'routingReceiver': 'roamly-unconfigured-notification',
        'groupBy': ['alertname', 'job'],
        'groupWait': '10s',
        'groupInterval': '5m',
        'repeatInterval': '4h',
        'syntheticAlertRouted': True,
        'silencePersistenceAfterRecreate': True,
        'notificationIntegrationConfigured': False,
        'publishedPorts': [18080]
    }
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/alertmanager-verified.json', 'w') as stream:
            stream.write(json.dumps(evidence, indent=2) + '\n')
    (ROOT / 'docs/verification/alertmanager-deployment.json').write_text(
        json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
    print('PASS: Alertmanager routes Prometheus alerts privately; no outbound notification integration is configured.')
