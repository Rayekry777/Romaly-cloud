"""Deploy and verify consumer and merchant public support attachments."""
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
from support_identity_env import ensure_support_identity_env
from support_media_env import ensure_support_media_env
from support_merchant_env import ensure_support_merchant_env
from verify_support_attachments import verify


ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / 'roamly-support/target/roamly-support-1.0.0-SNAPSHOT.jar'
SOURCES = [
    'roamly-api', 'roamly-infrastructure', 'roamly-clients', 'roamly-support',
    'pom.xml', 'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
    'scripts/deploy_support_attachments.py', 'scripts/verify_support_attachments.py',
    'scripts/support_identity_env.py', 'scripts/support_merchant_env.py',
    'scripts/support_media_env.py', 'scripts/service_identity_keys.py',
    'scripts/deploy_trade_redemption_confirmation.py',
    'scripts/artifact_integrity.py', 'scripts/remote.py', 'scripts/vm_tunnel.py']


def append_env(service, path):
    values = service.get('env_file', [])
    values = [values] if isinstance(values, str) else list(values)
    service['env_file'] = list(dict.fromkeys([*values, path]))


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit support attachment sources and deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-support', '-am',
                    'clean', 'package', '-DskipTests'], cwd=ROOT, check=True)
    shared = [ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar']
    require_embedded_dependencies(JAR, shared)
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        identity = ensure_support_identity_env(ssh)
        merchant = ensure_support_merchant_env(ssh)
        _, media_caller, _ = ensure_support_media_env(ssh)
        with ssh.open_sftp() as sftp:
            current = json.loads(sftp.open(REMOTE_ROOT + '/support-verified.json').read())
            gateway = json.loads(sftp.open(REMOTE_ROOT + '/gateway-verified.json').read())
            compose = yaml.safe_load(sftp.open(current['release'] + '/compose.yaml').read())
        release = f'{REMOTE_ROOT}/releases/{sha}/support-attachments'
        with ssh.open_sftp() as sftp:
            for directory in (f'{REMOTE_ROOT}/releases/{sha}', release):
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            sftp.put(str(JAR), release + '/application.jar')
            sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), release + '/Dockerfile')
            sftp.put(str(ROOT / '.runtime/Healthcheck.class'), release + '/Healthcheck.class')
        base = gateway['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
            raise RuntimeError('Invalid immutable Java runtime image')
        if execute(ssh, f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} '
                        f'--label org.opencontainers.image.revision={sha} '
                        f'-t roamly-support:{sha} .'):
            raise RuntimeError('Support image build failed')
        image = capture(ssh, f"docker image inspect roamly-support:{sha} --format '{{{{.Id}}}}'")
        if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
            raise RuntimeError('Invalid support image ID')
        support = compose['services']['support']
        support['image'] = image
        support['pull_policy'] = 'never'
        append_env(support, identity['supportCaller'])
        append_env(support, merchant['supportCaller'])
        append_env(support, media_caller)
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
        previous_release = current['release']
        try:
            if execute(ssh, command + ' config --quiet'):
                raise RuntimeError('Support attachment compose validation failed')
            target(ssh, release, 'support')
            wait_for_discovery(ssh, ('support',))
            document = actual_openapi(ssh, 'support')
            result = verify(ssh, document)

            target(ssh, previous_release, 'support')
            wait_for_discovery(ssh, ('support',))
            old_paths = actual_openapi(ssh, 'support').get('paths', {})
            if any('/attachments' in path and ('/v1/users/me/customer-service' in path
                    or '/v1/merchant/customer-service' in path) for path in old_paths):
                raise RuntimeError('Previous support attachment surface differs')

            target(ssh, release, 'support')
            wait_for_discovery(ssh, ('support',))
            restored = actual_openapi(ssh, 'support')
            restored_paths = restored.get('paths', {})
            if len([path for path in restored_paths if '/attachments' in path and
                    ('/v1/users/me/customer-service' in path
                     or '/v1/merchant/customer-service' in path)]) != 6:
                raise RuntimeError('Current support attachment surface was not restored')
            restored_result = verify(ssh, restored)

            host = json.loads(capture(
                ssh, "docker inspect roamly-cloud-support-1 --format '{{json .HostConfig}}'"))
            if not host['ReadonlyRootfs'] or host['PortBindings']:
                raise RuntimeError('Support container isolation differs')
            logs = capture(ssh, 'docker logs --since 180m --tail 3200 '
                           'roamly-cloud-support-1 2>&1')
            if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|'
                         r'BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
                raise RuntimeError('Support bounded log security check failed')
            published = [line for line in capture(
                ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith(
                    'roamly-cloud-gateway-1|') or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            try:
                target(ssh, previous_release, 'support')
                wait_for_discovery(ssh, ('support',))
            except Exception:
                pass
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = [*result['checks'],
                  'previous support rollback and current support restore',
                  'restored support attachment verification rerun',
                  'read-only root bounded logs and only Gateway port published']
        delivery = {
            'gitSha': sha, 'imageId': image, 'release': release,
            'verifiedAt': verified_at, 'checks': checks, 'allPassed': True,
            'databaseMigration': 'V2', 'fixtureRows': restored_result['fixtureRows'],
            'consumerAttachmentImplemented': True,
            'consumerAttachmentVerified': True,
            'merchantAttachmentImplemented': True,
            'merchantAttachmentVerified': True,
            'objectCompensationCoveredLocally': True,
            'platformOutageVerified': True, 'crossVersionRollbackVerified': True,
            'credentialsExposed': False, 'publishedPorts': [18080],
            'notVerified': ['database failure after successful object upload on VM',
                            'process kill', 'power failure', 'multi-instance contention',
                            'TLS', 'administrator attachment endpoints']}
        support_current = dict(current)
        support_current.update({
            'gitSha': sha, 'imageId': image, 'release': release,
            'verifiedAt': verified_at, 'databaseMigration': 'V2',
            'consumerAttachmentImplemented': True,
            'consumerAttachmentVerified': True,
            'merchantAttachmentImplemented': True,
            'merchantAttachmentVerified': True,
            'latestVerificationEvidence': 'docs/verification/support-attachments.json',
            'deployedOpenApiVerified': True, 'rollbackVerified': True,
            'readOnlyRootFilesystem': True, 'publishedPorts': [18080],
            'checks': checks,
            'notImplemented': ['administrator workbench and attachments',
                               'tag and transfer writes', 'SLA tasks'],
            'notVerified': delivery['notVerified']})
        with ssh.open_sftp() as sftp, \
                sftp.open(REMOTE_ROOT + '/support-verified.json', 'w') as stream:
            stream.write(json.dumps(support_current, ensure_ascii=False, indent=2))
        for path, value in (
                ('docs/verification/support-deployment.json', support_current),
                ('docs/verification/support-attachments.json', delivery),
                ('docs/openapi/support-deployed.json', restored)):
            (ROOT / path).write_text(
                json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && '
                     'docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks),
                          'imageId': image}, indent=2))


if __name__ == '__main__':
    main()
