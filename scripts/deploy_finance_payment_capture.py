"""Deploy and verify finance's signed payment-fact command boundary."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess
import time
import urllib.request

import yaml

from artifact_integrity import require_embedded_dependencies
from remote import connect, execute, REMOTE_ROOT
from trade_finance_env import ensure_trade_finance_env
from verify_finance_payment_capture import verify
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / 'roamly-finance/target/roamly-finance-1.0.0-SNAPSHOT.jar'
SOURCES = ['roamly-api', 'roamly-infrastructure', 'roamly-finance', 'pom.xml',
           'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
           'scripts/deploy_finance_payment_capture.py',
           'scripts/verify_finance_payment_capture.py', 'scripts/trade_finance_env.py',
           'scripts/service_identity_keys.py', 'scripts/service_request_trace.py',
           'scripts/artifact_integrity.py', 'scripts/remote.py', 'scripts/vm_tunnel.py']


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=300)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1800:] or 'Remote deployment command failed')
    return value


def target(ssh, release):
    command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 240 finance'):
        raise RuntimeError('Finance deployment failed')


def actual_openapi(ssh):
    with forward(ssh, container_ip(ssh, 'roamly-cloud-finance-1'), 8080) as port:
        with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
            return json.loads(response.read())


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit finance payment sources and deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-finance', '-am',
                    'clean', 'package', '-DskipTests'], cwd=ROOT, check=True)
    require_embedded_dependencies(JAR, [
        ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
        ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar'])
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        receiver_env, _, credentials_path = ensure_trade_finance_env(ssh)
        with ssh.open_sftp() as sftp:
            previous = json.loads(sftp.open(REMOTE_ROOT + '/finance-verified.json').read())
            gateway = json.loads(sftp.open(REMOTE_ROOT + '/gateway-verified.json').read())
            compose = yaml.safe_load(sftp.open(previous['release'] + '/compose.yaml').read())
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

        service = compose['services']['finance']
        service['image'] = image
        service['pull_policy'] = 'never'
        service['mem_limit'] = '384m'
        env_files = service.get('env_file', [])
        if isinstance(env_files, str):
            env_files = [env_files]
        service['env_file'] = list(dict.fromkeys([*env_files, receiver_env]))
        environment = service.setdefault('environment', {})
        if not isinstance(environment, dict):
            raise RuntimeError('Finance environment must use mapping form')
        environment['SEATA_ENABLED'] = 'false'
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
        try:
            if execute(ssh, command + ' config --quiet && ' + command
                       + ' up -d --no-deps --wait --wait-timeout 240 finance'):
                raise RuntimeError('Finance payment deployment failed readiness')
            result = verify(ssh, credentials_path)

            target(ssh, previous['release'])
            previous_openapi = actual_openapi(ssh)
            if '/internal/v1/payments/captures' in previous_openapi.get('paths', {}):
                raise RuntimeError('Previous finance release unexpectedly exposes payment command')
            target(ssh, release)
            time.sleep(2)
            restored = verify(ssh, credentials_path)
            if '/internal/v1/payments/captures' not in actual_openapi(ssh).get('paths', {}):
                raise RuntimeError('Current finance payment route was not restored')

            host = json.loads(capture(
                ssh, "docker inspect roamly-cloud-finance-1 --format '{{json .HostConfig}}'"))
            if not host['ReadonlyRootfs'] or host['PortBindings']:
                raise RuntimeError('Finance container isolation differs')
            environment_names = capture(ssh,
                "docker inspect roamly-cloud-finance-1 --format '{{range .Config.Env}}{{println .}}{{end}}' "
                "| cut -d= -f1")
            if 'RAY_INTERNAL_PAYMENT_TRUSTED_KEYS' not in environment_names.splitlines():
                raise RuntimeError('Finance payment trust configuration is missing')
            logs = capture(ssh, 'docker logs --since 60m --tail 1200 roamly-cloud-finance-1 2>&1')
            if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
                raise RuntimeError('Finance bounded log security check failed')
            published = [line for line in capture(
                ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
                    or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            try:
                target(ssh, previous['release'])
            except Exception:
                pass
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = result['checks'] + ['previous finance rollback and current restore',
            'second verification after restore',
            'read-only root, bounded logs and only Gateway port published']
        evidence = {'gitSha': sha, 'imageId': image, 'release': release,
            'verifiedAt': verified_at, 'checks': checks, 'allPassed': True,
            'databaseMigration': 'V3', 'flywayVersions': restored['flywayVersions'],
            'fixtureRows': 0, 'deployedOpenApiVerified': True,
            'signedPaymentCommandVerified': True, 'failedPaymentFactVerified': True,
            'paymentIdempotencyVerified': True, 'completedPaymentUniquenessVerified': True,
            'successRequiresGlobalTransactionVerified': True,
            'successfulPaymentBranchVerified': False, 'seataBranchParticipationVerified': False,
            'tradeIntegrationImplemented': False, 'frozenLedgerSuccessVerified': False,
            'rollbackVerified': True, 'credentialsExposed': False,
            'readOnlyRootFilesystem': True, 'publishedPorts': [18080],
            'notVerified': ['successful payment branch', 'Seata branch participation',
                            'trade payment orchestration', 'voucher issuance', 'sales confirmation',
                            'PAYMENT_FROZEN success fact', 'process kill', 'power failure',
                            'multi-instance retry', 'TLS']}
        previous.update({'gitSha': sha, 'imageId': image, 'release': release,
            'verifiedAt': verified_at,
            'checks': checks,
            'latestVerificationEvidence': 'docs/verification/finance-payment-capture.json',
            'latestChecks': checks, 'databaseMigration': 'V3',
            'flywayVersions': restored['flywayVersions'],
            'paymentCaptureCommandImplemented': True,
            'paymentCaptureFailureAndBoundaryVerified': True,
            'successfulPaymentBranchVerified': False,
            'seataBranchParticipationVerified': False,
            'tradeIntegrationImplemented': False,
            'fullFinanceDomainImplemented': False,
            'notImplemented': ['successful payment orchestration', 'refunds',
                               'ledger queries', 'settlements'],
            'notVerified': ['successful payment branch', 'Seata branch participation',
                            'trade payment orchestration', 'voucher issuance',
                            'sales confirmation', 'PAYMENT_FROZEN success fact',
                            'process kill', 'power failure', 'multi-instance retry', 'TLS']})
        with ssh.open_sftp() as sftp, \
                sftp.open(REMOTE_ROOT + '/finance-verified.json', 'w') as stream:
            stream.write(json.dumps(previous, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/finance-payment-capture.json').write_text(
            json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/verification/finance-deployment.json').write_text(
            json.dumps(previous, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/finance-deployed.json').write_text(
            json.dumps(restored['openApi'], ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks),
                          'financeImageId': image}, indent=2))


if __name__ == '__main__':
    main()
