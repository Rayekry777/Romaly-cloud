"""Deploy and verify product audit Outbox delivery through XXL-JOB."""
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
from product_xxl_job import ensure_product_xxl_job
from remote import connect, execute, REMOTE_ROOT
from verify_product_audit_job import (set_job_enabled, verify,
                                      verify_previous_failure)


ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / 'roamly-product/target/roamly-product-1.0.0-SNAPSHOT.jar'
SHARED = [ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
          ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
          ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar']
SOURCES = ['roamly-api', 'roamly-infrastructure', 'roamly-clients', 'roamly-product',
    'pom.xml', 'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
    'scripts/deploy_product_audit_job.py', 'scripts/verify_product_audit_job.py',
    'scripts/verify_product_draft_create.py', 'scripts/product_xxl_job.py',
    'scripts/xxl_job_env.py', 'scripts/deploy_rocketmq.py',
    'scripts/artifact_integrity.py', 'scripts/deploy_trade_redemption_confirmation.py',
    'scripts/remote.py', 'scripts/vm_tunnel.py']


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT,
                                  text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit product audit deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-product', '-am',
                    'clean', 'package', '-DskipTests'], cwd=ROOT, check=True)
    require_embedded_dependencies(JAR, SHARED)
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        executor_env, group_id, job_id, outcome_job_id = ensure_product_xxl_job(ssh)
        with ssh.open_sftp() as sftp:
            current = json.loads(sftp.open(REMOTE_ROOT + '/product-verified.json').read())
            platform_current = json.loads(
                sftp.open(REMOTE_ROOT + '/platform-verified.json').read())
            gateway = json.loads(sftp.open(REMOTE_ROOT + '/gateway-verified.json').read())
            broker = json.loads(sftp.open(REMOTE_ROOT + '/rocketmq-verified.json').read())
            compose = yaml.safe_load(sftp.open(current['release'] + '/compose.yaml').read())
            platform_compose = yaml.safe_load(
                sftp.open(platform_current['release'] + '/compose.yaml').read())
        compose['services']['platform'] = platform_compose['services']['platform']
        release = f'{REMOTE_ROOT}/releases/{sha}/product-audit-job'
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
                        f'-t roamly-product:{sha} .'):
            raise RuntimeError('Product image build failed')
        image = capture(ssh,
            f"docker image inspect roamly-product:{sha} --format '{{{{.Id}}}}'")
        service = compose['services']['product']
        service['image'] = image
        service['pull_policy'] = 'never'
        append_env(service, executor_env)
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        previous_release = current['release']
        try:
            command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet'):
                raise RuntimeError('Product audit compose validation failed')
            target(ssh, release, 'product')
            wait_for_discovery(ssh, ('product',))
            document = actual_openapi(ssh, 'product')
            result = verify(ssh, release, broker['release'])

            set_job_enabled(ssh, False)
            target(ssh, previous_release, 'product')
            wait_for_discovery(ssh, ('product',))
            previous_document = actual_openapi(ssh, 'product')
            if previous_document.get('paths') != document.get('paths'):
                raise RuntimeError('Audit-only release changed product HTTP surface')
            old_failure_log = verify_previous_failure(ssh)
            set_job_enabled(ssh, False)

            target(ssh, release, 'product')
            wait_for_discovery(ssh, ('product',))
            restored_document = actual_openapi(ssh, 'product')
            restored_result = verify(ssh, release, broker['release'])
            host = json.loads(capture(ssh,
                "docker inspect roamly-cloud-product-1 --format '{{json .HostConfig}}'"))
            if not host['ReadonlyRootfs'] or host['PortBindings']:
                raise RuntimeError('Product container isolation differs')
            logs = capture(ssh, 'docker logs --since 180m --tail 5000 '
                           'roamly-cloud-product-1 2>&1')
            if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|'
                         r'BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
                raise RuntimeError('Product bounded log security check failed')
            published = [line for line in capture(
                ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith(
                    'roamly-cloud-gateway-1|') or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            try:
                set_job_enabled(ssh, False)
                target(ssh, previous_release, 'product')
                target(ssh, platform_current['release'], 'platform')
                wait_for_discovery(ssh, ('platform', 'product'))
            except Exception:
                pass
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = [*result['checks'],
                  'product HTTP surface remains unchanged across deployment',
                  'previous image cannot execute product audit job',
                  'current image restored and full business verification rerun',
                  'read-only root bounded logs and only Gateway port published']
        delivery = {'gitSha': sha, 'imageId': image, 'release': release,
            'verifiedAt': verified_at, 'checks': checks, 'allPassed': True,
            'databaseMigration': 'V2', 'fixtureRows': restored_result['fixtureRows'],
            'xxlJobGroupId': group_id, 'xxlJobId': job_id,
            'jobHandler': 'productAuditDelivery', 'schedule': result['schedule'],
            'globalOutcomeXxlJobId': outcome_job_id,
            'globalOutcomeHandler': 'productGlobalOutcomeRecovery',
            'globalOutcomeSchedule': result['globalOutcomeSchedule'],
            'globalOutcomeHeldFailureVerified': True,
            'successLogs': result['successLogs'], 'failureLogs': result['failureLogs'],
            'previousImageFailureLogId': old_failure_log,
            'localSchedulerDisabledVerified': True,
            'brokerOutageRecoveryVerified': True,
            'platformInboxDedupVerified': True, 'crossVersionRollbackVerified': True,
            'credentialsExposed': False, 'publishedPorts': [18080],
            'notVerified': ['power failure', 'multi-broker failover',
                            'multi-instance scheduling contention', 'TLS']}
        product_current = dict(current)
        product_current.update({'gitSha': sha, 'imageId': image, 'release': release,
            'verifiedAt': verified_at, 'productAuditXxlJobImplemented': True,
            'productAuditXxlJobVerified': True,
            'productAuditLocalFallbackDisabled': True,
            'productGlobalOutcomeXxlJobImplemented': True,
            'productGlobalOutcomeXxlJobVerified': True,
            'productGlobalOutcomeLocalFallbackDisabled': True,
            'xxlJobGroupId': group_id, 'xxlJobId': job_id,
            'latestVerificationEvidence': 'docs/verification/product-audit-job.json',
            'deployedOpenApiVerified': True, 'rollbackVerified': True,
            'readOnlyRootFilesystem': True, 'publishedPorts': [18080],
            'checks': checks, 'notVerified': delivery['notVerified']})
        with ssh.open_sftp() as sftp, \
                sftp.open(REMOTE_ROOT + '/product-verified.json', 'w') as stream:
            stream.write(json.dumps(product_current, ensure_ascii=False, indent=2))
        for path, value in (
                ('docs/verification/product-deployment.json', product_current),
                ('docs/verification/product-audit-job.json', delivery),
                ('docs/openapi/product-deployed.json', restored_document)):
            (ROOT / path).write_text(
                json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && '
                     'docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks),
                          'imageId': image}, indent=2))


if __name__ == '__main__':
    main()
