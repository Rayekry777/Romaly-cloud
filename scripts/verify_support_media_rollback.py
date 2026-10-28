"""Rollback platform to its previous verified release, then restore and reverify support media."""
import json
from datetime import datetime, timezone
from pathlib import Path
import re
import subprocess

from remote import REMOTE_ROOT, connect, execute
from support_media_env import ensure_support_media_env
from verify_platform_audit import document
from verify_support_media import UPLOAD, verify_support_media


ROOT = Path(__file__).resolve().parents[1]


def _deploy(ssh, release):
    if not re.fullmatch(REMOTE_ROOT + r'/releases/[a-f0-9]{40}/[a-z0-9-]+', release):
        raise RuntimeError('Untrusted platform release path')
    command = (f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env '
               'config --quiet && docker compose --env-file '
               f'{REMOTE_ROOT}/core/.env up -d --no-deps --wait --wait-timeout 180 platform')
    if execute(ssh, command):
        raise RuntimeError('Platform rollback or restoration failed')


def _capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=120)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1200:] or 'Rollback check failed')
    return value


def main():
    previous = json.loads(subprocess.check_output(
        ['git', 'show', 'HEAD:docs/verification/platform-deployment.json'],
        cwd=ROOT, text=True))
    with connect() as ssh:
        with ssh.open_sftp() as sftp, sftp.open(
                REMOTE_ROOT + '/platform-verified.json') as stream:
            current = json.loads(stream.read())
        if current.get('gitSha') == previous.get('gitSha'):
            raise RuntimeError('Rollback baseline must differ from current platform')
        if current.get('supportMediaObjectOperationsImplemented') is not True:
            raise RuntimeError('Current platform has not passed support media verification')
        _, _, credentials = ensure_support_media_env(ssh)
        try:
            _deploy(ssh, previous['release'])
            rollback_api = document(ssh)
            if UPLOAD in rollback_api.get('paths', {}):
                raise AssertionError('Previous platform unexpectedly exposes support media')
        finally:
            _deploy(ssh, current['release'])
        restored_api = document(ssh)
        result = verify_support_media(ssh, credentials, restored_api)
        revision = _capture(ssh, "docker inspect roamly-cloud-platform-1 --format '{{index .Config.Labels \"org.opencontainers.image.revision\"}}'")
        if revision != current['gitSha']:
            raise AssertionError('Platform did not restore the current Git revision')
        ports = _capture(ssh, "docker ps --format '{{.Names}}|{{.Ports}}'")
        published = [line for line in ports.splitlines()
                     if ('0.0.0.0:' in line or '[::]:' in line)]
        if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
                or '18080->' not in published[0]:
            raise AssertionError('Only Gateway 18080 may be published')
        verified_at = datetime.now(timezone.utc).isoformat()
        current.update(rollbackDrillCompleted=True, rollbackVerifiedAt=verified_at,
                       rollbackPreviousGitSha=previous['gitSha'],
                       supportMediaReverifiedAfterRollback=True,
                       supportMediaObjectChecks=len(result['checks']))
        with ssh.open_sftp() as sftp, sftp.open(
                REMOTE_ROOT + '/platform-verified.json', 'w') as stream:
            stream.write(json.dumps(current, indent=2))
    local_platform = json.loads((ROOT / 'docs/verification/platform-deployment.json').read_text())
    local_platform.update(rollbackDrillCompleted=True, rollbackVerifiedAt=verified_at,
                          rollbackPreviousGitSha=previous['gitSha'],
                          supportMediaReverifiedAfterRollback=True)
    (ROOT / 'docs/verification/platform-deployment.json').write_text(
        json.dumps(local_platform, indent=2) + '\n', encoding='utf-8')
    support_path = ROOT / 'docs/verification/support-media-object.json'
    support = json.loads(support_path.read_text())
    support.update(rollbackDrillCompleted=True, rollbackVerifiedAt=verified_at,
                   rollbackPreviousGitSha=previous['gitSha'],
                   restoredGitSha=current['gitSha'], onlyGatewayPortPublished=True,
                   reverifiedAfterRollback=True)
    support_path.write_text(json.dumps(support, indent=2) + '\n', encoding='utf-8')
    print('PASS: previous platform release rolled back, current support media restored and reverified.')


if __name__ == '__main__':
    main()
