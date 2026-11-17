"""Deploy product/platform media reading, verify it, then prove rollback and restoration."""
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
from product_media_env import ensure_product_media_env
from remote import connect, execute, HOST, REMOTE_ROOT
from verify_product_media import verify
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
PRODUCT_JAR = ROOT / 'roamly-product/target/roamly-product-1.0.0-SNAPSHOT.jar'
PLATFORM_JAR = ROOT / 'roamly-platform/target/roamly-platform-1.0.0-SNAPSHOT.jar'
SOURCES = ['roamly-product', 'roamly-platform', 'roamly-clients', 'roamly-api',
           'roamly-infrastructure', 'pom.xml', 'deploy/Dockerfile.runtime',
           'deploy/Healthcheck.java', 'scripts/deploy_product_media.py',
           'scripts/verify_product_media.py', 'scripts/product_media_env.py',
           'scripts/content_post_media_env.py', 'scripts/merchant_review_media_env.py',
           'scripts/service_identity_keys.py', 'scripts/artifact_integrity.py',
           'scripts/vm_tunnel.py']


def read_output(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=180)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1200:] or 'Remote command failed')
    return value


def openapi(ssh, container):
    with forward(ssh, container_ip(ssh, container), 8080) as port:
        with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
            return json.loads(response.read())


def wait_public(path, expected, timeout=90):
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


sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES], cwd=ROOT, text=True).strip():
    raise SystemExit('Commit product media sources and deployment tooling before deployment')
maven = shutil.which('mvn.cmd') or shutil.which('mvn')
if not maven:
    raise SystemExit('Maven executable not found')
subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-platform,roamly-product',
                '-am', 'package', '-DskipTests'], cwd=ROOT, check=True)
for jar in (PLATFORM_JAR, PRODUCT_JAR):
    require_embedded_dependencies(jar, [
        ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
        ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
        ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar'])
subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                str(ROOT / 'deploy/Healthcheck.java')], check=True)

with connect() as ssh:
    receiver, caller, credentials, unscoped = ensure_product_media_env(ssh)
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/product-verified.json') as stream:
            product_evidence = json.loads(stream.read())
        with sftp.open(REMOTE_ROOT + '/platform-verified.json') as stream:
            platform_evidence = json.loads(stream.read())
        old_product_release = product_evidence['release']
        old_platform_release = platform_evidence['release']
        with sftp.open(old_product_release + '/compose.yaml') as stream:
            compose = yaml.safe_load(stream.read())

        platform_release = f'{REMOTE_ROOT}/releases/{sha}/platform'
        product_release = f'{REMOTE_ROOT}/releases/{sha}/product'
        for directory in (f'{REMOTE_ROOT}/releases/{sha}', platform_release, product_release):
            try:
                sftp.mkdir(directory, mode=0o700)
            except IOError:
                sftp.stat(directory)
        for jar, release in ((PLATFORM_JAR, platform_release), (PRODUCT_JAR, product_release)):
            sftp.put(str(jar), release + '/application.jar')
            sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), release + '/Dockerfile')
            sftp.put(str(ROOT / '.runtime/Healthcheck.class'), release + '/Healthcheck.class')

    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/gateway-verified.json') as stream:
        gateway = json.loads(stream.read())
    base = gateway['baseImage']
    if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
        raise RuntimeError('Invalid immutable Java runtime image')
    images = {}
    for service, release in (('platform', platform_release), ('product', product_release)):
        build = (f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} '
                 f'--label org.opencontainers.image.revision={sha} -t roamly-{service}:{sha} .')
        if execute(ssh, build):
            raise RuntimeError(f'{service} image build failed')
        image_id = read_output(
            ssh, f"docker image inspect roamly-{service}:{sha} --format '{{{{.Id}}}}'")
        if not re.fullmatch(r'sha256:[a-f0-9]{64}', image_id):
            raise RuntimeError(f'Invalid {service} image ID')
        images[service] = image_id

    compose['services']['platform']['image'] = images['platform']
    platform_env = [value for value in compose['services']['platform']['env_file']
                    if '/product-media/platform-' not in value]
    platform_env.append(receiver)
    compose['services']['platform']['env_file'] = platform_env
    compose['services']['product']['image'] = images['product']
    product_env = [value for value in compose['services']['product']['env_file']
                   if '/product-media/product-media-' not in value]
    product_env.append(caller)
    compose['services']['product']['env_file'] = product_env
    compose_text = yaml.safe_dump(compose, sort_keys=False)
    with ssh.open_sftp() as sftp:
        for release in (platform_release, product_release):
            with sftp.open(release + '/compose.yaml', 'w') as stream:
                stream.write(compose_text)

    command = f'cd {product_release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    old_product_command = (f'cd {old_product_release} && docker compose '
                           f'--env-file {REMOTE_ROOT}/core/.env')
    old_platform_command = (f'cd {old_platform_release} && docker compose '
                            f'--env-file {REMOTE_ROOT}/core/.env')
    try:
        if execute(ssh, command + ' config --quiet && ' + command
                   + ' up -d --no-deps --wait --wait-timeout 180 platform product'):
            raise RuntimeError('Platform or product failed readiness')
        result = verify(ssh, credentials, unscoped)

        if execute(ssh, old_platform_command + ' up -d --no-deps --wait --wait-timeout 180 platform'):
            raise RuntimeError('Previous platform rollback failed')
        if execute(ssh, old_product_command + ' up -d --no-deps --wait --wait-timeout 180 product'):
            raise RuntimeError('Previous product rollback failed')
        product_paths = openapi(ssh, 'roamly-cloud-product-1')['paths']
        for service, evidence in (('platform', platform_evidence), ('product', product_evidence)):
            actual = read_output(ssh, f"docker inspect roamly-cloud-{service}-1 --format '{{{{.Image}}}}'")
            if actual != evidence['imageId']:
                raise RuntimeError(f'Previous {service} image was not restored')
        old_operation = product_paths.get(
            '/v1/voucher-products/{productId}/media/{mediaId}/content', {}).get('get')
        if old_operation is not None:
            corrected = all(old_operation['responses'].get(status, {}).get('content', {})
                    .get('application/json', {}).get('schema', {}).get('$ref')
                    == '#/components/schemas/ErrorResult' for status in ('400', '404', '500', '503'))
            if corrected:
                raise RuntimeError('Previous release unexpectedly contains corrected media error schemas')

        if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 180 platform product'):
            raise RuntimeError('Current platform/product restore failed')
        wait_public('/v1/voucher-products/7999999999/media/7999999999/content', 404)
        restored_product = openapi(ssh, 'roamly-cloud-product-1')['paths']
        restored_platform = openapi(ssh, 'roamly-cloud-platform-1')['paths']
        if '/v1/voucher-products/{productId}/media/{mediaId}/content' not in restored_product \
                or '/internal/v1/business-media/voucher-products/{productId}/media/{mediaId}/content' not in restored_platform:
            raise RuntimeError('Current product media routes were not restored')
        for service in ('platform', 'product'):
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
        execute(ssh, 'docker unpause roamly-cloud-platform-1 >/dev/null 2>&1 || true')
        execute(ssh, 'docker unpause roamly-cloud-seaweedfs-1 >/dev/null 2>&1 || true')
        execute(ssh, old_platform_command + ' up -d --no-deps --wait --wait-timeout 180 platform')
        execute(ssh, old_product_command + ' up -d --no-deps --wait --wait-timeout 180 product')
        raise

    now = datetime.now(timezone.utc).isoformat()
    checks = result['checks'] + ['previous platform/product rollback and current restore',
                                 'read-only roots and no service host ports',
                                 'only Gateway port published']
    evidence = {
        'gitSha': sha, 'verifiedAt': now, 'checks': checks, 'allPassed': True,
        'productImageId': images['product'], 'platformImageId': images['platform'],
        'productRelease': product_release, 'platformRelease': platform_release,
        'credentialPath': credentials, 'credentialsExposed': False,
        'databaseMigration': {'product': 'V2', 'platform': 'V5'},
        'actualS3BytesVerified': True, 'deployedOpenApiVerified': True,
        'platformOutageVerified': True, 'objectStorageOutageVerified': True,
        'rollbackVerified': True, 'publishedPorts': [18080]
    }
    product_evidence.update({
        'gitSha': sha, 'imageId': images['product'], 'release': product_release,
        'verifiedAt': now, 'productMediaImplemented': True, 'productMediaVerified': True,
        'productMediaTrustConfigGitSha': sha})
    product_evidence['notImplemented'] = [value for value in product_evidence.get('notImplemented', [])
                                          if value != 'product media']
    platform_evidence.update({
        'gitSha': sha, 'imageId': images['platform'], 'release': platform_release,
        'verifiedAt': now, 'productMediaReadImplemented': True,
        'productMediaReadVerified': True, 'productMediaTrustConfigGitSha': sha})
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/product-verified.json', 'w') as stream:
            stream.write(json.dumps(product_evidence, ensure_ascii=False, indent=2))
        with sftp.open(REMOTE_ROOT + '/platform-verified.json', 'w') as stream:
            stream.write(json.dumps(platform_evidence, ensure_ascii=False, indent=2))
    (ROOT / 'docs/verification/product-media.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/openapi/product-deployed.json').write_text(
        json.dumps(result['openapi'], ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/openapi/platform-deployed.json').write_text(
        json.dumps(result['platformOpenapi'], ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({'gitSha': sha, 'checks': len(checks),
                      'productImageId': images['product'],
                      'platformImageId': images['platform']}, indent=2))
