"""Deploy and verify the administrator support read-only workbench slice."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess

import yaml

from artifact_integrity import require_embedded_dependencies
from deploy_trade_redemption_confirmation import (actual_openapi, append_env, capture,
                                                   target, wait_for_discovery)
from remote import connect, execute, REMOTE_ROOT
from support_admin_identity_env import ensure_support_admin_identity_env
from verify_support_admin_query import verify


ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / 'roamly-support/target/roamly-support-1.0.0-SNAPSHOT.jar'
SOURCES = [
    'roamly-api', 'roamly-infrastructure', 'roamly-clients', 'roamly-support',
    'pom.xml', 'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
    'scripts/deploy_support_admin_query.py', 'scripts/verify_support_admin_query.py',
    'scripts/support_admin_identity_env.py', 'scripts/support_identity_env.py',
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
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-support', '-am',
                    'clean', 'package', '-DskipTests'], cwd=ROOT, check=True)
    shared = [ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar']
    require_embedded_dependencies(JAR, shared)
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        environment = ensure_support_admin_identity_env(ssh)
        with ssh.open_sftp() as sftp:
            support_evidence = json.loads(
                sftp.open(REMOTE_ROOT + '/support-verified.json').read())
            identity_evidence = json.loads(
                sftp.open(REMOTE_ROOT + '/identity-verified.json').read())
            gateway_evidence = json.loads(
                sftp.open(REMOTE_ROOT + '/gateway-verified.json').read())
            support_compose = yaml.safe_load(
                sftp.open(support_evidence['release'] + '/compose.yaml').read())
            identity_compose = yaml.safe_load(
                sftp.open(identity_evidence['release'] + '/compose.yaml').read())
        compose = support_compose
        compose['services']['identity'] = identity_compose['services']['identity']
        release = f'{REMOTE_ROOT}/releases/{sha}/support-admin-query'
        directory = release + '/support'
        with ssh.open_sftp() as sftp:
            for path in (f'{REMOTE_ROOT}/releases/{sha}', release, directory):
                try:
                    sftp.mkdir(path, mode=0o700)
                except IOError:
                    sftp.stat(path)
            sftp.put(str(JAR), directory + '/application.jar')
            sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), directory + '/Dockerfile')
            sftp.put(str(ROOT / '.runtime/Healthcheck.class'),
                     directory + '/Healthcheck.class')

        base = gateway_evidence['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
            raise RuntimeError('Invalid immutable Java runtime image')
        if execute(ssh, f'cd {directory} && docker build '
                   f'--build-arg JAVA_RUNTIME_IMAGE={base} '
                   f'--label org.opencontainers.image.revision={sha} '
                   f'-t roamly-support:{sha} .'):
            raise RuntimeError('Support image build failed')
        image = capture(ssh,
            f"docker image inspect roamly-support:{sha} --format '{{{{.Id}}}}'")
        if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
            raise RuntimeError('Invalid support image ID')
        compose['services']['support']['image'] = image
        compose['services']['support']['pull_policy'] = 'never'
        append_env(compose['services']['identity'], environment['identityReceiver'])
        append_env(compose['services']['support'], environment['supportAdminCaller'])
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        previous = {
            'identity': identity_evidence['release'],
            'support': support_evidence['release'],
        }
        try:
            command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet && ' + command
                       + ' up -d --no-deps --wait --wait-timeout 240 identity support'):
                raise RuntimeError('Support administrator deployment failed readiness')
            wait_for_discovery(ssh, ('identity', 'support'))
            document = actual_openapi(ssh, 'support')
            result = verify(ssh, document)

            target(ssh, previous['support'], 'support')
            target(ssh, previous['identity'], 'identity')
            wait_for_discovery(ssh, ('identity', 'support'))
            previous_paths = actual_openapi(ssh, 'support').get('paths', {})
            if any(path.startswith('/v1/admin/customer-service/tickets')
                   for path in previous_paths):
                raise RuntimeError('Previous support release exposes administrator routes')

            target(ssh, release, 'identity')
            target(ssh, release, 'support')
            wait_for_discovery(ssh, ('identity', 'support'))
            restored = actual_openapi(ssh, 'support')
            expected = {
                ('/v1/admin/customer-service/tickets', 'get'):
                    'listAdminCustomerServiceTickets',
                ('/v1/admin/customer-service/tickets/{id}', 'get'):
                    'getAdminCustomerServiceTicket',
                ('/v1/admin/customer-service/tickets/{id}/messages', 'get'):
                    'listAdminCustomerServiceMessages',
            }
            if any(restored.get('paths', {}).get(path, {}).get(method, {}).get(
                    'operationId') != operation
                    for (path, method), operation in expected.items()):
                raise RuntimeError('Current support administrator routes were not restored')
            restored_result = verify(ssh, restored)

            for service in ('identity', 'support'):
                host = json.loads(capture(ssh,
                    f"docker inspect roamly-cloud-{service}-1 --format '{{{{json .HostConfig}}}}'"))
                if not host['ReadonlyRootfs'] or host['PortBindings']:
                    raise RuntimeError(service + ' container isolation differs')
                logs = capture(ssh, f'docker logs --since 120m --tail 3200 '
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
                target(ssh, previous['identity'], 'identity')
                wait_for_discovery(ssh, ('identity', 'support'))
            except Exception:
                pass
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = [*result['checks'],
                  'previous identity/support rollback and current release restore',
                  'restored administrator support verification rerun',
                  'read-only roots bounded logs and only Gateway port published']
        delivery = {
            'gitSha': sha, 'supportImageId': image,
            'identityImageId': identity_evidence['imageId'], 'release': release,
            'verifiedAt': verified_at, 'checks': checks, 'allPassed': True,
            'databaseMigration': 'V2', 'fixtureRows': restored_result['fixtureRows'],
            'adminQueryImplemented': True, 'adminQueryVerified': True,
            'identityPermissionVerified': True, 'identityOutageVerified': True,
            'businessFactsReadOnlyVerified': True, 'rollbackVerified': True,
            'credentialsExposed': False, 'publishedPorts': [18080],
            'notVerified': ['administrator claim reply status transfer and tags',
                            'administrator attachments and quick replies',
                            'SLA jobs', 'process kill', 'power failure',
                            'multi-instance contention', 'TLS'],
        }
        support_current = {**support_evidence}
        support_current.update({
            'gitSha': sha, 'imageId': image, 'release': release,
            'verifiedAt': verified_at, 'databaseMigration': 'V2',
            'adminQueryImplemented': True, 'adminQueryVerified': True,
            'supportAdminIdentityKeyId': 'support-identity-admin-v1',
            'latestVerificationEvidence':
                'docs/verification/support-admin-query.json',
            'deployedOpenApiVerified': True, 'rollbackVerified': True,
            'readOnlyRootFilesystem': True, 'publishedPorts': [18080],
            'checks': checks,
            'notImplemented': ['administrator mutations and attachments',
                               'tag and quick reply management', 'SLA tasks'],
            'notVerified': delivery['notVerified'],
        })
        identity_current = {**identity_evidence}
        identity_current.update({
            'release': release, 'verifiedAt': verified_at,
            'supportAdminVerificationTrusted': True,
            'supportAdminVerificationScopes': ['identity.admin.verify'],
        })
        with ssh.open_sftp() as sftp:
            for name, value in (('support-verified.json', support_current),
                                ('identity-verified.json', identity_current)):
                with sftp.open(REMOTE_ROOT + '/' + name, 'w') as stream:
                    stream.write(json.dumps(value, ensure_ascii=False, indent=2))
        for path, value in (
                ('docs/verification/support-deployment.json', support_current),
                ('docs/verification/identity-deployment.json', identity_current),
                ('docs/verification/support-admin-query.json', delivery),
                ('docs/openapi/support-deployed.json', restored)):
            (ROOT / path).write_text(
                json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && '
                     'docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks),
                          'imageId': image}, indent=2))


if __name__ == '__main__':
    main()
