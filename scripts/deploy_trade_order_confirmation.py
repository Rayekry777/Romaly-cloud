"""Deploy and verify trade order confirmation with isolated authority credentials."""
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
from trade_order_confirmation_env import ensure_trade_order_confirmation_env
from verify_trade_order_confirmation import verify
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
MERCHANT_JAR = ROOT / 'roamly-merchant/target/roamly-merchant-1.0.0-SNAPSHOT.jar'
TRADE_JAR = ROOT / 'roamly-trade/target/roamly-trade-1.0.0-SNAPSHOT.jar'
SOURCES = ['roamly-api', 'roamly-clients', 'roamly-infrastructure', 'roamly-merchant',
           'roamly-trade', 'pom.xml', 'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
           'scripts/deploy_trade_order_confirmation.py',
           'scripts/verify_trade_order_confirmation.py',
           'scripts/trade_order_confirmation_env.py', 'scripts/trade_product_env.py',
           'scripts/service_identity_keys.py', 'scripts/artifact_integrity.py',
           'scripts/vm_tunnel.py']


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=300)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1800:] or 'Remote deployment command failed')
    return value


def actual_openapi(ssh, container):
    with forward(ssh, container_ip(ssh, container), 8080) as port:
        with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
            return json.loads(response.read())


def target(ssh, release, service):
    command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 180 ' + service):
        raise RuntimeError(service + ' deployment failed')


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit order confirmation sources and deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-merchant,roamly-trade',
                    '-am', 'clean', 'package', '-DskipTests'], cwd=ROOT, check=True)
    shared = [ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar']
    require_embedded_dependencies(MERCHANT_JAR, shared)
    require_embedded_dependencies(TRADE_JAR, shared)
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        identities = ensure_trade_order_confirmation_env(ssh)
        with ssh.open_sftp() as sftp:
            evidence = {}
            for service in ('identity', 'merchant', 'product', 'trade', 'gateway'):
                with sftp.open(f'{REMOTE_ROOT}/{service}-verified.json') as stream:
                    evidence[service] = json.loads(stream.read())
            with sftp.open(evidence['product']['release'] + '/compose.yaml') as stream:
                compose = yaml.safe_load(stream.read())
            releases = {service: f'{REMOTE_ROOT}/releases/{sha}/{service}'
                        for service in ('identity', 'merchant', 'trade')}
            for directory in (f'{REMOTE_ROOT}/releases/{sha}', *releases.values()):
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            for jar, service in ((MERCHANT_JAR, 'merchant'), (TRADE_JAR, 'trade')):
                sftp.put(str(jar), releases[service] + '/application.jar')
                sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), releases[service] + '/Dockerfile')
                sftp.put(str(ROOT / '.runtime/Healthcheck.class'), releases[service] + '/Healthcheck.class')

        base = evidence['gateway']['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
            raise RuntimeError('Invalid immutable Java runtime image')
        images = {}
        for service in ('merchant', 'trade'):
            release = releases[service]
            if execute(ssh, f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} '
                       f'--label org.opencontainers.image.revision={sha} -t roamly-{service}:{sha} .'):
                raise RuntimeError(service + ' image build failed')
            image = capture(ssh, f"docker image inspect roamly-{service}:{sha} --format '{{{{.Id}}}}'")
            if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
                raise RuntimeError('Invalid ' + service + ' image ID')
            images[service] = image

        compose['services']['identity']['image'] = evidence['identity']['imageId']
        compose['services']['merchant']['image'] = images['merchant']
        compose['services']['trade']['image'] = images['trade']
        compose['services']['product']['image'] = evidence['product']['imageId']
        for service in ('identity', 'merchant', 'trade', 'product'):
            compose['services'][service]['pull_policy'] = 'never'

        def append_env(service, path, marker):
            current = [value for value in compose['services'][service].get('env_file', [])
                       if marker not in value]
            current.append(path)
            compose['services'][service]['env_file'] = current

        append_env('identity', identities['identityReceiver'], '/trade-order-confirmation/identity-')
        append_env('merchant', identities['merchantReceiver'], '/trade-order-confirmation/merchant-')
        append_env('product', identities['productReceiver'], '/trade-product/product-')
        for caller, marker in ((identities['identityCaller'], '/trade-order-confirmation/trade-identity-'),
                (identities['merchantCaller'], '/trade-order-confirmation/trade-shop-'),
                (identities['productCaller'], '/trade-product/trade-product-')):
            append_env('trade', caller, marker)

        serialized = yaml.safe_dump(compose, sort_keys=False)
        with ssh.open_sftp() as sftp:
            for release in releases.values():
                with sftp.open(release + '/compose.yaml', 'w') as stream:
                    stream.write(serialized)

        current = releases['trade']
        previous = {service: evidence[service]['release'] for service in ('identity', 'merchant', 'trade')}
        try:
            command = f'cd {current} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet && ' + command
                       + ' up -d --no-deps --wait --wait-timeout 180 identity merchant trade'):
                raise RuntimeError('Order confirmation deployment failed readiness')
            result = verify(ssh)

            for service in ('trade', 'merchant', 'identity'):
                target(ssh, previous[service], service)
            if '/v1/voucher-products/{productId}/order-confirmations' \
                    in actual_openapi(ssh, 'roamly-cloud-trade-1').get('paths', {}):
                raise RuntimeError('Previous trade release unexpectedly exposes order confirmation')
            target(ssh, current, 'identity')
            target(ssh, current, 'merchant')
            target(ssh, current, 'trade')
            restored_trade = actual_openapi(ssh, 'roamly-cloud-trade-1')
            restored_merchant = actual_openapi(ssh, 'roamly-cloud-merchant-1')
            if '/v1/voucher-products/{productId}/order-confirmations' not in restored_trade.get('paths', {}) \
                    or '/internal/v1/shops/{shopId}/trade-availability' not in restored_merchant.get('paths', {}):
                raise RuntimeError('Current trade or merchant routes were not restored')
            for service in ('identity', 'merchant', 'trade'):
                host = json.loads(capture(ssh, "docker inspect roamly-cloud-" + service
                    + "-1 --format '{{json .HostConfig}}'"))
                if not host['ReadonlyRootfs'] or host['PortBindings']:
                    raise RuntimeError(service + ' container isolation differs')
                logs = capture(ssh, 'docker logs --since 40m --tail 1000 roamly-cloud-'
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
            for service in ('identity', 'merchant', 'trade'):
                try:
                    target(ssh, previous[service], service)
                except Exception:
                    pass
            raise

        now = datetime.now(timezone.utc).isoformat()
        checks = result['checks'] + ['previous identity/merchant/trade rollback and current restore',
            'read-only roots, bounded logs and only Gateway port published']
        delivery = {'gitSha': sha, 'verifiedAt': now, 'checks': checks, 'allPassed': True,
            'merchantImageId': images['merchant'], 'tradeImageId': images['trade'],
            'merchantRelease': releases['merchant'], 'tradeRelease': releases['trade'],
            'identityRelease': releases['identity'], 'databaseMigrations': {'merchant': 'V4', 'trade': 'V2'},
            'fixtureRows': result['fixtureRows'], 'deployedOpenApiVerified': True,
            'readOnlyConfirmationVerified': True, 'dependencyOutagesVerified': True,
            'rollbackVerified': True, 'credentialsExposed': False, 'publishedPorts': [18080],
            'notVerified': ['formal order creation', 'Seata stock reservation', 'delayed close',
                            'process kill', 'power failure', 'multi-instance concurrent retry', 'TLS']}
        identity_evidence = evidence['identity']
        identity_evidence.update({'release': releases['identity'],
            'tradeConsumerVerificationTrusted': True, 'tradeTrustConfigGitSha': sha})
        merchant_evidence = evidence['merchant']
        merchant_evidence.update({'gitSha': sha, 'imageId': images['merchant'],
            'release': releases['merchant'], 'tradeShopAvailabilityImplemented': True,
            'tradeShopAvailabilityVerified': True, 'tradeShopTrustConfigGitSha': sha})
        trade_evidence = evidence['trade']
        trade_evidence.update({'gitSha': sha, 'imageId': images['trade'],
            'release': releases['trade'], 'orderConfirmationImplemented': True,
            'orderConfirmationVerified': True, 'fullTradeDomainImplemented': False})
        with ssh.open_sftp() as sftp:
            for service, value in (('identity', identity_evidence), ('merchant', merchant_evidence),
                    ('trade', trade_evidence)):
                with sftp.open(f'{REMOTE_ROOT}/{service}-verified.json', 'w') as stream:
                    stream.write(json.dumps(value, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/trade-order-confirmation.json').write_text(
            json.dumps(delivery, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/trade-deployed.json').write_text(
            json.dumps(result['tradeOpenapi'], ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/merchant-deployed.json').write_text(
            json.dumps(result['merchantOpenapi'], ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        print(json.dumps({'gitSha': sha, 'checks': len(checks),
                          'merchantImageId': images['merchant'],
                          'tradeImageId': images['trade']}, indent=2))


if __name__ == '__main__':
    main()
