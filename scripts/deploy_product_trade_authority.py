"""Deploy product transaction authority, verify it, roll back, and restore it."""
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
from trade_product_env import ensure_trade_product_env
from verify_product_trade_authority import verify
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
PRODUCT_JAR = ROOT / 'roamly-product/target/roamly-product-1.0.0-SNAPSHOT.jar'
SOURCES = ['roamly-product', 'roamly-clients', 'roamly-api', 'roamly-infrastructure',
           'pom.xml', 'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
           'scripts/deploy_product_trade_authority.py',
           'scripts/verify_product_trade_authority.py', 'scripts/trade_product_env.py',
           'scripts/service_identity_keys.py', 'scripts/service_request_trace.py',
           'scripts/artifact_integrity.py', 'scripts/vm_tunnel.py']


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=240)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1800:] or 'Remote deployment command failed')
    return value


def openapi(ssh):
    with forward(ssh, container_ip(ssh, 'roamly-cloud-product-1'), 8080) as port:
        with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
            return json.loads(response.read())


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit product trade authority sources and deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-product', '-am',
                    'clean', 'package', '-DskipTests'], cwd=ROOT, check=True)
    require_embedded_dependencies(PRODUCT_JAR,
        [ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
         ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
         ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar'])
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        receiver, caller, credentials = ensure_trade_product_env(ssh)
        with ssh.open_sftp() as sftp:
            product_evidence = json.loads(sftp.open(REMOTE_ROOT + '/product-verified.json').read())
            old_release = product_evidence['release']
            compose = yaml.safe_load(sftp.open(old_release + '/compose.yaml').read())
            gateway = json.loads(sftp.open(REMOTE_ROOT + '/gateway-verified.json').read())
            release = f'{REMOTE_ROOT}/releases/{sha}/product'
            for directory in (f'{REMOTE_ROOT}/releases/{sha}', release):
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            sftp.put(str(PRODUCT_JAR), release + '/application.jar')
            sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), release + '/Dockerfile')
            sftp.put(str(ROOT / '.runtime/Healthcheck.class'), release + '/Healthcheck.class')
        base = gateway['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
            raise RuntimeError('Invalid immutable Java runtime image')
        if execute(ssh, f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} '
                   f'--label org.opencontainers.image.revision={sha} -t roamly-product:{sha} .'):
            raise RuntimeError('Product image build failed')
        image = capture(ssh, f"docker image inspect roamly-product:{sha} --format '{{{{.Id}}}}'")
        if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
            raise RuntimeError('Invalid product image ID')

        compose['services']['product']['image'] = image
        product_env = [value for value in compose['services']['product']['env_file']
                       if '/trade-product/product-' not in value]
        product_env.append(receiver)
        compose['services']['product']['env_file'] = product_env
        trade_env = [value for value in compose['services']['trade'].get('env_file', [])
                     if '/trade-product/trade-product-' not in value]
        trade_env.append(caller)
        compose['services']['trade']['env_file'] = trade_env
        with ssh.open_sftp() as sftp:
            with sftp.open(release + '/compose.yaml', 'w') as stream:
                stream.write(yaml.safe_dump(compose, sort_keys=False))

        current = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
        previous = f'cd {old_release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
        try:
            if execute(ssh, current + ' config --quiet && ' + current
                       + ' up -d --no-deps --wait --wait-timeout 180 product'):
                raise RuntimeError('Product deployment failed readiness')
            result = verify(ssh, credentials)
            if execute(ssh, previous + ' up -d --no-deps --wait --wait-timeout 180 product'):
                raise RuntimeError('Previous product rollback failed')
            previous_paths = openapi(ssh).get('paths', {})
            if any(path.startswith('/internal/v1/products/{productId}/') and
                   path.rsplit('/', 1)[-1] in {'purchase-snapshot', 'stock-reservations',
                                               'stock-restorations', 'sales-confirmations'}
                   for path in previous_paths):
                raise RuntimeError('Previous product release unexpectedly exposes trade authority')
            if execute(ssh, current + ' up -d --no-deps --wait --wait-timeout 180 product'):
                raise RuntimeError('Current product restore failed')
            restored = openapi(ssh).get('paths', {})
            if '/internal/v1/products/{productId}/purchase-snapshot' not in restored \
                    or '/internal/v1/products/{productId}/stock-reservations' not in restored:
                raise RuntimeError('Current product trade routes were not restored')
            actual = capture(ssh, "docker inspect roamly-cloud-product-1 --format '{{.Image}}'")
            if actual != image:
                raise RuntimeError('Current product image was not restored')
            host = json.loads(capture(ssh,
                "docker inspect roamly-cloud-product-1 --format '{{json .HostConfig}}'"))
            if not host['ReadonlyRootfs'] or host['PortBindings']:
                raise RuntimeError('Product container isolation differs')
            logs = capture(ssh, 'docker logs --since 30m --tail 900 roamly-cloud-product-1 2>&1')
            if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
                raise RuntimeError('Product bounded log security check failed')
            published = [line for line in capture(ssh,
                "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
                    or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            execute(ssh, previous + ' up -d --no-deps --wait --wait-timeout 180 product')
            raise

        now = datetime.now(timezone.utc).isoformat()
        checks = result['checks'] + ['previous product rollback and current restore',
            'read-only root, bounded logs and only Gateway port published']
        evidence = {'gitSha': sha, 'verifiedAt': now, 'checks': checks, 'allPassed': True,
            'productImageId': image, 'productRelease': release,
            'credentialPath': credentials, 'databaseMigration': {'product': 'V2'},
            'fixtureCount': result['fixtureCount'], 'commandKeyCount': result['commandKeyCount'],
            'deployedOpenApiVerified': True, 'conditionalStockVerified': True,
            'commandIdempotencyVerified': True, 'concurrentReserveVerified': True,
            'rollbackVerified': True, 'credentialsExposed': False, 'publishedPorts': [18080],
            'notVerified': ['Seata global transaction participation', 'trade public order flow',
                            'process kill', 'power failure', 'multi-instance concurrent retry', 'TLS']}
        product_evidence.update({'gitSha': sha, 'imageId': image, 'release': release,
            'verifiedAt': now, 'tradePurchaseSnapshotImplemented': True,
            'tradeStockCommandsImplemented': True, 'tradeSoldConfirmationImplemented': True,
            'tradeAuthorityVerified': True})
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + '/product-verified.json', 'w') as stream:
                stream.write(json.dumps(product_evidence, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/product-trade-authority.json').write_text(
            json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/product-deployed.json').write_text(
            json.dumps(result['productOpenapi'], ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        print(json.dumps({'gitSha': sha, 'checks': len(checks), 'productImageId': image}, indent=2))


if __name__ == '__main__':
    main()
