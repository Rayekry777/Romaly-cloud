"""Deploy and verify stage-18 public settlement retry on the authorized VM."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess

import yaml

from artifact_integrity import require_embedded_dependencies
from deploy_trade_redemption_confirmation import (actual_openapi, append_env, capture,
                                                   target, wait_for_discovery)
from finance_admin_identity_env import ensure_finance_admin_identity_env
from remote import connect, execute, REMOTE_ROOT
from verify_finance_settlement_retry import verify


ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / 'roamly-finance/target/roamly-finance-1.0.0-SNAPSHOT.jar'
SOURCES = [
    'roamly-api', 'roamly-infrastructure', 'roamly-clients', 'roamly-finance',
    'pom.xml', 'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
    'scripts/deploy_finance_settlement_retry.py',
    'scripts/verify_finance_settlement_retry.py',
    'scripts/finance_admin_identity_env.py',
    'scripts/deploy_trade_redemption_confirmation.py',
    'scripts/service_identity_keys.py', 'scripts/artifact_integrity.py',
    'scripts/remote.py', 'scripts/vm_tunnel.py']


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT,
                                  text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit settlement retry deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-finance', '-am',
                    'clean', 'package', '-DskipTests'], cwd=ROOT, check=True)
    require_embedded_dependencies(JAR, [
        ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
        ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
        ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar'])
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        environment = ensure_finance_admin_identity_env(ssh)
        with ssh.open_sftp() as sftp:
            finance_evidence = json.loads(
                sftp.open(REMOTE_ROOT + '/finance-verified.json').read())
            gateway_evidence = json.loads(
                sftp.open(REMOTE_ROOT + '/gateway-verified.json').read())
            compose = yaml.safe_load(
                sftp.open(finance_evidence['release'] + '/compose.yaml').read())
        previous_release = finance_evidence['release']
        release = f'{REMOTE_ROOT}/releases/{sha}/finance-settlement-retry'
        directory = release + '/finance'
        with ssh.open_sftp() as sftp:
            for path in (f'{REMOTE_ROOT}/releases/{sha}', release, directory):
                try:
                    sftp.mkdir(path, mode=0o700)
                except IOError:
                    sftp.stat(path)
            sftp.put(str(JAR), directory + '/application.jar')
            sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), directory + '/Dockerfile')
            sftp.put(str(ROOT / '.runtime/Healthcheck.class'), directory + '/Healthcheck.class')

        base_image = gateway_evidence['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base_image):
            raise RuntimeError('Invalid immutable Java runtime image')
        if execute(ssh, f'cd {directory} && docker build --build-arg '
                   f'JAVA_RUNTIME_IMAGE={base_image} '
                   f'--label org.opencontainers.image.revision={sha} '
                   f'-t roamly-finance:{sha} .'):
            raise RuntimeError('Finance image build failed')
        image_id = capture(ssh,
            f"docker image inspect roamly-finance:{sha} --format '{{{{.Id}}}}'")
        if not re.fullmatch(r'sha256:[a-f0-9]{64}', image_id):
            raise RuntimeError('Invalid finance image ID')
        compose['services']['finance']['image'] = image_id
        compose['services']['finance']['pull_policy'] = 'never'
        append_env(compose['services']['finance'], environment['financeAdminCaller'])
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        try:
            command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet && ' + command
                       + ' up -d --no-deps --wait --wait-timeout 240 finance'):
                raise RuntimeError('Settlement retry deployment failed readiness')
            wait_for_discovery(ssh, ('finance',))
            result = verify(ssh)

            target(ssh, previous_release, 'finance')
            wait_for_discovery(ssh, ('finance',))
            previous_operation = actual_openapi(ssh, 'finance').get('paths', {}).get(
                '/v1/admin/settlements/{id}/retry', {}).get('post')
            if previous_operation is not None:
                raise RuntimeError('Previous finance release unexpectedly exposes retry route')

            target(ssh, release, 'finance')
            wait_for_discovery(ssh, ('finance',))
            restored_api = actual_openapi(ssh, 'finance')
            operation = restored_api.get('paths', {}).get(
                '/v1/admin/settlements/{id}/retry', {}).get('post', {})
            if operation.get('operationId') != 'retryAdminSettlement':
                raise RuntimeError('Current settlement retry route was not restored')
            host = json.loads(capture(ssh, "docker inspect roamly-cloud-finance-1 "
                "--format '{{json .HostConfig}}'"))
            if not host['ReadonlyRootfs'] or host['PortBindings']:
                raise RuntimeError('Finance container isolation differs')
            logs = capture(ssh,
                'docker logs --since 90m --tail 2500 roamly-cloud-finance-1 2>&1')
            if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|'
                         r'BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
                raise RuntimeError('Finance bounded log security check failed')
            published = [line for line in capture(ssh,
                "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith(
                    'roamly-cloud-gateway-1|') or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            try:
                target(ssh, previous_release, 'finance')
            except Exception:
                pass
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = [*result['checks'],
                  'previous finance release lacks retry and current release restored',
                  'read-only root, bounded logs and only Gateway port published']
        not_verified = ['settlement export', 'process kill during external call',
                        'power failure', 'multi-instance lease contention', 'TLS']
        delivery = {'gitSha': sha, 'verifiedAt': verified_at, 'checks': checks,
            'allPassed': True, 'financeImageId': image_id, 'release': release,
            'databaseMigration': 'V8', 'fixtureRows': result['fixtureRows'],
            'deployedOpenApiVerified': True,
            'settlementRetryVerified': True, 'settlementRetryRaceVerified': True,
            'settlementEventVerified': True, 'authorityOutageVerified': True,
            'rollbackVerified': True, 'credentialsExposed': False,
            'publishedPorts': [18080], 'notVerified': not_verified}
        current = {**finance_evidence}
        current.update({'gitSha': sha, 'imageId': image_id, 'release': release,
            'verifiedAt': verified_at, 'databaseMigration': 'V8',
            'flywayVersions': ['1', '2', '3', '4', '5', '6', '7', '8'],
            'settlementRetryImplemented': True, 'settlementRetryVerified': True,
            'latestVerificationEvidence':
                'docs/verification/finance-settlement-retry.json',
            'deployedOpenApiVerified': True, 'rollbackVerified': True,
            'readOnlyRootFilesystem': True, 'publishedPorts': [18080],
            'checks': checks, 'latestChecks': checks,
            'notImplemented': ['settlement export'], 'notVerified': not_verified})
        with ssh.open_sftp() as sftp, \
                sftp.open(REMOTE_ROOT + '/finance-verified.json', 'w') as stream:
            stream.write(json.dumps(current, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/finance-deployment.json').write_text(
            json.dumps(current, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/verification/finance-settlement-retry.json').write_text(
            json.dumps(delivery, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/finance-deployed.json').write_text(
            json.dumps(restored_api, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && '
                     'docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks),
                          'imageId': image_id}, indent=2))


if __name__ == '__main__':
    main()
