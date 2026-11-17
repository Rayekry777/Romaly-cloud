"""Deploy and verify support administrator commands and reliable audit delivery."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess

import yaml

from artifact_integrity import require_embedded_dependencies
from audit_ingestion_env import ensure_audit_receiver_env
from deploy_trade_redemption_confirmation import (actual_openapi, append_env, capture,
                                                   target, wait_for_discovery)
from remote import connect, execute, REMOTE_ROOT
from support_platform_audit_env import ensure_support_platform_audit_env
from verify_support_admin_commands import verify


ROOT = Path(__file__).resolve().parents[1]
JARS = {
    'support': ROOT / 'roamly-support/target/roamly-support-1.0.0-SNAPSHOT.jar',
    'platform': ROOT / 'roamly-platform/target/roamly-platform-1.0.0-SNAPSHOT.jar',
}
SHARED = [ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
          ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
          ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar']
SOURCES = [
    'roamly-api', 'roamly-infrastructure', 'roamly-clients', 'roamly-support',
    'roamly-platform', 'pom.xml', 'deploy/Dockerfile.runtime',
    'deploy/Healthcheck.java', 'scripts/deploy_support_admin_commands.py',
    'scripts/verify_support_admin_commands.py',
    'scripts/support_platform_audit_env.py', 'scripts/audit_ingestion_env.py',
    'scripts/merchant_platform_audit_env.py', 'scripts/platform_audit_env.py',
    'scripts/service_identity_keys.py', 'scripts/artifact_integrity.py',
    'scripts/deploy_trade_redemption_confirmation.py', 'scripts/remote.py',
    'scripts/vm_tunnel.py']


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT,
                                  text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit support administrator deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl',
                    'roamly-support,roamly-platform', '-am', 'clean', 'package',
                    '-DskipTests'], cwd=ROOT, check=True)
    for jar in JARS.values():
        require_embedded_dependencies(jar, SHARED)
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        support_audit, _, _ = ensure_support_platform_audit_env(ssh)
        audit_receiver, _ = ensure_audit_receiver_env(ssh)
        with ssh.open_sftp() as sftp:
            support_evidence = json.loads(
                sftp.open(REMOTE_ROOT + '/support-verified.json').read())
            platform_evidence = json.loads(
                sftp.open(REMOTE_ROOT + '/platform-verified.json').read())
            gateway_evidence = json.loads(
                sftp.open(REMOTE_ROOT + '/gateway-verified.json').read())
            compose = yaml.safe_load(
                sftp.open(support_evidence['release'] + '/compose.yaml').read())
            platform_compose = yaml.safe_load(
                sftp.open(platform_evidence['release'] + '/compose.yaml').read())
        compose['services']['platform'] = platform_compose['services']['platform']
        release = f'{REMOTE_ROOT}/releases/{sha}/support-admin-commands'
        with ssh.open_sftp() as sftp:
            for path in (f'{REMOTE_ROOT}/releases/{sha}', release,
                         release + '/support', release + '/platform'):
                try:
                    sftp.mkdir(path, mode=0o700)
                except IOError:
                    sftp.stat(path)
            for service, jar in JARS.items():
                directory = release + '/' + service
                sftp.put(str(jar), directory + '/application.jar')
                sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'),
                         directory + '/Dockerfile')
                sftp.put(str(ROOT / '.runtime/Healthcheck.class'),
                         directory + '/Healthcheck.class')

        base = gateway_evidence['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
            raise RuntimeError('Invalid immutable Java runtime image')
        images = {}
        for service in ('platform', 'support'):
            directory = release + '/' + service
            if execute(ssh, f'cd {directory} && docker build '
                       f'--build-arg JAVA_RUNTIME_IMAGE={base} '
                       f'--label org.opencontainers.image.revision={sha} '
                       f'-t roamly-{service}:{sha} .'):
                raise RuntimeError(service + ' image build failed')
            image = capture(ssh,
                f"docker image inspect roamly-{service}:{sha} --format '{{{{.Id}}}}'")
            if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
                raise RuntimeError('Invalid ' + service + ' image ID')
            images[service] = image
            compose['services'][service]['image'] = image
            compose['services'][service]['pull_policy'] = 'never'
        append_env(compose['services']['support'], support_audit)
        append_env(compose['services']['platform'], audit_receiver)
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        previous = {'support': support_evidence['release'],
                    'platform': platform_evidence['release']}
        try:
            command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet && ' + command
                       + ' up -d --no-deps --wait --wait-timeout 240 platform support'):
                raise RuntimeError('Support administrator command deployment failed readiness')
            wait_for_discovery(ssh, ('platform', 'support'))
            support_document = actual_openapi(ssh, 'support')
            platform_document = actual_openapi(ssh, 'platform')
            result = verify(ssh, support_document)

            target(ssh, previous['support'], 'support')
            target(ssh, previous['platform'], 'platform')
            wait_for_discovery(ssh, ('platform', 'support'))
            previous_paths = actual_openapi(ssh, 'support').get('paths', {})
            forbidden = (
                ('/v1/admin/customer-service/quick-replies', 'get'),
                ('/v1/admin/customer-service/quick-replies', 'post'),
                ('/v1/admin/customer-service/quick-replies/{id}', 'delete'),
            )
            if any(method in previous_paths.get(path, {}) for path, method in forbidden):
                raise RuntimeError('Previous support release exposes current mutation routes')

            target(ssh, release, 'platform')
            target(ssh, release, 'support')
            wait_for_discovery(ssh, ('platform', 'support'))
            restored_support = actual_openapi(ssh, 'support')
            restored_platform = actual_openapi(ssh, 'platform')
            restored_result = verify(ssh, restored_support)

            for service in ('platform', 'support'):
                host = json.loads(capture(ssh,
                    f"docker inspect roamly-cloud-{service}-1 --format '{{{{json .HostConfig}}}}'"))
                if not host['ReadonlyRootfs'] or host['PortBindings']:
                    raise RuntimeError(service + ' container isolation differs')
                logs = capture(ssh, f'docker logs --since 120m --tail 4200 '
                               f'roamly-cloud-{service}-1 2>&1')
                if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|'
                             r'BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
                    raise RuntimeError(service + ' bounded log security check failed')
            published = [line for line in capture(
                ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith(
                    'roamly-cloud-gateway-1|') or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            try:
                target(ssh, previous['support'], 'support')
                target(ssh, previous['platform'], 'platform')
                wait_for_discovery(ssh, ('platform', 'support'))
            except Exception:
                pass
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = [*result['checks'],
                  'previous support/platform rollback and current release restore',
                  'restored administrator command verification rerun',
                  'read-only roots bounded logs and only Gateway port published']
        delivery = {
            'gitSha': sha, 'supportImageId': images['support'],
            'platformImageId': images['platform'], 'release': release,
            'verifiedAt': verified_at, 'checks': checks, 'allPassed': True,
            'supportDatabaseMigration': 'V2', 'platformDatabaseMigration': 'V6',
            'fixtureRows': restored_result['fixtureRows'],
            'adminClaimReplyImplemented': True, 'adminClaimReplyVerified': True,
            'adminStatusTransitionImplemented': True,
            'adminStatusTransitionVerified': True,
            'adminTransferImplemented': True,
            'adminTransferVerified': True,
            'adminTagImplemented': True,
            'adminTagVerified': True,
            'adminQuickReplyImplemented': True,
            'adminQuickReplyVerified': True,
            'adminAttachmentImplemented': True, 'adminAttachmentVerified': True,
            'supportAuditOutboxImplemented': True, 'supportAuditOutboxVerified': True,
            'platformSupportAuditImplemented': True, 'platformSupportAuditVerified': True,
            'platformOutageRecoveryVerified': True, 'concurrentClaimVerified': True,
            'attachmentRollbackVerified': True, 'rollbackVerified': True,
            'credentialsExposed': False, 'publishedPorts': [18080],
            'notVerified': ['process kill', 'power failure',
                            'multi-instance scheduling contention', 'TLS'],
            'notImplemented': ['SLA jobs'],
        }
        support_current = {**support_evidence}
        support_current.update({
            'gitSha': sha, 'imageId': images['support'], 'release': release,
            'verifiedAt': verified_at, 'databaseMigration': 'V2',
            'adminClaimReplyImplemented': True, 'adminClaimReplyVerified': True,
            'adminStatusTransitionImplemented': True,
            'adminStatusTransitionVerified': True,
            'adminTransferImplemented': True,
            'adminTransferVerified': True,
            'adminTagImplemented': True,
            'adminTagVerified': True,
            'adminQuickReplyImplemented': True,
            'adminQuickReplyVerified': True,
            'adminAttachmentImplemented': True, 'adminAttachmentVerified': True,
            'supportAuditOutboxImplemented': True, 'supportAuditOutboxVerified': True,
            'platformOutageRecoveryVerified': True,
            'latestVerificationEvidence':
                'docs/verification/support-admin-commands.json',
            'deployedOpenApiVerified': True, 'rollbackVerified': True,
            'readOnlyRootFilesystem': True, 'publishedPorts': [18080],
            'checks': checks, 'notImplemented': delivery['notImplemented'],
            'notVerified': delivery['notVerified'],
        })
        platform_current = {**platform_evidence}
        platform_current.update({
            'gitSha': sha, 'imageId': images['platform'], 'release': release,
            'verifiedAt': verified_at, 'databaseMigration': 'V6',
            'supportAuditTrusted': True,
            'supportAuditScope': ['platform.audit.support'],
            'supportAuditActions': [
                'CUSTOMER_SERVICE_TICKET_CLAIMED',
                'CUSTOMER_SERVICE_REPLY_CREATED',
                'CUSTOMER_SERVICE_INTERNAL_NOTE_CREATED',
                'CUSTOMER_SERVICE_STATUS_CHANGED',
                'CUSTOMER_SERVICE_TICKET_TRANSFERRED',
                'CUSTOMER_SERVICE_TAGS_REPLACED',
                'CUSTOMER_SERVICE_QUICK_REPLY_CREATED',
                'CUSTOMER_SERVICE_QUICK_REPLY_DELETED'],
            'latestVerificationEvidence':
                'docs/verification/support-admin-commands.json',
            'deployedOpenApiVerified': True, 'rollbackVerified': True,
            'readOnlyRootFilesystem': True, 'publishedPorts': [18080],
        })
        with ssh.open_sftp() as sftp:
            for name, value in (('support-verified.json', support_current),
                                ('platform-verified.json', platform_current)):
                with sftp.open(REMOTE_ROOT + '/' + name, 'w') as stream:
                    stream.write(json.dumps(value, ensure_ascii=False, indent=2))
        for path, value in (
                ('docs/verification/support-deployment.json', support_current),
                ('docs/verification/platform-deployment.json', platform_current),
                ('docs/verification/support-admin-commands.json', delivery),
                ('docs/openapi/support-deployed.json', restored_support),
                ('docs/openapi/platform-deployed.json', restored_platform)):
            (ROOT / path).write_text(
                json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && '
                     'docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks),
                          'supportImageId': images['support'],
                          'platformImageId': images['platform']}, indent=2))


if __name__ == '__main__':
    main()
