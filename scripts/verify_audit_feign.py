"""Run finite Nacos/OpenFeign audit probe in the private VM network."""
from datetime import datetime,timezone
import json
from pathlib import Path
import re
import subprocess
from remote import connect,execute,REMOTE_ROOT
from audit_ingestion_env import ensure_audit_receiver_env
from verify_platform_audit import platform_revision

ROOT=Path(__file__).resolve().parents[1]


def main():
    sha=subprocess.check_output(['git','rev-parse','HEAD'],cwd=ROOT,text=True).strip()
    sources=['verification/internal-call-probe','roamly-api','roamly-clients','roamly-infrastructure','scripts/verify_audit_feign.py','scripts/audit_ingestion_env.py']
    if subprocess.check_output(['git','status','--porcelain','--',*sources],cwd=ROOT,text=True).strip():
        raise SystemExit('Commit audit probe sources before building image')
    with connect() as ssh:
        revision=platform_revision(ssh)
        _,caller=ensure_audit_receiver_env(ssh)
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT+'/gateway-verified.json') as stream: base=json.loads(stream.read())['baseImage']
            assert re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}',base)
            release=REMOTE_ROOT+'/releases/'+sha+'/audit-probe'
            for path in [REMOTE_ROOT+'/releases/'+sha,release]:
                try: sftp.mkdir(path,mode=0o700)
                except IOError: sftp.stat(path)
            for source,dest in [(ROOT/'verification/internal-call-probe/target/internal-call-probe-1.0.0-SNAPSHOT.jar','application.jar'),
                                (ROOT/'deploy/Dockerfile.runtime','Dockerfile'),(ROOT/'.runtime/Healthcheck.class','Healthcheck.class')]:
                sftp.put(str(source),release+'/'+dest)
        assert execute(ssh,f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} --label org.opencontainers.image.revision={sha} -t roamly-audit-probe:{sha} .')==0
        _,out,_=ssh.exec_command(f"docker image inspect roamly-audit-probe:{sha} --format '{{{{.Id}}}}'")
        image=out.read().decode().strip();assert re.fullmatch(r'sha256:[a-f0-9]{64}',image)
        command=(f'docker run --rm --network roamly-cloud_default --memory 384m --read-only --cap-drop ALL '
            f'--security-opt no-new-privileges:true --tmpfs /tmp:rw,noexec,nosuid,size=64m '
            f'--env-file {REMOTE_ROOT}/nacos/client.env --env-file {caller} -e RAY_VERIFICATION_MODE=audit '
            f'-e JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=65 -e JDK_JAVA_OPTIONS=-Duser.home=/tmp {image}')
        assert execute(ssh,command)==0,'Audit Nacos/Feign probe failed'
        assert platform_revision(ssh)==revision
    evidence=dict(probeGitSha=sha,probeImageId=image,platformGitSha=revision[0],verifiedAt=datetime.now(timezone.utc).isoformat(),
        transport='BOOT4_NACOS_OPENFEIGN_PRIVATE_NETWORK',checks=['signed JSON append','same receipt on fresh-signature retry',
        'changed payload 409','direct internal Gateway rejection','api/internal Gateway rejection'],
        businessProducerConnected=False,publishedProbePorts=[])
    (ROOT/'docs/verification/audit-feign.json').write_text(json.dumps(evidence,indent=2)+'\n',encoding='utf-8')
    print('PASS: real Nacos/OpenFeign audit commands; finite probe only, no business producer claim.')


if __name__=='__main__': main()
