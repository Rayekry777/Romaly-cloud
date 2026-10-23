"""Deploy and verify the first private finance runtime without business endpoints."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess
import time

import yaml

from remote import connect, execute, REMOTE_ROOT
from verify_finance_runtime import verify


ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / 'roamly-finance/target/roamly-finance-1.0.0-SNAPSHOT.jar'
SOURCES = ['roamly-finance', 'pom.xml', 'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
           'scripts/deploy_finance_runtime.py', 'scripts/verify_finance_runtime.py',
           'scripts/remote.py', 'scripts/vm_tunnel.py']


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=240)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1800:] or 'Remote deployment command failed')
    return value


def target(ssh, release):
    command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 180 finance'):
        raise RuntimeError('Finance deployment failed')


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit finance runtime sources and deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-finance', '-am',
                    'clean', 'package', '-DskipTests'], cwd=ROOT, check=True)
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        with ssh.open_sftp() as sftp:
            gateway = json.loads(sftp.open(REMOTE_ROOT + '/gateway-verified.json').read())
            trade = json.loads(sftp.open(REMOTE_ROOT + '/trade-verified.json').read())
            compose = yaml.safe_load(sftp.open(trade['release'] + '/compose.yaml').read())
            try:
                previous = json.loads(sftp.open(REMOTE_ROOT + '/finance-verified.json').read())
            except FileNotFoundError:
                previous = None
            release = f'{REMOTE_ROOT}/releases/{sha}/finance'
            for directory in (f'{REMOTE_ROOT}/releases/{sha}', release):
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            sftp.put(str(JAR), release + '/application.jar')
            sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), release + '/Dockerfile')
            sftp.put(str(ROOT / '.runtime/Healthcheck.class'), release + '/Healthcheck.class')

        base = gateway['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
            raise RuntimeError('Invalid immutable Java runtime image')
        if execute(ssh, f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} '
                   f'--label org.opencontainers.image.revision={sha} -t roamly-finance:{sha} .'):
            raise RuntimeError('Finance image build failed')
        image = capture(ssh, f"docker image inspect roamly-finance:{sha} --format '{{{{.Id}}}}'")
        if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
            raise RuntimeError('Invalid finance image ID')

        compose['services']['finance'] = {
            'image': image,
            'pull_policy': 'never',
            'env_file': [REMOTE_ROOT + '/nacos/client.env'],
            'mem_limit': '384m',
            'read_only': True,
            'tmpfs': ['/tmp:rw,noexec,nosuid,size=64m'],
            'cap_drop': ['ALL'],
            'security_opt': ['no-new-privileges:true'],
            'restart': 'unless-stopped',
            'environment': {
                'JAVA_TOOL_OPTIONS': ('-XX:MaxRAMPercentage=65 -XX:+ExitOnOutOfMemoryError '
                                      '-Duser.home=/tmp -Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8'),
                'SPRING_PROFILES_ACTIVE': 'dev,discovery',
                'DB_HOST': 'mysql',
                'FINANCE_DB_PASSWORD': '${FINANCE_DB_PASSWORD:?}',
                'OTEL_SERVICE_NAME': 'roamly-finance',
                'OTEL_RESOURCE_ATTRIBUTES': 'deployment.environment=test',
                'MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT': 'http://alloy:4318/v1/traces',
                'MANAGEMENT_TRACING_EXPORT_ENABLED': 'true',
                'MANAGEMENT_TRACING_EXPORT_OTLP_ENABLED': 'true',
                'MANAGEMENT_TRACING_SAMPLING_PROBABILITY': '1.0',
                'MANAGEMENT_TRACING_PROPAGATION_TYPE': 'W3C'
            },
            'healthcheck': {
                'test': ['CMD', 'java', '-Xmx32m', '-cp', '/app', 'Healthcheck'],
                'interval': '5s', 'timeout': '3s', 'retries': 30, 'start_period': '20s'
            }
        }
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        current = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
        try:
            if execute(ssh, current + ' config --quiet && ' + current
                       + ' up -d --no-deps --wait --wait-timeout 180 finance'):
                raise RuntimeError('Finance runtime failed readiness')
            result = verify(ssh)
            if previous:
                target(ssh, previous['release'])
                if capture(ssh, "docker inspect roamly-cloud-finance-1 --format '{{.Image}}'") \
                        != previous['imageId']:
                    raise RuntimeError('Previous finance image was not restored')
            else:
                if execute(ssh, current + ' stop finance'):
                    raise RuntimeError('Finance first-deployment rollback failed')
                state = capture(ssh, "docker inspect roamly-cloud-finance-1 --format '{{.State.Running}}'")
                if state != 'false':
                    raise RuntimeError('Finance first-deployment rollback did not stop runtime')
            target(ssh, release)
            if capture(ssh, "docker inspect roamly-cloud-finance-1 --format '{{.Image}}'") != image:
                raise RuntimeError('Current finance image was not restored')
            time.sleep(2)
            verify(ssh)
            host = json.loads(capture(
                ssh, "docker inspect roamly-cloud-finance-1 --format '{{json .HostConfig}}'"))
            if not host['ReadonlyRootfs'] or host['PortBindings']:
                raise RuntimeError('Finance container isolation differs')
            logs = capture(ssh, 'docker logs --since 30m --tail 800 roamly-cloud-finance-1 2>&1')
            if re.search(r'\bERROR\b|\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
                raise RuntimeError('Finance bounded log security check failed')
            published = [line for line in capture(
                ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
                    or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            if previous:
                try:
                    target(ssh, previous['release'])
                except Exception:
                    pass
            else:
                execute(ssh, current + ' stop finance')
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = result['checks'] + ['first deployment rollback and current restore',
            'read-only root, bounded logs and only Gateway port published']
        evidence = {
            'gitSha': sha, 'imageId': image, 'release': release, 'verifiedAt': verified_at,
            'checks': checks, 'allPassed': True, 'databaseMigration': 'V2',
            'flywayVersions': result['flywayVersions'],
            'businessRowCounts': result['businessRowCounts'],
            'deployedOpenApiVerified': True, 'nacosRegistrationVerified': True,
            'databaseBoundaryVerified': True, 'rollbackVerified': True,
            'readOnlyRootFilesystem': True, 'publishedPorts': [18080],
            'temporaryCredentialsStored': False, 'fullFinanceDomainImplemented': False,
            'notImplemented': ['payment commands', 'refunds', 'ledger queries', 'settlements'],
            'notVerified': ['Seata branch participation', 'process kill', 'power failure',
                            'multi-instance retry', 'TLS']
        }
        with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/finance-verified.json', 'w') as stream:
            stream.write(json.dumps(evidence, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/finance-deployment.json').write_text(
            json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/finance-deployed.json').write_text(
            json.dumps(result['openApi'], ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks), 'financeImageId': image}, indent=2))


if __name__ == '__main__':
    main()
