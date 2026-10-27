"""Deploy and verify merchant daily finance parity on the authorized VM."""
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
from finance_trade_summary_env import ensure_finance_trade_summary_env
from remote import connect, execute, REMOTE_ROOT
from verify_finance_merchant_today import verify


ROOT = Path(__file__).resolve().parents[1]
SERVICES = ('trade', 'finance')
JARS = {name: ROOT / f'roamly-{name}/target/roamly-{name}-1.0.0-SNAPSHOT.jar'
        for name in SERVICES}
SOURCES = [
    'roamly-api', 'roamly-infrastructure', 'roamly-clients',
    'roamly-trade', 'roamly-finance', 'pom.xml',
    'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
    'scripts/deploy_finance_merchant_today.py',
    'scripts/verify_finance_merchant_today.py',
    'scripts/finance_trade_summary_env.py', 'scripts/service_identity_keys.py',
    'scripts/deploy_trade_redemption_confirmation.py',
    'scripts/verify_finance_refund_query.py',
    'scripts/artifact_integrity.py', 'scripts/remote.py', 'scripts/vm_tunnel.py']


def env_files(service):
    values = service.get('env_file', [])
    return [values] if isinstance(values, str) else list(values)


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT,
                                  text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit merchant today deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl',
                    ','.join('roamly-' + name for name in SERVICES), '-am',
                    'clean', 'package', '-DskipTests'], cwd=ROOT, check=True)
    shared = [ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar']
    for jar in JARS.values():
        require_embedded_dependencies(jar, shared)
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        evidence = {}
        composes = {}
        with ssh.open_sftp() as sftp:
            for name in (*SERVICES, 'merchant', 'gateway'):
                with sftp.open(f'{REMOTE_ROOT}/{name}-verified.json') as stream:
                    evidence[name] = json.loads(stream.read())
                if name in SERVICES:
                    with sftp.open(evidence[name]['release'] + '/compose.yaml') as stream:
                        composes[name] = yaml.safe_load(stream.read())
        compose = composes['trade']
        compose['services']['trade'] = composes['trade']['services']['trade']
        compose['services']['finance'] = composes['finance']['services']['finance']
        receiver, caller, old_receivers, credentials = \
            ensure_finance_trade_summary_env(ssh, compose['services']['trade'])

        release = f'{REMOTE_ROOT}/releases/{sha}/finance-merchant-today'
        with ssh.open_sftp() as sftp:
            for directory in (f'{REMOTE_ROOT}/releases/{sha}', release,
                              *(release + '/' + name for name in SERVICES)):
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            for name in SERVICES:
                directory = release + '/' + name
                sftp.put(str(JARS[name]), directory + '/application.jar')
                sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), directory + '/Dockerfile')
                sftp.put(str(ROOT / '.runtime/Healthcheck.class'),
                         directory + '/Healthcheck.class')

        base_image = evidence['gateway']['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base_image):
            raise RuntimeError('Invalid immutable Java runtime image')
        images = {}
        for name in SERVICES:
            directory = release + '/' + name
            if execute(ssh, f'cd {directory} && docker build --build-arg '
                       f'JAVA_RUNTIME_IMAGE={base_image} '
                       f'--label org.opencontainers.image.revision={sha} '
                       f'-t roamly-{name}:{sha} .'):
                raise RuntimeError(name + ' image build failed')
            image_id = capture(ssh,
                f"docker image inspect roamly-{name}:{sha} --format '{{{{.Id}}}}'")
            if not re.fullmatch(r'sha256:[a-f0-9]{64}', image_id):
                raise RuntimeError('Invalid image ID for ' + name)
            images[name] = image_id
            compose['services'][name]['image'] = image_id
            compose['services'][name]['pull_policy'] = 'never'

        compose['services']['trade']['env_file'] = [value for value in env_files(
            compose['services']['trade']) if value not in old_receivers] + [receiver]
        finance_env = [value for value in env_files(compose['services']['finance'])
                       if '/finance-trade-summary/' not in str(value)]
        compose['services']['finance']['env_file'] = finance_env + [caller]
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        previous = {name: evidence[name]['release'] for name in SERVICES}
        try:
            command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet && ' + command
                       + ' up -d --no-deps --wait --wait-timeout 240 trade finance'):
                raise RuntimeError('Merchant today deployment failed readiness')
            wait_for_discovery(ssh, SERVICES)
            time.sleep(5)
            result = verify(ssh)

            for name in reversed(SERVICES):
                target(ssh, previous[name], name)
            wait_for_discovery(ssh, SERVICES)
            previous_finance = actual_openapi(ssh, 'finance').get('paths', {})
            previous_trade = actual_openapi(ssh, 'trade').get('paths', {})
            if '/v1/merchant/finance/today' in previous_finance \
                    or '/internal/v1/finance/shops/{shopId}/days/{date}/redemptions' \
                    in previous_trade:
                raise RuntimeError('Previous releases unexpectedly expose merchant today routes')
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
                        "WHERE table_schema='roamly_finance' AND table_name='voucher_refund' "
                        "AND index_name='idx_voucher_refund_shop_processed'")
                    if cursor.fetchone()[0] != 3:
                        raise RuntimeError('Finance V6 index did not survive old-image rollback')
                connection.close()

            for name in SERVICES:
                target(ssh, release, name)
            wait_for_discovery(ssh, SERVICES)
            time.sleep(5)
            restored_finance = actual_openapi(ssh, 'finance')
            restored_trade = actual_openapi(ssh, 'trade')
            if restored_finance.get('paths', {}).get('/v1/merchant/finance/today', {}).get(
                    'get', {}).get('operationId') != 'getMerchantTodayFinance' \
                    or restored_trade.get('paths', {}).get(
                    '/internal/v1/finance/shops/{shopId}/days/{date}/redemptions', {}).get(
                    'get', {}).get('operationId') != 'getInternalMerchantDailyRedemptions':
                raise RuntimeError('Current merchant today routes were not restored')

            for name in SERVICES:
                host = json.loads(capture(ssh, f"docker inspect roamly-cloud-{name}-1 "
                    "--format '{{json .HostConfig}}'"))
                if not host['ReadonlyRootfs'] or host['PortBindings']:
                    raise RuntimeError(name + ' container isolation differs')
                logs = capture(ssh, f'docker logs --since 90m --tail 2500 '
                               f'roamly-cloud-{name}-1 2>&1')
                if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|'
                             r'BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
                    raise RuntimeError(name + ' bounded log security check failed')
            published = [line for line in capture(ssh,
                "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith(
                    'roamly-cloud-gateway-1|') or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            for name in SERVICES:
                try:
                    target(ssh, previous[name], name)
                except Exception:
                    pass
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = [*result['checks'],
                  'previous trade/finance rollback kept V6 and current release restored',
                  'read-only roots, bounded logs and only Gateway port published']
        delivery = {
            'gitSha': sha, 'verifiedAt': verified_at, 'checks': checks,
            'allPassed': True, 'imageIds': images, 'release': release,
            'credentialPath': credentials,
            'databaseMigrations': {'trade': 'V5', 'finance': 'V6'},
            'fixtureRows': result['fixtureRows'], 'deployedOpenApiVerified': True,
            'merchantTodayFinanceVerified': True, 'shopIsolationVerified': True,
            'refundDeDupVerified': True, 'dependencyOutageVerified': True,
            'rollbackVerified': True, 'credentialsExposed': False,
            'publishedPorts': [18080],
            'notVerified': ['settlement generation, query, retry and export',
                            'process kill', 'power failure', 'TLS']}
        for name in SERVICES:
            current = {**evidence[name]}
            current.update({'gitSha': sha, 'imageId': images[name], 'release': release,
                            'verifiedAt': verified_at, 'checks': checks,
                            'latestChecks': checks,
                            'latestVerificationEvidence':
                                'docs/verification/finance-merchant-today.json',
                            'deployedOpenApiVerified': True,
                            'rollbackVerified': True})
            if name == 'finance':
                current.update({'databaseMigration': 'V6',
                                'flywayVersions': ['1', '2', '3', '4', '5', '6'],
                                'notImplemented': [
                                    'settlement generation, query, retry and export'],
                                'notVerified': delivery['notVerified'],
                                'merchantTodayFinanceImplemented': True,
                                'merchantTodayFinanceVerified': True,
                                'tradeSummaryIdentityKeyId':
                                    'finance-trade-summary-v1'})
            else:
                current.update({'scope': current.get('scope', '')
                                    + '; finance daily summary read',
                                'financeDailySummaryImplemented': True,
                                'financeDailySummaryVerified': True,
                                'financeSummaryIdentityKeyId':
                                    'finance-trade-summary-v1'})
            with ssh.open_sftp() as sftp, sftp.open(
                    f'{REMOTE_ROOT}/{name}-verified.json', 'w') as stream:
                stream.write(json.dumps(current, ensure_ascii=False, indent=2))
            (ROOT / f'docs/verification/{name}-deployment.json').write_text(
                json.dumps(current, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/verification/finance-merchant-today.json').write_text(
            json.dumps(delivery, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/finance-deployed.json').write_text(
            json.dumps(restored_finance, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/trade-deployed.json').write_text(
            json.dumps(restored_trade, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && '
                     'docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks),
                          'imageIds': images}, indent=2))


if __name__ == '__main__':
    main()
