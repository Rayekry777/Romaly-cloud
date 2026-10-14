"""Deploy platform with private ports and a dedicated caller; verify before recording success."""
import json
from pathlib import Path
import re
import subprocess
import yaml
from platform_service_env import ensure_platform_service_env
from audit_ingestion_env import ensure_audit_receiver_env
from verify_audit_ingestion import verify_ingestion
from remote import connect, execute, REMOTE_ROOT
from verify_platform_audit import verify
from rocketmq_security import ensure_security, SECURITY

ROOT=Path(__file__).resolve().parents[1]
sha=subprocess.check_output(['git','rev-parse','HEAD'],cwd=ROOT,text=True).strip()
sources=['roamly-platform','roamly-api','roamly-clients','roamly-infrastructure','pom.xml','deploy',
         'scripts/deploy_platform.py','scripts/platform_service_env.py','scripts/verify_platform_audit.py','scripts/platform_audit_scenarios.py','scripts/identity_audit_env.py','scripts/audit_ingestion_env.py','scripts/verify_audit_ingestion.py','scripts/rocketmq_security.py']
if subprocess.check_output(['git','status','--porcelain','--',*sources],cwd=ROOT,text=True).strip():
    raise SystemExit('Commit service/deployment sources before deployment')
with connect() as ssh:
    ensure_security(ssh)
    receiver,caller=ensure_platform_service_env(ssh)
    audit_receiver,_=ensure_audit_receiver_env(ssh)
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT+'/identity-verified.json') as stream: identity=json.loads(stream.read())
        with sftp.open(REMOTE_ROOT+'/gateway-verified.json') as stream: gateway=json.loads(stream.read())
        with sftp.open(identity['release']+'/compose.yaml') as stream: compose=yaml.safe_load(stream.read())
        assert receiver in compose['services']['identity']['env_file'], 'Deploy current identity trust before platform'
        try:
            with sftp.open(REMOTE_ROOT+'/platform-verified.json') as stream: previous=json.loads(stream.read())
        except FileNotFoundError: previous=None
        release=REMOTE_ROOT+'/releases/'+sha+'/platform'
        for path in [REMOTE_ROOT+'/releases/'+sha,release]:
            try: sftp.mkdir(path,mode=0o700)
            except IOError: sftp.stat(path)
        for local,remote in [(ROOT/'roamly-platform/target/roamly-platform-1.0.0-SNAPSHOT.jar','application.jar'),
                             (ROOT/'deploy/Dockerfile.runtime','Dockerfile'),(ROOT/'.runtime/Healthcheck.class','Healthcheck.class')]:
            sftp.put(str(local),release+'/'+remote)
    base=gateway['baseImage']; assert re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}',base)
    if execute(ssh,f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} --label org.opencontainers.image.revision={sha} -t roamly-platform:{sha} .'):
        raise RuntimeError('Platform image build failed')
    _,out,_=ssh.exec_command(f"docker image inspect roamly-platform:{sha} --format '{{{{.Id}}}}'")
    image=out.read().decode().strip(); assert re.fullmatch(r'sha256:[a-f0-9]{64}',image)
    compose['services']['platform']={
        'image':image,'pull_policy':'never','env_file':[caller,audit_receiver,REMOTE_ROOT+'/nacos/client.env',
            SECURITY+'/platform-audit.env',SECURITY+'/platform-dead-letter.env'],
        'mem_limit':'384m','read_only':True,'tmpfs':['/tmp:rw,noexec,nosuid,size=64m'],
        'cap_drop':['ALL'],'security_opt':['no-new-privileges:true'],'restart':'unless-stopped',
        'environment':{'JAVA_TOOL_OPTIONS':'-XX:MaxRAMPercentage=65 -XX:+ExitOnOutOfMemoryError -Duser.home=/tmp -Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8',
            'SPRING_PROFILES_ACTIVE':'dev,discovery','DB_HOST':'mysql','PLATFORM_DB_PASSWORD':'${PLATFORM_DB_PASSWORD:?}'},
        'healthcheck':{'test':['CMD','java','-Xmx32m','-cp','/app','Healthcheck'],'interval':'5s','timeout':'3s','retries':30,'start_period':'20s'}}
    with ssh.open_sftp() as sftp, sftp.open(release+'/compose.yaml','w') as stream:
        stream.write(yaml.safe_dump(compose,sort_keys=False))
    command=f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    try:
        if execute(ssh,command+' config --quiet && '+command+' up -d --no-deps --wait --wait-timeout 180 platform'):
            raise RuntimeError('Platform failed readiness')
        cases,api,identity_revision=verify(ssh)
        ingestion=verify_ingestion(ssh)
    except Exception:
        if previous:
            assert re.fullmatch(REMOTE_ROOT+r'/releases/[a-f0-9]{40}/platform',previous['release'])
            execute(ssh,f"cd {previous['release']} && docker compose --env-file {REMOTE_ROOT}/core/.env up -d --no-deps --wait --wait-timeout 180 platform")
        else:
            execute(ssh,command+' stop platform')
        raise
    evidence=dict(gitSha=sha,imageId=image,release=release,identityGitSha=identity_revision[0],
        gatewayGitSha=gateway['gitSha'],publishedPorts=[],parityCases=len(cases),deployedOpenApiVerified=True,
        databaseMigration='V2',auditIngestionImplemented=True,auditProducerConnected=False,auditIngestionChecks=len(ingestion['checks']),fullPlatformImplemented=False)
    evidence.update(rocketmqAuditConsumerConfigured=True, deadLetterPublishingConfigured=True,
        deadLetterTopic='roamly-dead-letter', manualDeadLetterReplayImplemented=False)
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT+'/platform-verified.json','w') as stream:
        stream.write(json.dumps(evidence,indent=2))
    (ROOT/'docs/verification/platform-deployment.json').write_text(json.dumps(evidence,indent=2)+'\n',encoding='utf-8')
    print('PASS: platform deployed privately; actual Gateway/Nacos/Feign audit parity passed.')
