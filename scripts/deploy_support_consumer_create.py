"""Deploy and verify support consumer creation with trade and finance authorities."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess

import yaml

from artifact_integrity import require_embedded_dependencies
from deploy_trade_redemption_confirmation import actual_openapi, capture, wait_for_discovery
from remote import connect, execute, REMOTE_ROOT
from support_identity_env import ensure_support_identity_env
from support_related_context_env import ensure_support_related_context_env
from verify_support_consumer_create import verify as verify_create
from verify_support_consumer_read import verify as verify_regression


ROOT = Path(__file__).resolve().parents[1]
JARS = {
    'trade': ROOT / 'roamly-trade/target/roamly-trade-1.0.0-SNAPSHOT.jar',
    'finance': ROOT / 'roamly-finance/target/roamly-finance-1.0.0-SNAPSHOT.jar',
    'support': ROOT / 'roamly-support/target/roamly-support-1.0.0-SNAPSHOT.jar'
}
SOURCES = [
    'roamly-api', 'roamly-infrastructure', 'roamly-clients', 'roamly-trade',
    'roamly-finance', 'roamly-support', 'pom.xml', 'deploy/Dockerfile.runtime',
    'deploy/Healthcheck.java', 'scripts/deploy_support_consumer_create.py',
    'scripts/verify_support_consumer_create.py',
    'scripts/verify_support_consumer_read.py',
    'scripts/support_related_context_env.py', 'scripts/support_identity_env.py',
    'scripts/service_identity_keys.py',
    'scripts/deploy_trade_redemption_confirmation.py',
    'scripts/artifact_integrity.py', 'scripts/remote.py', 'scripts/vm_tunnel.py']


def append_env(service, path):
    """Append one immutable environment file without changing existing order."""
    values = service.get('env_file', [])
    values = [values] if isinstance(values, str) else list(values)
    service['env_file'] = list(dict.fromkeys([*values, path]))


def target_services(ssh, release):
    """Update only the three services participating in support creation."""
    command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    if execute(ssh, command
               + ' up -d --no-deps --wait --wait-timeout 300 trade finance support'):
        raise RuntimeError('Trade, finance and support deployment failed')


def build_image(ssh, service, jar, release, base, sha):
    """Upload one committed JAR and return its immutable image ID."""
    directory = release + '/' + service
    with ssh.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)
        sftp.put(str(jar), directory + '/application.jar')
        sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), directory + '/Dockerfile')
        sftp.put(str(ROOT / '.runtime/Healthcheck.class'),
                 directory + '/Healthcheck.class')
    if execute(ssh,
            f'cd {directory} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} '
            f'--label org.opencontainers.image.revision={sha} '
            f'-t roamly-{service}:{sha} .'):
        raise RuntimeError(service + ' image build failed')
    image = capture(
        ssh, f"docker image inspect roamly-{service}:{sha} --format '{{{{.Id}}}}'")
    if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
        raise RuntimeError('Invalid ' + service + ' image ID')
    return image


def main():
    sha = subprocess.check_output(
        ['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(
            ['git', 'status', '--porcelain', '--', *SOURCES],
            cwd=ROOT, text=True).strip():
        raise SystemExit('Commit support consumer create sources and deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([
        maven, '--no-transfer-progress', '-pl',
        'roamly-trade,roamly-finance,roamly-support', '-am',
        'clean', 'package', '-DskipTests'
    ], cwd=ROOT, check=True)
    shared = [
        ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
        ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
        ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar']
    for jar in JARS.values():
        require_embedded_dependencies(jar, shared)
    subprocess.run([
        'javac', '--release', '21', '-d', str(ROOT / '.runtime'),
        str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        identity_environment = ensure_support_identity_env(ssh)
        related_environment = ensure_support_related_context_env(ssh)
        with ssh.open_sftp() as sftp:
            previous = json.loads(sftp.open(
                REMOTE_ROOT + '/support-verified.json').read())
            trade_previous = json.loads(sftp.open(
                REMOTE_ROOT + '/trade-verified.json').read())
            finance_previous = json.loads(sftp.open(
                REMOTE_ROOT + '/finance-verified.json').read())
            gateway = json.loads(sftp.open(
                REMOTE_ROOT + '/gateway-verified.json').read())
            compose = yaml.safe_load(sftp.open(
                previous['release'] + '/compose.yaml').read())

        base = gateway['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
            raise RuntimeError('Invalid immutable Java runtime image')
        release = f'{REMOTE_ROOT}/releases/{sha}/support-consumer-create'
        with ssh.open_sftp() as sftp:
            for path in (f'{REMOTE_ROOT}/releases/{sha}', release):
                try:
                    sftp.mkdir(path, mode=0o700)
                except IOError:
                    sftp.stat(path)
        images = {
            service: build_image(ssh, service, jar, release, base, sha)
            for service, jar in JARS.items()
        }
        for service, image in images.items():
            compose['services'][service]['image'] = image
            compose['services'][service]['pull_policy'] = 'never'
        append_env(compose['services']['support'], identity_environment['supportCaller'])
        append_env(compose['services']['identity'], identity_environment['identityReceiver'])
        append_env(compose['services']['support'], related_environment['supportCaller'])
        append_env(compose['services']['trade'], related_environment['tradeReceiver'])
        append_env(compose['services']['finance'], related_environment['financeReceiver'])
        with ssh.open_sftp() as sftp, \
                sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        previous_release = previous['release']
        try:
            target_services(ssh, release)
            wait_for_discovery(ssh, ('trade', 'finance', 'support'))
            regression = verify_regression(ssh)
            result = verify_create(ssh)

            target_services(ssh, previous_release)
            wait_for_discovery(ssh, ('trade', 'finance', 'support'))
            old_support = actual_openapi(ssh, 'support')
            old_trade = actual_openapi(ssh, 'trade')
            old_finance = actual_openapi(ssh, 'finance')
            if old_support.get('paths', {}).get(
                    '/v1/users/me/customer-service/tickets', {}).get('post') is not None \
                    or '/internal/v1/support/consumer-trade-context' in old_trade.get('paths', {}) \
                    or '/internal/v1/support/consumer-refund-context' in old_finance.get('paths', {}):
                raise RuntimeError('Previous cross-version surface differs')

            target_services(ssh, release)
            wait_for_discovery(ssh, ('trade', 'finance', 'support'))
            restored_support = actual_openapi(ssh, 'support')
            restored_trade = actual_openapi(ssh, 'trade')
            restored_finance = actual_openapi(ssh, 'finance')
            if restored_support.get('paths', {}).get(
                    '/v1/users/me/customer-service/tickets', {}).get(
                    'post', {}).get('operationId') != 'createCustomerServiceTicket' \
                    or restored_trade.get('paths', {}).get(
                        '/internal/v1/support/consumer-trade-context', {}).get(
                        'post', {}).get('operationId') != 'resolveSupportTradeContext' \
                    or restored_finance.get('paths', {}).get(
                        '/internal/v1/support/consumer-refund-context', {}).get(
                        'post', {}).get('operationId') != 'resolveSupportRefundContext':
                raise RuntimeError('Current support create surfaces were not restored')

            for service in ('trade', 'finance', 'support'):
                host = json.loads(capture(
                    ssh, f"docker inspect roamly-cloud-{service}-1 "
                         "--format '{{json .HostConfig}}'"))
                if not host['ReadonlyRootfs'] or host['PortBindings']:
                    raise RuntimeError(service + ' container isolation differs')
                logs = capture(
                    ssh, f'docker logs --since 120m --tail 2600 '
                         f'roamly-cloud-{service}-1 2>&1')
                if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|'
                             r'BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
                    raise RuntimeError(service + ' bounded log security check failed')
            published = [line for line in capture(
                ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 \
                    or not published[0].startswith('roamly-cloud-gateway-1|') \
                    or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            try:
                target_services(ssh, previous_release)
                wait_for_discovery(ssh, ('trade', 'finance', 'support'))
            except Exception:
                pass
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = [*regression['checks'], *result['checks'],
                  'trade finance support previous rollback and current restore',
                  'read-only roots bounded logs and only Gateway port published']
        not_verified = [
            'successful initial attachment binding before attachment-upload migration',
            'merchant tickets', 'administrator workbench',
            'attachment upload and content download', 'tag and transfer writes',
            'SLA scheduled tasks', 'process kill', 'power failure',
            'multi-instance contention', 'TLS']
        delivery = {
            'gitSha': sha,
            'imageIds': images,
            'release': release,
            'verifiedAt': verified_at,
            'checks': checks,
            'allPassed': True,
            'databaseMigration': 'V2',
            'flywayVersions': result['flywayVersions'],
            'fixtureRows': result['fixtureRows'],
            'consumerTicketCreateImplemented': True,
            'consumerTicketCreateVerified': True,
            'tradeContextAuthorityVerified': True,
            'financeContextAuthorityVerified': True,
            'sameOrderChainVerified': True,
            'createTransactionRollbackVerified': True,
            'tradeFinanceOutageVerified': True,
            'crossVersionRollbackVerified': True,
            'credentialsExposed': False,
            'publishedPorts': [18080],
            'notVerified': not_verified
        }

        documented = json.loads((ROOT / 'docs/verification/support-deployment.json')
                                .read_text(encoding='utf-8'))
        support_current = {**previous, **documented}
        support_current.update({
            'gitSha': sha,
            'imageId': images['support'],
            'release': release,
            'verifiedAt': verified_at,
            'databaseMigration': 'V2',
            'flywayVersions': ['1', '2'],
            'consumerTicketCreateImplemented': True,
            'consumerTicketCreateVerified': True,
            'tradeContextAuthorityVerified': True,
            'financeContextAuthorityVerified': True,
            'latestVerificationEvidence':
                'docs/verification/support-consumer-create.json',
            'deployedOpenApiVerified': True,
            'rollbackVerified': True,
            'readOnlyRootFilesystem': True,
            'publishedPorts': [18080],
            'checks': checks,
            'notImplemented': [
                'merchant tickets', 'administrator workbench',
                'attachment commands and content', 'tag and transfer writes',
                'SLA tasks'],
            'notVerified': not_verified
        })
        trade_current = dict(trade_previous)
        trade_current.update({
            'gitSha': sha, 'imageId': images['trade'], 'release': release,
            'verifiedAt': verified_at,
            'supportContextAuthorityImplemented': True,
            'supportContextAuthorityVerified': True,
            'latestSupportEvidence':
                'docs/verification/support-consumer-create.json'})
        finance_current = dict(finance_previous)
        finance_current.update({
            'gitSha': sha, 'imageId': images['finance'], 'release': release,
            'verifiedAt': verified_at,
            'supportContextAuthorityImplemented': True,
            'supportContextAuthorityVerified': True,
            'latestSupportEvidence':
                'docs/verification/support-consumer-create.json'})
        with ssh.open_sftp() as sftp:
            for name, value in (
                    ('support-verified.json', support_current),
                    ('trade-verified.json', trade_current),
                    ('finance-verified.json', finance_current)):
                with sftp.open(REMOTE_ROOT + '/' + name, 'w') as stream:
                    stream.write(json.dumps(value, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/support-deployment.json').write_text(
            json.dumps(support_current, ensure_ascii=False, indent=2) + '\n',
            encoding='utf-8')
        (ROOT / 'docs/verification/support-consumer-create.json').write_text(
            json.dumps(delivery, ensure_ascii=False, indent=2) + '\n',
            encoding='utf-8')
        (ROOT / 'docs/openapi/support-deployed.json').write_text(
            json.dumps(restored_support, ensure_ascii=False, indent=2) + '\n',
            encoding='utf-8')
        print(json.dumps({
            'gitSha': sha,
            'checks': len(checks),
            'imageIds': images
        }, indent=2))


if __name__ == '__main__':
    main()
