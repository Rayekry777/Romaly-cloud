"""Verify real administrator authority via Nacos/Feign with an independently scoped key."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import secrets
import subprocess
import pymysql
from internal_admin_env import ensure_admin_service_env
from remote import connect, execute, REMOTE_ROOT
from verify_identity_profile_runtime import request, deployed_revision, verify_deployed_document
from vm_tunnel import container_ip, forward

ROOT = Path(__file__).resolve().parents[1]


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    sources = ['verification/internal-call-probe', 'roamly-clients', 'roamly-api', 'roamly-infrastructure',
               'scripts/verify_internal_admin_feign.py', 'scripts/internal_admin_env.py',
               'scripts/internal_service_env.py', 'scripts/service_identity_keys.py', 'deploy/Dockerfile.runtime']
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *sources], cwd=ROOT, text=True).strip():
        raise SystemExit('Commit verification sources before image build')
    env = dict(line.split('=', 1) for line in (ROOT / '.runtime/cloud.env').read_text().splitlines() if '=' in line)
    with connect() as ssh:
        revision = deployed_revision(ssh)
        ensure_admin_service_env(ssh)
        document = verify_deployed_document(ssh)
        operation = document['paths']['/internal/v1/admins/session']['get']
        assert operation['security'] == [{'ServiceIdentity': [], 'BearerAuth': []}]
        assert set(document['components']['schemas']['AdminAuthority']['properties']) == {'id', 'role', 'permissions'}
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + '/gateway-verified.json') as stream:
                base = json.loads(stream.read())['baseImage']
            release = REMOTE_ROOT + '/releases/' + sha + '/internal-admin-probe'
            for path in [REMOTE_ROOT + '/releases/' + sha, release]:
                try:
                    sftp.mkdir(path, mode=0o700)
                except IOError:
                    sftp.stat(path)
            sftp.put(str(ROOT / 'verification/internal-call-probe/target/internal-call-probe-1.0.0-SNAPSHOT.jar'), release + '/application.jar')
            sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), release + '/Dockerfile')
            sftp.put(str(ROOT / '.runtime/Healthcheck.class'), release + '/Healthcheck.class')
        assert re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base)
        if execute(ssh, f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} --label org.opencontainers.image.revision={sha} -t roamly-internal-admin-probe:{sha} .'):
            raise RuntimeError('Administrator probe image build failed')
        _, out, _ = ssh.exec_command(f"docker image inspect roamly-internal-admin-probe:{sha} --format '{{{{.Id}}}}'")
        image = out.read().decode().strip()
        assert re.fullmatch(r'sha256:[a-f0-9]{64}', image)
        tokens = {}
        with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port, pymysql.connect(
                host='127.0.0.1', port=port, user='roamly_identity', password=env['IDENTITY_DB_PASSWORD'],
                database='roamly_identity', charset='utf8mb4', autocommit=True) as db:
            for kind in ['ADMIN', 'FINANCE', 'FORCED', 'DISABLED']:
                name = 'internal-' + secrets.token_hex(10)
                with db.cursor() as cur:
                    cur.execute('INSERT INTO admin_user '
                        '(username,password_hash,display_name,role,status,force_password_change,version) '
                        'VALUES (%s,%s,%s,%s,%s,%s,0)', (name,
                        '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO',
                        '内部授权验收', 'FINANCE' if kind == 'FINANCE' else 'PLATFORM_ADMIN', 'ACTIVE', int(kind == 'FORCED')))
                tokens[kind] = request('POST', '/v1/admin/auth/login', dict(username=name, password='Roamly123'))['data']['token']
                if kind == 'DISABLED':
                    with db.cursor() as cur:
                        cur.execute("UPDATE admin_user SET status='DISABLED' WHERE username=%s", (name,))
                        assert cur.rowcount == 1
        temporary = release + '/fixture-' + secrets.token_hex(12) + '.env'
        created = False
        try:
            with ssh.open_sftp() as sftp, sftp.open(temporary, 'wx') as stream:
                created = True
                sftp.chmod(temporary, 0o600)
                for kind, token in tokens.items():
                    assert re.fullmatch(r'[A-Za-z0-9._-]+', token)
                    stream.write('RAY_VERIFICATION_' + kind + '_TOKEN=' + token + '\n')
            command = (f'docker run --rm --network roamly-cloud_default --memory 384m --read-only '
                f'--cap-drop ALL --security-opt no-new-privileges:true --tmpfs /tmp:rw,noexec,nosuid,size=64m '
                f'--env-file {REMOTE_ROOT}/nacos/client.env --env-file {REMOTE_ROOT}/internal-admin/verification.env '
                f'--env-file {temporary} -e RAY_VERIFICATION_MODE=admin -e JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=65 -e JDK_JAVA_OPTIONS=-Duser.home=/tmp {image}')
            if execute(ssh, command):
                raise RuntimeError('Administrator Nacos/Feign verification failed')
        finally:
            if created:
                with ssh.open_sftp() as sftp:
                    sftp.remove(temporary)
            for kind, token in tokens.items():
                if kind != 'DISABLED':
                    status, _ = request('POST', '/v1/admin/auth/logout', token=token, expected=None)
                    assert status in {204, 401}, 'Fixture session cleanup failed'
        assert deployed_revision(ssh) == revision, 'Identity deployment changed during verification'
    checks = ['admin authority and string ID', 'finance denied AUDIT_READ', 'finance allowed TRADE_READ',
              'forced password change denied', 'disabled after login denied', 'admin key denied consumer scope',
              'gateway rejects direct internal', 'gateway rejects api/internal', 'logout immediately denied']
    evidence = dict(probeGitSha=sha, probeImageId=image, identityGitSha=revision[0], identityImageId=revision[1],
        verifiedAt=datetime.now(timezone.utc).isoformat(), transport='BOOT4_OPENFEIGN_NACOS_VM_NETWORK',
        checks=checks, deployedOpenApiVerified=True, minimalFields=['id', 'role', 'permissions'],
        probeIsBusinessService=False, publishedProbePorts=[], temporaryCredentialsRemoved=True,
        sensitiveDataStored=False, existingAdministratorsModified=False,
        notVerified=['platform audit delivery', 'administrator write governance', 'business service integration'])
    (ROOT / 'docs/verification/internal-admin-feign.json').write_text(json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
    print(f'PASS: {len(checks)} real administrator Nacos/Feign checks; temporary credentials removed.')


if __name__ == '__main__':
    main()
