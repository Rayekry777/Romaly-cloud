"""Verify merchant's consumer-only identity scope through real Nacos and OpenFeign."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import subprocess

import yaml

from merchant_identity_env import ensure_merchant_review_consumer_identity_env
from remote import connect, execute, REMOTE_ROOT
from verify_identity_profile_runtime import deployed_revision, verify_deployed_document


ROOT = Path(__file__).resolve().parents[1]


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    sources = ['verification/internal-call-probe', 'roamly-clients', 'roamly-api',
               'roamly-infrastructure', 'scripts/verify_identity_review_consumer.py',
               'scripts/merchant_identity_env.py', 'scripts/platform_service_env.py',
               'scripts/internal_admin_env.py', 'scripts/internal_service_env.py',
               'scripts/service_identity_keys.py', 'deploy/Dockerfile.runtime']
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *sources],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit merchant review identity verification sources before image build')
    jar = ROOT / 'verification/internal-call-probe/target/internal-call-probe-1.0.0-SNAPSHOT.jar'
    if not jar.is_file():
        raise SystemExit('Package internal-call-probe before verification')
    with connect() as ssh:
        revision = deployed_revision(ssh)
        receiver, caller, _ = ensure_merchant_review_consumer_identity_env(ssh)
        document = verify_deployed_document(ssh)
        session = document['paths']['/internal/v1/consumers/session']['get']
        summary = document['paths']['/internal/v1/consumers/{userId}']['get']
        if session['security'] != [{'ServiceIdentity': [], 'BearerAuth': []}]:
            raise RuntimeError('Consumer session security contract changed')
        if summary['security'] != [{'ServiceIdentity': []}]:
            raise RuntimeError('Consumer summary security contract changed')
        if set(document['components']['schemas']['ConsumerSummary']['properties']) != {
                'id', 'nickName', 'icon'}:
            raise RuntimeError('Consumer summary is no longer minimal')
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + '/identity-verified.json') as stream:
                identity = json.loads(stream.read())
            with sftp.open(identity['release'] + '/compose.yaml') as stream:
                compose = yaml.safe_load(stream.read())
            if receiver not in compose['services']['identity']['env_file']:
                raise RuntimeError('Current identity deployment does not trust review consumer key')
            with sftp.open(REMOTE_ROOT + '/gateway-verified.json') as stream:
                base = json.loads(stream.read())['baseImage']
            release = REMOTE_ROOT + '/releases/' + sha + '/review-consumer-probe'
            for path in [REMOTE_ROOT + '/releases/' + sha, release]:
                try:
                    sftp.mkdir(path, mode=0o700)
                except IOError:
                    sftp.stat(path)
            sftp.put(str(jar), release + '/application.jar')
            sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), release + '/Dockerfile')
            sftp.put(str(ROOT / '.runtime/Healthcheck.class'), release + '/Healthcheck.class')
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
            raise RuntimeError('Invalid immutable Java runtime image')
        if execute(ssh, f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} '
                f'--label org.opencontainers.image.revision={sha} -t roamly-review-consumer-probe:{sha} .'):
            raise RuntimeError('Review consumer probe image build failed')
        _, output, _ = ssh.exec_command(
            f"docker image inspect roamly-review-consumer-probe:{sha} --format '{{{{.Id}}}}'")
        image = output.read().decode().strip()
        if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
            raise RuntimeError('Invalid review consumer probe image')
        command = (f'docker run --rm --network roamly-cloud_default --memory 384m --read-only '
            f'--cap-drop ALL --security-opt no-new-privileges:true '
            f'--tmpfs /tmp:rw,noexec,nosuid,size=64m '
            f'--env-file {REMOTE_ROOT}/nacos/client.env --env-file {caller} '
            f'-e INTERNAL_PRIVATE_KEY=unused -e RAY_VERIFICATION_MODE=consumer '
            f'-e JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=65 -e JDK_JAVA_OPTIONS=-Duser.home=/tmp {image}')
        if execute(ssh, command):
            raise RuntimeError('Merchant review consumer Nacos/OpenFeign verification failed')
        if deployed_revision(ssh) != revision:
            raise RuntimeError('Identity deployment changed during review consumer verification')
    checks = ['real consumer registration', 'consumer session with bearer', 'minimal consumer summary',
              'administrator scope denied', 'gateway internal path denied',
              'api-prefixed internal path denied', 'logout invalidates session immediately',
              'missing consumer returns 404']
    evidence = {
        'probeGitSha': sha, 'probeImageId': image,
        'identityGitSha': revision[0], 'identityImageId': revision[1],
        'verifiedAt': datetime.now(timezone.utc).isoformat(),
        'transport': 'BOOT4_OPENFEIGN_NACOS_VM_NETWORK', 'caller': 'roamly-merchant',
        'scopes': ['identity.consumer.verify', 'identity.consumer.summary'],
        'checks': checks, 'deployedOpenApiVerified': True,
        'minimalFields': ['id', 'nickName', 'icon'],
        'administratorScopesDenied': True, 'publishedProbePorts': [],
        'temporaryCredentialsStored': False, 'fullMerchantReviewsImplemented': False
    }
    (ROOT / 'docs/verification/identity-review-consumer.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(f'PASS: {len(checks)} merchant review consumer identity checks through Nacos/OpenFeign.')


if __name__ == '__main__':
    main()
