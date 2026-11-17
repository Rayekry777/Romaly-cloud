"""Deploy product draft deletion, verify it, roll back, and restore verified images."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess
import urllib.request

import yaml

from artifact_integrity import require_embedded_dependencies
from product_merchant_env import ensure_product_merchant_env
from product_media_write_env import ensure_product_media_write_env
from product_trade_env import ensure_product_trade_env
from remote import connect, execute, REMOTE_ROOT
from rocketmq_security import ensure_security, SECURITY
from verify_product_delete import verify
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
PRODUCT_JAR = ROOT / 'roamly-product/target/roamly-product-1.0.0-SNAPSHOT.jar'
PLATFORM_JAR = ROOT / 'roamly-platform/target/roamly-platform-1.0.0-SNAPSHOT.jar'
TRADE_JAR = ROOT / 'roamly-trade/target/roamly-trade-1.0.0-SNAPSHOT.jar'
SOURCES = ['roamly-product', 'roamly-platform', 'roamly-clients', 'roamly-api',
           'roamly-infrastructure', 'pom.xml', 'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
           'scripts/deploy_product_delete.py', 'scripts/verify_product_delete.py',
           'scripts/product_trade_env.py', 'scripts/merchant_trade_env.py',
           'scripts/product_media_write_env.py', 'scripts/product_media_env.py',
           'scripts/product_merchant_env.py', 'scripts/product_shop_env.py',
           'scripts/content_shop_env.py', 'scripts/service_identity_keys.py',
           'scripts/rocketmq_security.py', 'scripts/artifact_integrity.py', 'scripts/vm_tunnel.py']


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=240)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1800:] or 'Remote deployment command failed')
    return value


def openapi(ssh, container):
    with forward(ssh, container_ip(ssh, container), 8080) as port:
        with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
            return json.loads(response.read())


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES], cwd=ROOT, text=True).strip():
        raise SystemExit('Commit product deletion sources and deployment tooling before deployment')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-platform,roamly-product,roamly-trade',
                    '-am', 'clean', 'package', '-DskipTests'], cwd=ROOT, check=True)
    common_dependencies = [ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
        ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar']
    client_dependency = ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar'
    require_embedded_dependencies(PLATFORM_JAR, common_dependencies + [client_dependency])
    require_embedded_dependencies(PRODUCT_JAR, common_dependencies + [client_dependency])
    require_embedded_dependencies(TRADE_JAR, common_dependencies)
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        merchant_receiver, merchant_caller, shop_caller, merchant_credentials = \
            ensure_product_merchant_env(ssh)
        media_receiver, media_caller, media_credentials, _ = ensure_product_media_write_env(ssh)
        trade_receiver, product_trade_caller, _, trade_credentials = ensure_product_trade_env(ssh)
        ensure_security(ssh)
        with ssh.open_sftp() as sftp:
            product_evidence = json.loads(sftp.open(REMOTE_ROOT + '/product-verified.json').read())
            platform_evidence = json.loads(sftp.open(REMOTE_ROOT + '/platform-verified.json').read())
            merchant_evidence = json.loads(sftp.open(REMOTE_ROOT + '/merchant-verified.json').read())
            trade_evidence = json.loads(sftp.open(REMOTE_ROOT + '/trade-verified.json').read())
            old_product_release = product_evidence['release']
            old_platform_release = platform_evidence['release']
            old_merchant_release = merchant_evidence['release']
            old_trade_release = trade_evidence['release']
            compose = yaml.safe_load(sftp.open(old_product_release + '/compose.yaml').read())
            trade_compose = yaml.safe_load(sftp.open(old_trade_release + '/compose.yaml').read())
            compose['services']['trade'] = trade_compose['services']['trade']
            product_release = f'{REMOTE_ROOT}/releases/{sha}/product'
            platform_release = f'{REMOTE_ROOT}/releases/{sha}/platform'
            merchant_release = f'{REMOTE_ROOT}/releases/{sha}/merchant'
            trade_release = f'{REMOTE_ROOT}/releases/{sha}/trade'
            for directory in (f'{REMOTE_ROOT}/releases/{sha}', product_release, platform_release,
                              merchant_release, trade_release):
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            for jar, release in ((PRODUCT_JAR, product_release), (PLATFORM_JAR, platform_release),
                                 (TRADE_JAR, trade_release)):
                sftp.put(str(jar), release + '/application.jar')
                sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), release + '/Dockerfile')
                sftp.put(str(ROOT / '.runtime/Healthcheck.class'), release + '/Healthcheck.class')
            gateway = json.loads(sftp.open(REMOTE_ROOT + '/gateway-verified.json').read())
        base = gateway['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
            raise RuntimeError('Invalid immutable Java runtime image')
        images = {}
        for service, release in (('product', product_release), ('platform', platform_release),
                                 ('trade', trade_release)):
            if execute(ssh, f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} '
                       f'--label org.opencontainers.image.revision={sha} -t roamly-{service}:{sha} .'):
                raise RuntimeError(f'{service} image build failed')
            images[service] = capture(ssh, f"docker image inspect roamly-{service}:{sha} --format '{{{{.Id}}}}'")
            if not re.fullmatch(r'sha256:[a-f0-9]{64}', images[service]):
                raise RuntimeError(f'Invalid {service} image ID')

        compose['services']['product']['image'] = images['product']
        product_env = [value for value in compose['services']['product']['env_file']
                       if '/product-shop/product-shop-' not in value
                       and '/product-merchant/product-merchant-' not in value
                       and value != SECURITY + '/product-audit.env']
        product_env.extend([shop_caller, merchant_caller, SECURITY + '/product-audit.env'])
        product_env = [value for value in product_env if '/product-trade/product-' not in value
                       and '/product-media/product-media-' not in value]
        product_env.extend([product_trade_caller, media_caller])
        compose['services']['product']['env_file'] = product_env
        merchant_env = [value for value in compose['services']['merchant']['env_file']
                        if '/product-shop/merchant-' not in value
                        and '/product-merchant/merchant-' not in value]
        merchant_env.append(merchant_receiver)
        compose['services']['merchant']['env_file'] = merchant_env
        compose['services']['platform']['image'] = images['platform']
        platform_env = [value for value in compose['services']['platform']['env_file']
                        if value not in {SECURITY + '/platform-audit.env',
                                         SECURITY + '/platform-dead-letter.env'}
                        and '/product-media/platform-' not in value]
        platform_env.extend([SECURITY + '/platform-audit.env', SECURITY + '/platform-dead-letter.env',
                             media_receiver])
        compose['services']['platform']['env_file'] = platform_env
        compose['services']['trade']['image'] = images['trade']
        trade_env = [value for value in compose['services']['trade']['env_file']
                     if '/merchant-trade/trade-' not in value and '/product-trade/trade-' not in value]
        trade_env.append(trade_receiver)
        compose['services']['trade']['env_file'] = trade_env
        compose_text = yaml.safe_dump(compose, sort_keys=False)
        with ssh.open_sftp() as sftp:
            for release in (product_release, platform_release, merchant_release, trade_release):
                with sftp.open(release + '/compose.yaml', 'w') as stream:
                    stream.write(compose_text)

        current = f'cd {product_release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
        old_product = f'cd {old_product_release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
        old_platform = f'cd {old_platform_release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
        old_merchant = f'cd {old_merchant_release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
        old_trade = f'cd {old_trade_release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
        try:
            if execute(ssh, current + ' config --quiet && ' + current
                       + ' up -d --no-deps --wait --wait-timeout 180 trade platform product'):
                raise RuntimeError('Trade/product/platform deployment failed readiness')
            result = verify(ssh, product_release)
            if execute(ssh, old_platform + ' up -d --no-deps --wait --wait-timeout 180 platform') \
                    or execute(ssh, old_product + ' up -d --no-deps --wait --wait-timeout 180 product'):
                raise RuntimeError('Previous product/platform rollback failed')
            if execute(ssh, old_trade + ' up -d --no-deps --wait --wait-timeout 180 trade'):
                raise RuntimeError('Previous trade rollback failed')
            delete_path = '/v1/merchant/voucher-products/{productId}'
            if 'delete' in openapi(ssh, 'roamly-cloud-product-1')['paths'].get(delete_path, {}):
                raise RuntimeError('Previous release unexpectedly exposes delete route')
            order_path = '/internal/v1/products/{productId}/order-existence'
            if order_path in openapi(ssh, 'roamly-cloud-trade-1')['paths']:
                raise RuntimeError('Previous trade unexpectedly exposes product-order route')
            if execute(ssh, current + ' up -d --no-deps --wait --wait-timeout 180 trade platform product'):
                raise RuntimeError('Current trade/product/platform restore failed')
            restored = openapi(ssh, 'roamly-cloud-product-1')['paths']
            if 'delete' not in restored.get(delete_path, {}):
                raise RuntimeError('Current delete route was not restored')
            if order_path not in openapi(ssh, 'roamly-cloud-trade-1')['paths']:
                raise RuntimeError('Current product-order route was not restored')
            for service in ('merchant', 'product', 'platform', 'trade'):
                actual = capture(ssh, f"docker inspect roamly-cloud-{service}-1 --format '{{{{.Image}}}}'")
                expected = merchant_evidence['imageId'] if service == 'merchant' else images[service]
                if actual != expected:
                    raise RuntimeError(f'Current {service} image was not restored')
                host = json.loads(capture(ssh,
                    f"docker inspect roamly-cloud-{service}-1 --format '{{{{json .HostConfig}}}}'"))
                if not host['ReadonlyRootfs'] or host['PortBindings']:
                    raise RuntimeError(f'{service} container isolation differs')
                logs = capture(ssh, f'docker logs --since 30m --tail 900 roamly-cloud-{service}-1 2>&1')
                if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
                    raise RuntimeError(f'{service} bounded log security check failed')
            published = [line for line in capture(ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                         if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
                    or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            execute(ssh, 'docker unpause roamly-cloud-platform-1 >/dev/null 2>&1 || true')
            execute(ssh, 'docker unpause roamly-cloud-merchant-1 >/dev/null 2>&1 || true')
            execute(ssh, old_merchant + ' up -d --no-deps --wait --wait-timeout 180 merchant')
            execute(ssh, old_platform + ' up -d --no-deps --wait --wait-timeout 180 platform')
            execute(ssh, old_product + ' up -d --no-deps --wait --wait-timeout 180 product')
            execute(ssh, old_trade + ' up -d --no-deps --wait --wait-timeout 180 trade')
            raise

        now = datetime.now(timezone.utc).isoformat()
        checks = result['checks'] + ['previous product/trade/platform rollback and current restore',
            'read-only roots, bounded logs and only Gateway port published']
        evidence = {'gitSha': sha, 'verifiedAt': now, 'checks': checks, 'allPassed': True,
            'productImageId': images['product'], 'platformImageId': images['platform'],
            'tradeImageId': images['trade'],
            'merchantImageId': merchant_evidence['imageId'],
            'productRelease': product_release, 'platformRelease': platform_release,
            'merchantRelease': merchant_release, 'credentialPath': merchant_credentials,
            'tradeRelease': trade_release, 'tradeCredentialPath': trade_credentials,
            'mediaCredentialPath': media_credentials,
            'databaseMigration': {'merchant': 'V4', 'product': 'V2', 'trade': 'V2', 'platform': 'V6'},
            'createdFixtureCount': result['productCount'], 'createdOrderCount': result['orderCount'],
            'auditEventCount': result['eventCount'], 'deployedOpenApiVerified': True,
            'tradeFailClosedVerified': True, 'platformPrepareFailClosedVerified': True,
            'platformInboxVerified': True, 'rollbackVerified': True,
            'credentialsExposed': False, 'publishedPorts': [18080],
            'notVerified': ['media commit response loss on VM', 'power failure',
                            'multi-broker failover', 'TLS']}
        product_evidence.update({'gitSha': sha, 'imageId': images['product'], 'release': product_release,
            'verifiedAt': now, 'merchantProductDraftDeleteImplemented': True,
            'merchantProductDraftDeleteVerified': True})
        platform_evidence.update({'gitSha': sha, 'imageId': images['platform'], 'release': platform_release,
            'verifiedAt': now, 'productDraftDeleteAuditImplemented': True,
            'productDraftDeleteAuditVerified': True})
        trade_evidence.update({'gitSha': sha, 'imageId': images['trade'], 'release': trade_release,
            'verifiedAt': now, 'productOrderExistenceImplemented': True,
            'productOrderExistenceVerified': True})
        merchant_evidence.update({'release': merchant_release,
            'productMerchantSessionTrustConfigGitSha': sha,
            'productMerchantSessionImplemented': True,
            'productMerchantSessionVerified': True})
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + '/product-verified.json', 'w') as stream:
                stream.write(json.dumps(product_evidence, ensure_ascii=False, indent=2))
            with sftp.open(REMOTE_ROOT + '/platform-verified.json', 'w') as stream:
                stream.write(json.dumps(platform_evidence, ensure_ascii=False, indent=2))
            with sftp.open(REMOTE_ROOT + '/merchant-verified.json', 'w') as stream:
                stream.write(json.dumps(merchant_evidence, ensure_ascii=False, indent=2))
            with sftp.open(REMOTE_ROOT + '/trade-verified.json', 'w') as stream:
                stream.write(json.dumps(trade_evidence, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/product-delete.json').write_text(
            json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/product-deployed.json').write_text(
            json.dumps(result['productOpenapi'], ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/platform-deployed.json').write_text(
            json.dumps(result['platformOpenapi'], ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/trade-deployed.json').write_text(
            json.dumps(result['tradeOpenapi'], ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        print(json.dumps({'gitSha': sha, 'checks': len(checks),
            'productImageId': images['product'], 'platformImageId': images['platform'],
            'tradeImageId': images['trade']}, indent=2))


if __name__ == '__main__':
    main()
