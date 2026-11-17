"""Deploy and verify stage-18 settlement query parity on the authorized VM."""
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
from finance_admin_identity_env import ensure_finance_admin_identity_env
from remote import connect, execute, REMOTE_ROOT
from verify_finance_settlement_query import verify


ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / 'roamly-finance/target/roamly-finance-1.0.0-SNAPSHOT.jar'
V6_ROLLBACK_RELEASE = (REMOTE_ROOT
    + '/releases/27c6d29b8776965f9fe04fe43afe0b38c99dcd7b/finance-merchant-today')
SOURCES = [
    'roamly-api', 'roamly-infrastructure', 'roamly-clients', 'roamly-finance',
    'pom.xml', 'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
    'scripts/deploy_finance_settlement_query.py',
    'scripts/verify_finance_settlement_query.py',
    'scripts/finance_admin_identity_env.py',
    'scripts/deploy_trade_redemption_confirmation.py',
    'scripts/service_identity_keys.py', 'scripts/artifact_integrity.py',
    'scripts/remote.py', 'scripts/vm_tunnel.py']


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT,
                                  text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit settlement query deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-finance', '-am',
                    'clean', 'package', '-DskipTests'], cwd=ROOT, check=True)
    shared = [ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar']
    require_embedded_dependencies(JAR, shared)
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        environment = ensure_finance_admin_identity_env(ssh)
        with ssh.open_sftp() as sftp:
            finance_evidence = json.loads(
                sftp.open(REMOTE_ROOT + '/finance-verified.json').read())
            gateway_evidence = json.loads(
                sftp.open(REMOTE_ROOT + '/gateway-verified.json').read())
            compose = yaml.safe_load(
                sftp.open(finance_evidence['release'] + '/compose.yaml').read())

        previous_release = finance_evidence['release']
        rollback_release = finance_evidence.get(
            'settlementQueryRollbackRelease', V6_ROLLBACK_RELEASE)
        release = f'{REMOTE_ROOT}/releases/{sha}/finance-settlement-query'
        directory = release + '/finance'
        with ssh.open_sftp() as sftp:
            for path in (f'{REMOTE_ROOT}/releases/{sha}', release, directory):
                try:
                    sftp.mkdir(path, mode=0o700)
                except IOError:
                    sftp.stat(path)
            sftp.put(str(JAR), directory + '/application.jar')
            sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), directory + '/Dockerfile')
            sftp.put(str(ROOT / '.runtime/Healthcheck.class'), directory + '/Healthcheck.class')

        base_image = gateway_evidence['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base_image):
            raise RuntimeError('Invalid immutable Java runtime image')
        if execute(ssh, f'cd {directory} && docker build --build-arg '
                   f'JAVA_RUNTIME_IMAGE={base_image} '
                   f'--label org.opencontainers.image.revision={sha} '
                   f'-t roamly-finance:{sha} .'):
            raise RuntimeError('Finance image build failed')
        image_id = capture(ssh,
            f"docker image inspect roamly-finance:{sha} --format '{{{{.Id}}}}'")
        if not re.fullmatch(r'sha256:[a-f0-9]{64}', image_id):
            raise RuntimeError('Invalid finance image ID')
        compose['services']['finance']['image'] = image_id
        compose['services']['finance']['pull_policy'] = 'never'
        append_env(compose['services']['finance'], environment['financeAdminCaller'])
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        try:
            command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet && ' + command
                       + ' up -d --no-deps --wait --wait-timeout 240 finance'):
                raise RuntimeError('Settlement query deployment failed readiness')
            wait_for_discovery(ssh, ('finance',))
            result = verify(ssh)

            target(ssh, rollback_release, 'finance')
            wait_for_discovery(ssh, ('finance',))
            previous_paths = actual_openapi(ssh, 'finance').get('paths', {})
            if any(path in previous_paths for path in (
                    '/v1/admin/settlements', '/v1/admin/settlements/{id}',
                    '/v1/merchant/settlements', '/v1/merchant/settlements/{id}')):
                raise RuntimeError('Previous finance release unexpectedly exposes settlement routes')
            with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
                core = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                            if '=' in line)
            from vm_tunnel import container_ip, forward
            import pymysql
            with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
                connection = pymysql.connect(host='127.0.0.1', port=port,
                    user='root', password=core['MYSQL_ROOT_PASSWORD'], autocommit=True)
                with connection.cursor() as cursor:
                    cursor.execute("SELECT COUNT(*) FROM information_schema.statistics "
                        "WHERE table_schema='roamly_finance' AND table_name='settlement_batch' "
                        "AND index_name='idx_settlement_batch_date_id'")
                    if cursor.fetchone()[0] != 2:
                        raise RuntimeError('Finance V7 index did not survive old-image rollback')
                connection.close()

            target(ssh, release, 'finance')
            wait_for_discovery(ssh, ('finance',))
            restored_api = actual_openapi(ssh, 'finance')
            restored_paths = restored_api.get('paths', {})
            expected = {
                ('/v1/admin/settlements', 'get'): 'listAdminSettlements',
                ('/v1/admin/settlements/{id}', 'get'): 'getAdminSettlement',
                ('/v1/merchant/settlements', 'get'): 'listMerchantSettlements',
                ('/v1/merchant/settlements/{id}', 'get'): 'getMerchantSettlement',
            }
            if any(restored_paths.get(path, {}).get(method, {}).get('operationId')
                   != operation for (path, method), operation in expected.items()):
                raise RuntimeError('Current settlement routes were not restored')

            host = json.loads(capture(ssh, "docker inspect roamly-cloud-finance-1 "
                "--format '{{json .HostConfig}}'"))
            if not host['ReadonlyRootfs'] or host['PortBindings']:
                raise RuntimeError('Finance container isolation differs')
            logs = capture(ssh,
                'docker logs --since 90m --tail 2500 roamly-cloud-finance-1 2>&1')
            if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|'
                         r'BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
                raise RuntimeError('Finance bounded log security check failed')
            published = [line for line in capture(ssh,
                "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith(
                    'roamly-cloud-gateway-1|') or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            try:
                target(ssh, previous_release, 'finance')
            except Exception:
                pass
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = [*result['checks'],
                  'previous finance rollback kept V7 and current release restored',
                  'read-only root, bounded logs and only Gateway port published']
        delivery = {
            'gitSha': sha, 'verifiedAt': verified_at, 'checks': checks,
            'allPassed': True, 'financeImageId': image_id, 'release': release,
            'databaseMigration': 'V7', 'fixtureRows': result['fixtureRows'],
            'deployedOpenApiVerified': True,
            'settlementManagePermissionVerified': True,
            'merchantShopIsolationVerified': True,
            'settlementStablePagingVerified': True,
            'settlementReadOnlyVerified': True,
            'authorityOutageVerified': True, 'rollbackVerified': True,
            'credentialsExposed': False, 'publishedPorts': [18080],
            'notVerified': ['settlement generation, retry and export',
                            'process kill', 'power failure', 'TLS']}
        finance_current = {**finance_evidence}
        finance_current.update({
            'gitSha': sha, 'imageId': image_id, 'release': release,
            'verifiedAt': verified_at, 'databaseMigration': 'V7',
            'flywayVersions': ['1', '2', '3', '4', '5', '6', '7'],
            'settlementQueryImplemented': True,
            'settlementQueryVerified': True,
            'settlementQueryRollbackRelease': rollback_release,
            'latestVerificationEvidence':
                'docs/verification/finance-settlement-query.json',
            'deployedOpenApiVerified': True, 'rollbackVerified': True,
            'readOnlyRootFilesystem': True, 'publishedPorts': [18080],
            'checks': checks, 'latestChecks': checks, 'notImplemented': [
                'settlement generation, retry and export'],
            'notVerified': delivery['notVerified']})
        with ssh.open_sftp() as sftp, \
                sftp.open(REMOTE_ROOT + '/finance-verified.json', 'w') as stream:
            stream.write(json.dumps(finance_current, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/finance-deployment.json').write_text(
            json.dumps(finance_current, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/verification/finance-settlement-query.json').write_text(
            json.dumps(delivery, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/finance-deployed.json').write_text(
            json.dumps(restored_api, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && '
                     'docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks),
                          'imageId': image_id}, indent=2))


if __name__ == '__main__':
    main()
