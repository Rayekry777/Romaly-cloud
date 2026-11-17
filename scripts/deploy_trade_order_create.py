"""Deploy product/trade order creation and verify real Seata business branches."""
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
from verify_trade_order_create import verify
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
PRODUCT_JAR = ROOT / 'roamly-product/target/roamly-product-1.0.0-SNAPSHOT.jar'
TRADE_JAR = ROOT / 'roamly-trade/target/roamly-trade-1.0.0-SNAPSHOT.jar'
SOURCES = ['roamly-api', 'roamly-clients', 'roamly-infrastructure', 'roamly-product',
           'roamly-trade', 'pom.xml', 'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
           'scripts/deploy_trade_order_create.py', 'scripts/verify_trade_order_create.py',
           'scripts/remote.py', 'scripts/vm_tunnel.py', 'scripts/artifact_integrity.py']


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
    if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 240 ' + service):
        raise RuntimeError(service + ' deployment failed')


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit formal order sources and deployment tooling first')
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
            for service in ('product', 'trade', 'gateway', 'seata'):
                with sftp.open(f'{REMOTE_ROOT}/{service}-verified.json') as stream:
                    evidence[service] = json.loads(stream.read())
            with sftp.open(evidence['trade']['release'] + '/compose.yaml') as stream:
                compose = yaml.safe_load(stream.read())
            releases = {service: f'{REMOTE_ROOT}/releases/{sha}/{service}'
                        for service in ('product', 'trade')}
            for directory in (f'{REMOTE_ROOT}/releases/{sha}', *releases.values()):
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            for jar, service in ((PRODUCT_JAR, 'product'), (TRADE_JAR, 'trade')):
                sftp.put(str(jar), releases[service] + '/application.jar')
                sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), releases[service] + '/Dockerfile')
                sftp.put(str(ROOT / '.runtime/Healthcheck.class'), releases[service] + '/Healthcheck.class')

        base = evidence['gateway']['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
            raise RuntimeError('Invalid immutable Java runtime image')
        images = {}
        for service in ('product', 'trade'):
            release = releases[service]
            if execute(ssh, f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} '
                       f'--label org.opencontainers.image.revision={sha} -t roamly-{service}:{sha} .'):
                raise RuntimeError(service + ' image build failed')
            image = capture(ssh, f"docker image inspect roamly-{service}:{sha} --format '{{{{.Id}}}}'")
            if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
                raise RuntimeError('Invalid ' + service + ' image ID')
            images[service] = image

        for service in ('product', 'trade'):
            compose['services'][service]['image'] = images[service]
            compose['services'][service]['pull_policy'] = 'never'
            environment = compose['services'][service].setdefault('environment', {})
            if not isinstance(environment, dict):
                raise RuntimeError(service + ' environment must use mapping form')
            environment['SEATA_ENABLED'] = 'true'
        serialized = yaml.safe_dump(compose, sort_keys=False)
        with ssh.open_sftp() as sftp:
            for release in releases.values():
                with sftp.open(release + '/compose.yaml', 'w') as stream:
                    stream.write(serialized)

        previous = {'product': evidence['product']['release'], 'trade': evidence['trade']['release']}
        current = releases['trade']
        try:
            command = f'cd {current} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet && ' + command
                       + ' up -d --no-deps --wait --wait-timeout 240 product trade'):
                raise RuntimeError('Formal order deployment failed readiness')
            result = verify(ssh)

            target(ssh, previous['trade'], 'trade')
            target(ssh, previous['product'], 'product')
            previous_openapi = actual_openapi(ssh, 'roamly-cloud-trade-1')
            if '/v1/voucher-products/{productId}/orders' in previous_openapi.get('paths', {}):
                raise RuntimeError('Previous trade release unexpectedly exposes formal order creation')
            target(ssh, current, 'product')
            target(ssh, current, 'trade')
            restored_trade = actual_openapi(ssh, 'roamly-cloud-trade-1')
            restored_product = actual_openapi(ssh, 'roamly-cloud-product-1')
            if '/v1/voucher-products/{productId}/orders' not in restored_trade.get('paths', {}) \
                    or '/internal/v1/products/{productId}/stock-reservations' \
                    not in restored_product.get('paths', {}):
                raise RuntimeError('Current order or product authority route was not restored')
            for service in ('product', 'trade'):
                host = json.loads(capture(ssh, "docker inspect roamly-cloud-" + service
                    + "-1 --format '{{json .HostConfig}}'"))
                if not host['ReadonlyRootfs'] or host['PortBindings']:
                    raise RuntimeError(service + ' container isolation differs')
                env_names = capture(ssh, "docker inspect roamly-cloud-" + service
                    + "-1 --format '{{range .Config.Env}}{{println .}}{{end}}' | cut -d= -f1")
                if 'SEATA_ENABLED' not in env_names.splitlines():
                    raise RuntimeError(service + ' Seata runtime flag is missing')
                logs = capture(ssh, 'docker logs --since 60m --tail 1400 roamly-cloud-'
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
            for service in ('trade', 'product'):
                try:
                    target(ssh, previous[service], service)
                except Exception:
                    pass
            raise

        now = datetime.now(timezone.utc).isoformat()
        checks = result['checks'] + ['previous product/trade rollback and current restore',
            'read-only roots, bounded logs, Seata flag and only Gateway port published']
        delivery = {'gitSha': sha, 'verifiedAt': now, 'checks': checks, 'allPassed': True,
            'productImageId': images['product'], 'tradeImageId': images['trade'],
            'productRelease': releases['product'], 'tradeRelease': releases['trade'],
            'databaseMigrations': {'product': 'V2', 'trade': 'V2'},
            'fixtureRows': result['fixtureRows'], 'createdOrders': result['createdOrders'],
            'deployedOpenApiVerified': True, 'seataBusinessCommitVerified': True,
            'seataBusinessRollbackVerified': True, 'lastStockConcurrencyVerified': True,
            'idempotencyVerified': True, 'rollbackVerified': True,
            'credentialsExposed': False, 'publishedPorts': [18080],
            'notVerified': ['15-minute delayed close', 'XXL-JOB expiry scan', 'process kill',
                            'power failure', 'multi-instance retry storm', 'TLS']}
        product_evidence = evidence['product']
        product_evidence.update({'gitSha': sha, 'imageId': images['product'],
            'release': releases['product'], 'tradeAuthoritySeataParticipantImplemented': True,
            'tradeAuthoritySeataParticipantVerified': True})
        trade_evidence = evidence['trade']
        trade_evidence.update({'gitSha': sha, 'imageId': images['trade'],
            'release': releases['trade'], 'orderCreateImplemented': True,
            'orderCreateVerified': True, 'fullTradeDomainImplemented': False})
        with ssh.open_sftp() as sftp:
            for service, value in (('product', product_evidence), ('trade', trade_evidence)):
                with sftp.open(f'{REMOTE_ROOT}/{service}-verified.json', 'w') as stream:
                    stream.write(json.dumps(value, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/trade-order-create.json').write_text(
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
