"""Deploy private Tempo, refresh Alloy, and verify an OTLP trace end to end."""
from datetime import datetime, timezone
import base64
import json
from pathlib import Path
import re
import secrets
import subprocess
import sys
import time

import yaml

from remote import connect, execute, REMOTE_ROOT


ROOT = Path(__file__).resolve().parents[1]
VERSION = '3.1.0'
IMAGE_TAG = f'grafana/tempo:{VERSION}'
SOURCES = [
    'deploy/tempo', 'deploy/alloy/config.alloy',
    'scripts/deploy_tempo.py', 'scripts/deploy_loki.py'
]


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


def wait_http(ssh, service, port, path, expected, timeout=120):
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            address = f'http://{container_ip(ssh, service)}:{port}{path}'
            encoded = base64.b64encode(address.encode()).decode()
            script = (
                'import base64,urllib.request\n'
                f'url=base64.b64decode("{encoded}").decode()\n'
                'print(urllib.request.urlopen(url,timeout=10).read().decode())\n')
            value = read_output(ssh, "python3 - <<'ROAMLY_PY'\n" + script + 'ROAMLY_PY')
            if expected in value.lower():
                return value
        except RuntimeError:
            pass
        time.sleep(3)
    raise RuntimeError(f'Component did not become operational: {service}{path}')


def remote_http_status(ssh, address):
    encoded = base64.b64encode(address.encode()).decode()
    script = (
        'import base64,urllib.error,urllib.request\n'
        f'url=base64.b64decode("{encoded}").decode()\n'
        'try:\n'
        ' print(urllib.request.urlopen(url,timeout=15).status)\n'
        'except urllib.error.HTTPError as error:\n'
        ' print(error.code)\n')
    return int(read_output(ssh, "python3 - <<'ROAMLY_PY'\n" + script + 'ROAMLY_PY'))


def post_trace(ssh, trace_id, span_id):
    start = time.time_ns()
    payload = json.dumps({
        'resourceSpans': [{
            'resource': {'attributes': [
                {'key': 'service.name', 'value': {'stringValue': 'roamly-verification'}},
                {'key': 'deployment.environment', 'value': {'stringValue': 'test'}}
            ]},
            'scopeSpans': [{
                'scope': {'name': 'roamly.observability.verification', 'version': '1'},
                'spans': [{
                    'traceId': trace_id,
                    'spanId': span_id,
                    'name': 'verify-tempo-pipeline',
                    'kind': 2,
                    'startTimeUnixNano': str(start),
                    'endTimeUnixNano': str(start + 5_000_000),
                    'attributes': [{
                        'key': 'roamly.synthetic', 'value': {'boolValue': True}
                    }],
                    'status': {'code': 1}
                }]
            }]
        }]
    }, separators=(',', ':')).encode()
    encoded = base64.b64encode(payload).decode()
    alloy_ip = container_ip(ssh, 'alloy')
    script = (
        'import base64,urllib.request\n'
        f'data=base64.b64decode("{encoded}")\n'
        f'request=urllib.request.Request("http://{alloy_ip}:4318/v1/traces",data=data,'
        'headers={"Content-Type":"application/json"},method="POST")\n'
        'print(urllib.request.urlopen(request,timeout=15).status)\n')
    status = read_output(ssh, "python3 - <<'ROAMLY_PY'\n" + script + 'ROAMLY_PY')
    if status not in {'200', '202'}:
        raise RuntimeError('Alloy did not accept the synthetic OTLP trace')


def wait_trace(ssh, trace_id, timeout=120):
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            tempo_ip = container_ip(ssh, 'tempo')
            address = f'http://{tempo_ip}:3200/api/traces/{trace_id}'
            encoded = base64.b64encode(address.encode()).decode()
            script = (
                'import base64,urllib.request\n'
                f'url=base64.b64decode("{encoded}").decode()\n'
                'print(urllib.request.urlopen(url,timeout=15).read().decode())\n')
            payload = json.loads(read_output(
                ssh, "python3 - <<'ROAMLY_PY'\n" + script + 'ROAMLY_PY'))
            resources = payload.get('batches') or payload.get('resourceSpans') or []
            serialized = json.dumps(resources, separators=(',', ':'))
            if ('roamly-verification' in serialized
                    and 'verify-tempo-pipeline' in serialized):
                return payload
        except (RuntimeError, json.JSONDecodeError):
            pass
        time.sleep(3)
    raise RuntimeError('Tempo did not return the synthetic trace')


sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                           cwd=ROOT, text=True).strip():
    raise SystemExit('Commit Tempo and Alloy deployment sources before deployment')

with connect() as ssh:
    with ssh.open_sftp() as sftp:
        try:
            with sftp.open(REMOTE_ROOT + '/tempo-verified.json') as stream:
                previous = json.loads(stream.read())
        except FileNotFoundError:
            previous = None

    if execute(ssh, f'docker pull --quiet {IMAGE_TAG}'):
        raise RuntimeError('Tempo image pull failed')
    digests = json.loads(read_output(
        ssh, f"docker image inspect {IMAGE_TAG} --format '{{{{json .RepoDigests}}}}'"))
    image = next((item for item in digests
                  if re.fullmatch(r'grafana/tempo@sha256:[a-f0-9]{64}', item)), None)
    if image is None:
        raise RuntimeError('Tempo immutable image digest was not available')
    image_user = read_output(ssh, f"docker image inspect {image} --format '{{{{.Config.User}}}}'")
    if not image_user or image_user in {'0', 'root', '0:0'}:
        raise RuntimeError('Tempo image must define a non-root user')

    release = f'{REMOTE_ROOT}/releases/{sha}/tempo'
    with ssh.open_sftp() as sftp:
        for directory in (f'{REMOTE_ROOT}/releases/{sha}', release):
            try:
                sftp.mkdir(directory, mode=0o700)
            except IOError:
                sftp.stat(directory)
            sftp.chmod(directory, 0o755)
        remote_config = release + '/tempo.yml'
        sftp.put(str(ROOT / 'deploy/tempo/tempo.yml'), remote_config)
        sftp.chmod(remote_config, 0o644)
        compose = {
            'name': 'roamly-cloud',
            'services': {
                'tempo': {
                    'image': image,
                    'pull_policy': 'never',
                    'command': ['-target=all', '-config.file=/etc/tempo/tempo.yml'],
                    'mem_limit': '768m',
                    'read_only': True,
                    'tmpfs': ['/tmp:rw,noexec,nosuid,size=32m'],
                    'cap_drop': ['ALL'],
                    'security_opt': ['no-new-privileges:true'],
                    'volumes': [
                        f'{remote_config}:/etc/tempo/tempo.yml:ro',
                        'tempo-data:/var/tempo'
                    ],
                    'restart': 'unless-stopped'
                }
            },
            'volumes': {'tempo-data': {}},
            'networks': {'default': {'external': True, 'name': 'roamly-cloud_default'}}
        }
        with sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))
        sftp.chmod(release + '/compose.yaml', 0o644)

    if execute(
            ssh,
            f'docker run --rm -v {release}/tempo.yml:/etc/tempo/tempo.yml:ro '
            f'{image} -config.file=/etc/tempo/tempo.yml -config.verify=true'):
        raise RuntimeError('Tempo configuration validation failed')
    command = f'cd {release} && docker compose'
    try:
        if execute(ssh, command + ' config --quiet && ' + command + ' up -d --no-deps tempo'):
            raise RuntimeError('Tempo deployment failed')
        wait_http(ssh, 'tempo', 3200, '/ready', 'ready')
    except Exception:
        if previous:
            rollback = previous['release']
            if not re.fullmatch(REMOTE_ROOT + r'/releases/[a-f0-9]{40}/tempo', rollback):
                raise RuntimeError('Invalid Tempo rollback release')
            execute(ssh, f'cd {rollback} && docker compose up -d --no-deps tempo')
        else:
            execute(ssh, command + ' stop tempo')
        raise

# Deploy the committed Alloy receiver configuration only after Tempo is available.
subprocess.run([sys.executable, str(ROOT / 'scripts/deploy_loki.py')], cwd=ROOT, check=True)

with connect() as ssh:
    command = f'cd {release} && docker compose'
    try:
        wait_http(ssh, 'alloy', 12345, '/-/ready', 'ready')
        trace_id = secrets.token_hex(16)
        span_id = secrets.token_hex(8)
        post_trace(ssh, trace_id, span_id)
        wait_trace(ssh, trace_id)

        if execute(ssh, command + ' up -d --no-deps --force-recreate tempo'):
            raise RuntimeError('Tempo failed after container recreation')
        wait_http(ssh, 'tempo', 3200, '/ready', 'ready')
        wait_trace(ssh, trace_id)

        host_config = json.loads(read_output(
            ssh, "docker inspect roamly-cloud-tempo-1 --format '{{json .HostConfig}}'"))
        runtime_user = read_output(
            ssh, "docker inspect roamly-cloud-tempo-1 --format '{{.Config.User}}'")
        if (not host_config['ReadonlyRootfs'] or host_config['PortBindings']
                or not runtime_user or runtime_user in {'0', 'root', '0:0'}):
            raise RuntimeError('Tempo runtime isolation differs')

        published = [line for line in read_output(
            ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
            if '0.0.0.0:' in line or '[::]:' in line]
        if (len(published) != 1
                or not published[0].startswith('roamly-cloud-gateway-1|')
                or '18080' not in published[0]):
            raise RuntimeError('Published port isolation changed')

        public_status = remote_http_status(
            ssh, 'http://127.0.0.1:18080/api/v1/cities')
        internal_status = remote_http_status(
            ssh, 'http://127.0.0.1:18080/internal/v1/users/1')
        if public_status != 200 or internal_status != 404:
            raise RuntimeError('Gateway public or internal-path boundary changed')

        time.sleep(15)
        recent = read_output(ssh, 'docker logs --since 10s roamly-cloud-tempo-1 2>&1 || true')
        error_count = sum(
            1 for line in recent.splitlines()
            if re.search(r'(?i)(level=error|\berror\b|\bfatal\b)', line))
        if error_count:
            raise RuntimeError('Tempo has settled runtime errors')

        rollback_verified = False
        if previous and previous.get('gitSha') != sha:
            rollback = previous['release']
            if not re.fullmatch(REMOTE_ROOT + r'/releases/[a-f0-9]{40}/tempo', rollback):
                raise RuntimeError('Invalid Tempo rollback release')
            if execute(ssh, f'cd {rollback} && docker compose up -d --no-deps tempo'):
                raise RuntimeError('Tempo rollback deployment failed')
            wait_http(ssh, 'tempo', 3200, '/ready', 'ready')
            wait_trace(ssh, trace_id)
            if execute(ssh, command + ' up -d --no-deps tempo'):
                raise RuntimeError('Tempo current deployment could not be restored')
            wait_http(ssh, 'tempo', 3200, '/ready', 'ready')
            wait_trace(ssh, trace_id)
            time.sleep(15)
            restored_logs = read_output(
                ssh, 'docker logs --since 10s roamly-cloud-tempo-1 2>&1 || true')
            error_count = sum(
                1 for line in restored_logs.splitlines()
                if re.search(r'(?i)(level=error|\berror\b|\bfatal\b)', line))
            if error_count:
                raise RuntimeError('Tempo has settled runtime errors after rollback recovery')
            rollback_verified = True
    except Exception:
        if previous:
            rollback = previous['release']
            execute(ssh, f'cd {rollback} && docker compose up -d --no-deps tempo')
        else:
            execute(ssh, command + ' stop tempo')
        raise

    evidence = {
        'gitSha': sha,
        'version': VERSION,
        'image': image,
        'imageUser': image_user,
        'runtimeUser': runtime_user,
        'release': release,
        'verifiedAt': datetime.now(timezone.utc).isoformat(),
        'mode': 'monolithic',
        'storage': 'local-filesystem',
        'alloyOtlpHttpReceiver': '4318/internal-only',
        'alloyOtlpGrpcReceiver': '4317/internal-only',
        'syntheticTraceStoredAndQueried': True,
        'tracePersistenceAfterRecreate': True,
        'crossVersionRollbackVerified': rollback_verified,
        'runtimeErrorCount': error_count,
        'gatewayPublicSmokeStatus': public_status,
        'gatewayInternalBoundaryStatus': internal_status,
        'publishedPorts': [18080],
        'grafanaDatasourceVerified': False,
        'applicationInstrumentationImplemented': False,
        'productionHighAvailabilityImplemented': False
    }
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/tempo-verified.json', 'w') as stream:
            stream.write(json.dumps(evidence, indent=2) + '\n')
    (ROOT / 'docs/verification/tempo-deployment.json').write_text(
        json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
    print('PASS: Tempo stores and returns a synthetic trace received through Alloy OTLP.')
