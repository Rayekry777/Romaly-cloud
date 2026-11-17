"""Deploy the private trade eligibility slice and verify it before recording success."""
import json
from datetime import datetime, timezone
from pathlib import Path
import re
import subprocess

import yaml

from merchant_trade_env import ensure_merchant_trade_env
from remote import connect, execute, REMOTE_ROOT
from verify_trade_consumption_eligibility import verify
from artifact_integrity import require_embedded_dependencies


ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / 'roamly-trade/target/roamly-trade-1.0.0-SNAPSHOT.jar'
SOURCES = ['roamly-trade', 'roamly-api', 'roamly-infrastructure', 'pom.xml',
           'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java', 'scripts/deploy_trade.py',
           'scripts/merchant_trade_env.py', 'scripts/verify_trade_consumption_eligibility.py',
           'scripts/service_request_trace.py',
           'scripts/artifact_integrity.py',
           'scripts/service_identity_keys.py', 'scripts/vm_tunnel.py']


def read_output(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=120)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1200:] or 'Remote command failed')
    return value


sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES], cwd=ROOT, text=True).strip():
    raise SystemExit('Commit trade service and deployment sources before deployment')
if not JAR.is_file():
    raise SystemExit('Package roamly-trade before deployment')
require_embedded_dependencies(JAR, [
    ROOT/'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
    ROOT/'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar'])
subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                str(ROOT / 'deploy/Healthcheck.java')], check=True)

with connect() as ssh:
    receiver, _, credentials = ensure_merchant_trade_env(ssh)
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/gateway-verified.json') as stream:
            gateway = json.loads(stream.read())
        with sftp.open(REMOTE_ROOT + '/merchant-verified.json') as stream:
            merchant = json.loads(stream.read())
        with sftp.open(merchant['release'] + '/compose.yaml') as stream:
            compose = yaml.safe_load(stream.read())
        try:
            with sftp.open(REMOTE_ROOT + '/trade-verified.json') as stream:
                previous = json.loads(stream.read())
        except FileNotFoundError:
            previous = None
        release = f'{REMOTE_ROOT}/releases/{sha}/trade'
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
    build = (f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} '
             f'--label org.opencontainers.image.revision={sha} -t roamly-trade:{sha} .')
    if execute(ssh, build):
        raise RuntimeError('Trade image build failed')
    image_id = read_output(ssh, f"docker image inspect roamly-trade:{sha} --format '{{{{.Id}}}}'")
    if not re.fullmatch(r'sha256:[a-f0-9]{64}', image_id):
        raise RuntimeError('Invalid trade image ID')
    compose['services']['trade'] = {
        'image': image_id,
        'pull_policy': 'never',
        'env_file': [REMOTE_ROOT + '/nacos/client.env', receiver],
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
            'REDIS_HOST': 'redis',
            'TRADE_DB_PASSWORD': '${TRADE_DB_PASSWORD:?}',
            'REDIS_PASSWORD': '${REDIS_PASSWORD:?}',
            'OTEL_SERVICE_NAME': 'roamly-trade',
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
    command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    try:
        if execute(ssh, command + ' config --quiet && ' + command
                   + ' up -d --no-deps --wait --wait-timeout 180 trade'):
            raise RuntimeError('Trade failed readiness')
        result = verify(ssh, credentials)
        inspect = json.loads(read_output(ssh, "docker inspect roamly-cloud-trade-1 --format '{{json .HostConfig}}'"))
        if not inspect['ReadonlyRootfs'] or inspect['PortBindings']:
            raise RuntimeError('Trade container isolation differs')
        logs = read_output(ssh, 'docker logs --since 10m --tail 400 roamly-cloud-trade-1 2>&1')
        if re.search(r'\bERROR\b|\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
            raise RuntimeError('Trade bounded runtime log check failed')
        published = [line for line in read_output(ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                     if '0.0.0.0:' in line or '[::]:' in line]
        if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') or '18080' not in published[0]:
            raise RuntimeError('Published port isolation changed')
    except Exception:
        if previous:
            rollback = previous['release']
            if not re.fullmatch(REMOTE_ROOT + r'/releases/[a-f0-9]{40}/trade', rollback):
                raise RuntimeError('Invalid trade rollback release')
            execute(ssh, f'cd {rollback} && docker compose --env-file {REMOTE_ROOT}/core/.env '
                    'up -d --no-deps --wait --wait-timeout 180 trade')
        else:
            execute(ssh, command + ' stop trade')
        raise
    evidence = {
        'gitSha': sha, 'imageId': image_id, 'release': release,
        'verifiedAt': datetime.now(timezone.utc).isoformat(),
        'transport': 'SIGNED_HTTP_VM_NETWORK_MYSQL_REDIS_NACOS',
        'scope': 'trade.consumption-eligibility.read',
        'checks': result['checks'], 'allPassed': True,
        'databaseMigration': 'V2', 'flywayVersions': result['flywayVersions'],
        'fixtureRows': result['fixtureRows'], 'deployedOpenApiVerified': True,
        'readOnlyRootFilesystem': True, 'publishedPorts': [18080],
        'temporaryCredentialsStored': False,
        'openTelemetryConfigured': True,
        'tradeTracingVerified': False,
        'consumptionEligibilityImplemented': True,
        'fullTradeDomainImplemented': False,
        'notImplemented': ['orders', 'payments', 'voucher issuance', 'redemption', 'reversal']
    }
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/trade-verified.json', 'w') as stream:
        stream.write(json.dumps(evidence, ensure_ascii=False, indent=2))
    (ROOT / 'docs/verification/trade-consumption-eligibility.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/openapi/trade-deployed.json').write_text(
        json.dumps(result['openApi'], ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print('PASS: trade eligibility deployed privately and verified through signed HTTP, MySQL, Redis and Nacos.')
