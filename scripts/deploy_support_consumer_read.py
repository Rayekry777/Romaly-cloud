"""Deploy and verify support consumer read, cursor, close and reopen slices."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess

import yaml

from artifact_integrity import require_embedded_dependencies
from deploy_trade_redemption_confirmation import actual_openapi, capture, wait_for_discovery
from remote import connect, execute, REMOTE_ROOT
from support_identity_env import ensure_support_identity_env
from verify_support_consumer_read import verify


ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / 'roamly-support/target/roamly-support-1.0.0-SNAPSHOT.jar'
SOURCES = [
    'roamly-api', 'roamly-infrastructure', 'roamly-clients', 'roamly-support',
    'pom.xml', 'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
    'scripts/deploy_support_consumer_read.py',
    'scripts/verify_support_consumer_read.py',
    'scripts/support_identity_env.py', 'scripts/service_identity_keys.py',
    'scripts/deploy_trade_redemption_confirmation.py',
    'scripts/artifact_integrity.py', 'scripts/remote.py', 'scripts/vm_tunnel.py']


def append_env(service, path):
    values = service.get('env_file', [])
    values = [values] if isinstance(values, str) else list(values)
    service['env_file'] = list(dict.fromkeys([*values, path]))


def target_pair(ssh, release):
    command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    if execute(ssh, command
               + ' up -d --no-deps --wait --wait-timeout 240 identity support'):
        raise RuntimeError('Identity and support deployment failed')


def main():
    sha = subprocess.check_output(
        ['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(
            ['git', 'status', '--porcelain', '--', *SOURCES],
            cwd=ROOT, text=True).strip():
        raise SystemExit('Commit support consumer read sources and deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([
        maven, '--no-transfer-progress', '-pl', 'roamly-support', '-am',
        'clean', 'package', '-DskipTests'
    ], cwd=ROOT, check=True)
    shared = [
        ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
        ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
        ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar']
    require_embedded_dependencies(JAR, shared)
    subprocess.run([
        'javac', '--release', '21', '-d', str(ROOT / '.runtime'),
        str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        identity_environment = ensure_support_identity_env(ssh)
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + '/support-verified.json') as stream:
                previous = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + '/gateway-verified.json') as stream:
                gateway = json.loads(stream.read())
            with sftp.open(previous['release'] + '/compose.yaml') as stream:
                compose = yaml.safe_load(stream.read())

        release = f'{REMOTE_ROOT}/releases/{sha}/support-consumer-read'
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

        base = gateway['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
            raise RuntimeError('Invalid immutable Java runtime image')
        if execute(ssh,
                f'cd {directory} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} '
                f'--label org.opencontainers.image.revision={sha} '
                f'-t roamly-support:{sha} .'):
            raise RuntimeError('Support image build failed')
        image = capture(
            ssh, f"docker image inspect roamly-support:{sha} --format '{{{{.Id}}}}'")
        if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
            raise RuntimeError('Invalid support image ID')

        compose['services']['support']['image'] = image
        compose['services']['support']['pull_policy'] = 'never'
        append_env(compose['services']['support'], identity_environment['supportCaller'])
        append_env(compose['services']['identity'], identity_environment['identityReceiver'])
        with ssh.open_sftp() as sftp, \
                sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        previous_release = previous['release']
        try:
            target_pair(ssh, release)
            wait_for_discovery(ssh, ('identity', 'support'))
            result = verify(ssh)

            target_pair(ssh, previous_release)
            wait_for_discovery(ssh, ('identity', 'support'))
            previous_api = actual_openapi(ssh, 'support')
            previous_paths = previous_api.get('paths', {})
            if previous_paths.get('/v1/users/me/customer-service/tickets', {}).get(
                    'get', {}).get('operationId') != 'listMyCustomerServiceTickets' \
                    or previous_paths.get(
                        '/v1/users/me/customer-service/tickets/{id}', {}).get(
                        'get', {}).get('operationId') != 'getMyCustomerServiceTicket' \
                    or previous_paths.get(
                        '/v1/users/me/customer-service/tickets/{id}/messages', {}).get(
                        'get', {}).get('operationId') != 'listMyCustomerServiceMessages' \
                    or previous_paths.get(
                        '/v1/users/me/customer-service/tickets/{id}/messages', {}).get(
                        'post') is not None \
                    or previous_paths.get(
                        '/v1/users/me/customer-service/tickets/{id}/closure', {}).get(
                        'post', {}).get('operationId') != 'closeMyCustomerServiceTicket' \
                    or previous_paths.get(
                        '/v1/users/me/customer-service/tickets/{id}/reopening', {}).get(
                        'post', {}).get('operationId') != 'reopenMyCustomerServiceTicket':
                raise RuntimeError('Previous support consumer lifecycle release differs')

            target_pair(ssh, release)
            wait_for_discovery(ssh, ('identity', 'support'))
            restored_api = actual_openapi(ssh, 'support')
            paths = restored_api.get('paths', {})
            if paths.get('/v1/users/me/customer-service/tickets', {}).get(
                    'get', {}).get('operationId') != 'listMyCustomerServiceTickets' \
                    or paths.get('/v1/users/me/customer-service/tickets/{id}', {}).get(
                        'get', {}).get('operationId') != 'getMyCustomerServiceTicket' \
                    or paths.get(
                        '/v1/users/me/customer-service/tickets/{id}/messages', {}).get(
                        'get', {}).get('operationId') != 'listMyCustomerServiceMessages' \
                    or paths.get(
                        '/v1/users/me/customer-service/tickets/{id}/messages', {}).get(
                        'post', {}).get('operationId') != 'replyMyCustomerServiceTicket' \
                    or paths.get(
                        '/v1/users/me/customer-service/tickets/{id}/closure', {}).get(
                        'post', {}).get('operationId') != 'closeMyCustomerServiceTicket' \
                    or paths.get(
                        '/v1/users/me/customer-service/tickets/{id}/reopening', {}).get(
                        'post', {}).get('operationId') != 'reopenMyCustomerServiceTicket':
                raise RuntimeError('Current support consumer routes were not restored')

            host = json.loads(capture(
                ssh, "docker inspect roamly-cloud-support-1 "
                     "--format '{{json .HostConfig}}'"))
            if not host['ReadonlyRootfs'] or host['PortBindings']:
                raise RuntimeError('Support container isolation differs')
            logs = capture(
                ssh, 'docker logs --since 90m --tail 1800 '
                     'roamly-cloud-support-1 2>&1')
            if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|'
                         r'BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
                raise RuntimeError('Support bounded log security check failed')
            published = [line for line in capture(
                ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 \
                    or not published[0].startswith('roamly-cloud-gateway-1|') \
                    or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            try:
                target_pair(ssh, previous_release)
                wait_for_discovery(ssh, ('identity', 'support'))
            except Exception:
                pass
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = [*result['checks'],
                  'previous support rollback and current consumer reply restore',
                  'read-only root, bounded logs and only Gateway port published']
        delivery = {
            'gitSha': sha,
            'imageId': image,
            'release': release,
            'verifiedAt': verified_at,
            'checks': checks,
            'allPassed': True,
            'databaseMigration': 'V2',
            'flywayVersions': result['flywayVersions'],
            'fixtureRows': result['fixtureRows'],
            'deployedOpenApiVerified': True,
            'consumerTicketReadImplemented': True,
            'consumerTicketReadVerified': True,
            'consumerMessageCursorImplemented': True,
            'consumerMessageCursorVerified': True,
            'consumerTicketLifecycleImplemented': True,
            'consumerTicketLifecycleVerified': True,
            'consumerTicketReplyImplemented': True,
            'consumerTicketReplyVerified': True,
            'identityOutageVerified': True,
            'ticketMessageAttachmentFactsUnchanged': True,
            'readCursorAdvanceVerified': True,
            'replyAttachmentAtomicityVerified': True,
            'replyConcurrencyVerified': True,
            'rollbackVerified': True,
            'credentialsExposed': False,
            'publishedPorts': [18080],
            'notVerified': [
                'consumer ticket creation',
                'merchant tickets', 'administrator workbench',
                'attachment upload and content download', 'tag and transfer writes',
                'SLA scheduled tasks', 'process kill', 'power failure',
                'multi-instance contention', 'TLS']
        }
        documented = json.loads(
            (ROOT / 'docs/verification/support-deployment.json')
            .read_text(encoding='utf-8'))
        current = {**previous, **documented}
        current.update({
            'gitSha': sha,
            'imageId': image,
            'release': release,
            'verifiedAt': verified_at,
            'databaseMigration': 'V2',
            'flywayVersions': ['1', '2'],
            'consumerTicketReadImplemented': True,
            'consumerTicketReadVerified': True,
            'consumerMessageCursorImplemented': True,
            'consumerMessageCursorVerified': True,
            'consumerTicketLifecycleImplemented': True,
            'consumerTicketLifecycleVerified': True,
            'consumerTicketReplyImplemented': True,
            'consumerTicketReplyVerified': True,
            'latestVerificationEvidence':
                'docs/verification/support-consumer-reply.json',
            'deployedOpenApiVerified': True,
            'rollbackVerified': True,
            'readOnlyRootFilesystem': True,
            'publishedPorts': [18080],
            'checks': checks,
            'notImplemented': [
                'consumer ticket create', 'merchant tickets',
                'administrator workbench', 'attachment commands and content',
                'tag and transfer writes', 'SLA tasks'],
            'notVerified': delivery['notVerified']
        })
        with ssh.open_sftp() as sftp, \
                sftp.open(REMOTE_ROOT + '/support-verified.json', 'w') as stream:
            stream.write(json.dumps(current, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/support-deployment.json').write_text(
            json.dumps(current, ensure_ascii=False, indent=2) + '\n',
            encoding='utf-8')
        (ROOT / 'docs/verification/support-consumer-reply.json').write_text(
            json.dumps(delivery, ensure_ascii=False, indent=2) + '\n',
            encoding='utf-8')
        (ROOT / 'docs/openapi/support-deployed.json').write_text(
            json.dumps(restored_api, ensure_ascii=False, indent=2) + '\n',
            encoding='utf-8')
        execute(ssh,
                'docker image prune -f >/dev/null && '
                'docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({
            'gitSha': sha,
            'checks': len(checks),
            'supportImageId': image
        }, indent=2))


if __name__ == '__main__':
    main()
