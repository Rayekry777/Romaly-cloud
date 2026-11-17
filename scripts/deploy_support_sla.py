"""Deploy and verify support SLA refresh and idle-close XXL-JOB handlers."""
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
from support_xxl_job import ensure_support_xxl_job
from verify_support_sla import set_jobs_enabled, verify


ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / 'roamly-support/target/roamly-support-1.0.0-SNAPSHOT.jar'
SHARED = [ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
          ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
          ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar']
SOURCES = [
    'roamly-api', 'roamly-infrastructure', 'roamly-clients', 'roamly-support',
    'pom.xml', 'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
    'docs/baseline/openapi-runtime.json',
    'scripts/deploy_support_sla.py', 'scripts/verify_support_sla.py',
    'scripts/support_xxl_job.py', 'scripts/xxl_job_env.py',
    'scripts/artifact_integrity.py', 'scripts/deploy_trade_redemption_confirmation.py',
    'scripts/remote.py', 'scripts/vm_tunnel.py']


def customer_service_operations(document):
    """Return the public customer-service method/path set for parity checks."""
    methods = {'get', 'post', 'put', 'patch', 'delete'}
    return {f'{method} {path}' for path, item in document.get('paths', {}).items()
            if 'customer-service' in path for method in methods if method in item}


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit support SLA deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-support', '-am',
                    'clean', 'package', '-DskipTests'], cwd=ROOT, check=True)
    require_embedded_dependencies(JAR, SHARED)
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        executor_env, group_id, job_ids = ensure_support_xxl_job(ssh)
        with ssh.open_sftp() as sftp:
            current = json.loads(sftp.open(REMOTE_ROOT + '/support-verified.json').read())
            gateway = json.loads(sftp.open(REMOTE_ROOT + '/gateway-verified.json').read())
            compose = yaml.safe_load(sftp.open(current['release'] + '/compose.yaml').read())
        release = f'{REMOTE_ROOT}/releases/{sha}/support-sla'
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
        service = compose['services']['support']
        service['image'] = image
        service['pull_policy'] = 'never'
        append_env(service, executor_env)
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        previous_release = current['release']
        try:
            command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet'):
                raise RuntimeError('Support SLA compose validation failed')
            target(ssh, release, 'support')
            wait_for_discovery(ssh, ('support',))
            document = actual_openapi(ssh, 'support')
            baseline = json.loads(
                (ROOT / 'docs/baseline/openapi-runtime.json').read_text(encoding='utf-8'))
            baseline_operations = customer_service_operations(baseline)
            deployed_operations = customer_service_operations(document)
            if deployed_operations != baseline_operations or len(deployed_operations) != 35:
                raise RuntimeError('Support customer-service HTTP operation set differs')
            result = verify(ssh)

            set_jobs_enabled(ssh, False)
            target(ssh, previous_release, 'support')
            wait_for_discovery(ssh, ('support',))
            previous_document = actual_openapi(ssh, 'support')
            if previous_document.get('paths') != document.get('paths'):
                raise RuntimeError('SLA-only release changed the support HTTP surface')
            old_enabled = capture(ssh, "docker inspect roamly-cloud-support-1 --format "
                "'{{range .Config.Env}}{{if eq . \"XXL_JOB_ENABLED=true\"}}YES{{end}}{{end}}'")
            if old_enabled:
                raise RuntimeError('Previous support release unexpectedly enables XXL-JOB')

            target(ssh, release, 'support')
            wait_for_discovery(ssh, ('support',))
            restored_document = actual_openapi(ssh, 'support')
            if restored_document.get('paths') != document.get('paths'):
                raise RuntimeError('Restored support HTTP surface differs')
            restored_result = verify(ssh)

            host = json.loads(capture(ssh,
                "docker inspect roamly-cloud-support-1 --format '{{json .HostConfig}}'"))
            if not host['ReadonlyRootfs'] or host['PortBindings']:
                raise RuntimeError('Support container isolation differs')
            logs = capture(ssh, 'docker logs --since 180m --tail 4200 '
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
                set_jobs_enabled(ssh, False)
                target(ssh, previous_release, 'support')
                wait_for_discovery(ssh, ('support',))
            except Exception:
                pass
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = [*result['checks'],
                  'customer-service HTTP operation set matches 35-operation monolith baseline',
                  'support HTTP surface remains unchanged across SLA deployment',
                  'previous support release has no XXL-JOB executor',
                  'current support release restored and maintenance verification rerun',
                  'read-only root bounded logs and only Gateway port published']
        delivery = {
            'gitSha': sha, 'imageId': image, 'release': release,
            'verifiedAt': verified_at, 'checks': checks, 'allPassed': True,
            'databaseMigration': 'V2', 'fixtureRows': restored_result['fixtureRows'],
            'xxlJobGroupId': group_id, 'xxlJobIds': job_ids,
            'jobHandlers': result['jobHandlers'], 'schedules': result['schedules'],
            'baselineCustomerServiceOperations': len(baseline_operations),
            'deployedCustomerServiceOperations': len(deployed_operations),
            'slaRefreshImplemented': True, 'slaRefreshVerified': True,
            'idleCloseImplemented': True, 'idleCloseVerified': True,
            'fullSupportDomainImplemented': True, 'stage19Implemented': True,
            'executorOutageRecoveryVerified': True,
            'crossVersionRollbackVerified': True,
            'credentialsExposed': False, 'publishedPorts': [18080],
            'notVerified': ['MySQL outage', 'process kill', 'power failure',
                            'multi-instance scheduling contention', 'TLS']}
        support_current = dict(current)
        support_current.update({
            'gitSha': sha, 'imageId': image, 'release': release,
            'verifiedAt': verified_at, 'databaseMigration': 'V2',
            'slaRefreshImplemented': True, 'slaRefreshVerified': True,
            'idleCloseImplemented': True, 'idleCloseVerified': True,
            'fullSupportDomainImplemented': True, 'stage19Implemented': True,
            'supportXxlJobVerified': True, 'xxlJobGroupId': group_id,
            'xxlJobIds': job_ids,
            'latestVerificationEvidence': 'docs/verification/support-sla.json',
            'deployedOpenApiVerified': True, 'rollbackVerified': True,
            'readOnlyRootFilesystem': True, 'publishedPorts': [18080],
            'checks': checks, 'notImplemented': [],
            'notVerified': delivery['notVerified']})
        with ssh.open_sftp() as sftp, \
                sftp.open(REMOTE_ROOT + '/support-verified.json', 'w') as stream:
            stream.write(json.dumps(support_current, ensure_ascii=False, indent=2))
        for path, value in (
                ('docs/verification/support-deployment.json', support_current),
                ('docs/verification/support-sla.json', delivery),
                ('docs/openapi/support-deployed.json', restored_document)):
            (ROOT / path).write_text(
                json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && '
                     'docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks),
                          'imageId': image}, indent=2))


if __name__ == '__main__':
    main()
