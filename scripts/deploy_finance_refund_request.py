"""Deploy and verify the consumer refund request slice on the authorized VM."""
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
from finance_refund_env import ensure_finance_refund_env
from remote import connect, execute, REMOTE_ROOT
from verify_finance_refund_request import verify as verify_refunds
from verify_product_trade_authority import verify as verify_product_snapshot


ROOT = Path(__file__).resolve().parents[1]
SERVICES = ('identity', 'product', 'trade', 'finance')
BUILD_SERVICES = ('product', 'trade', 'finance')
JARS = {name: ROOT / f'roamly-{name}/target/roamly-{name}-1.0.0-SNAPSHOT.jar'
        for name in BUILD_SERVICES}
SOURCES = [
    'roamly-api', 'roamly-clients', 'roamly-infrastructure', 'roamly-product',
    'roamly-trade', 'roamly-finance', 'pom.xml', 'deploy/Dockerfile.runtime',
    'deploy/Healthcheck.java', 'scripts/deploy_finance_refund_request.py',
    'scripts/finance_refund_env.py', 'scripts/verify_finance_refund_request.py',
    'scripts/verify_product_trade_authority.py',
    'scripts/deploy_trade_redemption_confirmation.py',
    'scripts/trade_order_confirmation_env.py', 'scripts/product_trade_env.py',
    'scripts/service_identity_keys.py', 'scripts/artifact_integrity.py',
    'scripts/remote.py', 'scripts/vm_tunnel.py'
]


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit refund sources and deployment tooling first')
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
        environment = ensure_finance_refund_env(ssh)
        evidence = {}
        composes = {}
        with ssh.open_sftp() as sftp:
            for name in (*SERVICES, 'gateway'):
                with sftp.open(f'{REMOTE_ROOT}/{name}-verified.json') as stream:
                    evidence[name] = json.loads(stream.read())
            for name in SERVICES:
                with sftp.open(evidence[name]['release'] + '/compose.yaml') as stream:
                    composes[name] = yaml.safe_load(stream.read())

        compose = composes['trade']
        for name in SERVICES:
            compose['services'][name] = composes[name]['services'][name]
        release = f'{REMOTE_ROOT}/releases/{sha}/finance-refund-request'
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
        for name in ('trade', 'finance'):
            service_environment = compose['services'][name].setdefault('environment', {})
            if not isinstance(service_environment, dict):
                raise RuntimeError(name + ' environment must use mapping form')
            service_environment['SEATA_ENABLED'] = 'true'
        append_env(compose['services']['identity'], environment['identityReceiver'])
        append_env(compose['services']['trade'], environment['tradeReceiver'])
        append_env(compose['services']['finance'], environment['financeCaller'])
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        previous = {name: evidence[name]['release'] for name in SERVICES}
        try:
            command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet && ' + command
                       + ' up -d --no-deps --wait --wait-timeout 240 ' + ' '.join(SERVICES)):
                raise RuntimeError('Refund deployment failed readiness')
            wait_for_discovery(ssh, SERVICES)
            product_result = verify_product_snapshot(ssh, environment['tradeProductCredentials'])
            refund_result = verify_refunds(ssh)

            for name in reversed(SERVICES):
                target(ssh, previous[name], name)
            previous_trade = actual_openapi(ssh, 'trade').get('paths', {})
            previous_finance = actual_openapi(ssh, 'finance').get('paths', {})
            if '/internal/v1/refunds/reservations' in previous_trade \
                    or '/v1/users/me/refunds' in previous_finance \
                    or '/v1/users/me/vouchers/{voucherId}/refunds' in previous_finance:
                raise RuntimeError('Previous releases unexpectedly expose refund routes')
            for name in SERVICES:
                target(ssh, release, name)
            wait_for_discovery(ssh, SERVICES)
            restored_product = actual_openapi(ssh, 'product')
            restored_trade = actual_openapi(ssh, 'trade')
            restored_finance = actual_openapi(ssh, 'finance')
            if '/internal/v1/refunds/reservations' not in restored_trade.get('paths', {}) \
                    or '/v1/users/me/refunds' not in restored_finance.get('paths', {}) \
                    or '/v1/users/me/vouchers/{voucherId}/refunds' not in restored_finance.get(
                        'paths', {}):
                raise RuntimeError('Current refund routes were not restored')
            for name in SERVICES:
                host = json.loads(capture(ssh, f"docker inspect roamly-cloud-{name}-1 "
                    "--format '{{json .HostConfig}}'"))
                if not host['ReadonlyRootfs'] or host['PortBindings']:
                    raise RuntimeError(name + ' container isolation differs')
                logs = capture(ssh,
                    f'docker logs --since 90m --tail 2000 roamly-cloud-{name}-1 2>&1')
                if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|BEGIN PRIVATE KEY|PRIVATE_KEY=)',
                             logs):
                    raise RuntimeError(name + ' bounded log security check failed')
            published = [line for line in capture(ssh,
                "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
                    or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            for name in SERVICES:
                try:
                    target(ssh, previous[name], name)
                except Exception:
                    pass
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = product_result['checks'] + refund_result['checks'] + [
            'previous four-service rollback and current restore',
            'read-only roots, bounded logs and only Gateway port published']
        delivery = {
            'gitSha': sha, 'verifiedAt': verified_at, 'checks': checks, 'allPassed': True,
            'imageIds': images, 'release': release,
            'databaseMigrations': {'product': 'V2', 'trade': 'V5', 'finance': 'V4'},
            'fixtureRows': refund_result['fixtureRows'],
            'deployedOpenApiVerified': True, 'refundPolicySnapshotVerified': True,
            'consumerRefundRequestVerified': True, 'seataRollbackVerified': True,
            'dependencyOutageVerified': True, 'rollbackVerified': True,
            'verifiedMetadataSynchronized': True,
            'historicalCapabilityEvidencePreserved': True,
            'credentialsExposed': False, 'publishedPorts': [18080],
            'notVerified': [
                'refund list detail and timeline', 'refund approval', 'worker lease',
                'external refund channel', 'result writeback retry and manual handling',
                'refund ledger reversal', 'refund versus redemption or settlement races',
                'process kill', 'power failure', 'multi-instance contention', 'TLS']
        }
        common_checks = ['previous four-service rollback and current restore',
                         'read-only roots, bounded logs and only Gateway port published']
        updates = {
            'identity': {
                'financeRefundConsumerTrustVerified': True,
                'latestVerificationEvidence': 'docs/verification/finance-refund-request.json',
                'latestChecks': [
                    'finance consumer session identity accepted only with dedicated scope',
                    'identity outage fails closed and the original refund request recovers',
                    *common_checks[:1]]},
            'product': {
                'databaseMigration': 'V2', 'refundPolicySnapshotVerified': True,
                'latestVerificationEvidence': 'docs/verification/finance-refund-request.json',
                'latestChecks': [*product_result['checks'], *common_checks]},
            'trade': {
                'databaseMigration': 'V5', 'flywayVersions': ['1', '2', '3', '4', '5'],
                'refundReservationImplemented': True, 'refundReservationVerified': True,
                'latestVerificationEvidence': 'docs/verification/finance-refund-request.json',
                'latestChecks': [*refund_result['checks'], *common_checks]},
            'finance': {
                'databaseMigration': 'V4', 'flywayVersions': ['1', '2', '3', '4'],
                'consumerRefundRequestImplemented': True,
                'consumerRefundRequestVerified': True,
                'latestVerificationEvidence': 'docs/verification/finance-refund-request.json',
                'latestChecks': [*refund_result['checks'], *common_checks]}
        }
        for name in SERVICES:
            documented = json.loads((ROOT / f'docs/verification/{name}-deployment.json')
                                    .read_text(encoding='utf-8'))
            current = {**evidence[name], **documented}
            current.update({'gitSha': sha, 'imageId': images[name], 'release': release,
                            'verifiedAt': verified_at, 'deployedOpenApiVerified': True,
                            'rollbackVerified': True, 'readOnlyRootFilesystem': True,
                            'publishedPorts': [18080], 'checks': updates[name]['latestChecks'],
                            **updates[name]})
            with ssh.open_sftp() as sftp, sftp.open(
                    f'{REMOTE_ROOT}/{name}-verified.json', 'w') as stream:
                stream.write(json.dumps(current, ensure_ascii=False, indent=2))
            (ROOT / f'docs/verification/{name}-deployment.json').write_text(
                json.dumps(current, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/verification/finance-refund-request.json').write_text(
            json.dumps(delivery, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/product-deployed.json').write_text(
            json.dumps(restored_product, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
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
