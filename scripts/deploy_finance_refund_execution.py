"""Deploy and verify the finance refund execution slice on the authorized VM."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess

import yaml

from artifact_integrity import require_embedded_dependencies
from deploy_rocketmq import compose_command as rocketmq_compose, wait_registered
from deploy_trade_redemption_confirmation import (actual_openapi, append_env, capture,
                                                   target, wait_for_discovery)
from finance_refund_env import ensure_finance_refund_env
from finance_xxl_job import ensure_finance_xxl_job
from remote import connect, execute, REMOTE_ROOT
from rocketmq_security import ensure_security, SECURITY
from verify_finance_refund_execution import verify


ROOT = Path(__file__).resolve().parents[1]
SERVICES = ('trade', 'finance')
JARS = {name: ROOT / f'roamly-{name}/target/roamly-{name}-1.0.0-SNAPSHOT.jar'
        for name in SERVICES}
PROBE_JAR = ROOT / 'verification/rocketmq-probe/target/rocketmq-probe-1.0.0-SNAPSHOT.jar'
SOURCES = [
    'roamly-api', 'roamly-clients', 'roamly-infrastructure', 'roamly-trade',
    'roamly-finance', 'verification/rocketmq-probe', 'pom.xml',
    'deploy/Dockerfile.runtime', 'deploy/Dockerfile.rocketmq-probe',
    'deploy/Healthcheck.java', 'scripts/deploy_finance_refund_execution.py',
    'scripts/verify_finance_refund_execution.py', 'scripts/finance_refund_env.py',
    'scripts/finance_xxl_job.py', 'scripts/xxl_job_env.py',
    'scripts/rocketmq_security.py', 'scripts/deploy_rocketmq.py',
    'scripts/deploy_trade_redemption_confirmation.py', 'scripts/service_identity_keys.py',
    'scripts/artifact_integrity.py', 'scripts/remote.py', 'scripts/vm_tunnel.py']


def probe(ssh, image, mode, role, secrets):
    command = (f'docker run --rm --network roamly-cloud_default --memory 384m --read-only '
        f'--cap-drop ALL --security-opt no-new-privileges:true '
        f'--tmpfs /tmp:rw,noexec,nosuid,size=32m '
        f'--mount type=bind,source={SECURITY}/{role}.json,'
        f'target=/run/roamly/credentials.json,readonly {image} {mode}')
    _, out, err = ssh.exec_command(command, timeout=180)
    output = out.read().decode(); errors = err.read().decode()
    if any(value in output + errors for value in secrets.values()):
        raise RuntimeError('RocketMQ probe emitted credential material')
    if out.channel.recv_exit_status():
        failure = re.search(r'检查失败，mode=([^\r\n]+)', output + errors)
        raise RuntimeError('RocketMQ probe failed: '
                           + (failure.group(1) if failure else mode))
    if len(re.findall(r'ROAMLY_PROBE_RESULT', output)) != 1:
        raise RuntimeError('RocketMQ probe result count differs: ' + mode)


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit refund execution deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl',
                    'roamly-trade,roamly-finance,verification/rocketmq-probe', '-am',
                    'clean', 'package', '-DskipTests'], cwd=ROOT, check=True)
    shared = [ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar']
    for jar in JARS.values():
        require_embedded_dependencies(jar, shared)
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        credentials = ensure_security(ssh)
        identities = ensure_finance_refund_env(ssh)
        executor_env, group_id, job_ids = ensure_finance_xxl_job(ssh)
        evidence = {}
        composes = {}
        with ssh.open_sftp() as sftp:
            for name in (*SERVICES, 'gateway', 'rocketmq'):
                with sftp.open(f'{REMOTE_ROOT}/{name}-verified.json') as stream:
                    evidence[name] = json.loads(stream.read())
            for name in SERVICES:
                with sftp.open(evidence[name]['release'] + '/compose.yaml') as stream:
                    composes[name] = yaml.safe_load(stream.read())
        compose = composes['finance']
        compose['services']['trade'] = composes['trade']['services']['trade']
        release = f'{REMOTE_ROOT}/releases/{sha}/finance-refund-execution'
        probe_release = release + '/rocketmq-probe'
        with ssh.open_sftp() as sftp:
            for directory in (f'{REMOTE_ROOT}/releases/{sha}', release, probe_release,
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
            sftp.put(str(PROBE_JAR), probe_release + '/application.jar')
            sftp.put(str(ROOT / 'deploy/Dockerfile.rocketmq-probe'), probe_release + '/Dockerfile')

        base = evidence['gateway']['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
            raise RuntimeError('Invalid immutable Java runtime image')
        images = {}
        for name in SERVICES:
            directory = release + '/' + name
            if execute(ssh, f'cd {directory} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} '
                       f'--label org.opencontainers.image.revision={sha} -t roamly-{name}:{sha} .'):
                raise RuntimeError(name + ' image build failed')
            images[name] = capture(ssh,
                f"docker image inspect roamly-{name}:{sha} --format '{{{{.Id}}}}'")
            compose['services'][name]['image'] = images[name]
            compose['services'][name]['pull_policy'] = 'never'
            environment = compose['services'][name].setdefault('environment', {})
            environment['SEATA_ENABLED'] = 'true'
        if execute(ssh, f'cd {probe_release} && docker build '
                   f'--build-arg JAVA_RUNTIME_IMAGE={base} '
                   f'--label org.opencontainers.image.revision={sha} '
                   f'-t roamly-rocketmq-probe:{sha} .'):
            raise RuntimeError('RocketMQ probe image build failed')
        probe_image = capture(ssh,
            f"docker image inspect roamly-rocketmq-probe:{sha} --format '{{{{.Id}}}}'")
        probe(ssh, probe_image, 'bootstrap', 'bootstrap', credentials)
        for mode, role in (('finance-producer-acl', 'finance-event-producer'),
                           ('finance-consumer-acl', 'finance-refund-consumer'),
                           ('finance-dead-letter-acl', 'finance-dead-letter-producer')):
            probe(ssh, probe_image, mode, role, credentials)

        append_env(compose['services']['trade'], identities['tradeReceiver'])
        append_env(compose['services']['finance'], identities['financeCaller'])
        append_env(compose['services']['finance'], executor_env)
        append_env(compose['services']['finance'], SECURITY + '/finance-refund-execution.env')
        compose['services']['finance']['expose'] = ['9995']
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        previous = {name: evidence[name]['release'] for name in SERVICES}
        rocket = rocketmq_compose(evidence['rocketmq']['release'])
        stop_broker = lambda: capture(ssh, rocket + ' stop rocketmq-broker rocketmq-nameserver')
        def start_broker():
            capture(ssh, rocket + ' up -d --no-deps --wait --wait-timeout 180 '
                    'rocketmq-nameserver rocketmq-broker')
            wait_registered(ssh)
        try:
            command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet && ' + command
                       + ' up -d --no-deps --wait --wait-timeout 240 ' + ' '.join(SERVICES)):
                raise RuntimeError('Refund execution deployment failed readiness')
            wait_for_discovery(ssh, SERVICES)
            result = verify(ssh, stop_broker, start_broker)
            deployed_trade = actual_openapi(ssh, 'trade')
            deployed_finance = actual_openapi(ssh, 'finance')
            operation = deployed_trade.get('paths', {}).get(
                '/internal/v1/refunds/results', {}).get('post', {})
            if operation.get('operationId') != 'applyRefundExecutionResult' \
                    or operation.get('security') != [{'ServiceIdentity': []}]:
                raise RuntimeError('Trade refund result OpenAPI differs')
            for name in reversed(SERVICES):
                target(ssh, previous[name], name)
            wait_for_discovery(ssh, SERVICES)
            previous_trade = actual_openapi(ssh, 'trade')
            if '/internal/v1/refunds/results' in previous_trade.get('paths', {}):
                raise RuntimeError('Previous trade unexpectedly exposes refund result route')
            for name in SERVICES:
                target(ssh, release, name)
            wait_for_discovery(ssh, SERVICES)
            if actual_openapi(ssh, 'trade').get('paths', {}).get(
                    '/internal/v1/refunds/results', {}).get('post', {}).get(
                        'operationId') != 'applyRefundExecutionResult':
                raise RuntimeError('Current refund result route was not restored')
            for name in SERVICES:
                host = json.loads(capture(ssh, f"docker inspect roamly-cloud-{name}-1 "
                    "--format '{{json .HostConfig}}'"))
                if not host['ReadonlyRootfs'] or host['PortBindings']:
                    raise RuntimeError(name + ' container isolation differs')
            published = [line for line in capture(ssh,
                "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
                    or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            try:
                start_broker()
            except Exception:
                pass
            for name in SERVICES:
                try:
                    target(ssh, previous[name], name)
                except Exception:
                    pass
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = [*result['checks'], 'dedicated RocketMQ ACL probes',
                  'actual OpenAPI and cross-version rollback/restore',
                  'read-only roots and only Gateway port published']
        not_verified = ['poison-message dead-letter query and manual replay',
                        'process kill during external call', 'power failure',
                        'multi-instance lease contention', 'TLS']
        delivery = {'gitSha': sha, 'verifiedAt': verified_at, 'checks': checks,
            'allPassed': True, 'imageIds': images, 'probeImageId': probe_image,
            'release': release, 'xxlJobGroupId': group_id, 'xxlJobIds': job_ids,
            'fixtureRows': 0, 'seataCommitVerified': True, 'seataRollbackVerified': True,
            'brokerRecoveryVerified': True, 'expiredLeaseRecoveryVerified': True,
            'duplicateConsumptionVerified': True, 'deadLetterVerified': False,
            'deployedOpenApiVerified': True, 'rollbackVerified': True,
            'credentialsExposed': False, 'publishedPorts': [18080],
            'notVerified': not_verified}
        for name in SERVICES:
            current = {**evidence[name], **json.loads(
                (ROOT / f'docs/verification/{name}-deployment.json').read_text(encoding='utf-8'))}
            current.update({'gitSha': sha, 'imageId': images[name], 'release': release,
                'verifiedAt': verified_at,
                'latestVerificationEvidence': 'docs/verification/finance-refund-execution.json',
                'deployedOpenApiVerified': True, 'rollbackVerified': True,
                'readOnlyRootFilesystem': True, 'publishedPorts': [18080],
                'checks': checks, 'notVerified': not_verified})
            if name == 'trade':
                current.update(refundExecutionResultCommandImplemented=True,
                               refundExecutionResultCommandVerified=True)
            else:
                current.update(refundExecutionWorkerImplemented=True,
                               refundExecutionWorkerVerified=True,
                               financeRocketMqAclVerified=True,
                               financeXxlJobVerified=True)
            with ssh.open_sftp() as sftp, sftp.open(
                    f'{REMOTE_ROOT}/{name}-verified.json', 'w') as stream:
                stream.write(json.dumps(current, ensure_ascii=False, indent=2))
            (ROOT / f'docs/verification/{name}-deployment.json').write_text(
                json.dumps(current, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/verification/finance-refund-execution.json').write_text(
            json.dumps(delivery, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/trade-deployed.json').write_text(
            json.dumps(deployed_trade, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/finance-deployed.json').write_text(
            json.dumps(deployed_finance, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && '
                     'docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks), 'imageIds': images}, indent=2))


if __name__ == '__main__':
    main()
