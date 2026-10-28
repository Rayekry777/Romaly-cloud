"""Deploy and verify merchant support create, message cursor and reply slices."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess

import yaml

from artifact_integrity import require_embedded_dependencies
from deploy_trade_redemption_confirmation import (
    actual_openapi, capture, target, wait_for_discovery)
from remote import connect, execute, REMOTE_ROOT
from support_identity_env import ensure_support_identity_env
from support_merchant_env import ensure_support_merchant_env
from support_related_context_env import ensure_support_related_context_env
from verify_support_consumer_read import verify as verify_consumer_read
from verify_support_merchant_read import verify as verify_merchant_read
from verify_support_merchant_commands import verify as verify_commands


ROOT = Path(__file__).resolve().parents[1]
SERVICES = ('trade', 'finance', 'support')
JARS = {name: ROOT / f'roamly-{name}/target/roamly-{name}-1.0.0-SNAPSHOT.jar'
        for name in SERVICES}
SOURCES = [
    'roamly-api', 'roamly-infrastructure', 'roamly-clients',
    'roamly-merchant', 'roamly-trade', 'roamly-finance', 'roamly-support',
    'pom.xml', 'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
    'scripts/deploy_support_merchant_commands.py',
    'scripts/verify_support_merchant_commands.py',
    'scripts/verify_support_consumer_read.py',
    'scripts/verify_support_merchant_read.py',
    'scripts/support_identity_env.py', 'scripts/support_merchant_env.py',
    'scripts/support_related_context_env.py', 'scripts/service_identity_keys.py',
    'scripts/deploy_trade_redemption_confirmation.py',
    'scripts/artifact_integrity.py', 'scripts/remote.py', 'scripts/vm_tunnel.py']


def append_env(service, path):
    """Append one immutable environment file without changing existing order."""
    values = service.get('env_file', [])
    values = [values] if isinstance(values, str) else list(values)
    service['env_file'] = list(dict.fromkeys([*values, path]))


def build_image(ssh, service, release, base, sha):
    """Upload one committed JAR and return its immutable image ID."""
    directory = release + '/' + service
    with ssh.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)
        sftp.put(str(JARS[service]), directory + '/application.jar')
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


def deploy_current(ssh, release):
    """Deploy authorities before support so new callers never reach old contracts."""
    command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    if execute(ssh, command + ' config --quiet'):
        raise RuntimeError('Merchant support command compose validation failed')
    if execute(ssh, command
               + ' up -d --no-deps --wait --wait-timeout 300 trade finance'):
        raise RuntimeError('Trade and finance authority deployment failed')
    wait_for_discovery(ssh, ('trade', 'finance'))
    target(ssh, release, 'support')
    wait_for_discovery(ssh, ('support',))


def rollback_previous(ssh, releases):
    """Rollback caller first, then each authority to its own verified release."""
    target(ssh, releases['support'], 'support')
    wait_for_discovery(ssh, ('support',))
    target(ssh, releases['trade'], 'trade')
    target(ssh, releases['finance'], 'finance')
    wait_for_discovery(ssh, ('trade', 'finance'))


def main():
    sha = subprocess.check_output(
        ['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(
            ['git', 'status', '--porcelain', '--', *SOURCES],
            cwd=ROOT, text=True).strip():
        raise SystemExit('Commit merchant support command deployment tooling first')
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
        merchant_environment = ensure_support_merchant_env(ssh)
        related_environment = ensure_support_related_context_env(ssh)
        evidence = {}
        composes = {}
        with ssh.open_sftp() as sftp:
            for name in (*SERVICES, 'merchant', 'gateway'):
                evidence[name] = json.loads(sftp.open(
                    f'{REMOTE_ROOT}/{name}-verified.json').read())
            for name in SERVICES:
                composes[name] = yaml.safe_load(sftp.open(
                    evidence[name]['release'] + '/compose.yaml').read())
        compose = composes['support']
        compose['services']['trade'] = composes['trade']['services']['trade']
        compose['services']['finance'] = composes['finance']['services']['finance']

        base = evidence['gateway']['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
            raise RuntimeError('Invalid immutable Java runtime image')
        release = f'{REMOTE_ROOT}/releases/{sha}/support-merchant-commands'
        with ssh.open_sftp() as sftp:
            for path in (f'{REMOTE_ROOT}/releases/{sha}', release):
                try:
                    sftp.mkdir(path, mode=0o700)
                except IOError:
                    sftp.stat(path)
        images = {name: build_image(ssh, name, release, base, sha)
                  for name in SERVICES}
        for name, image in images.items():
            compose['services'][name]['image'] = image
            compose['services'][name]['pull_policy'] = 'never'
        append_env(compose['services']['support'], identity_environment['supportCaller'])
        append_env(compose['services']['identity'], identity_environment['identityReceiver'])
        append_env(compose['services']['support'], merchant_environment['supportCaller'])
        append_env(compose['services']['merchant'], merchant_environment['merchantReceiver'])
        append_env(compose['services']['support'], related_environment['supportCaller'])
        append_env(compose['services']['trade'], related_environment['tradeReceiver'])
        append_env(compose['services']['finance'], related_environment['financeReceiver'])
        with ssh.open_sftp() as sftp, \
                sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        previous = {name: evidence[name]['release'] for name in SERVICES}
        try:
            deploy_current(ssh, release)
            consumer_regression = verify_consumer_read(ssh)
            merchant_regression = verify_merchant_read(ssh)
            result = verify_commands(ssh)

            rollback_previous(ssh, previous)
            old_support = actual_openapi(ssh, 'support')
            old_trade = actual_openapi(ssh, 'trade')
            old_finance = actual_openapi(ssh, 'finance')
            old_support_paths = old_support.get('paths', {})
            if old_support_paths.get(
                    '/v1/merchant/customer-service/tickets', {}).get('post') is not None \
                    or old_support_paths.get(
                        '/v1/merchant/customer-service/tickets/{id}/messages') is not None \
                    or '/internal/v1/support/merchant-trade-context' in old_trade.get('paths', {}) \
                    or '/internal/v1/support/merchant-refund-context' in old_finance.get('paths', {}):
                raise RuntimeError('Previous merchant support command surface differs')

            deploy_current(ssh, release)
            restored_support = actual_openapi(ssh, 'support')
            restored_trade = actual_openapi(ssh, 'trade')
            restored_finance = actual_openapi(ssh, 'finance')
            paths = restored_support.get('paths', {})
            message_path = '/v1/merchant/customer-service/tickets/{id}/messages'
            if paths.get('/v1/merchant/customer-service/tickets', {}).get(
                    'post', {}).get('operationId') != 'createMerchantCustomerServiceTicket' \
                    or paths.get(message_path, {}).get(
                        'get', {}).get('operationId') != 'listMerchantCustomerServiceMessages' \
                    or paths.get(message_path, {}).get(
                        'post', {}).get('operationId') != 'replyMerchantCustomerServiceTicket' \
                    or restored_trade.get('paths', {}).get(
                        '/internal/v1/support/merchant-trade-context', {}).get(
                        'post', {}).get('operationId') != 'resolveMerchantSupportTradeContext' \
                    or restored_finance.get('paths', {}).get(
                        '/internal/v1/support/merchant-refund-context', {}).get(
                        'post', {}).get('operationId') != 'resolveMerchantSupportRefundContext':
                raise RuntimeError('Current merchant support command surfaces were not restored')

            for service in SERVICES:
                host = json.loads(capture(
                    ssh, f"docker inspect roamly-cloud-{service}-1 "
                         "--format '{{json .HostConfig}}'"))
                if not host['ReadonlyRootfs'] or host['PortBindings']:
                    raise RuntimeError(service + ' container isolation differs')
                logs = capture(
                    ssh, f'docker logs --since 180m --tail 3200 '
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
                rollback_previous(ssh, previous)
            except Exception:
                pass
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = [*consumer_regression['checks'], *merchant_regression['checks'],
                  *result['checks'],
                  'trade finance support previous rollback and current restore',
                  'read-only roots bounded logs and only Gateway port published']
        not_verified = [
            'successful initial attachment binding before attachment-upload migration',
            'attachment upload delete and content download',
            'administrator workbench', 'tag and transfer writes',
            'SLA scheduled tasks', 'process kill', 'power failure',
            'multi-instance contention', 'TLS']
        delivery = {
            'gitSha': sha, 'imageIds': images, 'release': release,
            'verifiedAt': verified_at, 'checks': checks, 'allPassed': True,
            'databaseMigrations': {'trade': 'V5', 'finance': 'V8', 'support': 'V2'},
            'fixtureRows': result['fixtureRows'],
            'merchantTicketCreateImplemented': True,
            'merchantTicketCreateVerified': True,
            'merchantMessageCursorImplemented': True,
            'merchantMessageCursorVerified': True,
            'merchantReplyImplemented': True,
            'merchantReplyVerified': True,
            'merchantTradeContextAuthorityVerified': True,
            'merchantFinanceContextAuthorityVerified': True,
            'sameOrderChainVerified': True,
            'replyTransactionRollbackVerified': True,
            'tradeFinanceOutageVerified': True,
            'crossVersionRollbackVerified': True,
            'credentialsExposed': False, 'publishedPorts': [18080],
            'notVerified': not_verified}

        support_documented = json.loads((
            ROOT / 'docs/verification/support-deployment.json').read_text(
                encoding='utf-8'))
        support_current = {**evidence['support'], **support_documented}
        support_current.update({
            'gitSha': sha, 'imageId': images['support'], 'release': release,
            'verifiedAt': verified_at, 'databaseMigration': 'V2',
            'merchantTicketCreateImplemented': True,
            'merchantTicketCreateVerified': True,
            'merchantMessageCursorImplemented': True,
            'merchantMessageCursorVerified': True,
            'merchantReplyImplemented': True,
            'merchantReplyVerified': True,
            'latestVerificationEvidence':
                'docs/verification/support-merchant-commands.json',
            'deployedOpenApiVerified': True, 'rollbackVerified': True,
            'readOnlyRootFilesystem': True, 'publishedPorts': [18080],
            'checks': checks,
            'notImplemented': [
                'attachment commands and content', 'administrator workbench',
                'tag and transfer writes', 'SLA tasks'],
            'notVerified': not_verified})
        trade_current = dict(evidence['trade'])
        trade_current.update({
            'gitSha': sha, 'imageId': images['trade'], 'release': release,
            'verifiedAt': verified_at,
            'merchantSupportContextAuthorityImplemented': True,
            'merchantSupportContextAuthorityVerified': True,
            'latestSupportEvidence':
                'docs/verification/support-merchant-commands.json'})
        finance_current = dict(evidence['finance'])
        finance_current.update({
            'gitSha': sha, 'imageId': images['finance'], 'release': release,
            'verifiedAt': verified_at,
            'merchantSupportContextAuthorityImplemented': True,
            'merchantSupportContextAuthorityVerified': True,
            'latestSupportEvidence':
                'docs/verification/support-merchant-commands.json'})
        with ssh.open_sftp() as sftp:
            for name, value in (
                    ('support-verified.json', support_current),
                    ('trade-verified.json', trade_current),
                    ('finance-verified.json', finance_current)):
                with sftp.open(REMOTE_ROOT + '/' + name, 'w') as stream:
                    stream.write(json.dumps(value, ensure_ascii=False, indent=2))
        for path, value in (
                ('docs/verification/support-deployment.json', support_current),
                ('docs/verification/trade-deployment.json', trade_current),
                ('docs/verification/finance-deployment.json', finance_current),
                ('docs/verification/support-merchant-commands.json', delivery),
                ('docs/openapi/support-deployed.json', restored_support),
                ('docs/openapi/trade-deployed.json', restored_trade),
                ('docs/openapi/finance-deployed.json', restored_finance)):
            (ROOT / path).write_text(
                json.dumps(value, ensure_ascii=False, indent=2) + '\n',
                encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && '
                     'docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks),
                          'imageIds': images}, indent=2))


if __name__ == '__main__':
    main()
