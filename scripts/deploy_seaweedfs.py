"""Deploy an internal-only persistent SeaweedFS 4.47 S3 service and verify recovery."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shlex
import subprocess

import yaml

from remote import connect, REMOTE_ROOT
from seaweedfs_env import ensure_seaweedfs_env


ROOT = Path(__file__).resolve().parents[1]
TAG = 'chrislusf/seaweedfs:4.47'
DIGEST = 'chrislusf/seaweedfs@sha256:ce9e796f1fe6f06968f4c04bdaf8f678dad9c8acdfef3d244133d71bfa6bf882'
SOURCES = ['deploy/seaweedfs', 'scripts/deploy_seaweedfs.py', 'scripts/seaweedfs_env.py']


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=300)
    value = out.read().decode().strip()
    failure = out.channel.recv_exit_status()
    if failure:
        raise RuntimeError(err.read().decode().strip()[-2000:] or 'SeaweedFS deployment command failed')
    return value


def compose(release):
    if not re.fullmatch(re.escape(REMOTE_ROOT) + r'/releases/[a-f0-9]{40}/seaweedfs', release):
        raise ValueError('Invalid SeaweedFS release path')
    return 'cd ' + shlex.quote(release) + ' && docker compose'


sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES], cwd=ROOT, text=True).strip():
    raise SystemExit('Commit SeaweedFS deployment sources before deployment')

with connect() as ssh:
    s3_config, platform_env = ensure_seaweedfs_env(ssh)
    capture(ssh, 'docker pull ' + shlex.quote(TAG) + ' >/dev/null')
    repo_digests = json.loads(capture(ssh, 'docker image inspect ' + shlex.quote(TAG)
        + " --format '{{json .RepoDigests}}'"))
    if DIGEST not in repo_digests:
        raise RuntimeError('SeaweedFS tag does not resolve to the reviewed digest')
    release = f'{REMOTE_ROOT}/releases/{sha}/seaweedfs'
    previous = None
    with ssh.open_sftp() as sftp:
        try:
            with sftp.open(REMOTE_ROOT + '/seaweedfs-verified.json') as stream:
                previous = json.loads(stream.read())
        except FileNotFoundError:
            pass
        for directory in (f'{REMOTE_ROOT}/releases/{sha}', release):
            try:
                sftp.mkdir(directory, mode=0o700)
            except IOError:
                sftp.stat(directory)
        document = yaml.safe_load((ROOT / 'deploy/seaweedfs/compose.yaml').read_text(encoding='utf-8'))
        document['services']['seaweedfs']['image'] = DIGEST
        document['services']['seaweedfs']['volumes'][1] = s3_config + ':/run/roamly/s3.json:ro'
        with sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(document, sort_keys=False))
    command = compose(release)
    capture(ssh, 'docker volume create roamly-cloud_seaweedfs-data >/dev/null')
    capture(ssh, 'docker run --rm --user 0:0 --entrypoint sh '
        '-v roamly-cloud_seaweedfs-data:/data ' + shlex.quote(DIGEST)
        + " -c 'chown -R 1000:1000 /data'")
    try:
        capture(ssh, command + ' config --quiet')
        capture(ssh, command + ' up -d --wait --wait-timeout 180 seaweedfs')
        marker = 'storage-verification-' + sha[:12]
        probe = ("set -eu; printf 'persistent-object' >/tmp/object; "
            "curl -fsS --aws-sigv4 'aws:amz:${S3_REGION}:s3' --user \"${S3_ACCESS_KEY}:${S3_SECRET_KEY}\" "
            "-X PUT --data-binary @/tmp/object \"${S3_ENDPOINT}/${S3_BUCKET}/" + marker + "\" >/dev/null; "
            "test \"$(curl -fsS --aws-sigv4 'aws:amz:${S3_REGION}:s3' --user \"${S3_ACCESS_KEY}:${S3_SECRET_KEY}\" "
            "\"${S3_ENDPOINT}/${S3_BUCKET}/" + marker + "\")\" = persistent-object")
        runner = ('docker run --rm --network roamly-cloud_default --read-only '
            '--tmpfs /tmp:rw,noexec,nosuid,size=8m --cap-drop ALL --security-opt no-new-privileges:true '
            '--env-file ' + shlex.quote(platform_env) + ' --entrypoint sh ' + shlex.quote(DIGEST)
            + ' -c ' + shlex.quote(probe))
        capture(ssh, runner)
        capture(ssh, command + ' up -d --force-recreate --wait --wait-timeout 180 seaweedfs')
        read_after_recreate = ("set -eu; test \"$(curl -fsS --aws-sigv4 'aws:amz:${S3_REGION}:s3' "
            "--user \"${S3_ACCESS_KEY}:${S3_SECRET_KEY}\" \"${S3_ENDPOINT}/${S3_BUCKET}/" + marker
            + "\")\" = persistent-object; curl -fsS --aws-sigv4 'aws:amz:${S3_REGION}:s3' "
            "--user \"${S3_ACCESS_KEY}:${S3_SECRET_KEY}\" -X DELETE \"${S3_ENDPOINT}/${S3_BUCKET}/" + marker + "\" >/dev/null")
        capture(ssh, runner.rsplit(' -c ', 1)[0] + ' -c ' + shlex.quote(read_after_recreate))
        anonymous = capture(ssh, "docker exec roamly-cloud-seaweedfs-1 sh -c "
            + shlex.quote("code=$(curl -sS -o /dev/null -w '%{http_code}' http://127.0.0.1:8333/roamly-business); test \"$code\" = 403; echo $code"))
        if anonymous != '403':
            raise RuntimeError('Anonymous S3 access was not rejected')
        inspected = json.loads(capture(ssh, 'docker inspect roamly-cloud-seaweedfs-1'))[0]
        if (inspected['State']['Health']['Status'] != 'healthy'
                or inspected['Config']['User'] != '1000:1000'
                or inspected['HostConfig']['PortBindings']
                or not inspected['HostConfig']['ReadonlyRootfs']):
            raise RuntimeError('SeaweedFS runtime hardening check failed')
        published = capture(ssh, "docker ps --format '{{.Names}}|{{.Ports}}' | grep -E '0.0.0.0:|\\[::\\]:'")
        if published.splitlines() != ['roamly-cloud-gateway-1|0.0.0.0:18080->8080/tcp, [::]:18080->8080/tcp']:
            raise RuntimeError('Unexpected published host port')
    except Exception:
        if previous:
            capture(ssh, compose(previous['release']) + ' up -d --wait --wait-timeout 180 seaweedfs')
        else:
            capture(ssh, command + ' stop seaweedfs')
        raise
    evidence = {
        'gitSha': sha, 'image': DIGEST, 'version': '4.47', 'release': release,
        'verifiedAt': datetime.now(timezone.utc).isoformat(), 'service': 'seaweedfs',
        's3Endpoint': 'http://seaweedfs:8333', 'bucket': 'roamly-business',
        'publishedPorts': [], 'anonymousDenied': True, 'credentialFileMode': '0600',
        'runtimeUser': '1000:1000', 'readOnlyRoot': True,
        'putGetDeleteVerified': True, 'recreatePersistenceVerified': True,
        'platformEnv': platform_env, 'businessIntegrationImplemented': False,
        'notVerified': ['power loss', 'multi-node replication', 'off-host backup']
    }
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/seaweedfs-verified.json', 'w') as stream:
        stream.write(json.dumps(evidence, ensure_ascii=False, indent=2) + '\n')
    (ROOT / 'docs/verification/seaweedfs-deployment.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print('PASS: SeaweedFS S3 is internal-only, authenticated, persistent across recreation, and non-root.')
