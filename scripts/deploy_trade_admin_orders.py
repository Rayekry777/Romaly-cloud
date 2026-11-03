"""Deploy only trade and verify its administrator order-list slice."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess

import yaml

from artifact_integrity import require_embedded_dependencies
from deploy_trade_redemption_confirmation import actual_openapi, capture, target, wait_for_discovery
from remote import connect, execute, REMOTE_ROOT
from verify_trade_admin_orders import verify


ROOT = Path(__file__).resolve().parents[1]
SOURCES = ['roamly-api', 'roamly-infrastructure', 'roamly-clients', 'roamly-trade',
    'pom.xml', 'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
    'scripts/deploy_trade_admin_orders.py', 'scripts/verify_trade_admin_orders.py']


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES], cwd=ROOT, text=True).strip():
        raise RuntimeError('Commit order-list sources and tooling before deployment')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-trade', '-am',
        'package', '-DskipTests'], cwd=ROOT, check=True)
    jar = ROOT / 'roamly-trade/target/roamly-trade-1.0.0-SNAPSHOT.jar'
    require_embedded_dependencies(jar, [ROOT / ('roamly-' + name + '/target/roamly-' + name + '-1.0.0-SNAPSHOT.jar')
                                      for name in ('api', 'infrastructure', 'clients')])
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
        str(ROOT / 'deploy/Healthcheck.java')], check=True)
    with connect() as ssh:
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + '/trade-verified.json') as stream:
                previous = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + '/gateway-verified.json') as stream:
                gateway = json.loads(stream.read())
            with sftp.open(previous['release'] + '/compose.yaml') as stream:
                compose = yaml.safe_load(stream.read())
        base_image = gateway['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base_image):
            raise RuntimeError('Invalid immutable Java image')
        release = f'{REMOTE_ROOT}/releases/{sha}/trade-admin-orders'
        with ssh.open_sftp() as sftp:
            for directory in (f'{REMOTE_ROOT}/releases/{sha}', release):
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            for source, destination in ((jar, 'application.jar'),
                    (ROOT / 'deploy/Dockerfile.runtime', 'Dockerfile'),
                    (ROOT / '.runtime/Healthcheck.class', 'Healthcheck.class')):
                sftp.put(str(source), release + '/' + destination)
        if execute(ssh, f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base_image} '
                f'--label org.opencontainers.image.revision={sha} -t roamly-trade:{sha} .'):
            raise RuntimeError('Order-list image build failed')
        image = capture(ssh, f"docker image inspect roamly-trade:{sha} --format '{{{{.Id}}}}'")
        if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
            raise RuntimeError('Invalid trade image ID')
        compose['services']['trade']['image'] = image
        compose['services']['trade']['pull_policy'] = 'never'
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))
        try:
            command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet'):
                raise RuntimeError('Order-list Compose failed validation')
            target(ssh, release, 'trade')
            wait_for_discovery(ssh, ('identity', 'trade'))
            result = verify(ssh)
            target(ssh, previous['release'], 'trade')
            wait_for_discovery(ssh, ('trade',))
            if '/v1/admin/orders' in actual_openapi(ssh, 'trade')['paths']:
                raise RuntimeError('Previous image unexpectedly includes order list')
            target(ssh, release, 'trade')
            wait_for_discovery(ssh, ('identity', 'trade'))
            restored = verify(ssh)
            template = ('{"image":{{json .Image}},"readonly":{{json .HostConfig.ReadonlyRootfs}},'
                        '"ports":{{json .HostConfig.PortBindings}}}')
            state = json.loads(capture(ssh, "docker inspect roamly-cloud-trade-1 --format '" + template + "'"))
            if state['image'] != image or not state['readonly'] or state['ports']:
                raise RuntimeError('Restored trade container isolation differs')
            published = [line for line in capture(ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                         if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') or '18080' not in published[0]:
                raise RuntimeError('Gateway port isolation changed')
        except Exception:
            target(ssh, previous['release'], 'trade')
            raise
        checks = [*result['checks'], 'previous trade image rollback and full current verification repeated',
                  'current trade image, read-only root and Gateway-only port isolation']
        delivery = {'gitSha': sha, 'imageId': image, 'release': release,
            'verifiedAt': datetime.now(timezone.utc).isoformat(), 'allPassed': True,
            'checks': checks, 'fixtureRows': restored['fixtureRows'], 'databaseMigration': 'V5',
            'notVerified': ['full live-monolith parity', 'process kill', 'power loss', 'multi-instance contention', 'TLS']}
        current = dict(previous)
        current.update({'gitSha': sha, 'imageId': image, 'release': release,
            'verifiedAt': delivery['verifiedAt'], 'adminOrderListImplemented': True,
            'adminOrderListVerified': True, 'deployedOpenApiVerified': True,
            'rollbackVerified': True, 'latestChecks': checks,
            'latestVerificationEvidence': 'docs/verification/trade-admin-orders.json'})
        with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/trade-verified.json', 'w') as stream:
            stream.write(json.dumps(current, ensure_ascii=False, indent=2))
        for path, value in (('docs/verification/trade-admin-orders.json', delivery),
                ('docs/verification/trade-deployment.json', current),
                ('docs/openapi/trade-deployed.json', restored['tradeOpenApi']),
                ('docs/openapi/trade.json', restored['tradeOpenApi'])):
            (ROOT / path).write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        print(json.dumps({'gitSha': sha, 'checks': len(checks), 'allPassed': True}, indent=2))


if __name__ == '__main__':
    main()
