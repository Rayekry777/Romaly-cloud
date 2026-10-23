"""Deploy and verify the read-only trade payment preparation slice."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess
import urllib.request

import yaml

from artifact_integrity import require_embedded_dependencies
from remote import connect, execute, REMOTE_ROOT
from verify_trade_payment_prepare import capture, verify, wait_healthy


ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / 'roamly-trade/target/roamly-trade-1.0.0-SNAPSHOT.jar'
SOURCES = ['roamly-api', 'roamly-clients', 'roamly-infrastructure', 'roamly-trade', 'pom.xml',
           'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
           'scripts/deploy_trade_payment_prepare.py', 'scripts/verify_trade_payment_prepare.py',
           'scripts/remote.py', 'scripts/vm_tunnel.py', 'scripts/artifact_integrity.py']


def target(ssh, release):
    command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 240 trade'):
        raise RuntimeError('Trade deployment failed')


def actual_openapi(ssh):
    from vm_tunnel import container_ip, forward
    with forward(ssh, container_ip(ssh, 'roamly-cloud-trade-1'), 8080) as port:
        with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
            return json.loads(response.read())


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit trade payment preparation sources and deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-trade', '-am',
                    'clean', 'package', '-DskipTests'], cwd=ROOT, check=True)
    shared = [ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar']
    require_embedded_dependencies(JAR, shared)
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + '/trade-verified.json') as stream:
                previous = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + '/gateway-verified.json') as stream:
                gateway = json.loads(stream.read())
            with sftp.open(previous['release'] + '/compose.yaml') as stream:
                compose = yaml.safe_load(stream.read())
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
        if execute(ssh, f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} '
                   f'--label org.opencontainers.image.revision={sha} -t roamly-trade:{sha} .'):
            raise RuntimeError('Trade image build failed')
        image = capture(ssh, f"docker image inspect roamly-trade:{sha} --format '{{{{.Id}}}}'")
        if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
            raise RuntimeError('Invalid trade image ID')
        service = compose['services']['trade']
        service['image'] = image
        service['pull_policy'] = 'never'
        service['mem_limit'] = '512m'
        service.setdefault('environment', {})['RAY_PAYMENT_MODE'] = 'MOCK'
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        try:
            command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet && ' + command
                       + ' up -d --no-deps --wait --wait-timeout 240 trade'):
                raise RuntimeError('Trade payment preparation deployment failed readiness')
            result = verify(ssh)
            target(ssh, previous['release'])
            previous_runtime_image = capture(
                ssh, "docker inspect roamly-cloud-trade-1 --format '{{.Image}}'")
            if previous_runtime_image != previous['imageId']:
                raise RuntimeError('Previous trade release image was not restored')
            if '/v1/users/me/orders/{orderId}/payments/prepare' not in actual_openapi(ssh).get('paths', {}):
                raise RuntimeError('Previous verified payment preparation route is unavailable')
            target(ssh, release)
            wait_healthy(ssh, 'roamly-cloud-trade-1')
            current_runtime_image = capture(
                ssh, "docker inspect roamly-cloud-trade-1 --format '{{.Image}}'")
            if current_runtime_image != image:
                raise RuntimeError('Current trade release image was not restored')
            if '/v1/users/me/orders/{orderId}/payments/prepare' not in actual_openapi(ssh).get('paths', {}):
                raise RuntimeError('Current payment preparation route was not restored')
            host = json.loads(capture(ssh,
                "docker inspect roamly-cloud-trade-1 --format '{{json .HostConfig}}'"))
            if not host['ReadonlyRootfs'] or host['PortBindings']:
                raise RuntimeError('Trade container isolation differs')
            published = [line for line in capture(ssh,
                "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
                    or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
            runtime = json.loads(capture(ssh,
                "docker inspect roamly-cloud-trade-1 --format '{{json .Config.Env}}'"))
            if 'RAY_PAYMENT_MODE=MOCK' not in runtime:
                raise RuntimeError('Trade payment mode differs')
            logs = capture(ssh, 'docker logs --since 40m --tail 1000 roamly-cloud-trade-1 2>&1')
            if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
                raise RuntimeError('Trade bounded log security check failed')
        except Exception:
            try:
                target(ssh, previous['release'])
            except Exception:
                pass
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = result['checks'] + ['previous trade rollback and current restore',
            'read-only container, bounded logs and Gateway-only published port']
        evidence = {'gitSha': sha, 'tradeImageId': image, 'tradeRelease': release,
            'verifiedAt': verified_at, 'checks': checks, 'allPassed': True,
            'databaseMigration': 'V3', 'fixtureRows': 0, 'deployedOpenApiVerified': True,
            'readOnlyPreparationVerified': True, 'identityOutageVerified': True,
            'rollbackVerified': True, 'credentialsExposed': False, 'publishedPorts': [18080],
            'paymentMode': 'MOCK', 'tradeMemoryLimitMiB': 512,
            'notVerified': ['payment confirmation', 'voucher issuance', 'sales confirmation',
                            'PAYMENT_FROZEN ledger', 'process kill', 'power failure',
                            'multi-instance concurrent retry', 'TLS']}
        previous.update({'gitSha': sha, 'imageId': image, 'release': release,
            'verifiedAt': verified_at, 'latestVerificationEvidence':
            'docs/verification/trade-payment-prepare.json', 'latestChecks': checks,
            'fixtureRows': 0, 'paymentPrepareImplemented': True,
            'paymentPrepareVerified': True, 'fullTradeDomainImplemented': False,
            'notImplemented': ['payment confirmation', 'voucher issuance', 'redemption', 'reversal']})
        with ssh.open_sftp() as sftp, \
                sftp.open(REMOTE_ROOT + '/trade-verified.json', 'w') as stream:
            stream.write(json.dumps(previous, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/trade-payment-prepare.json').write_text(
            json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/verification/trade-deployment.json').write_text(
            json.dumps(previous, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/trade-deployed.json').write_text(
            json.dumps(result['tradeOpenapi'], ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks), 'tradeImageId': image}, indent=2))


if __name__ == '__main__':
    main()
