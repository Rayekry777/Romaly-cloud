"""Deploy and verify trade-owned order and redemption exports on the authorized VM."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess
import urllib.error
import urllib.request

import yaml

from artifact_integrity import require_embedded_dependencies
from deploy_trade_redemption_confirmation import (actual_openapi, append_env, capture,
                                                   target, wait_for_discovery)
from remote import connect, execute, HOST, REMOTE_ROOT
from trade_admin_identity_env import ensure_trade_admin_identity_env
from verify_trade_export import verify


ROOT = Path(__file__).resolve().parents[1]
JARS = {
    'trade': ROOT / 'roamly-trade/target/roamly-trade-1.0.0-SNAPSHOT.jar',
    'gateway': ROOT / 'roamly-gateway/target/roamly-gateway-1.0.0-SNAPSHOT.jar'}
SOURCES = [
    'roamly-api', 'roamly-infrastructure', 'roamly-clients', 'roamly-trade',
    'roamly-gateway', 'pom.xml', 'deploy/Dockerfile.runtime',
    'deploy/Healthcheck.java', 'scripts/deploy_trade_export.py',
    'scripts/verify_trade_export.py', 'scripts/trade_admin_identity_env.py',
    'scripts/deploy_trade_redemption_confirmation.py',
    'scripts/service_identity_keys.py', 'scripts/artifact_integrity.py',
    'scripts/remote.py', 'scripts/vm_tunnel.py']


def external_status(path):
    request = urllib.request.Request(f'http://{HOST}:18080{path}', method='POST')
    try:
        response = urllib.request.urlopen(request, timeout=30)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        return response.status


def build(ssh, service, directory, sha, base_image):
    if execute(ssh, f'cd {directory} && docker build --build-arg '
               f'JAVA_RUNTIME_IMAGE={base_image} '
               f'--label org.opencontainers.image.revision={sha} '
               f'-t roamly-{service}:{sha} .'):
        raise RuntimeError(f'{service} image build failed')
    image_id = capture(ssh, f"docker image inspect roamly-{service}:{sha} "
                       "--format '{{.Id}}'")
    if not re.fullmatch(r'sha256:[a-f0-9]{64}', image_id):
        raise RuntimeError(f'Invalid {service} image ID')
    return image_id


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT,
                                  text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit trade export deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl',
                    'roamly-trade,roamly-gateway', '-am', 'clean', 'package',
                    '-DskipTests'], cwd=ROOT, check=True)
    shared = [ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar']
    require_embedded_dependencies(JARS['gateway'], shared)
    require_embedded_dependencies(JARS['trade'], [*shared,
        ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar'])
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        environment = ensure_trade_admin_identity_env(ssh)
        evidence = {}
        composes = {}
        with ssh.open_sftp() as sftp:
            for name in ('identity', 'trade', 'gateway'):
                evidence[name] = json.loads(
                    sftp.open(f'{REMOTE_ROOT}/{name}-verified.json').read())
                composes[name] = yaml.safe_load(
                    sftp.open(evidence[name]['release'] + '/compose.yaml').read())
        compose = composes['trade']
        compose['services']['identity'] = composes['identity']['services']['identity']
        compose['services']['gateway'] = composes['gateway']['services']['gateway']
        release = f'{REMOTE_ROOT}/releases/{sha}/trade-export'
        with ssh.open_sftp() as sftp:
            for path in (f'{REMOTE_ROOT}/releases/{sha}', release,
                         release + '/trade', release + '/gateway'):
                try:
                    sftp.mkdir(path, mode=0o700)
                except IOError:
                    sftp.stat(path)
            for service, jar in JARS.items():
                directory = release + '/' + service
                sftp.put(str(jar), directory + '/application.jar')
                sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), directory + '/Dockerfile')
                sftp.put(str(ROOT / '.runtime/Healthcheck.class'),
                         directory + '/Healthcheck.class')

        base_image = evidence['gateway']['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base_image):
            raise RuntimeError('Invalid immutable Java runtime image')
        images = {service: build(ssh, service, release + '/' + service, sha,
                                 base_image) for service in JARS}
        for service, image_id in images.items():
            compose['services'][service]['image'] = image_id
            compose['services'][service]['pull_policy'] = 'never'
        append_env(compose['services']['identity'], environment['identityReceiver'])
        append_env(compose['services']['trade'], environment['tradeCaller'])
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        previous = {name: evidence[name]['release']
                    for name in ('identity', 'trade', 'gateway')}
        try:
            command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet && ' + command
                       + ' up -d --no-deps --wait --wait-timeout 300 '
                       + 'identity trade gateway'):
                raise RuntimeError('Trade export deployment failed readiness')
            wait_for_discovery(ssh, ('identity', 'trade'))
            result = verify(ssh)

            target(ssh, previous['gateway'], 'gateway')
            target(ssh, previous['trade'], 'trade')
            target(ssh, previous['identity'], 'identity')
            wait_for_discovery(ssh, ('identity', 'trade'))
            old_paths = actual_openapi(ssh, 'trade').get('paths', {})
            if '/v1/admin/{resource}/export' in old_paths \
                    or external_status('/api/v1/admin/orders/export') != 400 \
                    or external_status('/api/v1/admin/redemptions/export') != 400:
                raise RuntimeError('Previous releases unexpectedly expose trade export')

            target(ssh, release, 'identity')
            target(ssh, release, 'trade')
            target(ssh, release, 'gateway')
            wait_for_discovery(ssh, ('identity', 'trade'))
            restored_api = actual_openapi(ssh, 'trade')
            operation = restored_api.get('paths', {}).get(
                '/v1/admin/{resource}/export', {}).get('post', {})
            if operation.get('operationId') != 'exportAdminTradeResource' \
                    or external_status('/api/v1/admin/orders/export') != 401 \
                    or external_status('/api/v1/admin/redemptions/export') != 401:
                raise RuntimeError('Current trade export was not restored')
            for service in ('identity', 'trade', 'gateway'):
                host = json.loads(capture(ssh, f"docker inspect roamly-cloud-{service}-1 "
                    "--format '{{json .HostConfig}}'"))
                if not host['ReadonlyRootfs'] \
                        or (service != 'gateway' and host['PortBindings']):
                    raise RuntimeError(f'{service} container isolation differs')
                logs = capture(ssh, f'docker logs --since 90m --tail 2500 '
                               f'roamly-cloud-{service}-1 2>&1')
                if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|'
                             r'BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
                    raise RuntimeError(f'{service} bounded log security check failed')
            published = [line for line in capture(ssh,
                "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith(
                    'roamly-cloud-gateway-1|') or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            for name in ('gateway', 'trade', 'identity'):
                try:
                    target(ssh, previous[name], name)
                except Exception:
                    pass
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = [*result['checks'],
                  'previous identity/trade/gateway rollback and current release restore',
                  'read-only roots, bounded logs and only Gateway port published']
        not_verified = ['process kill', 'power failure', 'multi-instance contention', 'TLS']
        delivery = {'gitSha': sha, 'verifiedAt': verified_at, 'checks': checks,
            'allPassed': True, 'tradeImageId': images['trade'],
            'gatewayImageId': images['gateway'],
            'identityImageId': evidence['identity']['imageId'], 'release': release,
            'databaseMigration': 'V5', 'fixtureRows': result['fixtureRows'],
            'deployedOpenApiVerified': True, 'tradeExportVerified': True,
            'rowLimitVerified': True, 'formulaGuardVerified': True,
            'authorityOutageVerified': True, 'rollbackVerified': True,
            'credentialsExposed': False, 'publishedPorts': [18080],
            'notVerified': not_verified}
        trade_current = {**evidence['trade']}
        trade_current.update({'gitSha': sha, 'imageId': images['trade'],
            'release': release, 'verifiedAt': verified_at,
            'databaseMigration': 'V5', 'tradeExportImplemented': True,
            'tradeExportVerified': True,
            'latestVerificationEvidence': 'docs/verification/trade-export.json',
            'deployedOpenApiVerified': True, 'rollbackVerified': True,
            'readOnlyRootFilesystem': True, 'publishedPorts': [],
            'checks': checks, 'latestChecks': checks, 'notVerified': not_verified})
        gateway_current = {**evidence['gateway']}
        gateway_current.update({'gitSha': sha, 'imageId': images['gateway'],
            'release': release, 'verifiedAt': verified_at,
            'tradeExportExactRoutesVerified': True, 'rollbackVerified': True,
            'rollbackDrillCompleted': True, 'readOnlyRootFilesystem': True,
            'publishedPorts': [18080], 'latestChecks': checks})
        identity_current = {**evidence['identity']}
        identity_current.update({'release': release, 'verifiedAt': verified_at,
            'tradeAdminVerificationTrusted': True,
            'tradeAdminVerificationScopes': ['identity.admin.verify']})
        with ssh.open_sftp() as sftp:
            for name, value in (('trade-verified.json', trade_current),
                                ('gateway-verified.json', gateway_current),
                                ('identity-verified.json', identity_current)):
                with sftp.open(REMOTE_ROOT + '/' + name, 'w') as stream:
                    stream.write(json.dumps(value, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/trade-deployment.json').write_text(
            json.dumps(trade_current, ensure_ascii=False, indent=2) + '\n',
            encoding='utf-8')
        (ROOT / 'docs/verification/gateway-deployment.json').write_text(
            json.dumps(gateway_current, ensure_ascii=False, indent=2) + '\n',
            encoding='utf-8')
        (ROOT / 'docs/verification/identity-deployment.json').write_text(
            json.dumps(identity_current, ensure_ascii=False, indent=2) + '\n',
            encoding='utf-8')
        (ROOT / 'docs/verification/trade-export.json').write_text(
            json.dumps(delivery, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/trade-deployed.json').write_text(
            json.dumps(restored_api, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/trade.json').write_text(
            json.dumps(restored_api, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && '
                     'docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks),
                          'tradeImageId': images['trade'],
                          'gatewayImageId': images['gateway']}, indent=2))


if __name__ == '__main__':
    main()
