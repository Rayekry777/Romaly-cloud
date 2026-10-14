"""Verify merchant authority through a finite Boot4/OpenFeign/Nacos caller."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import subprocess
from merchant_service_env import ensure_merchant_service_env
from remote import connect, execute, REMOTE_ROOT

ROOT = Path(__file__).resolve().parents[1]
sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
sources = ['verification/internal-call-probe', 'roamly-clients', 'roamly-api', 'roamly-infrastructure',
           'scripts/verify_merchant_internal_feign.py', 'scripts/merchant_service_env.py',
           'scripts/platform_service_env.py', 'scripts/internal_admin_env.py', 'scripts/internal_service_env.py',
           'scripts/service_identity_keys.py', 'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java']
if subprocess.check_output(['git', 'status', '--porcelain', '--', *sources], cwd=ROOT, text=True).strip():
    raise SystemExit('Commit merchant client and verification sources before image build')
jar = ROOT / 'verification/internal-call-probe/target/internal-call-probe-1.0.0-SNAPSHOT.jar'
subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                str(ROOT / 'deploy/Healthcheck.java')], check=True)

with connect() as ssh:
    _, caller_env = ensure_merchant_service_env(ssh)
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/gateway-verified.json') as stream:
            gateway = json.loads(stream.read())
        with sftp.open(REMOTE_ROOT + '/merchant-verified.json') as stream:
            merchant = json.loads(stream.read())
        release = REMOTE_ROOT + '/releases/' + sha + '/merchant-internal-probe'
        for path in [REMOTE_ROOT + '/releases/' + sha, release]:
            try: sftp.mkdir(path, mode=0o700)
            except IOError: sftp.stat(path)
        sftp.put(str(jar), release + '/application.jar')
        sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), release + '/Dockerfile')
        sftp.put(str(ROOT / '.runtime/Healthcheck.class'), release + '/Healthcheck.class')
    base = gateway['baseImage']
    assert re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base)
    if execute(ssh, f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} '
            f'--label org.opencontainers.image.revision={sha} -t roamly-merchant-internal-probe:{sha} .'):
        raise RuntimeError('Merchant internal probe image build failed')
    _, out, _ = ssh.exec_command(f"docker image inspect roamly-merchant-internal-probe:{sha} --format '{{{{.Id}}}}'")
    image = out.read().decode().strip()
    assert re.fullmatch(r'sha256:[a-f0-9]{64}', image)
    command = (f'docker run --rm --network roamly-cloud_default --memory 384m --read-only '
        f'--cap-drop ALL --security-opt no-new-privileges:true --tmpfs /tmp:rw,noexec,nosuid,size=64m '
        f'--env-file {REMOTE_ROOT}/nacos/client.env --env-file {caller_env} '
        f'-e RAY_VERIFICATION_MODE=merchant -e RAY_INTERNAL_CALLER=roamly-platform '
        f'-e RAY_INTERNAL_KEY_ID=platform-v1 -e JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=65 '
        f'-e JDK_JAVA_OPTIONS=-Duser.home=/tmp {image}')
    if execute(ssh, command):
        raise RuntimeError('Merchant Nacos/OpenFeign verification failed')

evidence = {
    'probeGitSha': sha, 'probeImageId': image, 'merchantGitSha': merchant['gitSha'],
    'merchantImageId': merchant['imageId'], 'verifiedAt': datetime.now(timezone.utc).isoformat(),
    'transport': 'BOOT4_OPENFEIGN_NACOS_VM_NETWORK', 'serviceIdentity': 'Ed25519',
    'scope': 'merchant.session.verify', 'minimalFields': ['id', 'role', 'status', 'shopId', 'permissions'],
    'checks': ['real merchant session', 'minimal authority', 'visitor permissions', 'revocation immediate',
               'gateway blocks internal', 'api/internal blocked'],
    'publishedProbePorts': [], 'temporaryCredentialsStored': False,
    'notVerified': ['platform media integration', 'merchant media ownership', 'merchant onboarding']
}
(ROOT / 'docs/verification/merchant-internal-feign.json').write_text(
    json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
print('PASS: merchant authority verified through real Nacos/OpenFeign; no probe port published.')
