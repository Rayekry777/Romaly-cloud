"""Deploy and verify merchant support ticket list/detail slices."""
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
from support_merchant_env import ensure_support_merchant_env
from verify_support_consumer_read import verify as verify_regression
from verify_support_merchant_read import verify as verify_merchant


ROOT = Path(__file__).resolve().parents[1]
SERVICES = ('merchant', 'support')
JARS = {name: ROOT / f'roamly-{name}/target/roamly-{name}-1.0.0-SNAPSHOT.jar'
        for name in SERVICES}
SOURCES = [
    'roamly-api', 'roamly-infrastructure', 'roamly-clients',
    'roamly-merchant', 'roamly-support', 'pom.xml',
    'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
    'scripts/deploy_support_merchant_read.py',
    'scripts/verify_support_merchant_read.py',
    'scripts/verify_support_consumer_read.py',
    'scripts/support_merchant_env.py', 'scripts/service_identity_keys.py',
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
    """Deploy merchant before support so the expanded authority is always available."""
    command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    if execute(ssh, command + ' config --quiet'):
        raise RuntimeError('Support merchant compose validation failed')
    target(ssh, release, 'merchant')
    wait_for_discovery(ssh, ('merchant',))
    target(ssh, release, 'support')
    wait_for_discovery(ssh, ('support',))


def rollback_previous(ssh, releases):
    """Rollback support before merchant to avoid exposing a new caller to an old contract."""
    target(ssh, releases['support'], 'support')
    wait_for_discovery(ssh, ('support',))
    target(ssh, releases['merchant'], 'merchant')
    wait_for_discovery(ssh, ('merchant',))


def main():
    sha = subprocess.check_output(
        ['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(
            ['git', 'status', '--porcelain', '--', *SOURCES],
            cwd=ROOT, text=True).strip():
        raise SystemExit('Commit support merchant deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([
        maven, '--no-transfer-progress', '-pl',
        'roamly-merchant,roamly-support', '-am',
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
        environment = ensure_support_merchant_env(ssh)
        evidence = {}
        composes = {}
        with ssh.open_sftp() as sftp:
            for name in (*SERVICES, 'gateway'):
                with sftp.open(f'{REMOTE_ROOT}/{name}-verified.json') as stream:
                    evidence[name] = json.loads(stream.read())
                if name in SERVICES:
                    with sftp.open(evidence[name]['release'] + '/compose.yaml') as stream:
                        composes[name] = yaml.safe_load(stream.read())
        compose = composes['support']
        compose['services']['merchant'] = composes['merchant']['services']['merchant']
        compose['services']['support'] = composes['support']['services']['support']

        base = evidence['gateway']['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
            raise RuntimeError('Invalid immutable Java runtime image')
        release = f'{REMOTE_ROOT}/releases/{sha}/support-merchant-read'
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
        append_env(compose['services']['merchant'], environment['merchantReceiver'])
        append_env(compose['services']['support'], environment['supportCaller'])
        with ssh.open_sftp() as sftp, \
                sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        previous = {name: evidence[name]['release'] for name in SERVICES}
        try:
            deploy_current(ssh, release)
            regression = verify_regression(ssh)
            result = verify_merchant(ssh)

            rollback_previous(ssh, previous)
            old_support = actual_openapi(ssh, 'support')
            if '/v1/merchant/customer-service/tickets' in old_support.get('paths', {}):
                raise RuntimeError('Previous support release exposes merchant read routes')

            deploy_current(ssh, release)
            restored_support = actual_openapi(ssh, 'support')
            restored_merchant = actual_openapi(ssh, 'merchant')
            support_paths = restored_support.get('paths', {})
            if support_paths.get('/v1/merchant/customer-service/tickets', {}).get(
                    'get', {}).get('operationId') != 'listMerchantCustomerServiceTickets' \
                    or support_paths.get(
                        '/v1/merchant/customer-service/tickets/{id}', {}).get(
                        'get', {}).get('operationId') != 'getMerchantCustomerServiceTicket':
                raise RuntimeError('Current merchant support routes were not restored')
            authority = restored_merchant.get('components', {}).get(
                'schemas', {}).get('MerchantAuthority', {}).get('properties', {})
            if 'disabledSource' not in authority or 'shopStatus' not in authority:
                raise RuntimeError('Current merchant authority contract was not restored')

            for service in SERVICES:
                host = json.loads(capture(
                    ssh, f"docker inspect roamly-cloud-{service}-1 "
                         "--format '{{json .HostConfig}}'"))
                if not host['ReadonlyRootfs'] or host['PortBindings']:
                    raise RuntimeError(service + ' container isolation differs')
                logs = capture(
                    ssh, f'docker logs --since 120m --tail 2800 '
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
        checks = [*regression['checks'], *result['checks'],
                  'previous merchant and support rollback then current restore',
                  'read-only roots bounded logs and only Gateway port published']
        not_verified = [
            'merchant ticket create message cursor reply and attachment commands',
            'administrator workbench', 'attachment upload and content download',
            'tag and transfer writes', 'SLA scheduled tasks', 'process kill',
            'power failure', 'multi-instance contention', 'TLS']
        delivery = {
            'gitSha': sha, 'imageIds': images, 'release': release,
            'verifiedAt': verified_at, 'checks': checks, 'allPassed': True,
            'databaseMigrations': {'merchant': 'V4', 'support': 'V2'},
            'fixtureRows': result['fixtureRows'],
            'merchantTicketReadImplemented': True,
            'merchantTicketReadVerified': True,
            'sameShopAccountIsolationVerified': True,
            'merchantOperatingGateVerified': True,
            'dependencyOutageVerified': True,
            'crossVersionRollbackVerified': True,
            'deployedOpenApiVerified': True,
            'credentialsExposed': False, 'publishedPorts': [18080],
            'notVerified': not_verified}

        support_documented = json.loads((
            ROOT / 'docs/verification/support-deployment.json').read_text(
                encoding='utf-8'))
        support_current = {**evidence['support'], **support_documented}
        support_current.update({
            'gitSha': sha, 'imageId': images['support'], 'release': release,
            'verifiedAt': verified_at, 'databaseMigration': 'V2',
            'merchantTicketReadImplemented': True,
            'merchantTicketReadVerified': True,
            'merchantSessionIdentityKeyId': 'support-merchant-session-v1',
            'latestVerificationEvidence':
                'docs/verification/support-merchant-read.json',
            'deployedOpenApiVerified': True, 'rollbackVerified': True,
            'readOnlyRootFilesystem': True, 'publishedPorts': [18080],
            'checks': checks,
            'notImplemented': [
                'merchant ticket create message cursor reply and attachment commands',
                'administrator workbench', 'attachment commands and content',
                'tag and transfer writes', 'SLA tasks'],
            'notVerified': not_verified})
        merchant_documented = json.loads((
            ROOT / 'docs/verification/merchant-deployment.json').read_text(
                encoding='utf-8'))
        merchant_current = {**evidence['merchant'], **merchant_documented}
        merchant_current.update({
            'gitSha': sha, 'imageId': images['merchant'], 'release': release,
            'verifiedAt': verified_at,
            'merchantAuthorityOperatingFieldsImplemented': True,
            'merchantAuthorityOperatingFieldsVerified': True,
            'supportSessionIdentityKeyId': 'support-merchant-session-v1',
            'latestSupportEvidence':
                'docs/verification/support-merchant-read.json',
            'deployedOpenApiVerified': True, 'rollbackVerified': True})
        with ssh.open_sftp() as sftp:
            for name, value in (('support-verified.json', support_current),
                                ('merchant-verified.json', merchant_current)):
                with sftp.open(REMOTE_ROOT + '/' + name, 'w') as stream:
                    stream.write(json.dumps(value, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/support-deployment.json').write_text(
            json.dumps(support_current, ensure_ascii=False, indent=2) + '\n',
            encoding='utf-8')
        (ROOT / 'docs/verification/merchant-deployment.json').write_text(
            json.dumps(merchant_current, ensure_ascii=False, indent=2) + '\n',
            encoding='utf-8')
        (ROOT / 'docs/verification/support-merchant-read.json').write_text(
            json.dumps(delivery, ensure_ascii=False, indent=2) + '\n',
            encoding='utf-8')
        (ROOT / 'docs/openapi/support-deployed.json').write_text(
            json.dumps(restored_support, ensure_ascii=False, indent=2) + '\n',
            encoding='utf-8')
        (ROOT / 'docs/openapi/merchant-deployed.json').write_text(
            json.dumps(restored_merchant, ensure_ascii=False, indent=2) + '\n',
            encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && '
                     'docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks),
                          'imageIds': images}, indent=2))


if __name__ == '__main__':
    main()
