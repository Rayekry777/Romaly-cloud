"""Run a finite Boot4/OpenFeign caller inside the VM network, with only its own signing key."""
import json
from pathlib import Path
import re
import subprocess
from remote import connect, execute, REMOTE_ROOT
from internal_service_env import ensure_internal_service_env
from verify_identity_profile_runtime import deployed_revision

ROOT=Path(__file__).resolve().parents[1]
sha=subprocess.check_output(['git','rev-parse','HEAD'],cwd=ROOT,text=True).strip()
if subprocess.check_output(['git','status','--porcelain','--','verification/internal-call-probe','roamly-clients','roamly-api','roamly-infrastructure','scripts/verify_internal_feign.py','scripts/internal_service_env.py','scripts/service_identity_keys.py'],cwd=ROOT,text=True).strip():
    raise SystemExit('Commit internal client and verification sources before image build')
jar=ROOT/'verification/internal-call-probe/target/internal-call-probe-1.0.0-SNAPSHOT.jar'
with connect() as client:
    revision=deployed_revision(client)
    ensure_internal_service_env(client)
    with client.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT+'/gateway-verified.json') as stream: gateway=json.loads(stream.read())
        with sftp.open(REMOTE_ROOT+'/identity-verified.json') as stream: identity=json.loads(stream.read())
        release=REMOTE_ROOT+'/releases/'+sha+'/internal-call-probe'
        for path in [REMOTE_ROOT+'/releases/'+sha,release]:
            try: sftp.mkdir(path,mode=0o700)
            except IOError: sftp.stat(path)
        sftp.put(str(jar),release+'/application.jar')
        sftp.put(str(ROOT/'deploy/Dockerfile.runtime'),release+'/Dockerfile')
        sftp.put(str(ROOT/'.runtime/Healthcheck.class'),release+'/Healthcheck.class')
    base=gateway['baseImage'];assert re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}',base)
    if execute(client,f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} --label org.opencontainers.image.revision={sha} -t roamly-internal-call-probe:{sha} .'):
        raise SystemExit('Internal probe image build failed')
    _,out,_=client.exec_command(f"docker image inspect roamly-internal-call-probe:{sha} --format '{{{{.Id}}}}'")
    image=out.read().decode().strip();assert re.fullmatch(r'sha256:[a-f0-9]{64}',image)
    command=f'docker run --rm --network roamly-cloud_default --memory 384m --read-only --cap-drop ALL --security-opt no-new-privileges:true --tmpfs /tmp:rw,noexec,nosuid,size=64m --env-file {REMOTE_ROOT}/nacos/client.env --env-file {REMOTE_ROOT}/internal-identity/verification.env -e JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=65 -e JDK_JAVA_OPTIONS=-Duser.home=/tmp {image}'
    if execute(client,command): raise SystemExit('Real internal Nacos/Feign verification failed')
    assert deployed_revision(client)==revision, 'Deployment changed during verification'
    evidence={'probeGitSha':sha,'probeImageId':image,'identityGitSha':revision[0],'identityImageId':revision[1],
        'transport':'BOOT4_OPENFEIGN_NACOS_VM_NETWORK','serviceIdentity':'Ed25519',
        'checks':['independent service identity','real consumer session','minimal summary','revocation immediate',
                  'missing account 404','gateway blocks internal','consumer key denied administrator scope'],
        'probeIsBusinessService':False,'publishedProbePorts':[],'scope':'consumer authority regression'}
    (ROOT/'docs/verification/internal-feign.json').write_text(json.dumps(evidence,indent=2)+'\n',encoding='utf-8')
    print('PASS: finite internal probe used real Nacos/OpenFeign and current identity; no public probe endpoint.')
