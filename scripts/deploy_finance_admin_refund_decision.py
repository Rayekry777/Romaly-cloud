"""Deploy and verify the administrator refund decision slice on the authorized VM."""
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
from verify_finance_admin_refund_decision import verify


ROOT = Path(__file__).resolve().parents[1]
SERVICES = ('identity', 'trade', 'finance')
BUILD_SERVICES = ('trade', 'finance')
JARS = {name: ROOT / f'roamly-{name}/target/roamly-{name}-1.0.0-SNAPSHOT.jar'
        for name in BUILD_SERVICES}
SOURCES = [
    'roamly-api', 'roamly-clients', 'roamly-infrastructure', 'roamly-trade',
    'roamly-finance', 'pom.xml', 'deploy/Dockerfile.runtime',
    'deploy/Healthcheck.java', 'scripts/deploy_finance_admin_refund_decision.py',
    'scripts/verify_finance_admin_refund_decision.py',
    'scripts/finance_admin_identity_env.py', 'scripts/finance_refund_env.py',
    'scripts/deploy_trade_redemption_confirmation.py',
    'scripts/trade_order_confirmation_env.py', 'scripts/product_trade_env.py',
    'scripts/service_identity_keys.py', 'scripts/artifact_integrity.py',
    'scripts/verify_finance_refund_query.py', 'scripts/remote.py',
    'scripts/vm_tunnel.py'
]


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit administrator refund decision deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl',
                    ','.join('roamly-' + name for name in BUILD_SERVICES), '-am',
                    'clean', 'package', '-DskipTests'], cwd=ROOT, check=True)
    shared = [ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar']
    for name in BUILD_SERVICES:
        require_embedded_dependencies(JARS[name], shared)
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        environment = ensure_finance_admin_identity_env(ssh)
        evidence = {}
        composes = {}
        with ssh.open_sftp() as sftp:
            for name in (*SERVICES, 'gateway'):
                with sftp.open(f'{REMOTE_ROOT}/{name}-verified.json') as stream:
                    evidence[name] = json.loads(stream.read())
            for name in SERVICES:
                with sftp.open(evidence[name]['release'] + '/compose.yaml') as stream:
                    composes[name] = yaml.safe_load(stream.read())

        compose = composes['finance']
        for name in SERVICES:
            compose['services'][name] = composes[name]['services'][name]
        release = f'{REMOTE_ROOT}/releases/{sha}/finance-admin-refund-decision'
        with ssh.open_sftp() as sftp:
            for directory in (f'{REMOTE_ROOT}/releases/{sha}', release,
                              *(release + '/' + name for name in BUILD_SERVICES)):
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            for name in BUILD_SERVICES:
                directory = release + '/' + name
                sftp.put(str(JARS[name]), directory + '/application.jar')
                sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), directory + '/Dockerfile')
                sftp.put(str(ROOT / '.runtime/Healthcheck.class'), directory + '/Healthcheck.class')

        base_image = evidence['gateway']['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base_image):
            raise RuntimeError('Invalid immutable Java runtime image')
        images = {'identity': evidence['identity']['imageId']}
        for name in BUILD_SERVICES:
            directory = release + '/' + name
            if execute(ssh, f'cd {directory} && docker build --build-arg JAVA_RUNTIME_IMAGE={base_image} '
                       f'--label org.opencontainers.image.revision={sha} -t roamly-{name}:{sha} .'):
                raise RuntimeError(name + ' image build failed')
            image_id = capture(ssh,
                f"docker image inspect roamly-{name}:{sha} --format '{{{{.Id}}}}'")
            if not re.fullmatch(r'sha256:[a-f0-9]{64}', image_id):
                raise RuntimeError('Invalid image ID for ' + name)
            images[name] = image_id
            compose['services'][name]['image'] = image_id
            compose['services'][name]['pull_policy'] = 'never'
        for name in BUILD_SERVICES:
            service_environment = compose['services'][name].setdefault('environment', {})
            if not isinstance(service_environment, dict):
                raise RuntimeError(name + ' environment must use mapping form')
            service_environment['SEATA_ENABLED'] = 'true'
        append_env(compose['services']['identity'], environment['identityReceiver'])
        append_env(compose['services']['trade'], environment['tradeReceiver'])
        append_env(compose['services']['finance'], environment['financeCaller'])
        append_env(compose['services']['finance'], environment['financeAdminCaller'])
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        previous = {name: evidence[name]['release'] for name in SERVICES}
        try:
            command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet && ' + command
                       + ' up -d --no-deps --wait --wait-timeout 240 ' + ' '.join(SERVICES)):
                raise RuntimeError('Administrator refund decision deployment failed readiness')
            wait_for_discovery(ssh, SERVICES)
            result = verify(ssh)

            for name in reversed(SERVICES):
                target(ssh, previous[name], name)
            wait_for_discovery(ssh, SERVICES)
            previous_trade = actual_openapi(ssh, 'trade').get('paths', {})
            previous_finance = actual_openapi(ssh, 'finance').get('paths', {})
            if '/internal/v1/refunds/decisions' in previous_trade \
                    or '/v1/admin/refunds/{id}/approval' in previous_finance \
                    or '/v1/admin/refunds/{id}/rejection' in previous_finance:
                raise RuntimeError('Previous releases unexpectedly expose refund decision routes')
            if previous_finance.get('/v1/admin/refunds', {}).get('get', {}).get(
                    'operationId') != 'listAdminRefunds':
                raise RuntimeError('Previous administrator refund query was not preserved')

            for name in SERVICES:
                target(ssh, release, name)
            wait_for_discovery(ssh, SERVICES)
            restored_trade = actual_openapi(ssh, 'trade')
            restored_finance = actual_openapi(ssh, 'finance')
            restored_finance_paths = restored_finance.get('paths', {})
            if '/internal/v1/refunds/decisions' not in restored_trade.get('paths', {}) \
                    or restored_finance_paths.get(
                        '/v1/admin/refunds/{id}/approval', {}).get('post', {}).get(
                            'operationId') != 'approveAdminRefund' \
                    or restored_finance_paths.get(
                        '/v1/admin/refunds/{id}/rejection', {}).get('post', {}).get(
                            'operationId') != 'rejectAdminRefund':
                raise RuntimeError('Current refund decision routes were not restored')

            for name in SERVICES:
                host = json.loads(capture(ssh, f"docker inspect roamly-cloud-{name}-1 "
                    "--format '{{json .HostConfig}}'"))
                if not host['ReadonlyRootfs'] or host['PortBindings']:
                    raise RuntimeError(name + ' container isolation differs')
                logs = capture(ssh,
                    f'docker logs --since 90m --tail 2500 roamly-cloud-{name}-1 2>&1')
                if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|'
                             r'BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
                    raise RuntimeError(name + ' bounded log security check failed')
            published = [line for line in capture(ssh,
                "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith(
                    'roamly-cloud-gateway-1|') or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            for name in SERVICES:
                try:
                    target(ssh, previous[name], name)
                except Exception:
                    pass
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = [*result['checks'],
                  'previous three-service rollback and current release restore',
                  'read-only roots, bounded logs and only Gateway port published']
        not_verified = [
            'administrator refund creation and retry', 'worker lease',
            'external refund channel', 'result writeback retry and manual handling',
            'refund ledger reversal', 'refund versus redemption or settlement races',
            'process kill', 'power failure', 'multi-instance contention', 'TLS']
        delivery = {
            'gitSha': sha, 'verifiedAt': verified_at, 'checks': checks,
            'allPassed': True, 'imageIds': images, 'release': release,
            'databaseMigrations': {'trade': 'V5', 'finance': 'V5'},
            'fixtureRows': result['fixtureRows'], 'deployedOpenApiVerified': True,
            'adminRefundDecisionVerified': True, 'refundOrderDecisionGuardVerified': True,
            'seataCommitVerified': True, 'seataRollbackVerified': True,
            'concurrentDecisionVerified': True, 'rollbackVerified': True,
            'credentialsExposed': False, 'publishedPorts': [18080],
            'notVerified': not_verified
        }
        updates = {
            'identity': {
                'financeAdminVerificationTrusted': True,
                'financeAdminVerificationScopes': ['identity.admin.verify']},
            'trade': {
                'databaseMigration': 'V5',
                'flywayVersions': ['1', '2', '3', '4', '5'],
                'refundDecisionCommandImplemented': True,
                'refundDecisionCommandVerified': True},
            'finance': {
                'databaseMigration': 'V5',
                'flywayVersions': ['1', '2', '3', '4', '5'],
                'adminRefundDecisionImplemented': True,
                'adminRefundDecisionVerified': True,
                'refundOrderDecisionGuardVerified': True,
                'seataRollbackVerified': True,
                'concurrentDecisionVerified': True}
        }
        for name in SERVICES:
            documented = json.loads((ROOT / f'docs/verification/{name}-deployment.json')
                                    .read_text(encoding='utf-8'))
            current = {**evidence[name], **documented}
            current.update({
                'gitSha': sha, 'imageId': images[name], 'release': release,
                'verifiedAt': verified_at,
                'latestVerificationEvidence':
                    'docs/verification/finance-admin-refund-decision.json',
                'deployedOpenApiVerified': True, 'rollbackVerified': True,
                'readOnlyRootFilesystem': True, 'publishedPorts': [18080],
                'checks': checks, 'notVerified': not_verified, **updates[name]})
            with ssh.open_sftp() as sftp, sftp.open(
                    f'{REMOTE_ROOT}/{name}-verified.json', 'w') as stream:
                stream.write(json.dumps(current, ensure_ascii=False, indent=2))
            (ROOT / f'docs/verification/{name}-deployment.json').write_text(
                json.dumps(current, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/verification/finance-admin-refund-decision.json').write_text(
            json.dumps(delivery, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/trade-deployed.json').write_text(
            json.dumps(restored_trade, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/finance-deployed.json').write_text(
            json.dumps(restored_finance, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && '
                     'docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks),
                          'imageIds': images}, indent=2))


if __name__ == '__main__':
    main()
