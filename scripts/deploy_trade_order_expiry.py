"""Deploy the committed trade expiry scanner and verify Seata rollback and XXL-JOB recovery."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess
import time

import yaml

from artifact_integrity import require_embedded_dependencies
from remote import connect, execute, REMOTE_ROOT
from trade_xxl_job import ensure_trade_xxl_job
from verify_trade_order_expiry import verify, verify_restored_runtime


ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / 'roamly-trade/target/roamly-trade-1.0.0-SNAPSHOT.jar'
SOURCES = ['roamly-api', 'roamly-clients', 'roamly-infrastructure', 'roamly-trade', 'pom.xml',
           'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
           'scripts/deploy_trade_order_expiry.py', 'scripts/verify_trade_order_expiry.py',
           'scripts/trade_xxl_job.py', 'scripts/xxl_job_env.py', 'scripts/remote.py',
           'scripts/vm_tunnel.py', 'scripts/artifact_integrity.py']


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=300)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1800:] or 'Remote deployment command failed')
    return value


def target(ssh, release):
    command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 240 trade'):
        raise RuntimeError('Trade deployment failed')


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit trade expiry sources and deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-trade', '-am',
                    'clean', 'package', '-DskipTests'], cwd=ROOT, check=True)
    shared = [ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar']
    require_embedded_dependencies(JAR, shared)
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        executor_env, group_id, job_id = ensure_trade_xxl_job(ssh)
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + '/trade-verified.json') as stream:
                previous = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + '/gateway-verified.json') as stream:
                gateway = json.loads(stream.read())
            with sftp.open(previous['release'] + '/compose.yaml') as stream:
                compose = yaml.safe_load(stream.read())
            release = f'{REMOTE_ROOT}/releases/{sha}/trade'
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
                   f'--label org.opencontainers.image.revision={sha} -t roamly-trade:{sha} .'):
            raise RuntimeError('Trade image build failed')
        image = capture(ssh, f"docker image inspect roamly-trade:{sha} --format '{{{{.Id}}}}'")
        if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
            raise RuntimeError('Invalid trade image ID')
        service = compose['services']['trade']
        service['image'] = image
        service['pull_policy'] = 'never'
        env_files = service.setdefault('env_file', [])
        if executor_env not in env_files:
            env_files.append(executor_env)
        service['expose'] = ['9996']
        environment = service.setdefault('environment', {})
        environment['SEATA_ENABLED'] = 'true'
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        try:
            command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet && ' + command
                       + ' up -d --no-deps --wait --wait-timeout 240 trade'):
                raise RuntimeError('Trade expiry deployment failed readiness')
            result = verify(ssh)
            target(ssh, previous['release'])
            restored_after = int(time.time())
            target(ssh, release)
            restored_runtime = verify_restored_runtime(ssh, restored_after)
            host = json.loads(capture(ssh,
                "docker inspect roamly-cloud-trade-1 --format '{{json .HostConfig}}'"))
            if not host['ReadonlyRootfs'] or host['PortBindings']:
                raise RuntimeError('Trade container isolation differs')
            published = [line for line in capture(ssh,
                "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
                    or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            try:
                target(ssh, previous['release'])
            except Exception:
                pass
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = result['checks'] + ['previous trade rollback and current restore']
        evidence = {'gitSha': sha, 'tradeImageId': image, 'tradeRelease': release,
            'verifiedAt': verified_at, 'checks': checks, 'allPassed': True,
            'jobHandler': result['jobHandler'], 'schedule': result['schedule'],
            'xxlJobGroupId': group_id, 'xxlJobId': job_id,
            'failureLogIdPresent': result['failureLogId'] > 0,
            'recoveryLogIdPresent': result['recoveryLogId'] > 0,
            'repeatLogIdPresent': result['repeatLogId'] > 0,
            'rollbackRestoreReverified': restored_runtime['fixtureRows'] == 0,
            'restoredExecutorRegisteredAt': restored_runtime['registeredAt'],
            'databaseMigrations': {'trade': 'V3', 'product': 'V2'},
            'fixtureRows': 0, 'readOnlyRootFilesystem': True, 'publishedPorts': [18080],
            'delayedMessageImplemented': False,
            'notVerified': ['RocketMQ 15-minute delay message', 'payment-close live concurrency',
                            'process kill', 'power failure', 'multi-instance retry storm', 'TLS']}
        previous.update({'gitSha': sha, 'imageId': image, 'release': release,
            'verifiedAt': verified_at, 'databaseMigration': 'V3',
            'flywayVersions': ['1', '2', '3'],
            'latestVerificationEvidence': 'docs/verification/trade-order-expiry.json',
            'latestChecks': checks, 'fixtureRows': 0,
            'orderExpiryScanImplemented': True, 'orderExpiryScanVerified': True,
            'tradeXxlJobExecutorConfigured': True, 'tradeXxlJobExecutorRegistered': True,
            'fullTradeDomainImplemented': False,
            'notImplemented': ['payments', 'voucher issuance', 'redemption', 'reversal',
                               'RocketMQ delayed close']})
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + '/trade-verified.json', 'w') as stream:
                stream.write(json.dumps(previous, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/trade-order-expiry.json').write_text(
            json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/verification/trade-deployment.json').write_text(
            json.dumps(previous, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks), 'tradeImageId': image}, indent=2))


if __name__ == '__main__':
    main()
