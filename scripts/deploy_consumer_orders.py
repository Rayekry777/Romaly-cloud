"""Deploy and verify the consumer order list and minimal product presentation batches."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess

import yaml

from artifact_integrity import require_embedded_dependencies
from deploy_trade_redemption_confirmation import actual_openapi, capture, target, wait_for_discovery
from remote import connect, execute, REMOTE_ROOT
from verify_consumer_orders import verify
from verify_vm_recovery import SERVICES as ALL_APPS, snapshot, validate_snapshot


ROOT = Path(__file__).resolve().parents[1]
SERVICES = ('product', 'trade')
SOURCES = ['roamly-api', 'roamly-infrastructure', 'roamly-clients',
    'roamly-product', 'roamly-trade', 'pom.xml', 'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
    'scripts/deploy_consumer_orders.py', 'scripts/verify_consumer_orders.py',
    'scripts/verify_vm_recovery.py']
NEW_PATHS = {'product': '/internal/v1/products/order-presentations/{productIds}',
             'trade': '/v1/users/me/orders'}


def deploy(verify_probe, slice_name, new_paths, evidence_name, manifest_flag, extra_sources=(),
           services=SERVICES, new_method='get', configure=None):
    """Reuse the verified two-service release, rollback and manifest gates for read slices."""
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES,
            *('roamly-' + name for name in services), *extra_sources], cwd=ROOT, text=True).strip():
        raise RuntimeError('Commit detail sources and tooling before deployment')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    subprocess.run([maven, '--no-transfer-progress', '-pl', ','.join('roamly-' + name for name in services),
        '-am', 'package', '-DskipTests'], cwd=ROOT, check=True)
    jars = {name: ROOT / ('roamly-' + name + '/target/roamly-' + name + '-1.0.0-SNAPSHOT.jar') for name in services}
    shared = [ROOT / ('roamly-' + name + '/target/roamly-' + name + '-1.0.0-SNAPSHOT.jar')
              for name in ('api', 'infrastructure', 'clients')]
    for jar in jars.values():
        require_embedded_dependencies(jar, shared)
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'), str(ROOT / 'deploy/Healthcheck.java')], check=True)
    with connect() as ssh:
        previous, composes = {}, {}
        with ssh.open_sftp() as sftp:
            for name in ALL_APPS:
                with sftp.open(REMOTE_ROOT + '/' + name + '-verified.json') as stream:
                    previous[name] = json.loads(stream.read())
            for name in services:
                with sftp.open(previous[name]['release'] + '/compose.yaml') as stream:
                    composes[name] = yaml.safe_load(stream.read())
        compose = composes[services[-1]]
        for name in services:
            compose['services'][name] = composes[name]['services'][name]
        if configure is not None:
            configure(ssh,compose,previous)
        untouched = {name: capture(ssh, "docker inspect roamly-cloud-" + name + "-1 --format '{{.Id}}'")
                     for name in ALL_APPS if name not in services}
        base_image = previous['gateway']['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base_image):
            raise RuntimeError('Invalid immutable Java image')
        release = f'{REMOTE_ROOT}/releases/{sha}/{slice_name}'
        with ssh.open_sftp() as sftp:
            for directory in (f'{REMOTE_ROOT}/releases/{sha}', release, *(release + '/' + name for name in services)):
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            for name, jar in jars.items():
                for source, destination in ((jar, 'application.jar'),
                        (ROOT / 'deploy/Dockerfile.runtime', 'Dockerfile'),
                        (ROOT / '.runtime/Healthcheck.class', 'Healthcheck.class')):
                    sftp.put(str(source), release + '/' + name + '/' + destination)
        images = {}
        for name in services:
            if execute(ssh, f'cd {release}/{name} && docker build --build-arg JAVA_RUNTIME_IMAGE={base_image} '
                    f'--label org.opencontainers.image.revision={sha} -t roamly-{name}:{sha} .'):
                raise RuntimeError(name + ' image build failed')
            image = capture(ssh, f"docker image inspect roamly-{name}:{sha} --format '{{{{.Id}}}}'")
            if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
                raise RuntimeError('Invalid content image ID')
            images[name] = image
            compose['services'][name]['image'] = image
            compose['services'][name]['pull_policy'] = 'never'
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))
        try:
            command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet'):
                raise RuntimeError('Detail Compose validation failed')
            for name in services:
                target(ssh, release, name)
            wait_for_discovery(ssh, ('identity', *services))
            first = verify_probe(ssh)
            for name in reversed(services):
                target(ssh, previous[name]['release'], name)
            wait_for_discovery(ssh, services)
            for name, paths in new_paths.items():
                previous_paths = actual_openapi(ssh, name)['paths']
                for path in (paths,) if isinstance(paths, str) else paths:
                    if new_method in previous_paths.get(path, {}):
                        raise RuntimeError(name + ': previous version unexpectedly contains new endpoint')
            for name in services:
                target(ssh, release, name)
            wait_for_discovery(ssh, ('identity', *services))
            restored = verify_probe(ssh)
            expected = dict(previous)
            for name in services:
                expected[name] = {'imageId': images[name]}
                logs = capture(ssh, f'docker logs --since 10m --tail 1000 roamly-cloud-{name}-1 2>&1')
                if re.search(r'BEGIN PRIVATE KEY|PRIVATE_KEY=|(?i:authorization\s*[:=]\s*bearer)', logs):
                    raise RuntimeError('Sensitive marker in bounded service logs')
            errors = validate_snapshot(snapshot(ssh), expected)
            if errors:
                raise RuntimeError('; '.join(errors))
            if any(capture(ssh, 'docker inspect roamly-cloud-' + name + "-1 --format '{{.Id}}'") != identity
                   for name, identity in untouched.items()):
                raise RuntimeError('Unrelated application container recreated')
        except Exception:
            failures = []
            for name in reversed(services):
                try:
                    target(ssh, previous[name]['release'], name)
                except Exception:
                    failures.append(name)
            if failures:
                raise RuntimeError('Rollback needs attention: ' + ','.join(failures))
            raise
        checks = [*first['checks'], 'previous ' + '/'.join(services) + ' images restored and new operations absent',
                  'current ' + '/'.join(services) + ' images restored and full verification repeated',
                  '23 components ready; authoritative images, read-only roots and Gateway-only ports',
                  'unrelated application containers preserved and bounded logs checked']
        verified_at = datetime.now(timezone.utc).isoformat()
        delivery = {'gitSha': sha, 'images': images, 'release': release,
            'verifiedAt': verified_at, 'allPassed': True, 'checks': checks,
            'fixtureRows': restored['fixtureRows'], 'databaseMigrations': {name: {'merchant': 'V4', 'product': 'V2', 'trade': 'V5', 'finance': 'V8'}[name] for name in services},
            'notVerified': ['full live-monolith parity', 'process kill', 'power loss', 'multi-instance contention', 'TLS']}
        documents = dict(restored['relatedOpenApis'])
        if 'tradeOpenApi' in restored:
            documents['trade'] = restored['tradeOpenApi']
        with ssh.open_sftp() as sftp:
            for name in services:
                current = dict(previous[name])
                current.update({'gitSha': sha, 'imageId': images[name], 'release': release, 'verifiedAt': verified_at,
                    manifest_flag: True, 'deployedOpenApiVerified': True, 'rollbackVerified': True,
                    'latestChecks': checks, 'latestVerificationEvidence': 'docs/verification/' + evidence_name + '.json'})
                with sftp.open(REMOTE_ROOT + '/' + name + '-verified.json', 'w') as stream:
                    stream.write(json.dumps(current, ensure_ascii=False, indent=2))
                (ROOT / ('docs/verification/' + name + '-deployment.json')).write_text(
                    json.dumps(current, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
                (ROOT / ('docs/openapi/' + name + '-deployed.json')).write_text(
                    json.dumps(documents[name], ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
                (ROOT / ('docs/openapi/' + name + '.json')).write_text(
                    json.dumps(documents[name], ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        (ROOT / ('docs/verification/' + evidence_name + '.json')).write_text(
            json.dumps(delivery, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        print(json.dumps({'gitSha': sha, 'checks': len(checks), 'allPassed': True}, indent=2))


def main():
    deploy(verify, 'consumer-orders', NEW_PATHS, 'consumer-orders', 'consumerOrderListVerified')


if __name__ == '__main__':
    main()
