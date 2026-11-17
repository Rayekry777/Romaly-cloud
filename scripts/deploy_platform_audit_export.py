"""Deploy and verify platform-owned audit exports on the authorized VM."""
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
from deploy_trade_redemption_confirmation import (actual_openapi, capture, target,
                                                   wait_for_discovery)
from remote import connect, execute, HOST, REMOTE_ROOT
from verify_platform_audit_export import verify


ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / 'roamly-platform/target/roamly-platform-1.0.0-SNAPSHOT.jar'
SOURCES = ['roamly-api', 'roamly-infrastructure', 'roamly-clients', 'roamly-platform',
    'pom.xml', 'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
    'scripts/deploy_platform_audit_export.py', 'scripts/verify_platform_audit_export.py',
    'scripts/deploy_trade_redemption_confirmation.py', 'scripts/artifact_integrity.py',
    'scripts/remote.py', 'scripts/vm_tunnel.py']


def external_status(path):
    call = urllib.request.Request(f'http://{HOST}:18080{path}', method='POST')
    try:
        response = urllib.request.urlopen(call, timeout=30)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        return response.status


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT,
                                  text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit platform audit export deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-platform', '-am',
                    'clean', 'package', '-DskipTests'], cwd=ROOT, check=True)
    require_embedded_dependencies(JAR, [
        ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
        ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
        ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar'])
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)
    with connect() as ssh:
        with ssh.open_sftp() as sftp:
            platform_evidence = json.loads(
                sftp.open(REMOTE_ROOT + '/platform-verified.json').read())
            gateway_evidence = json.loads(
                sftp.open(REMOTE_ROOT + '/gateway-verified.json').read())
            compose = yaml.safe_load(
                sftp.open(platform_evidence['release'] + '/compose.yaml').read())
        previous_release = platform_evidence['release']
        release = f'{REMOTE_ROOT}/releases/{sha}/platform-audit-export'
        with ssh.open_sftp() as sftp:
            for path in (f'{REMOTE_ROOT}/releases/{sha}', release):
                try:
                    sftp.mkdir(path, mode=0o700)
                except IOError:
                    sftp.stat(path)
            sftp.put(str(JAR), release + '/application.jar')
            sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), release + '/Dockerfile')
            sftp.put(str(ROOT / '.runtime/Healthcheck.class'), release + '/Healthcheck.class')
        base_image = gateway_evidence['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base_image):
            raise RuntimeError('Invalid immutable Java runtime image')
        if execute(ssh, f'cd {release} && docker build --build-arg '
                   f'JAVA_RUNTIME_IMAGE={base_image} '
                   f'--label org.opencontainers.image.revision={sha} '
                   f'-t roamly-platform:{sha} .'):
            raise RuntimeError('Platform image build failed')
        image_id = capture(ssh,
            f"docker image inspect roamly-platform:{sha} --format '{{{{.Id}}}}'")
        if not re.fullmatch(r'sha256:[a-f0-9]{64}', image_id):
            raise RuntimeError('Invalid platform image ID')
        compose['services']['platform']['image'] = image_id
        compose['services']['platform']['pull_policy'] = 'never'
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))
        try:
            command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet && ' + command
                       + ' up -d --no-deps --wait --wait-timeout 300 platform'):
                raise RuntimeError('Platform audit export deployment failed readiness')
            wait_for_discovery(ssh, ('platform',))
            result = verify(ssh)

            target(ssh, previous_release, 'platform')
            wait_for_discovery(ssh, ('platform',))
            if '/v1/admin/{resource}/export' in actual_openapi(ssh, 'platform').get(
                    'paths', {}) or external_status('/api/v1/admin/audits/export') != 404:
                raise RuntimeError('Previous platform unexpectedly exposes audit export')
            target(ssh, release, 'platform')
            wait_for_discovery(ssh, ('platform',))
            restored_api = actual_openapi(ssh, 'platform')
            operation = restored_api.get('paths', {}).get(
                '/v1/admin/{resource}/export', {}).get('post', {})
            if operation.get('operationId') != 'exportAdminResource' \
                    or external_status('/api/v1/admin/audits/export') != 401:
                raise RuntimeError('Current platform audit export was not restored')
            host = json.loads(capture(ssh, "docker inspect roamly-cloud-platform-1 "
                "--format '{{json .HostConfig}}'"))
            if not host['ReadonlyRootfs'] or host['PortBindings']:
                raise RuntimeError('Platform container isolation differs')
            logs = capture(ssh,
                'docker logs --since 90m --tail 2500 roamly-cloud-platform-1 2>&1')
            if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|'
                         r'BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
                raise RuntimeError('Platform bounded log security check failed')
            published = [line for line in capture(ssh,
                "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith(
                    'roamly-cloud-gateway-1|') or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            try:
                target(ssh, previous_release, 'platform')
            except Exception:
                pass
            raise
        verified_at = datetime.now(timezone.utc).isoformat()
        checks = [*result['checks'],
                  'previous platform lacks audit export and current release restored',
                  'read-only root, bounded logs and only Gateway port published']
        not_verified = ['merchant, product and trade resource exports',
                        'process kill', 'power failure', 'TLS']
        delivery = {'gitSha': sha, 'verifiedAt': verified_at, 'checks': checks,
            'allPassed': True, 'platformImageId': image_id, 'release': release,
            'databaseMigration': 'V6', 'fixtureRows': result['fixtureRows'],
            'deployedOpenApiVerified': True, 'auditExportVerified': True,
            'rowLimitVerified': True, 'formulaGuardVerified': True,
            'authorityOutageVerified': True, 'rollbackVerified': True,
            'credentialsExposed': False, 'publishedPorts': [18080],
            'notVerified': not_verified}
        current = {**platform_evidence}
        current.update({'gitSha': sha, 'imageId': image_id, 'release': release,
            'verifiedAt': verified_at, 'databaseMigration': 'V6',
            'auditExportImplemented': True, 'auditExportVerified': True,
            'latestVerificationEvidence':
                'docs/verification/platform-audit-export.json',
            'deployedOpenApiVerified': True, 'rollbackVerified': True,
            'readOnlyRootFilesystem': True, 'publishedPorts': [],
            'checks': checks, 'latestChecks': checks, 'notVerified': not_verified})
        with ssh.open_sftp() as sftp, \
                sftp.open(REMOTE_ROOT + '/platform-verified.json', 'w') as stream:
            stream.write(json.dumps(current, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/platform-deployment.json').write_text(
            json.dumps(current, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/verification/platform-audit-export.json').write_text(
            json.dumps(delivery, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/platform-deployed.json').write_text(
            json.dumps(restored_api, ensure_ascii=False, indent=2) + '\n',
            encoding='utf-8')
        (ROOT / 'docs/openapi/platform.json').write_text(
            json.dumps(restored_api, ensure_ascii=False, indent=2) + '\n',
            encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && '
                     'docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks),
                          'imageId': image_id}, indent=2))


if __name__ == '__main__':
    main()
