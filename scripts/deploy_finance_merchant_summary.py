"""Deploy and verify merchant finance summary and service-fee policy."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess
import time

import yaml

from artifact_integrity import require_embedded_dependencies
from deploy_trade_redemption_confirmation import (actual_openapi, capture, target,
                                                   wait_for_discovery)
from finance_merchant_env import ensure_finance_merchant_env
from remote import connect, execute, REMOTE_ROOT
from verify_finance_merchant_summary import verify


ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / 'roamly-finance/target/roamly-finance-1.0.0-SNAPSHOT.jar'
SOURCES = [
    'roamly-api', 'roamly-infrastructure', 'roamly-clients', 'roamly-finance',
    'pom.xml', 'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
    'scripts/deploy_finance_merchant_summary.py',
    'scripts/verify_finance_merchant_summary.py',
    'scripts/finance_merchant_env.py', 'scripts/service_identity_keys.py',
    'scripts/deploy_trade_redemption_confirmation.py',
    'scripts/artifact_integrity.py', 'scripts/remote.py', 'scripts/vm_tunnel.py']


def env_files(service):
    values = service.get('env_file', [])
    return [values] if isinstance(values, str) else list(values)


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT,
                                  text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit merchant finance deployment tooling first')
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
        with ssh.open_sftp() as sftp:
            evidence = {}
            composes = {}
            for service in ('merchant', 'finance', 'gateway'):
                with sftp.open(f'{REMOTE_ROOT}/{service}-verified.json') as stream:
                    evidence[service] = json.loads(stream.read())
                if service != 'gateway':
                    with sftp.open(evidence[service]['release'] + '/compose.yaml') as stream:
                        composes[service] = yaml.safe_load(stream.read())
            compose = composes['finance']
            compose['services']['merchant'] = composes['merchant']['services']['merchant']

        receiver, caller, old_receivers, credentials = ensure_finance_merchant_env(
            ssh, compose['services']['merchant'])
        release = f'{REMOTE_ROOT}/releases/{sha}/finance-merchant-summary'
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

        base_image = evidence['gateway']['baseImage']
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

        for service in ('merchant', 'finance'):
            compose['services'][service]['pull_policy'] = 'never'
        compose['services']['merchant']['image'] = evidence['merchant']['imageId']
        compose['services']['finance']['image'] = image_id
        compose['services']['merchant']['env_file'] = [value for value in env_files(
            compose['services']['merchant']) if value not in old_receivers] + [receiver]
        compose['services']['finance']['env_file'] = [value for value in env_files(
            compose['services']['finance']) if '/finance-merchant/' not in str(value)] + [caller]
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        previous = {service: evidence[service]['release']
                    for service in ('merchant', 'finance')}
        try:
            command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet && ' + command
                       + ' up -d --no-deps --wait --wait-timeout 240 merchant finance'):
                raise RuntimeError('Merchant finance deployment failed readiness')
            wait_for_discovery(ssh, ('merchant', 'finance'))
            time.sleep(5)
            result = verify(ssh)

            for service in ('finance', 'merchant'):
                target(ssh, previous[service], service)
            wait_for_discovery(ssh, ('merchant', 'finance'))
            previous_paths = actual_openapi(ssh, 'finance').get('paths', {})
            if any(path in previous_paths for path in (
                    '/v1/merchant/finance/summary',
                    '/v1/merchant/finance/service-fee-policy')):
                raise RuntimeError('Previous finance release unexpectedly exposes merchant routes')
            if previous_paths.get('/v1/admin/finance/summary', {}).get('get', {}).get(
                    'operationId') != 'getAdminFinanceSummary':
                raise RuntimeError('Previous administrator finance route was not preserved')

            for service in ('merchant', 'finance'):
                target(ssh, release, service)
            wait_for_discovery(ssh, ('merchant', 'finance'))
            time.sleep(5)
            restored_api = actual_openapi(ssh, 'finance')
            restored_paths = restored_api.get('paths', {})
            expected = {
                '/v1/merchant/finance/summary': 'getMerchantFinanceSummary',
                '/v1/merchant/finance/service-fee-policy':
                    'getMerchantServiceFeePolicy',
            }
            if any(restored_paths.get(path, {}).get('get', {}).get('operationId')
                   != operation for path, operation in expected.items()):
                raise RuntimeError('Current merchant finance routes were not restored')

            for service in ('merchant', 'finance'):
                host = json.loads(capture(ssh, 'docker inspect roamly-cloud-' + service
                    + "-1 --format '{{json .HostConfig}}'"))
                if not host['ReadonlyRootfs'] or host['PortBindings']:
                    raise RuntimeError(service + ' container isolation differs')
                logs = capture(ssh, 'docker logs --since 90m --tail 2500 roamly-cloud-'
                               + service + '-1 2>&1')
                if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|'
                             r'BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
                    raise RuntimeError(service + ' bounded log security check failed')
            published = [line for line in capture(ssh,
                "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith(
                    'roamly-cloud-gateway-1|') or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            for service in ('merchant', 'finance'):
                try:
                    target(ssh, previous[service], service)
                except Exception:
                    pass
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = [*result['checks'],
                  'previous merchant/finance rollback and current release restore',
                  'read-only roots, bounded logs and only Gateway port published']
        delivery = {
            'gitSha': sha, 'verifiedAt': verified_at, 'checks': checks,
            'allPassed': True, 'merchantImageId': evidence['merchant']['imageId'],
            'financeImageId': image_id, 'release': release,
            'credentialPath': credentials,
            'databaseMigrations': {'merchant': 'V4', 'finance': 'V5'},
            'fixtureRows': result['fixtureRows'], 'deployedOpenApiVerified': True,
            'merchantAuthorityVerified': True, 'shopIsolationVerified': True,
            'serviceFeePriorityVerified': True, 'merchantOutageVerified': True,
            'rollbackVerified': True, 'credentialsExposed': False,
            'publishedPorts': [18080],
            'notVerified': ['merchant today finance query',
                            'redemption income breakdown',
                            'settlement generation, query, retry and export',
                            'process kill', 'power failure', 'TLS']}
        finance_current = {**evidence['finance']}
        finance_current.update({
            'gitSha': sha, 'imageId': image_id, 'release': release,
            'verifiedAt': verified_at, 'databaseMigration': 'V5',
            'merchantFinanceSummaryImplemented': True,
            'merchantFinanceSummaryVerified': True,
            'merchantServiceFeePolicyImplemented': True,
            'merchantServiceFeePolicyVerified': True,
            'merchantSessionIdentityKeyId': 'finance-merchant-session-v1',
            'latestVerificationEvidence':
                'docs/verification/finance-merchant-summary.json',
            'deployedOpenApiVerified': True, 'rollbackVerified': True,
            'readOnlyRootFilesystem': True, 'publishedPorts': [18080],
            'checks': checks, 'notVerified': delivery['notVerified']})
        merchant_current = {**evidence['merchant']}
        merchant_current.update({
            'release': release, 'financeSessionTrusted': True,
            'financeSessionTrustConfigGitSha': sha})
        with ssh.open_sftp() as sftp:
            for service, current in (('finance', finance_current),
                                     ('merchant', merchant_current)):
                with sftp.open(f'{REMOTE_ROOT}/{service}-verified.json', 'w') as stream:
                    stream.write(json.dumps(current, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/finance-deployment.json').write_text(
            json.dumps(finance_current, ensure_ascii=False, indent=2) + '\n',
            encoding='utf-8')
        (ROOT / 'docs/verification/merchant-deployment.json').write_text(
            json.dumps(merchant_current, ensure_ascii=False, indent=2) + '\n',
            encoding='utf-8')
        (ROOT / 'docs/verification/finance-merchant-summary.json').write_text(
            json.dumps(delivery, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/finance-deployed.json').write_text(
            json.dumps(restored_api, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && '
                     'docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks),
                          'financeImageId': image_id}, indent=2))


if __name__ == '__main__':
    main()
