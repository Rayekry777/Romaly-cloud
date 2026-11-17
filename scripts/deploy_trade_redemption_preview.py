"""Deploy and verify merchant code-redemption preview on the authorized VM."""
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
from trade_redemption_env import ensure_trade_redemption_env
from verify_trade_redemption_preview import verify
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
PRODUCT_JAR = ROOT / 'roamly-product/target/roamly-product-1.0.0-SNAPSHOT.jar'
TRADE_JAR = ROOT / 'roamly-trade/target/roamly-trade-1.0.0-SNAPSHOT.jar'
SOURCES = ['roamly-api', 'roamly-clients', 'roamly-infrastructure', 'roamly-product',
           'roamly-trade', 'pom.xml', 'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
           'scripts/deploy_trade_redemption_preview.py',
           'scripts/verify_trade_redemption_preview.py', 'scripts/trade_redemption_env.py',
           'scripts/service_identity_keys.py', 'scripts/artifact_integrity.py',
           'scripts/remote.py', 'scripts/vm_tunnel.py']


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=300)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1800:] or 'Remote deployment failed')
    return value


def target(ssh, release, service):
    command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 240 ' + service):
        raise RuntimeError(service + ' deployment failed')


def actual_openapi(ssh, service):
    with forward(ssh, container_ip(ssh, f'roamly-cloud-{service}-1'), 8080) as port:
        with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
            return json.loads(response.read())


def env_files(service):
    values = service.get('env_file', [])
    return [values] if isinstance(values, str) else list(values)


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit redemption preview sources and deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-product,roamly-trade',
                    '-am', 'clean', 'package', '-DskipTests'], cwd=ROOT, check=True)
    shared = [ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar']
    require_embedded_dependencies(PRODUCT_JAR, shared)
    require_embedded_dependencies(TRADE_JAR, shared)
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        with ssh.open_sftp() as sftp:
            evidence = {}
            composes = {}
            for service in ('merchant', 'product', 'trade', 'gateway'):
                with sftp.open(f'{REMOTE_ROOT}/{service}-verified.json') as stream:
                    evidence[service] = json.loads(stream.read())
                if service != 'gateway':
                    with sftp.open(evidence[service]['release'] + '/compose.yaml') as stream:
                        composes[service] = yaml.safe_load(stream.read())
            compose = composes['trade']
            compose['services']['merchant'] = composes['merchant']['services']['merchant']
            compose['services']['product'] = composes['product']['services']['product']

        receiver, caller, old_receivers, credentials = ensure_trade_redemption_env(
            ssh, compose['services']['merchant'])
        release = f'{REMOTE_ROOT}/releases/{sha}/redemption-preview'
        directories = (f'{REMOTE_ROOT}/releases/{sha}', release,
                       release + '/product', release + '/trade')
        with ssh.open_sftp() as sftp:
            for directory in directories:
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            for jar, service in ((PRODUCT_JAR, 'product'), (TRADE_JAR, 'trade')):
                directory = release + '/' + service
                sftp.put(str(jar), directory + '/application.jar')
                sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), directory + '/Dockerfile')
                sftp.put(str(ROOT / '.runtime/Healthcheck.class'), directory + '/Healthcheck.class')

        base = evidence['gateway']['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
            raise RuntimeError('Invalid immutable Java runtime image')
        images = {}
        for service in ('product', 'trade'):
            directory = release + '/' + service
            if execute(ssh, f'cd {directory} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} '
                       f'--label org.opencontainers.image.revision={sha} -t roamly-{service}:{sha} .'):
                raise RuntimeError(service + ' image build failed')
            image = capture(ssh, f"docker image inspect roamly-{service}:{sha} --format '{{{{.Id}}}}'")
            if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
                raise RuntimeError('Invalid ' + service + ' image ID')
            images[service] = image

        for service in ('merchant', 'product', 'trade'):
            compose['services'][service]['pull_policy'] = 'never'
        compose['services']['merchant']['image'] = evidence['merchant']['imageId']
        compose['services']['product']['image'] = images['product']
        compose['services']['trade']['image'] = images['trade']
        compose['services']['merchant']['env_file'] = [value for value in env_files(
            compose['services']['merchant']) if value not in old_receivers] + [receiver]
        compose['services']['trade']['env_file'] = [value for value in env_files(
            compose['services']['trade']) if '/trade-redemption/' not in str(value)] + [caller]
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        previous = {service: evidence[service]['release'] for service in ('merchant', 'product', 'trade')}
        try:
            command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet && ' + command
                       + ' up -d --no-deps --wait --wait-timeout 240 merchant product trade'):
                raise RuntimeError('Redemption preview deployment failed readiness')
            time.sleep(5)
            result = verify(ssh)

            for service in ('trade', 'product', 'merchant'):
                target(ssh, previous[service], service)
            previous_trade = actual_openapi(ssh, 'trade').get('paths', {})
            previous_product = actual_openapi(ssh, 'product').get('paths', {})
            if '/v1/merchant/redemptions/previews/by-code' in previous_trade \
                    or '/internal/v1/products/{productId}/redemption-snapshot' in previous_product:
                raise RuntimeError('Previous release unexpectedly exposes redemption preview')
            for service in ('merchant', 'product', 'trade'):
                target(ssh, release, service)
            time.sleep(5)
            restored_trade = actual_openapi(ssh, 'trade')
            restored_product = actual_openapi(ssh, 'product')
            if '/v1/merchant/redemptions/previews/by-code' not in restored_trade.get('paths', {}) \
                    or '/internal/v1/products/{productId}/redemption-snapshot' not in restored_product.get('paths', {}):
                raise RuntimeError('Current redemption routes were not restored')
            for service in ('merchant', 'product', 'trade'):
                host = json.loads(capture(ssh, "docker inspect roamly-cloud-" + service
                    + "-1 --format '{{json .HostConfig}}'"))
                if not host['ReadonlyRootfs'] or host['PortBindings']:
                    raise RuntimeError(service + ' container isolation differs')
                logs = capture(ssh, 'docker logs --since 60m --tail 1600 roamly-cloud-'
                               + service + '-1 2>&1')
                if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
                    raise RuntimeError(service + ' bounded log security check failed')
            published = [line for line in capture(ssh,
                "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
                    or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            for service in ('merchant', 'product', 'trade'):
                try:
                    target(ssh, previous[service], service)
                except Exception:
                    pass
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = result['checks'] + ['previous merchant/product/trade rollback and current restore',
            'read-only roots, bounded logs and only Gateway port published']
        delivery = {'gitSha': sha, 'verifiedAt': verified_at, 'checks': checks, 'allPassed': True,
            'merchantImageId': evidence['merchant']['imageId'], 'productImageId': images['product'],
            'tradeImageId': images['trade'], 'release': release, 'credentialPath': credentials,
            'databaseMigrations': {'merchant': 'V4', 'product': 'V2', 'trade': 'V3'},
            'fixtureRows': result['fixtureRows'], 'deployedOpenApiVerified': True,
            'merchantAuthorityVerified': True, 'productPresentationVerified': True,
            'redisPreviewTtlVerified': True, 'readOnlyPreviewVerified': True,
            'dependencyOutagesVerified': True, 'rollbackVerified': True,
            'credentialsExposed': False, 'publishedPorts': [18080],
            'notVerified': ['QR token preview', 'redemption confirmation', 'multi-use decrement',
                            'redemption ledger', 'reversal', 'process kill', 'power failure', 'TLS']}
        updates = {
            'merchant': {'release': release, 'redemptionSessionTrusted': True,
                         'redemptionTrustConfigGitSha': sha},
            'product': {'gitSha': sha, 'imageId': images['product'], 'release': release,
                        'redemptionSnapshotImplemented': True, 'redemptionSnapshotVerified': True},
            'trade': {'gitSha': sha, 'imageId': images['trade'], 'release': release,
                      'codeRedemptionPreviewImplemented': True,
                      'codeRedemptionPreviewVerified': True, 'fullTradeDomainImplemented': False}}
        with ssh.open_sftp() as sftp:
            for service, values in updates.items():
                current = evidence[service]
                current.update(values)
                with sftp.open(f'{REMOTE_ROOT}/{service}-verified.json', 'w') as stream:
                    stream.write(json.dumps(current, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/trade-redemption-preview.json').write_text(
            json.dumps(delivery, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/trade-deployed.json').write_text(
            json.dumps(restored_trade, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/product-deployed.json').write_text(
            json.dumps(restored_product, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks),
                          'productImageId': images['product'],
                          'tradeImageId': images['trade']}, indent=2))


if __name__ == '__main__':
    main()
