"""Deploy and verify merchant redemption confirmation on the authorized VM."""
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
from trade_finance_redemption_env import ensure_trade_finance_redemption_env
from verify_nacos import call as nacos_call
from verify_trade_redemption_confirmation import verify
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
SERVICES = ('merchant', 'product', 'finance', 'trade')
JARS = {name: ROOT / f'roamly-{name}/target/roamly-{name}-1.0.0-SNAPSHOT.jar'
        for name in SERVICES}
SOURCES = ['roamly-api', 'roamly-clients', 'roamly-infrastructure',
           'roamly-merchant', 'roamly-product', 'roamly-finance', 'roamly-trade',
           'pom.xml', 'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
           'scripts/deploy_trade_redemption_confirmation.py',
           'scripts/verify_trade_redemption_confirmation.py',
           'scripts/trade_finance_redemption_env.py', 'scripts/service_identity_keys.py',
           'scripts/artifact_integrity.py', 'scripts/remote.py', 'scripts/vm_tunnel.py']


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


def actual_openapi(ssh, service):
    with forward(ssh, container_ip(ssh, f'roamly-cloud-{service}-1'), 8080) as port:
        with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
            return json.loads(response.read())


def wait_for_discovery(ssh, names, timeout=120):
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/nacos/client.env') as stream:
        credentials = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    expected = {name: container_ip(ssh, f'roamly-cloud-{name}-1') for name in names}
    deadline = time.monotonic() + timeout
    with forward(ssh, container_ip(ssh, 'roamly-cloud-nacos-1'), 8848) as port:
        base = f'http://127.0.0.1:{port}/nacos'
        _, login = nacos_call(base, 'POST', '/v3/auth/user/login',
            {'username': credentials['NACOS_USERNAME'], 'password': credentials['NACOS_PASSWORD']})
        pending = set(names)
        while pending and time.monotonic() < deadline:
            for name in list(pending):
                query = urllib.parse.urlencode({'serviceName': 'roamly-' + name,
                    'groupName': 'ROAMLY', 'namespaceId': 'roamly-dev', 'healthyOnly': 'true'})
                _, instances = nacos_call(base, 'GET', '/v1/ns/instance/list?' + query,
                                          token=login['accessToken'])
                hosts = [item for item in instances.get('hosts', []) if item.get('healthy')]
                if len(hosts) == 1 and hosts[0].get('ip') == expected[name] \
                        and hosts[0].get('port') == 8080:
                    pending.remove(name)
            if pending:
                time.sleep(2)
    if pending:
        raise RuntimeError('Current instances not exclusively discoverable: ' + ','.join(sorted(pending)))
    time.sleep(6)


def append_env(service, path):
    values = service.get('env_file', [])
    values = [values] if isinstance(values, str) else list(values)
    service['env_file'] = list(dict.fromkeys([*values, path]))


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit redemption sources and deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl',
                    ','.join('roamly-' + name for name in SERVICES), '-am',
                    'clean', 'package', '-DskipTests'], cwd=ROOT, check=True)
    shared = [ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar']
    for name in SERVICES:
        require_embedded_dependencies(JARS[name], shared if name != 'finance' else shared[:2])
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        receiver_env, caller_env, _ = ensure_trade_finance_redemption_env(ssh)
        evidence = {}
        composes = {}
        with ssh.open_sftp() as sftp:
            for name in (*SERVICES, 'gateway'):
                with sftp.open(f'{REMOTE_ROOT}/{name}-verified.json') as stream:
                    evidence[name] = json.loads(stream.read())
            for name in SERVICES:
                with sftp.open(evidence[name]['release'] + '/compose.yaml') as stream:
                    composes[name] = yaml.safe_load(stream.read())
        compose = composes['trade']
        for name in SERVICES:
            compose['services'][name] = composes[name]['services'][name]
        release = f'{REMOTE_ROOT}/releases/{sha}/trade-redemption-confirmation'
        with ssh.open_sftp() as sftp:
            for directory in (f'{REMOTE_ROOT}/releases/{sha}', release,
                              *(release + '/' + name for name in SERVICES)):
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            for name in SERVICES:
                directory = release + '/' + name
                sftp.put(str(JARS[name]), directory + '/application.jar')
                sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), directory + '/Dockerfile')
                sftp.put(str(ROOT / '.runtime/Healthcheck.class'), directory + '/Healthcheck.class')

        base_image = evidence['gateway']['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base_image):
            raise RuntimeError('Invalid immutable Java runtime image')
        images = {}
        for name in SERVICES:
            directory = release + '/' + name
            if execute(ssh, f'cd {directory} && docker build --build-arg JAVA_RUNTIME_IMAGE={base_image} '
                       f'--label org.opencontainers.image.revision={sha} -t roamly-{name}:{sha} .'):
                raise RuntimeError(name + ' image build failed')
            image_id = capture(ssh, f"docker image inspect roamly-{name}:{sha} --format '{{{{.Id}}}}'")
            if not re.fullmatch(r'sha256:[a-f0-9]{64}', image_id):
                raise RuntimeError('Invalid image ID for ' + name)
            images[name] = image_id
            compose['services'][name]['image'] = image_id
            compose['services'][name]['pull_policy'] = 'never'
        for name in ('trade', 'finance'):
            environment = compose['services'][name].setdefault('environment', {})
            if not isinstance(environment, dict):
                raise RuntimeError(name + ' environment must use mapping form')
            environment['SEATA_ENABLED'] = 'true'
        append_env(compose['services']['trade'], caller_env)
        append_env(compose['services']['finance'], receiver_env)
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        previous = {name: evidence[name]['release'] for name in SERVICES}
        try:
            command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet && ' + command
                       + ' up -d --no-deps --wait --wait-timeout 240 merchant product finance trade'):
                raise RuntimeError('Redemption deployment failed readiness')
            wait_for_discovery(ssh, ('merchant', 'product', 'finance', 'trade'))
            result = verify(ssh)

            for name in reversed(SERVICES):
                target(ssh, previous[name], name)
            previous_trade = actual_openapi(ssh, 'trade').get('paths', {})
            previous_finance = actual_openapi(ssh, 'finance').get('paths', {})
            if '/v1/merchant/redemptions' in previous_trade \
                    or '/internal/v1/redemptions/recognitions' in previous_finance:
                raise RuntimeError('Previous releases unexpectedly expose redemption confirmation')
            for name in SERVICES:
                target(ssh, release, name)
            wait_for_discovery(ssh, ('merchant', 'product', 'finance', 'trade'))
            restored_trade = actual_openapi(ssh, 'trade')
            restored_finance = actual_openapi(ssh, 'finance')
            if '/v1/merchant/redemptions' not in restored_trade.get('paths', {}) \
                    or '/internal/v1/redemptions/recognitions' not in restored_finance.get('paths', {}):
                raise RuntimeError('Current redemption routes were not restored')
            for name in SERVICES:
                host = json.loads(capture(ssh, f"docker inspect roamly-cloud-{name}-1 "
                    "--format '{{json .HostConfig}}'"))
                if not host['ReadonlyRootfs'] or host['PortBindings']:
                    raise RuntimeError(name + ' container isolation differs')
                logs = capture(ssh, f'docker logs --since 90m --tail 2000 roamly-cloud-{name}-1 2>&1')
                if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
                    raise RuntimeError(name + ' bounded log security check failed')
            published = [line for line in capture(ssh,
                "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
                    or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            for name in SERVICES:
                try:
                    target(ssh, previous[name], name)
                except Exception:
                    pass
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = result['checks'] + ['previous four-service rollback and current restore',
            'read-only roots, bounded logs and only Gateway port published']
        delivery = {'gitSha': sha, 'verifiedAt': verified_at, 'checks': checks, 'allPassed': True,
            'imageIds': images, 'release': release,
            'databaseMigrations': {'merchant': 'V4', 'product': 'V2', 'trade': 'V4', 'finance': 'V3'},
            'fixtureRows': result['fixtureRows'], 'deployedOpenApiVerified': True,
            'redemptionConfirmationVerified': True, 'multiUseVerified': True,
            'redemptionLedgerVerified': True, 'seataRollbackVerified': True,
            'dependencyOutageVerified': True, 'rollbackVerified': True,
            'credentialsExposed': False, 'publishedPorts': [18080],
            'notVerified': ['redemption reversal', 'refund race', 'settlement race',
                            'process kill', 'power failure', 'multi-instance contention', 'TLS']}
        for name in SERVICES:
            current = evidence[name]
            current.update({'gitSha': sha, 'imageId': images[name], 'release': release})
            if name in ('trade', 'finance'):
                current.update({'redemptionConfirmationImplemented': True,
                                'redemptionConfirmationVerified': True})
            with ssh.open_sftp() as sftp, sftp.open(
                    f'{REMOTE_ROOT}/{name}-verified.json', 'w') as stream:
                stream.write(json.dumps(current, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/trade-redemption-confirmation.json').write_text(
            json.dumps(delivery, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/trade-deployed.json').write_text(
            json.dumps(restored_trade, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/finance-deployed.json').write_text(
            json.dumps(restored_finance, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks), 'imageIds': images}, indent=2))


if __name__ == '__main__':
    main()
