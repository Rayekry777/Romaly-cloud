"""Deploy trade and finance payment orchestration and verify the real Seata branches."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess
import time
import urllib.parse
import urllib.request

import yaml

from artifact_integrity import require_embedded_dependencies
from remote import connect, execute, REMOTE_ROOT
from trade_finance_env import ensure_trade_finance_env
from verify_nacos import call as nacos_call
from verify_trade_payment import verify
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
TRADE_JAR = ROOT / 'roamly-trade/target/roamly-trade-1.0.0-SNAPSHOT.jar'
FINANCE_JAR = ROOT / 'roamly-finance/target/roamly-finance-1.0.0-SNAPSHOT.jar'
SOURCES = ['roamly-api', 'roamly-clients', 'roamly-infrastructure', 'roamly-product',
           'roamly-trade', 'roamly-finance', 'pom.xml', 'deploy/Dockerfile.runtime',
           'deploy/Healthcheck.java', 'scripts/deploy_trade_payment.py',
           'scripts/verify_trade_payment.py', 'scripts/trade_finance_env.py',
           'scripts/service_identity_keys.py', 'scripts/artifact_integrity.py',
           'scripts/remote.py', 'scripts/vm_tunnel.py']


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=300)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1800:] or 'Remote deployment command failed')
    return value


def target(ssh, release, service):
    command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 240 ' + service):
        raise RuntimeError(service + ' deployment failed')


def actual_openapi(ssh, container):
    with forward(ssh, container_ip(ssh, container), 8080) as port:
        with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
            return json.loads(response.read())


def wait_for_finance_discovery(ssh, timeout=90):
    """Wait until Nacos exposes only the current healthy finance container."""
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/nacos/client.env') as stream:
        credentials = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                           if '=' in line)
    expected_ip = container_ip(ssh, 'roamly-cloud-finance-1')
    query = urllib.parse.urlencode({'serviceName': 'roamly-finance', 'groupName': 'ROAMLY',
                                    'namespaceId': 'roamly-dev', 'healthyOnly': 'true'})
    deadline = time.monotonic() + timeout
    with forward(ssh, container_ip(ssh, 'roamly-cloud-nacos-1'), 8848) as port:
        base = f'http://127.0.0.1:{port}/nacos'
        _, login = nacos_call(base, 'POST', '/v3/auth/user/login',
                              {'username': credentials['NACOS_USERNAME'],
                               'password': credentials['NACOS_PASSWORD']})
        while time.monotonic() < deadline:
            _, instances = nacos_call(base, 'GET', '/v1/ns/instance/list?' + query,
                                      token=login['accessToken'])
            hosts = [host for host in instances.get('hosts', []) if host.get('healthy')]
            if len(hosts) == 1 and hosts[0].get('ip') == expected_ip \
                    and hosts[0].get('port') == 8080:
                # Give the long-lived trade subscription time to observe the registry revision.
                time.sleep(5)
                return
            time.sleep(2)
    raise RuntimeError('Current finance instance was not exclusively discoverable before timeout')


def append_env_file(service, path):
    files = service.get('env_file', [])
    if isinstance(files, str):
        files = [files]
    service['env_file'] = list(dict.fromkeys([*files, path]))


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit payment orchestration sources and deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-trade,roamly-finance',
                    '-am', 'clean', 'package', '-DskipTests'], cwd=ROOT, check=True)
    shared = [ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar']
    require_embedded_dependencies(TRADE_JAR, shared)
    require_embedded_dependencies(FINANCE_JAR, shared[:2])
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        receiver_env, caller_env, _ = ensure_trade_finance_env(ssh)
        with ssh.open_sftp() as sftp:
            evidence = {}
            for service in ('trade', 'finance', 'product', 'gateway'):
                with sftp.open(f'{REMOTE_ROOT}/{service}-verified.json') as stream:
                    evidence[service] = json.loads(stream.read())
            with sftp.open(evidence['trade']['release'] + '/compose.yaml') as stream:
                compose = yaml.safe_load(stream.read())
            with sftp.open(evidence['finance']['release'] + '/compose.yaml') as stream:
                finance_compose = yaml.safe_load(stream.read())
            compose['services']['finance'] = finance_compose['services']['finance']
            release = f'{REMOTE_ROOT}/releases/{sha}/payment'
            directories = (f'{REMOTE_ROOT}/releases/{sha}', release,
                           release + '/trade', release + '/finance')
            for directory in directories:
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            for jar, service in ((TRADE_JAR, 'trade'), (FINANCE_JAR, 'finance')):
                target_dir = release + '/' + service
                sftp.put(str(jar), target_dir + '/application.jar')
                sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), target_dir + '/Dockerfile')
                sftp.put(str(ROOT / '.runtime/Healthcheck.class'), target_dir + '/Healthcheck.class')

        base = evidence['gateway']['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
            raise RuntimeError('Invalid immutable Java runtime image')
        images = {}
        for service in ('trade', 'finance'):
            directory = release + '/' + service
            if execute(ssh, f'cd {directory} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} '
                       f'--label org.opencontainers.image.revision={sha} -t roamly-{service}:{sha} .'):
                raise RuntimeError(service + ' image build failed')
            image = capture(ssh, f"docker image inspect roamly-{service}:{sha} --format '{{{{.Id}}}}'")
            if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
                raise RuntimeError('Invalid ' + service + ' image ID')
            images[service] = image

        for service in ('trade', 'finance'):
            config = compose['services'][service]
            config['image'] = images[service]
            config['pull_policy'] = 'never'
            environment = config.setdefault('environment', {})
            if not isinstance(environment, dict):
                raise RuntimeError(service + ' environment must use mapping form')
            environment['SEATA_ENABLED'] = 'true'
        compose['services']['trade']['environment']['RAY_PAYMENT_MODE'] = 'MOCK'
        append_env_file(compose['services']['trade'], caller_env)
        append_env_file(compose['services']['finance'], receiver_env)
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        previous = {'trade': evidence['trade']['release'], 'finance': evidence['finance']['release']}
        previous_has_payment = bool(evidence['trade'].get('paymentOrchestrationVerified'))
        try:
            command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet && ' + command
                       + ' up -d --no-deps --wait --wait-timeout 240 finance trade'):
                raise RuntimeError('Payment deployment failed readiness')
            wait_for_finance_discovery(ssh)
            result = verify(ssh)

            target(ssh, previous['trade'], 'trade')
            target(ssh, previous['finance'], 'finance')
            previous_trade = actual_openapi(ssh, 'roamly-cloud-trade-1')
            previous_finance = actual_openapi(ssh, 'roamly-cloud-finance-1')
            previous_routes_present = '/v1/users/me/orders/{orderId}/payments' \
                    in previous_trade.get('paths', {}) and any(
                        '/resolutions/' in path for path in previous_finance.get('paths', {}))
            if previous_routes_present != previous_has_payment:
                raise RuntimeError('Previous payment routes differ from verified release metadata')
            target(ssh, release, 'finance')
            target(ssh, release, 'trade')
            time.sleep(2)
            restored_trade = actual_openapi(ssh, 'roamly-cloud-trade-1')
            restored_finance = actual_openapi(ssh, 'roamly-cloud-finance-1')
            if '/v1/users/me/orders/{orderId}/payments' not in restored_trade.get('paths', {}) \
                    or not any('/resolutions/' in path for path in restored_finance.get('paths', {})):
                raise RuntimeError('Current payment routes were not restored')
            for service in ('trade', 'finance'):
                host = json.loads(capture(ssh, "docker inspect roamly-cloud-" + service
                    + "-1 --format '{{json .HostConfig}}'"))
                if not host['ReadonlyRootfs'] or host['PortBindings']:
                    raise RuntimeError(service + ' container isolation differs')
                env_names = capture(ssh, "docker inspect roamly-cloud-" + service
                    + "-1 --format '{{range .Config.Env}}{{println .}}{{end}}' | cut -d= -f1")
                if 'SEATA_ENABLED' not in env_names.splitlines():
                    raise RuntimeError(service + ' Seata flag is missing')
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
            for service in ('trade', 'finance'):
                try:
                    target(ssh, previous[service], service)
                except Exception:
                    pass
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = result['checks'] + ['current finance instance visible through Nacos before payment',
            'previous trade/finance rollback and current restore',
            'read-only roots, bounded logs, Seata flags and only Gateway port published']
        delivery = {'gitSha': sha, 'verifiedAt': verified_at, 'checks': checks, 'allPassed': True,
            'tradeImageId': images['trade'], 'financeImageId': images['finance'],
            'productImageId': evidence['product']['imageId'], 'release': release,
            'databaseMigrations': {'trade': 'V3', 'finance': 'V3'},
            'fixtureRows': result['fixtureRows'], 'deployedOpenApiVerified': True,
            'successfulPaymentVerified': True, 'failedPaymentVerified': True,
            'paymentReplayVerified': True, 'seataThreeServiceCommitVerified': True,
            'seataThreeServiceRollbackVerified': True, 'voucherIssuanceVerified': True,
            'salesConfirmationVerified': True, 'frozenLedgerVerified': True,
            'paymentOutboxVerified': True, 'rollbackVerified': True,
            'credentialsExposed': False, 'publishedPorts': [18080],
            'notVerified': ['payment versus delayed-close race', 'process kill', 'power failure',
                            'multi-instance retry storm', 'TLS']}
        for service in ('trade', 'finance'):
            current = evidence[service]
            current.update({'gitSha': sha, 'imageId': images[service], 'release': release,
                            'paymentOrchestrationImplemented': True,
                            'paymentOrchestrationVerified': True})
            with ssh.open_sftp() as sftp, sftp.open(
                    f'{REMOTE_ROOT}/{service}-verified.json', 'w') as stream:
                stream.write(json.dumps(current, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/trade-payment.json').write_text(
            json.dumps(delivery, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/trade-deployed.json').write_text(
            json.dumps(restored_trade, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/finance-deployed.json').write_text(
            json.dumps(restored_finance, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks),
                          'tradeImageId': images['trade'],
                          'financeImageId': images['finance']}, indent=2))


if __name__ == '__main__':
    main()
