"""Deploy and verify fixed-QR issue and merchant QR preview on the authorized VM."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess
import time
import urllib.request

import yaml

from artifact_integrity import require_embedded_dependencies
from remote import connect, execute, REMOTE_ROOT
from trade_qr_env import ensure_trade_qr_env
from verify_trade_qr_preview import verify
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
TRADE_JAR = ROOT / 'roamly-trade/target/roamly-trade-1.0.0-SNAPSHOT.jar'
SOURCES = ['roamly-api', 'roamly-clients', 'roamly-infrastructure', 'roamly-trade', 'pom.xml',
           'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
           'scripts/deploy_trade_qr_preview.py', 'scripts/verify_trade_qr_preview.py',
           'scripts/trade_qr_env.py', 'scripts/artifact_integrity.py', 'scripts/remote.py',
           'scripts/vm_tunnel.py']


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=300)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1800:] or 'Remote deployment failed')
    return value


def target(ssh, release):
    command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 240 trade'):
        raise RuntimeError('trade deployment failed')


def actual_openapi(ssh):
    with forward(ssh, container_ip(ssh, 'roamly-cloud-trade-1'), 8080) as port:
        with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
            return json.loads(response.read())


def env_files(service):
    values = service.get('env_file', [])
    return [values] if isinstance(values, str) else list(values)


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit fixed-QR sources and deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-trade', '-am',
                    'clean', 'package', '-DskipTests'], cwd=ROOT, check=True)
    shared = [ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar']
    require_embedded_dependencies(TRADE_JAR, shared)
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        with ssh.open_sftp() as sftp:
            with sftp.open(f'{REMOTE_ROOT}/trade-verified.json') as stream:
                evidence = json.loads(stream.read())
            with sftp.open(f'{REMOTE_ROOT}/gateway-verified.json') as stream:
                gateway = json.loads(stream.read())
            with sftp.open(evidence['release'] + '/compose.yaml') as stream:
                compose = yaml.safe_load(stream.read())
        qr_env, qr_secret = ensure_trade_qr_env(ssh)
        release = f'{REMOTE_ROOT}/releases/{sha}/trade-qr-preview'
        directories = (f'{REMOTE_ROOT}/releases/{sha}', release, release + '/trade')
        with ssh.open_sftp() as sftp:
            for directory in directories:
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            for source, target_path in ((TRADE_JAR, release + '/trade/application.jar'),
                                        (ROOT / 'deploy/Dockerfile.runtime', release + '/trade/Dockerfile'),
                                        (ROOT / '.runtime/Healthcheck.class', release + '/trade/Healthcheck.class')):
                sftp.put(str(source), target_path)

        base = gateway['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
            raise RuntimeError('Invalid immutable Java runtime image')
        directory = release + '/trade'
        if execute(ssh, f'cd {directory} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} '
                   f'--label org.opencontainers.image.revision={sha} -t roamly-trade:{sha} .'):
            raise RuntimeError('trade image build failed')
        image = capture(ssh, f"docker image inspect roamly-trade:{sha} --format '{{{{.Id}}}}'")
        if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
            raise RuntimeError('Invalid trade image ID')
        compose['services']['trade']['pull_policy'] = 'never'
        compose['services']['trade']['image'] = image
        compose['services']['trade']['env_file'] = [value for value in env_files(
            compose['services']['trade']) if '/trade-qr/' not in str(value)] + [qr_env]
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        previous = evidence['release']
        try:
            command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet && ' + command
                       + ' up -d --no-deps --wait --wait-timeout 240 trade'):
                raise RuntimeError('Fixed-QR deployment failed readiness')
            time.sleep(5)
            result = verify(ssh, qr_secret)

            target(ssh, previous)
            previous_paths = actual_openapi(ssh).get('paths', {})
            if '/v1/users/me/vouchers/{voucherId}/qr-tokens' in previous_paths \
                    or '/v1/merchant/redemptions/previews/by-qr-token' in previous_paths:
                raise RuntimeError('Previous release unexpectedly exposes fixed-QR routes')
            target(ssh, release)
            time.sleep(5)
            restored = actual_openapi(ssh)
            restored_paths = restored.get('paths', {})
            if '/v1/users/me/vouchers/{voucherId}/qr-tokens' not in restored_paths \
                    or '/v1/merchant/redemptions/previews/by-qr-token' not in restored_paths:
                raise RuntimeError('Current fixed-QR routes were not restored')
            host = json.loads(capture(ssh,
                "docker inspect roamly-cloud-trade-1 --format '{{json .HostConfig}}'"))
            if not host['ReadonlyRootfs'] or host['PortBindings']:
                raise RuntimeError('trade container isolation differs')
            logs = capture(ssh, 'docker logs --since 60m --tail 1800 roamly-cloud-trade-1 2>&1')
            if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|BEGIN PRIVATE KEY|PRIVATE_KEY=|RAY_QR_HMAC_SECRET)', logs):
                raise RuntimeError('trade bounded log security check failed')
            published = [line for line in capture(ssh,
                "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
                    or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            try:
                target(ssh, previous)
            except Exception:
                pass
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = result['checks'] + ['previous trade rollback and current restore',
            'read-only root, bounded logs and only Gateway port published']
        delivery = {'gitSha': sha, 'verifiedAt': verified_at, 'checks': checks, 'allPassed': True,
            'tradeImageId': image, 'release': release, 'credentialPath': qr_env,
            'databaseMigrations': {'trade': 'V3'}, 'fixtureRows': result['fixtureRows'],
            'deployedOpenApiVerified': True, 'knife4jVerified': True,
            'fixedQrIssueVerified': True, 'qrPreviewVerified': True,
            'readOnlyPreviewVerified': True, 'dependencyOutagesVerified': True,
            'rollbackVerified': True, 'credentialsExposed': False, 'publishedPorts': [18080],
            'notVerified': ['redemption confirmation', 'multi-use decrement', 'redemption ledger',
                            'reversal', 'process kill', 'power failure', 'TLS']}
        evidence.update({'gitSha': sha, 'imageId': image, 'release': release,
                         'fixedQrIssueImplemented': True, 'fixedQrIssueVerified': True,
                         'qrRedemptionPreviewImplemented': True,
                         'qrRedemptionPreviewVerified': True,
                         'fullTradeDomainImplemented': False})
        with ssh.open_sftp() as sftp, sftp.open(f'{REMOTE_ROOT}/trade-verified.json', 'w') as stream:
            stream.write(json.dumps(evidence, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/trade-qr-preview.json').write_text(
            json.dumps(delivery, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/trade-deployed.json').write_text(
            json.dumps(restored, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks), 'tradeImageId': image}, indent=2))


if __name__ == '__main__':
    main()
