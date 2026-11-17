"""Deploy private Loki and Alloy, then verify filtered and recoverable Docker log ingestion."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import subprocess
import time
import urllib.parse

import yaml

from alloy_positions import archive_invalid_positions
from remote import connect, execute, REMOTE_ROOT


ROOT = Path(__file__).resolve().parents[1]
LOKI_VERSION = '3.7.8'
ALLOY_VERSION = '1.20.1'
LOKI_TAG = f'grafana/loki:{LOKI_VERSION}'
ALLOY_TAG = f'grafana/alloy:v{ALLOY_VERSION}'
SOURCES = [
    'deploy/loki', 'deploy/alloy', 'scripts/deploy_loki.py',
    'scripts/alloy_positions.py'
]


def read_output(ssh, command, timeout=120):
    _, out, err = ssh.exec_command(command, timeout=timeout)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1200:] or 'Remote command failed')
    return value


def immutable_image(ssh, tag, repository, require_declared_non_root=True):
    if execute(ssh, f'docker pull --quiet {tag}'):
        raise RuntimeError(f'{repository} image pull failed')
    digests = json.loads(read_output(
        ssh, f"docker image inspect {tag} --format '{{{{json .RepoDigests}}}}'"))
    image = next((item for item in digests
                  if re.fullmatch(re.escape(repository) + r'@sha256:[a-f0-9]{64}', item)), None)
    if image is None:
        raise RuntimeError(f'{repository} immutable image digest was not available')
    image_user = read_output(ssh, f"docker image inspect {image} --format '{{{{.Config.User}}}}'")
    if require_declared_non_root and (not image_user or image_user in {'0', 'root', '0:0'}):
        raise RuntimeError(f'{repository} image must define a non-root user')
    return image, image_user


def wait_for_log(ssh, marker, timeout=90):
    query = urllib.parse.quote(f'{{environment="test"}} |= "{marker}"', safe='')
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            loki_ip = read_output(
                ssh, "docker inspect roamly-cloud-loki-1 --format "
                "'{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}'")
            payload = json.loads(read_output(
                ssh,
                "docker exec roamly-cloud-prometheus-1 wget -qO- "
                f"'http://{loki_ip}:3100/loki/api/v1/query_range?query={query}&limit=100'",
                timeout=20))
            result = payload.get('data', {}).get('result', [])
            lines = [value[1] for stream in result for value in stream.get('values', [])]
            if any(marker in line for line in lines):
                return lines
        except (RuntimeError, json.JSONDecodeError):
            pass
        time.sleep(3)
    raise RuntimeError('Loki did not return the verification log marker')


def wait_ready(ssh, service, port, path, expected, timeout=120):
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            container = f'roamly-cloud-{service}-1'
            service_ip = read_output(
                ssh, f"docker inspect {container} --format "
                "'{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}'")
            value = read_output(
                ssh, "docker exec roamly-cloud-prometheus-1 wget -qO- "
                f"'http://{service_ip}:{port}{path}'", timeout=20)
            if expected in value.lower():
                return value
        except RuntimeError:
            pass
        time.sleep(3)
    raise RuntimeError(f'Component did not become operational: {service}{path}')


def marker_container(ssh, marker, suffix):
    name = f'roamly-log-verification-{suffix}'
    command = (
        f'docker rm -f {name} >/dev/null 2>&1 || true; '
        f'docker run -d --name {name} '
        '--label com.docker.compose.project=roamly-cloud '
        '--label com.docker.compose.service=log-verification '
        '--network roamly-cloud_default redis:7.4 '
        f'sh -c {json.dumps("sleep 8; echo " + marker + "; sleep 20")} >/dev/null')
    if execute(ssh, command):
        raise RuntimeError('Verification log container could not start')
    time.sleep(13)
    return name


sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                           cwd=ROOT, text=True).strip():
    raise SystemExit('Commit Loki and Alloy deployment sources before deployment')

with connect() as ssh:
    with ssh.open_sftp() as sftp:
        try:
            with sftp.open(REMOTE_ROOT + '/loki-verified.json') as stream:
                previous = json.loads(stream.read())
        except FileNotFoundError:
            previous = None

    loki_image, loki_image_user = immutable_image(ssh, LOKI_TAG, 'grafana/loki')
    alloy_image, alloy_image_user = immutable_image(
        ssh, ALLOY_TAG, 'grafana/alloy', require_declared_non_root=False)
    if read_output(ssh, f'docker run --rm --user 473:473 {alloy_image} --version').find(
            f'v{ALLOY_VERSION}') < 0:
        raise RuntimeError('Alloy does not support the explicit non-root runtime identity')
    socket_gid = read_output(ssh, "stat -c '%g' /var/run/docker.sock")
    if not socket_gid.isdigit():
        raise RuntimeError('Docker socket group could not be determined')

    release = f'{REMOTE_ROOT}/releases/{sha}/logging'
    with ssh.open_sftp() as sftp:
        for directory in (f'{REMOTE_ROOT}/releases/{sha}', release):
            try:
                sftp.mkdir(directory, mode=0o700)
            except IOError:
                sftp.stat(directory)
            sftp.chmod(directory, 0o755)
        for local, remote_name in (
                (ROOT / 'deploy/loki/loki.yml', 'loki.yml'),
                (ROOT / 'deploy/alloy/config.alloy', 'config.alloy')):
            remote = f'{release}/{remote_name}'
            sftp.put(str(local), remote)
            sftp.chmod(remote, 0o644)

        compose = {
            'name': 'roamly-cloud',
            'services': {
                'loki': {
                    'image': loki_image,
                    'pull_policy': 'never',
                    'command': ['-config.file=/etc/loki/loki.yml'],
                    'mem_limit': '512m',
                    'read_only': True,
                    'tmpfs': ['/tmp:rw,noexec,nosuid,size=32m'],
                    'cap_drop': ['ALL'],
                    'security_opt': ['no-new-privileges:true'],
                    'volumes': [
                        f'{release}/loki.yml:/etc/loki/loki.yml:ro',
                        'loki-data:/loki'
                    ],
                    'restart': 'unless-stopped'
                },
                'alloy': {
                    'image': alloy_image,
                    'pull_policy': 'never',
                    'command': [
                        'run', '--server.http.listen-addr=0.0.0.0:12345',
                        '--storage.path=/var/lib/alloy/data', '/etc/alloy/config.alloy'
                    ],
                    'mem_limit': '384m',
                    'user': '473:473',
                    'read_only': True,
                    'tmpfs': ['/tmp:rw,noexec,nosuid,size=32m'],
                    'group_add': [socket_gid],
                    'cap_drop': ['ALL'],
                    'security_opt': ['no-new-privileges:true'],
                    'volumes': [
                        f'{release}/config.alloy:/etc/alloy/config.alloy:ro',
                        '/var/run/docker.sock:/var/run/docker.sock:ro',
                        'alloy-data:/var/lib/alloy/data'
                    ],
                    'depends_on': {'loki': {'condition': 'service_started'}},
                    'restart': 'unless-stopped'
                }
            },
            'volumes': {
                'loki-data': {},
                'alloy-data': {'external': True, 'name': 'roamly-cloud_alloy-data'}
            },
            'networks': {'default': {'external': True, 'name': 'roamly-cloud_default'}}
        }
        with sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))
        sftp.chmod(release + '/compose.yaml', 0o644)

    if execute(
            ssh,
            f'docker run --rm -v {release}/loki.yml:/etc/loki/loki.yml:ro '
            f'{loki_image} -config.file=/etc/loki/loki.yml -verify-config=true'):
        raise RuntimeError('Loki configuration validation failed')
    if execute(
            ssh,
            f'docker run --rm -v {release}/config.alloy:/etc/alloy/config.alloy:ro '
            f'{alloy_image} fmt --test /etc/alloy/config.alloy'):
        raise RuntimeError('Alloy configuration validation failed')

    if execute(ssh, 'docker volume create roamly-cloud_alloy-data >/dev/null'):
        raise RuntimeError('Alloy state volume could not be created')
    if execute(
            ssh,
            f'docker run --rm --user 0 --entrypoint /bin/sh '
            f'-v roamly-cloud_alloy-data:/var/lib/alloy/data {alloy_image} '
            "-c 'chown -R 473:473 /var/lib/alloy/data'"):
        raise RuntimeError('Alloy state volume permissions could not be initialized')
    archived_positions = archive_invalid_positions(
        ssh, alloy_image, read_output, execute)

    command = f'cd {release} && docker compose'
    created = []
    try:
        if execute(ssh, command + ' config --quiet && ' + command
                   + ' up -d --no-deps loki alloy'):
            raise RuntimeError('Loki or Alloy failed readiness')
        build_info = wait_ready(
            ssh, 'loki', 3100, '/loki/api/v1/status/buildinfo', LOKI_VERSION)
        if LOKI_VERSION not in build_info:
            raise RuntimeError('Loki build information differs')
        alloy_ready = wait_ready(ssh, 'alloy', 12345, '/-/ready', 'ready')
        if 'ready' not in alloy_ready.lower():
            raise RuntimeError('Alloy readiness response differs')

        marker = f'roamly-log-{sha[:12]}'
        created.append(marker_container(ssh, marker, 'baseline'))
        wait_for_log(ssh, marker)

        redaction_marker = f'roamly-redaction-{sha[:12]}'
        sensitive_value = f'sensitive-{sha[:12]}'
        created.append(marker_container(
            ssh, f'{redaction_marker} password={sensitive_value}', 'redaction'))
        redacted_lines = wait_for_log(ssh, redaction_marker)
        if any(sensitive_value in line for line in redacted_lines):
            raise RuntimeError('Sensitive verification value was not redacted')
        if not any('[REDACTED]' in line for line in redacted_lines):
            raise RuntimeError('Redaction marker was not present')

        if execute(ssh, 'docker stop roamly-cloud-loki-1 >/dev/null'):
            raise RuntimeError('Loki could not stop for recovery verification')
        recovery_marker = f'roamly-recovery-{sha[:12]}'
        created.append(marker_container(ssh, recovery_marker, 'recovery'))
        if execute(ssh, 'docker start roamly-cloud-loki-1 >/dev/null'):
            raise RuntimeError('Loki could not restart for recovery verification')
        time.sleep(10)
        wait_for_log(ssh, recovery_marker, timeout=120)

        if execute(ssh, command + ' up -d --no-deps --force-recreate loki alloy'):
            raise RuntimeError('Loki or Alloy failed after container recreation')
        wait_ready(ssh, 'loki', 3100, '/loki/api/v1/status/buildinfo', LOKI_VERSION)
        wait_ready(ssh, 'alloy', 12345, '/-/ready', 'ready')
        wait_for_log(ssh, marker)

        host_configs = {}
        runtime_users = {}
        for service in ('loki', 'alloy'):
            container = f'roamly-cloud-{service}-1'
            host_configs[service] = json.loads(read_output(
                ssh, f"docker inspect {container} --format '{{{{json .HostConfig}}}}'"))
            runtime_users[service] = read_output(
                ssh, f"docker inspect {container} --format '{{{{.Config.User}}}}'")
            if (not host_configs[service]['ReadonlyRootfs']
                    or host_configs[service]['PortBindings']
                    or not runtime_users[service]
                    or runtime_users[service] in {'0', 'root', '0:0'}):
                raise RuntimeError(f'{service} runtime isolation differs')
        alloy_mounts = json.loads(read_output(
            ssh, "docker inspect roamly-cloud-alloy-1 --format '{{json .Mounts}}'"))
        socket_mount = next((mount for mount in alloy_mounts
                             if mount.get('Destination') == '/var/run/docker.sock'), None)
        if socket_mount is None or socket_mount.get('RW'):
            raise RuntimeError('Alloy Docker socket mount is missing or writable')

        published = [line for line in read_output(
            ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
            if '0.0.0.0:' in line or '[::]:' in line]
        if (len(published) != 1
                or not published[0].startswith('roamly-cloud-gateway-1|')
                or '18080' not in published[0]):
            raise RuntimeError('Published port isolation changed')

        # Loki can emit two ring/scheduler errors during its first seconds. Only
        # evaluate the settled runtime window after both endpoints and queries pass.
        time.sleep(15)
        errors = {}
        for service in ('loki', 'alloy'):
            container = f'roamly-cloud-{service}-1'
            recent = read_output(ssh, f'docker logs --since 10s {container} 2>&1 || true')
            errors[service] = sum(
                1 for line in recent.splitlines()
                if re.search(r'(?i)(level=error|\berror\b|\bfatal\b)', line))
        if any(errors.values()):
            raise RuntimeError(f'Logging component errors remain after recovery: {errors}')

        rollback_verified = False
        if previous and previous.get('gitSha') != sha:
            rollback = previous['release']
            if not re.fullmatch(REMOTE_ROOT + r'/releases/[a-f0-9]{40}/logging', rollback):
                raise RuntimeError('Invalid logging rollback release')
            if execute(ssh, f'cd {rollback} && docker compose up -d --no-deps loki alloy'):
                raise RuntimeError('Logging rollback deployment failed')
            wait_ready(ssh, 'loki', 3100, '/loki/api/v1/status/buildinfo', LOKI_VERSION)
            wait_ready(ssh, 'alloy', 12345, '/-/ready', 'ready')
            wait_for_log(ssh, marker)
            if execute(ssh, command + ' up -d --no-deps loki alloy'):
                raise RuntimeError('Logging current deployment could not be restored')
            wait_ready(ssh, 'loki', 3100, '/loki/api/v1/status/buildinfo', LOKI_VERSION)
            wait_ready(ssh, 'alloy', 12345, '/-/ready', 'ready')
            wait_for_log(ssh, marker)
            rollback_verified = True
    except Exception:
        if previous:
            rollback = previous['release']
            if not re.fullmatch(REMOTE_ROOT + r'/releases/[a-f0-9]{40}/logging', rollback):
                raise RuntimeError('Invalid logging rollback release')
            execute(ssh, f'cd {rollback} && docker compose up -d --no-deps loki alloy')
        else:
            execute(ssh, command + ' stop alloy loki')
        raise
    finally:
        for name in created:
            execute(ssh, f'docker rm -f {name} >/dev/null 2>&1 || true')

    evidence = {
        'gitSha': sha,
        'release': release,
        'verifiedAt': datetime.now(timezone.utc).isoformat(),
        'loki': {
            'version': LOKI_VERSION,
            'image': loki_image,
            'imageUser': loki_image_user,
            'runtimeUser': runtime_users['loki'],
            'retention': '168h',
            'storage': 'single-binary-tsdb-filesystem'
        },
        'alloy': {
            'version': ALLOY_VERSION,
            'image': alloy_image,
            'imageUser': alloy_image_user or None,
            'runtimeUser': runtime_users['alloy'],
            'explicitRuntimeIdentity': '473:473',
            'source': 'loki.source.docker',
            'dockerSocketReadOnly': True,
            'composeProjectFilter': 'roamly-cloud',
            'selfLogFeedbackExcluded': True,
            'invalidPositionsArchive': archived_positions
        },
        'markerIngestion': True,
        'lokiOperationalEndpoint': '/loki/api/v1/status/buildinfo',
        'initialHistoryAdoptionWindow': '1h',
        'sensitiveValueRedaction': True,
        'lokiFailureRecovery': True,
        'persistenceAfterRecreate': True,
        'crossVersionRollbackVerified': rollback_verified,
        'publishedPorts': [18080],
        'runtimeErrorCounts': errors,
        'grafanaDatasourceVerified': False,
        'distributedTracingImplemented': False,
        'productionHighAvailabilityImplemented': False
    }
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/loki-verified.json', 'w') as stream:
            stream.write(json.dumps(evidence, indent=2) + '\n')
    (ROOT / 'docs/verification/loki-deployment.json').write_text(
        json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
    print('PASS: Loki and Alloy privately retain, redact, and recover Roamly Docker logs.')
