"""Verify the merchant-scoped administrator summary through real Nacos and OpenFeign."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import secrets
import subprocess

import pymysql

from merchant_identity_env import ensure_merchant_identity_env
from remote import connect, execute, REMOTE_ROOT
from verify_identity_profile_runtime import deployed_revision, verify_deployed_document
from vm_tunnel import container_ip, forward

ROOT = Path(__file__).resolve().parents[1]


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    sources = ['verification/internal-call-probe', 'roamly-clients', 'roamly-api', 'roamly-infrastructure',
               'scripts/verify_identity_admin_summary.py', 'scripts/merchant_identity_env.py',
               'scripts/platform_service_env.py', 'scripts/internal_admin_env.py',
               'scripts/internal_service_env.py', 'scripts/service_identity_keys.py', 'deploy/Dockerfile.runtime']
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *sources], cwd=ROOT, text=True).strip():
        raise SystemExit('Commit administrator summary verification sources before image build')
    env = dict(line.split('=', 1) for line in (ROOT / '.runtime/cloud.env').read_text().splitlines() if '=' in line)
    with connect() as ssh:
        revision = deployed_revision(ssh)
        _, caller = ensure_merchant_identity_env(ssh)
        document = verify_deployed_document(ssh)
        operation = document['paths']['/internal/v1/admins/{adminId}']['get']
        assert operation['security'] == [{'ServiceIdentity': []}]
        assert set(operation['responses']) == {
            '200', '400', '401', '403', '404', '409', '429', '500', '503'}
        assert set(document['components']['schemas']['AdminSummary']['properties']) == {
            'id', 'displayName', 'role', 'status'}

        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + '/gateway-verified.json') as stream:
                base = json.loads(stream.read())['baseImage']
            release = REMOTE_ROOT + '/releases/' + sha + '/admin-summary-probe'
            for path in [REMOTE_ROOT + '/releases/' + sha, release]:
                try:
                    sftp.mkdir(path, mode=0o700)
                except IOError:
                    sftp.stat(path)
            sftp.put(str(ROOT / 'verification/internal-call-probe/target/internal-call-probe-1.0.0-SNAPSHOT.jar'),
                     release + '/application.jar')
            sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), release + '/Dockerfile')
            sftp.put(str(ROOT / '.runtime/Healthcheck.class'), release + '/Healthcheck.class')
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
            raise RuntimeError('Invalid immutable Java runtime image')
        if execute(ssh, f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} '
                f'--label org.opencontainers.image.revision={sha} -t roamly-admin-summary-probe:{sha} .'):
            raise RuntimeError('Administrator summary probe image build failed')
        _, output, _ = ssh.exec_command(
            f"docker image inspect roamly-admin-summary-probe:{sha} --format '{{{{.Id}}}}'")
        image = output.read().decode().strip()
        if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
            raise RuntimeError('Invalid administrator summary probe image')

        name = 'summary-' + secrets.token_hex(10)
        with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port, pymysql.connect(
                host='127.0.0.1', port=port, user='roamly_identity', password=env['IDENTITY_DB_PASSWORD'],
                database='roamly_identity', charset='utf8mb4', autocommit=True) as database:
            with database.cursor() as cursor:
                cursor.execute('INSERT INTO admin_user '
                    '(username,password_hash,display_name,role,status,force_password_change,version) '
                    "VALUES (%s,%s,'入驻审核历史','MERCHANT_REVIEWER','DISABLED',0,0)",
                    (name, '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'))
                admin_id = str(cursor.lastrowid)

        fixture = release + '/fixture-' + secrets.token_hex(12) + '.env'
        created = False
        try:
            with ssh.open_sftp() as sftp, sftp.open(fixture, 'wx') as stream:
                created = True
                sftp.chmod(fixture, 0o600)
                stream.write('RAY_VERIFICATION_ADMIN_ID=' + admin_id + '\n')
            command = (f'docker run --rm --network roamly-cloud_default --memory 384m --read-only '
                f'--cap-drop ALL --security-opt no-new-privileges:true --tmpfs /tmp:rw,noexec,nosuid,size=64m '
                f'--env-file {REMOTE_ROOT}/nacos/client.env --env-file {caller} --env-file {fixture} '
                f'-e RAY_VERIFICATION_MODE=admin-summary '
                f'-e INTERNAL_PRIVATE_KEY=unused '
                f'-e JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=65 -e JDK_JAVA_OPTIONS=-Duser.home=/tmp {image}')
            if execute(ssh, command):
                raise RuntimeError('Administrator summary Nacos/OpenFeign verification failed')
        finally:
            if created:
                with ssh.open_sftp() as sftp:
                    sftp.remove(fixture)
        assert deployed_revision(ssh) == revision, 'Identity deployment changed during verification'

    checks = ['disabled administrator summary', 'minimal response fields', 'missing administrator 404',
              'admin authority scope accepted and invalid bearer rejected', 'consumer summary scope denied',
              'gateway rejects direct internal', 'gateway rejects api/internal']
    evidence = dict(probeGitSha=sha, probeImageId=image, identityGitSha=revision[0],
        identityImageId=revision[1], verifiedAt=datetime.now(timezone.utc).isoformat(),
        transport='BOOT4_OPENFEIGN_NACOS_VM_NETWORK', caller='roamly-merchant',
        scopes=['identity.admin.verify', 'identity.admin.summary'], checks=checks, deployedOpenApiVerified=True,
        minimalFields=['id', 'displayName', 'role', 'status'], publishedProbePorts=[],
        temporaryCredentialsRemoved=True, sensitiveDataStored=False, existingAdministratorsModified=False,
        notVerified=['merchant administrator application query', 'administrator review commands'])
    (ROOT / 'docs/verification/identity-admin-summary.json').write_text(
        json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
    print(f'PASS: {len(checks)} administrator summary Nacos/OpenFeign checks; temporary fixture removed.')


if __name__ == '__main__':
    main()
