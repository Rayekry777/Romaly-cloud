"""Deploy product review decisions, verify them, roll back, and restore current images."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess
import urllib.request

import yaml

from artifact_integrity import require_embedded_dependencies
from product_identity_env import ensure_product_identity_env
from remote import connect, execute, REMOTE_ROOT
from verify_product_review_decision import verify
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
PRODUCT_JAR = ROOT / 'roamly-product/target/roamly-product-1.0.0-SNAPSHOT.jar'
PLATFORM_JAR = ROOT / 'roamly-platform/target/roamly-platform-1.0.0-SNAPSHOT.jar'
SOURCES = ['roamly-product', 'roamly-platform', 'roamly-clients', 'roamly-api',
           'roamly-infrastructure', 'pom.xml', 'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
           'scripts/deploy_product_review_decision.py',
           'scripts/verify_product_review_decision.py', 'scripts/product_identity_env.py',
           'scripts/content_identity_env.py', 'scripts/platform_consumer_identity_env.py',
           'scripts/platform_service_env.py', 'scripts/internal_admin_env.py',
           'scripts/internal_service_env.py', 'scripts/service_identity_keys.py',
           'scripts/artifact_integrity.py', 'scripts/vm_tunnel.py']


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=240)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1800:] or 'Remote deployment command failed')
    return value


def openapi(ssh, container):
    with forward(ssh, container_ip(ssh, container), 8080) as port:
        with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
            return json.loads(response.read())


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit product review decision sources and deployment tooling before deployment')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-platform,roamly-product',
                    '-am', 'clean', 'package', '-DskipTests'], cwd=ROOT, check=True)
    for jar in (PLATFORM_JAR, PRODUCT_JAR):
        require_embedded_dependencies(jar, [ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
            ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
            ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar'])
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        identity_receiver, product_caller = ensure_product_identity_env(ssh)
        with ssh.open_sftp() as sftp:
            product_evidence = json.loads(sftp.open(REMOTE_ROOT + '/product-verified.json').read())
            platform_evidence = json.loads(sftp.open(REMOTE_ROOT + '/platform-verified.json').read())
            identity_evidence = json.loads(sftp.open(REMOTE_ROOT + '/identity-verified.json').read())
            old_release = product_evidence['release']
            compose = yaml.safe_load(sftp.open(old_release + '/compose.yaml').read())
            product_release = f'{REMOTE_ROOT}/releases/{sha}/product'
            platform_release = f'{REMOTE_ROOT}/releases/{sha}/platform'
            for directory in (f'{REMOTE_ROOT}/releases/{sha}', product_release, platform_release):
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            for jar, release in ((PRODUCT_JAR, product_release), (PLATFORM_JAR, platform_release)):
                sftp.put(str(jar), release + '/application.jar')
                sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), release + '/Dockerfile')
                sftp.put(str(ROOT / '.runtime/Healthcheck.class'), release + '/Healthcheck.class')
            gateway = json.loads(sftp.open(REMOTE_ROOT + '/gateway-verified.json').read())
        base = gateway['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
            raise RuntimeError('Invalid immutable Java runtime image')
        images = {}
        for service, release in (('product', product_release), ('platform', platform_release)):
            if execute(ssh, f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} '
                       f'--label org.opencontainers.image.revision={sha} -t roamly-{service}:{sha} .'):
                raise RuntimeError(f'{service} image build failed')
            images[service] = capture(
                ssh, f"docker image inspect roamly-{service}:{sha} --format '{{{{.Id}}}}'")
            if not re.fullmatch(r'sha256:[a-f0-9]{64}', images[service]):
                raise RuntimeError(f'Invalid {service} image ID')

        compose['services']['product']['image'] = images['product']
        product_env = [value for value in compose['services']['product']['env_file']
                       if '/product-identity/' not in value]
        product_env.append(product_caller)
        compose['services']['product']['env_file'] = product_env
        compose['services']['platform']['image'] = images['platform']
        identity_env = [value for value in compose['services']['identity']['env_file']
                        if '/product-identity/' not in value]
        identity_env.append(identity_receiver)
        compose['services']['identity']['env_file'] = identity_env
        compose_text = yaml.safe_dump(compose, sort_keys=False)
        with ssh.open_sftp() as sftp:
            for release in (product_release, platform_release):
                with sftp.open(release + '/compose.yaml', 'w') as stream:
                    stream.write(compose_text)

        current = f'cd {product_release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
        previous = f'cd {old_release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
        try:
            if execute(ssh, current + ' config --quiet && ' + current
                       + ' up -d --no-deps --wait --wait-timeout 180 identity platform product'):
                raise RuntimeError('Identity/product/platform deployment failed readiness')
            result = verify(ssh, product_release)
            if execute(ssh, previous
                       + ' up -d --no-deps --wait --wait-timeout 180 identity platform product'):
                raise RuntimeError('Previous identity/product/platform rollback failed')
            approval_path = '/v1/admin/voucher-reviews/{productId}/approval'
            if approval_path in openapi(ssh, 'roamly-cloud-product-1')['paths']:
                raise RuntimeError('Previous product release unexpectedly exposes review route')
            if execute(ssh, current
                       + ' up -d --no-deps --wait --wait-timeout 180 identity platform product'):
                raise RuntimeError('Current identity/product/platform restore failed')
            restored = openapi(ssh, 'roamly-cloud-product-1')['paths']
            if 'post' not in restored.get(approval_path, {}):
                raise RuntimeError('Current review route was not restored')
            for service in ('identity', 'product', 'platform'):
                host = json.loads(capture(ssh,
                    f"docker inspect roamly-cloud-{service}-1 --format '{{{{json .HostConfig}}}}'"))
                if not host['ReadonlyRootfs'] or host['PortBindings']:
                    raise RuntimeError(f'{service} container isolation differs')
                logs = capture(ssh, f'docker logs --since 30m --tail 1000 roamly-cloud-{service}-1 2>&1')
                if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
                    raise RuntimeError(f'{service} bounded log security check failed')
            for service in ('product', 'platform'):
                actual = capture(ssh, f"docker inspect roamly-cloud-{service}-1 --format '{{{{.Image}}}}'")
                if actual != images[service]:
                    raise RuntimeError(f'Current {service} image was not restored')
            published = [line for line in capture(
                ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if '0.0.0.0:' in line or '[::]:' in line]
            if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
                    or '18080' not in published[0]:
                raise RuntimeError('Published port isolation changed')
        except Exception:
            execute(ssh, previous
                    + ' up -d --no-deps --wait --wait-timeout 180 identity platform product')
            raise

        now = datetime.now(timezone.utc).isoformat()
        checks = result['checks'] + ['previous release rollback and current release restore',
            'read-only roots, bounded logs and only Gateway port published']
        evidence = {'gitSha': sha, 'verifiedAt': now, 'checks': checks, 'allPassed': True,
            'productImageId': images['product'], 'platformImageId': images['platform'],
            'productRelease': product_release, 'platformRelease': platform_release,
            'identityImageId': identity_evidence['imageId'],
            'databaseMigration': {'product': 'V2', 'platform': 'V6'},
            'createdProductFixtureCount': result['productCount'], 'auditEventCount': result['eventCount'],
            'deployedOpenApiVerified': True, 'identityFailClosedVerified': True,
            'platformInboxVerified': True, 'oppositeDecisionConcurrencyVerified': True,
            'rollbackVerified': True, 'credentialsExposed': False, 'publishedPorts': [18080],
            'notVerified': ['power failure', 'multi-broker failover', 'TLS']}
        product_evidence.update({'gitSha': sha, 'imageId': images['product'],
            'release': product_release, 'verifiedAt': now,
            'adminReviewDecisionImplemented': True,
            'adminReviewDecisionVerified': True,
            'productAdminIdentityKeyId': 'product-identity-admin-v2'})
        platform_evidence.update({'gitSha': sha, 'imageId': images['platform'],
            'release': platform_release, 'verifiedAt': now,
            'productReviewDecisionAuditImplemented': True,
            'productReviewDecisionAuditVerified': True})
        identity_evidence.update({'verifiedAt': now, 'productAdminVerificationTrusted': True,
                                  'productAdminVerificationScopes': ['identity.admin.verify', 'identity.admin.summary']})
        with ssh.open_sftp() as sftp:
            for name, value in (('product-verified.json', product_evidence),
                                ('platform-verified.json', platform_evidence),
                                ('identity-verified.json', identity_evidence)):
                with sftp.open(REMOTE_ROOT + '/' + name, 'w') as stream:
                    stream.write(json.dumps(value, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/product-review-decision.json').write_text(
            json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/product-deployed.json').write_text(
            json.dumps(result['productOpenapi'], ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/openapi/platform-deployed.json').write_text(
            json.dumps(result['platformOpenapi'], ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        print(json.dumps({'gitSha': sha, 'checks': len(checks),
            'productImageId': images['product'], 'platformImageId': images['platform']}, indent=2))


if __name__ == '__main__':
    main()

