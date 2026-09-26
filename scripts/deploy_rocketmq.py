"""Deploy only the internal RocketMQ test pair, retaining all volumes and existing services."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shlex
import subprocess
import time
from remote import connect, REMOTE_ROOT
from prepare_rocketmq import BUILD, SHA512, prepare
from rocketmq_security import ensure_security, SECURITY

ROOT = Path(__file__).resolve().parents[1]
SERVICES = ['rocketmq-nameserver', 'rocketmq-broker']


def capture(ssh, command, check_java_error=False):
    _, out, err = ssh.exec_command(command, timeout=300)
    value = out.read().decode()
    error = err.read().decode()
    java_error = check_java_error and re.search(
        r'(?m)^(?:Exception in thread |(?:Caused by: )?(?:[\w$]+\.)*[\w$]*(?:Exception|Error)(?::|$))',
        error + '\n' + value)
    if out.channel.recv_exit_status() or java_error:
        raise RuntimeError(f'Command failed: {command}\n{error[-3000:]}\n{value[-1000:]}')
    return value


def compose_command(release):
    if not re.fullmatch(re.escape(REMOTE_ROOT) + r'/releases/[a-f0-9]{40}/rocketmq', release):
        raise ValueError('Invalid RocketMQ release path')
    return f'cd {shlex.quote(release)} && docker compose'


def admin(ssh, args):
    # Official tools.sh fixes a 1GiB heap without JAVA_OPT_EXT; use the same CLI main with explicit limits.
    return capture(ssh, 'docker exec roamly-cloud-rocketmq-broker-1 java '
        '-Xms32m -Xmx128m -XX:MaxDirectMemorySize=64m -XX:ActiveProcessorCount=2 '
        "-Duser.home=/home/rocketmq -cp '/opt/rocketmq/conf:/opt/rocketmq/lib/*' "
        'org.apache.rocketmq.tools.command.MQAdminStartup ' + shlex.join(args), check_java_error=True)


def wait_registered(ssh):
    """TCP readiness precedes asynchronous registration; require a real bounded cluster check."""
    deadline = time.monotonic() + 60
    while time.monotonic() < deadline:
        cluster = admin(ssh, ['clusterList', '-n', 'rocketmq-nameserver:9876'])
        if 'roamly-broker' in cluster and 'RoamlyTest' in cluster:
            return
        time.sleep(2)
    raise RuntimeError('Broker did not register within 60 seconds')


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    pending = subprocess.check_output(['git', 'status', '--porcelain', '--',
        'deploy/rocketmq', 'scripts/deploy_rocketmq.py', 'scripts/prepare_rocketmq.py', 'scripts/rocketmq_security.py'], cwd=ROOT, text=True)
    if pending.strip():
        raise RuntimeError('Commit deployment sources before building an image')
    prepare()
    with connect() as ssh:
        ensure_security(ssh)
        with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/gateway-verified.json') as stream:
            digest = json.loads(stream.read())['baseImage']
        if not re.fullmatch(r'mcr.microsoft.com/openjdk/jdk@sha256:[a-f0-9]{64}', digest):
            raise RuntimeError('Expected verified Java runtime digest')
        release = f'{REMOTE_ROOT}/releases/{sha}/rocketmq'
        previous = None
        with ssh.open_sftp() as sftp:
            try:
                with sftp.open(REMOTE_ROOT + '/rocketmq-verified.json') as stream:
                    previous = json.loads(stream.read())
            except FileNotFoundError:
                pass
            for directory in [f'{REMOTE_ROOT}/releases/{sha}', release]:
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            for source in (ROOT / 'deploy/rocketmq').iterdir():
                # Explicit UTF-8/LF for Linux shell and YAML; no secret env files are used.
                with sftp.open(release + '/' + source.name, 'w') as stream:
                    stream.write(source.read_text(encoding='utf-8').replace('\r\n', '\n'))
            for source in sorted((BUILD / 'distribution').rglob('*')):
                remote = release + '/distribution/' + source.relative_to(BUILD / 'distribution').as_posix()
                parts = remote.rsplit('/', 1)[0].split('/')
                current = ''
                for part in parts[1:]:
                    current += '/' + part
                    try:
                        sftp.mkdir(current, mode=0o755)
                    except IOError:
                        sftp.stat(current)
                if source.is_file():
                    sftp.put(str(source), remote)
        capture(ssh, f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={digest} '
            f'--label org.opencontainers.image.revision={sha} -t roamly-rocketmq:{sha} .')
        image = json.loads(capture(ssh, f'docker image inspect roamly-rocketmq:{sha}'))[0]['Id']
        if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
            raise RuntimeError('Invalid image ID')
        # .env is not needed: put the immutable non-secret image reference in release YAML.
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write((ROOT / 'deploy/rocketmq/compose.yaml').read_text(encoding='utf-8')
                .replace('${ROCKETMQ_DEPLOY_IMAGE:?required immutable image ID}', image)
                .replace('${ROCKETMQ_SECURITY_DIR:?required external security directory}', SECURITY))
        command = compose_command(release)
        capture(ssh, command + ' config --quiet')
        try:
            capture(ssh, command + ' up -d --wait --wait-timeout 180 ' + ' '.join(SERVICES))
            wait_registered(ssh)
            admin(ssh, ['updateTopic', '-n', 'rocketmq-nameserver:9876', '-c', 'RoamlyTest',
                '-t', 'roamly-verification', '-r', '2', '-w', '2'])
            containers = json.loads(capture(ssh, 'docker inspect ' + ' '.join('roamly-cloud-' + s + '-1' for s in SERVICES)))
            for item in containers:
                assert item['State']['Health']['Status'] == 'healthy'
                assert not item['HostConfig']['PortBindings']
                assert item['Config']['User'] == '3000:3000'
        except Exception:
            if previous:
                capture(ssh, compose_command(previous['release']) + ' up -d --wait --wait-timeout 180 ' + ' '.join(SERVICES))
            else:
                capture(ssh, command + ' stop ' + ' '.join(SERVICES))
            raise
        evidence = dict(gitSha=sha, imageId=image, baseImage=digest, release=release,
            version='5.3.1', officialReleaseSha512=SHA512, verifiedAt=datetime.now(timezone.utc).isoformat(),
            healthyServices=SERVICES, publishedPorts=[], registeredBroker='roamly-broker',
            testTopic='roamly-verification', businessTransportEnabled=False,
            aclImplemented=False, acl2Configured=True, authorizationVerified=False, persistenceRecoveryVerified=False)
        with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/rocketmq-verified.json', 'w') as stream:
            stream.write(json.dumps(evidence, indent=2) + '\n')
        (ROOT / 'docs/verification/rocketmq-deployment.json').write_text(json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
        print('PASS: RocketMQ pair healthy, broker registered, test topic created, no published ports.')


if __name__ == '__main__':
    main()
