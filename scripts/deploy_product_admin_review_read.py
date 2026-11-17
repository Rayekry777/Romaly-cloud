"""Deploy administrator voucher-review reads, verify rollback, and restore current images."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess
import time
import urllib.error
import urllib.request

import yaml

from artifact_integrity import require_embedded_dependencies
from product_identity_env import ensure_product_identity_env
from product_media_env import ensure_product_media_env
from product_shop_env import ensure_product_shop_env
from remote import connect, execute, HOST, REMOTE_ROOT
from verify_product_admin_review_read import verify
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
MERCHANT_JAR = ROOT / 'roamly-merchant/target/roamly-merchant-1.0.0-SNAPSHOT.jar'
PRODUCT_JAR = ROOT / 'roamly-product/target/roamly-product-1.0.0-SNAPSHOT.jar'
SOURCES = ['roamly-merchant', 'roamly-product', 'roamly-clients', 'roamly-api',
           'roamly-infrastructure', 'pom.xml', 'deploy/Dockerfile.runtime',
           'deploy/Healthcheck.java', 'scripts/deploy_product_admin_review_read.py',
           'scripts/verify_product_admin_review_read.py', 'scripts/product_identity_env.py',
           'scripts/product_media_env.py', 'scripts/product_shop_env.py',
           'scripts/service_identity_keys.py', 'scripts/artifact_integrity.py',
           'scripts/vm_tunnel.py']


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=240)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1600:] or 'Remote deployment command failed')
    return value


def openapi(ssh, container):
    with forward(ssh, container_ip(ssh, container), 8080) as port:
        with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
            return json.loads(response.read())


def wait_public(path, expected, timeout=90):
    deadline, last = time.monotonic() + timeout, None
    while time.monotonic() < deadline:
        try:
            response = urllib.request.urlopen(f'http://{HOST}:18080/api{path}', timeout=10)
        except urllib.error.HTTPError as error:
            response = error
        except urllib.error.URLError:
            response = None
        if response is not None:
            with response:
                response.read()
                last = response.status
            if last == expected:
                return
        time.sleep(2)
    raise AssertionError(f'{path}: expected {expected}, last={last}')


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit review-read sources and deployment tooling before deployment')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-merchant,roamly-product',
                    '-am', 'clean', 'package', '-DskipTests'], cwd=ROOT, check=True)
    dependencies = [ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
                    ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
                    ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar']
    for jar in (MERCHANT_JAR, PRODUCT_JAR):
        require_embedded_dependencies(jar, dependencies)
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        identity_receiver, identity_caller = ensure_product_identity_env(ssh)
        merchant_receiver, shop_caller, credentials_path = ensure_product_shop_env(ssh)
        platform_receiver, media_caller, _, _ = ensure_product_media_env(ssh)
        with ssh.open_sftp() as sftp:
            product_evidence = json.loads(sftp.open(REMOTE_ROOT + '/product-verified.json').read())
            merchant_evidence = json.loads(sftp.open(REMOTE_ROOT + '/merchant-verified.json').read())
            identity_evidence = json.loads(sftp.open(REMOTE_ROOT + '/identity-verified.json').read())
            platform_evidence = json.loads(sftp.open(REMOTE_ROOT + '/platform-verified.json').read())
            gateway_evidence = json.loads(sftp.open(REMOTE_ROOT + '/gateway-verified.json').read())
            old_product_release = product_evidence['release']
            old_merchant_release = merchant_evidence['release']
            compose = yaml.safe_load(sftp.open(old_product_release + '/compose.yaml').read())
            product_release = f'{REMOTE_ROOT}/releases/{sha}/product'
            merchant_release = f'{REMOTE_ROOT}/releases/{sha}/merchant'
            for directory in (f'{REMOTE_ROOT}/releases/{sha}', product_release, merchant_release):
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            for jar, release in ((PRODUCT_JAR, product_release), (MERCHANT_JAR, merchant_release)):
                sftp.put(str(jar), release + '/application.jar')
                sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), release + '/Dockerfile')
                sftp.put(str(ROOT / '.runtime/Healthcheck.class'), release + '/Healthcheck.class')

        base = gateway_evidence['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
            raise RuntimeError('Invalid immutable Java runtime image')
        images = {}
        for service, release in (('merchant', merchant_release), ('product', product_release)):
            command = (f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} '
                       f'--label org.opencontainers.image.revision={sha} '
                       f'-t roamly-{service}:{sha} .')
            if execute(ssh, command):
                raise RuntimeError(f'{service} image build failed')
            images[service] = capture(
                ssh, f"docker image inspect roamly-{service}:{sha} --format '{{{{.Id}}}}'")
            if not re.fullmatch(r'sha256:[a-f0-9]{64}', images[service]):
                raise RuntimeError(f'Invalid {service} image ID')

        compose['services']['merchant']['image'] = images['merchant']
        compose['services']['product']['image'] = images['product']
        identity_env = [value for value in compose['services']['identity']['env_file']
                        if '/product-identity/' not in value]
        identity_env.append(identity_receiver)
        compose['services']['identity']['env_file'] = identity_env
        merchant_env = [value for value in compose['services']['merchant']['env_file']
                        if '/product-shop/' not in value]
        merchant_env.append(merchant_receiver)
        compose['services']['merchant']['env_file'] = merchant_env
        platform_env = [value for value in compose['services']['platform']['env_file']
                        if '/product-media/platform-' not in value]
        platform_env.append(platform_receiver)
        compose['services']['platform']['env_file'] = platform_env
        product_env = [value for value in compose['services']['product']['env_file']
                       if '/product-identity/' not in value
                       and '/product-shop/' not in value
                       and '/product-media/product-media-' not in value]
        product_env.extend([identity_caller, shop_caller, media_caller])
        compose['services']['product']['env_file'] = product_env
        compose_text = yaml.safe_dump(compose, sort_keys=False)
        with ssh.open_sftp() as sftp:
            for release in (product_release, merchant_release):
                with sftp.open(release + '/compose.yaml', 'w') as stream:
                    stream.write(compose_text)

        current = f'cd {product_release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
        old_product = (f'cd {old_product_release} && docker compose '
                       f'--env-file {REMOTE_ROOT}/core/.env')
        old_merchant = (f'cd {old_merchant_release} && docker compose '
                        f'--env-file {REMOTE_ROOT}/core/.env')
        try:
            if execute(ssh, current + ' config --quiet && ' + current
                       + ' up -d --no-deps --wait --wait-timeout 180 merchant product'):
                raise RuntimeError('Merchant/product deployment failed readiness')
            result = verify(ssh)

            if execute(ssh, old_merchant + ' up -d --no-deps --wait --wait-timeout 180 merchant'):
                raise RuntimeError('Previous merchant rollback failed')
            if execute(ssh, old_product + ' up -d --no-deps --wait --wait-timeout 180 product'):
                raise RuntimeError('Previous product rollback failed')
            old_product_paths = openapi(ssh, 'roamly-cloud-product-1')['paths']
            old_merchant_paths = openapi(ssh, 'roamly-cloud-merchant-1')['paths']
            if '/v1/admin/voucher-reviews' in old_product_paths \
                    or '/internal/v1/shops/product-review-snapshots' in old_merchant_paths:
                raise RuntimeError('Previous release unexpectedly exposes review reads')

            if execute(ssh, current
                       + ' up -d --no-deps --wait --wait-timeout 180 merchant product'):
                raise RuntimeError('Current merchant/product restore failed')
            wait_public('/v1/admin/voucher-reviews', 401)
            restored_product = openapi(ssh, 'roamly-cloud-product-1')['paths']
            restored_merchant = openapi(ssh, 'roamly-cloud-merchant-1')['paths']
            if 'get' not in restored_product.get('/v1/admin/voucher-reviews', {}) \
                    or 'get' not in restored_product.get(
                        '/v1/admin/voucher-reviews/{productId}', {}) \
                    or 'get' not in restored_merchant.get(
                        '/internal/v1/shops/product-review-snapshots', {}):
                raise RuntimeError('Current review-read routes were not restored')
            for service in ('merchant', 'product'):
                actual = capture(ssh,
                    f"docker inspect roamly-cloud-{service}-1 --format '{{{{.Image}}}}'")
                if actual != images[service]:
                    raise RuntimeError(f'Current {service} image was not restored')
            for service in ('identity', 'merchant', 'platform', 'product'):
                host = json.loads(capture(ssh,
                    f"docker inspect roamly-cloud-{service}-1 --format '{{{{json .HostConfig}}}}'"))
                if not host['ReadonlyRootfs'] or host['PortBindings']:
                    raise RuntimeError(f'{service} container isolation differs')
                logs = capture(ssh,
                    f'docker logs --since 30m --tail 1000 roamly-cloud-{service}-1 2>&1')
                if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
                    raise RuntimeError(f'{service} bounded log security check failed')
            published = [line for line in capture(
                ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
                    or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            for service in ('identity', 'merchant', 'platform'):
                execute(ssh, f'docker unpause roamly-cloud-{service}-1 >/dev/null 2>&1 || true')
            execute(ssh, old_merchant + ' up -d --no-deps --wait --wait-timeout 180 merchant')
            execute(ssh, old_product + ' up -d --no-deps --wait --wait-timeout 180 product')
            raise

        now = datetime.now(timezone.utc).isoformat()
        checks = result['checks'] + ['previous merchant/product rollback and current release restore',
            'read-only roots, bounded logs and only Gateway port published']
        evidence = {'gitSha': sha, 'verifiedAt': now, 'checks': checks, 'allPassed': True,
            'merchantImageId': images['merchant'], 'productImageId': images['product'],
            'merchantRelease': merchant_release, 'productRelease': product_release,
            'identityImageId': identity_evidence['imageId'],
            'platformImageId': platform_evidence['imageId'],
            'credentialPath': credentials_path, 'credentialsExposed': False,
            'databaseMigration': {'merchant': 'V4', 'product': 'V2', 'platform': 'V6'},
            'fixtureProducts': result['fixtureProducts'], 'deployedOpenApiVerified': True,
            'deployedKnife4jVerified': True, 'swaggerUiDisabledVerified': True,
            'identityOutageVerified': True, 'merchantOutageVerified': True,
            'platformOutageVerified': True, 'readOnlyVerified': True,
            'rollbackVerified': True, 'publishedPorts': [18080],
            'notVerified': ['power failure', 'multi-instance failover', 'TLS']}
        product_evidence.update({'gitSha': sha, 'imageId': images['product'],
            'release': product_release, 'verifiedAt': now,
            'adminReviewReadImplemented': True, 'adminReviewReadVerified': True})
        merchant_evidence.update({'gitSha': sha, 'imageId': images['merchant'],
            'release': merchant_release, 'verifiedAt': now,
            'productReviewSnapshotImplemented': True,
            'productReviewSnapshotVerified': True})
        with ssh.open_sftp() as sftp:
            for name, value in (('product-verified.json', product_evidence),
                                ('merchant-verified.json', merchant_evidence)):
                with sftp.open(REMOTE_ROOT + '/' + name, 'w') as stream:
                    stream.write(json.dumps(value, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/product-admin-review-read.json').write_text(
            json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/product-deployed.json').write_text(
            json.dumps(result['productOpenapi'], ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/merchant-deployed.json').write_text(
            json.dumps(result['merchantOpenapi'], ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        print(json.dumps({'gitSha': sha, 'checks': len(checks),
            'merchantImageId': images['merchant'], 'productImageId': images['product']}, indent=2))


if __name__ == '__main__':
    main()
