"""Deploy merchant product authority and the first product slice, then verify and roll back safely."""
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
from product_shop_env import ensure_product_shop_env
from remote import connect, execute, HOST, REMOTE_ROOT
from verify_product_public import verify
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
PRODUCT_JAR = ROOT / 'roamly-product/target/roamly-product-1.0.0-SNAPSHOT.jar'
MERCHANT_JAR = ROOT / 'roamly-merchant/target/roamly-merchant-1.0.0-SNAPSHOT.jar'
SOURCES = ['roamly-product', 'roamly-merchant', 'roamly-api', 'roamly-clients',
           'roamly-infrastructure', 'pom.xml', 'deploy/Dockerfile.runtime',
           'deploy/Healthcheck.java', 'scripts/deploy_product_public.py',
           'scripts/verify_product_public.py', 'scripts/product_shop_env.py',
           'scripts/content_shop_env.py', 'scripts/merchant_service_env.py',
           'scripts/service_identity_keys.py', 'scripts/artifact_integrity.py',
           'scripts/vm_tunnel.py']


def read_output(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=180)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1200:] or 'Remote command failed')
    return value


def wait_status(path, expected, timeout=90):
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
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
    raise AssertionError(f'{path}: expected {expected}, last status {last}')


def product_openapi(ssh):
    with forward(ssh, container_ip(ssh, 'roamly-cloud-product-1'), 8080) as port:
        with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
            return json.loads(response.read())


sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES], cwd=ROOT, text=True).strip():
    raise SystemExit('Commit product service and deployment sources before deployment')
maven = shutil.which('mvn.cmd') or shutil.which('mvn')
if not maven:
    raise SystemExit('Maven executable not found')
subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-merchant,roamly-product',
                '-am', 'package', '-DskipTests'], cwd=ROOT, check=True)
for jar in (PRODUCT_JAR, MERCHANT_JAR):
    if not jar.is_file():
        raise SystemExit(f'Package {jar.name} before deployment')
for jar in (PRODUCT_JAR, MERCHANT_JAR):
    require_embedded_dependencies(jar, [
        ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
        ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
        ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar'])
subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                str(ROOT / 'deploy/Healthcheck.java')], check=True)

with connect() as ssh:
    receiver, caller, credentials = ensure_product_shop_env(ssh)
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/gateway-verified.json') as stream:
            gateway = json.loads(stream.read())
        with sftp.open(REMOTE_ROOT + '/merchant-verified.json') as stream:
            merchant_evidence = json.loads(stream.read())
        old_merchant_release = merchant_evidence['release']
        with sftp.open(old_merchant_release + '/compose.yaml') as stream:
            compose = yaml.safe_load(stream.read())
        try:
            with sftp.open(REMOTE_ROOT + '/product-verified.json') as stream:
                previous_product = json.loads(stream.read())
        except FileNotFoundError:
            previous_product = None

        merchant_release = f'{REMOTE_ROOT}/releases/{sha}/merchant'
        product_release = f'{REMOTE_ROOT}/releases/{sha}/product'
        for directory in (f'{REMOTE_ROOT}/releases/{sha}', merchant_release, product_release):
            try:
                sftp.mkdir(directory, mode=0o700)
            except IOError:
                sftp.stat(directory)
        for jar, release in ((MERCHANT_JAR, merchant_release), (PRODUCT_JAR, product_release)):
            sftp.put(str(jar), release + '/application.jar')
            sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), release + '/Dockerfile')
            sftp.put(str(ROOT / '.runtime/Healthcheck.class'), release + '/Healthcheck.class')

    base = gateway['baseImage']
    if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
        raise RuntimeError('Invalid immutable Java runtime image')
    images = {}
    for service, release in (('merchant', merchant_release), ('product', product_release)):
        build = (f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} '
                 f'--label org.opencontainers.image.revision={sha} -t roamly-{service}:{sha} .')
        if execute(ssh, build):
            raise RuntimeError(f'{service} image build failed')
        image_id = read_output(
            ssh, f"docker image inspect roamly-{service}:{sha} --format '{{{{.Id}}}}'")
        if not re.fullmatch(r'sha256:[a-f0-9]{64}', image_id):
            raise RuntimeError(f'Invalid {service} image ID')
        images[service] = image_id

    compose['services']['merchant']['image'] = images['merchant']
    merchant_env = [value for value in compose['services']['merchant']['env_file']
                    if '/content-shop/merchant-' not in value and '/product-shop/merchant-' not in value]
    merchant_env.append(receiver)
    compose['services']['merchant']['env_file'] = merchant_env
    compose['services']['product'] = {
        'image': images['product'],
        'pull_policy': 'never',
        'env_file': [REMOTE_ROOT + '/nacos/client.env', caller],
        'mem_limit': '384m',
        'read_only': True,
        'tmpfs': ['/tmp:rw,noexec,nosuid,size=64m'],
        'cap_drop': ['ALL'],
        'security_opt': ['no-new-privileges:true'],
        'restart': 'unless-stopped',
        'environment': {
            'JAVA_TOOL_OPTIONS': ('-XX:MaxRAMPercentage=65 -XX:+ExitOnOutOfMemoryError '
                                  '-Duser.home=/tmp -Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8'),
            'SPRING_PROFILES_ACTIVE': 'dev,discovery',
            'DB_HOST': 'mysql',
            'PRODUCT_DB_PASSWORD': '${PRODUCT_DB_PASSWORD:?}',
            'OTEL_SERVICE_NAME': 'roamly-product',
            'OTEL_RESOURCE_ATTRIBUTES': 'deployment.environment=test',
            'MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT': 'http://alloy:4318/v1/traces',
            'MANAGEMENT_TRACING_EXPORT_ENABLED': 'true',
            'MANAGEMENT_TRACING_EXPORT_OTLP_ENABLED': 'true',
            'MANAGEMENT_TRACING_SAMPLING_PROBABILITY': '1.0',
            'MANAGEMENT_TRACING_PROPAGATION_TYPE': 'W3C'
        },
        'healthcheck': {
            'test': ['CMD', 'java', '-Xmx32m', '-cp', '/app', 'Healthcheck'],
            'interval': '5s', 'timeout': '3s', 'retries': 30, 'start_period': '20s'
        }
    }
    compose_text = yaml.safe_dump(compose, sort_keys=False)
    with ssh.open_sftp() as sftp:
        for release in (merchant_release, product_release):
            with sftp.open(release + '/compose.yaml', 'w') as stream:
                stream.write(compose_text)

    command = f'cd {product_release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    old_merchant_command = (f'cd {old_merchant_release} && docker compose '
                            f'--env-file {REMOTE_ROOT}/core/.env')
    try:
        if execute(ssh, command + ' config --quiet && ' + command
                   + ' up -d --no-deps --wait --wait-timeout 180 merchant product'):
            raise RuntimeError('Merchant or product failed readiness')
        result = verify(ssh)

        # First product release rolls back by stopping product and restoring the last verified merchant image.
        if previous_product:
            rollback_release = previous_product['release']
            if not re.fullmatch(REMOTE_ROOT + r'/releases/[a-f0-9]{40}/product', rollback_release):
                raise RuntimeError('Invalid product rollback release')
            rollback_command = (f'cd {rollback_release} && docker compose '
                                f'--env-file {REMOTE_ROOT}/core/.env')
            if execute(ssh, rollback_command + ' up -d --no-deps --wait --wait-timeout 180 merchant product'):
                raise RuntimeError('Previous product release rollback failed')
            previous_paths = product_openapi(ssh)['paths']
            if '/v1/shops/{shopId}/voucher-products' in previous_paths:
                raise RuntimeError('Previous product release unexpectedly contains current route')
        else:
            if execute(ssh, command + ' stop product'):
                raise RuntimeError('First product rollback stop failed')
            if execute(ssh, old_merchant_command + ' up -d --no-deps --wait --wait-timeout 180 merchant'):
                raise RuntimeError('Previous merchant restore failed')
            wait_status('/v1/shops/1/voucher-products', 503)

        if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 180 merchant product'):
            raise RuntimeError('Current merchant/product restore failed')
        wait_status('/v1/shops/7999999999/voucher-products', 404)
        restored_paths = product_openapi(ssh)['paths']
        if '/v1/shops/{shopId}/voucher-products' not in restored_paths \
                or '/v1/voucher-products/{productId}' not in restored_paths:
            raise RuntimeError('Current product OpenAPI was not restored')
        for service in ('merchant', 'product'):
            actual = read_output(ssh, f"docker inspect roamly-cloud-{service}-1 --format '{{{{.Image}}}}'")
            if actual != images[service]:
                raise RuntimeError(f'Current {service} image was not restored')
            host = json.loads(read_output(
                ssh, f"docker inspect roamly-cloud-{service}-1 --format '{{{{json .HostConfig}}}}'"))
            if not host['ReadonlyRootfs'] or host['PortBindings']:
                raise RuntimeError(f'{service} container isolation differs')
            logs = read_output(ssh, f'docker logs --since 20m --tail 700 roamly-cloud-{service}-1 2>&1')
            if re.search(r'\bERROR\b|\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
                raise RuntimeError(f'{service} bounded runtime log check failed')
        published = [line for line in read_output(ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                     if '0.0.0.0:' in line or '[::]:' in line]
        if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
                or '18080' not in published[0]:
            raise RuntimeError('Published port isolation changed')
    except Exception:
        execute(ssh, 'docker unpause roamly-cloud-merchant-1 >/dev/null 2>&1 || true')
        execute(ssh, old_merchant_command + ' up -d --no-deps --wait --wait-timeout 180 merchant')
        if previous_product:
            rollback = previous_product['release']
            execute(ssh, f'cd {rollback} && docker compose --env-file {REMOTE_ROOT}/core/.env '
                    'up -d --no-deps --wait --wait-timeout 180 product')
        else:
            execute(ssh, command + ' stop product')
        raise

    now = datetime.now(timezone.utc).isoformat()
    evidence = {
        'gitSha': sha, 'imageId': images['product'], 'release': product_release,
        'verifiedAt': now, 'externalUrl': f'http://{HOST}:18080/api/v1/shops/{{shopId}}/voucher-products',
        'checks': result['checks'] + ['first-release rollback and restore' if not previous_product
                                      else 'previous release rollback and restore',
                                      'read-only root filesystem', 'only Gateway port published'],
        'allPassed': True, 'databaseMigration': 'V2', 'deployedOpenApiVerified': True,
        'nacosDiscoveryVerifiedThroughGateway': True, 'readOnlyRootFilesystem': True,
        'publishedPorts': [18080], 'temporaryCredentialsStored': False,
        'publicProductListImplemented': True, 'publicProductDetailImplemented': True,
        'productMediaImplemented': False, 'merchantProductManagementImplemented': False,
        'adminProductReviewImplemented': False, 'stockCommandsImplemented': False,
        'salesEventsImplemented': False, 'fullProductDomainImplemented': False,
        'notImplemented': ['product media', 'merchant product management', 'admin product review',
                           'stock commands', 'sales events', 'trade purchase snapshot']
    }
    merchant_evidence.update({
        'gitSha': sha, 'imageId': images['merchant'], 'release': merchant_release,
        'productShopSnapshotImplemented': True, 'productShopSnapshotVerified': True,
        'productShopTrustConfigGitSha': sha})
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/product-verified.json', 'w') as stream:
            stream.write(json.dumps(evidence, ensure_ascii=False, indent=2))
        with sftp.open(REMOTE_ROOT + '/merchant-verified.json', 'w') as stream:
            stream.write(json.dumps(merchant_evidence, ensure_ascii=False, indent=2))

    (ROOT / 'docs/verification/product-public.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/product-deployment.json').write_text(
        json.dumps({'gitSha': sha, 'productImageId': images['product'],
                    'merchantImageId': images['merchant'], 'release': product_release,
                    'verifiedAt': now, 'credentialPath': credentials,
                    'credentialsExposed': False, 'onlyGatewayPortPublished': True,
                    'rollbackVerified': True}, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/openapi/product-deployed.json').write_text(
        json.dumps(result['openapi'], ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({'gitSha': sha, 'checks': len(evidence['checks']),
                      'productImageId': images['product'], 'merchantImageId': images['merchant']}, indent=2))
