"""Deploy the committed identity auth slice alongside the verified gateway; never expose identity directly."""
import json
from pathlib import Path
import re
import subprocess
import time
import urllib.request
import urllib.error
import yaml
from remote import connect,execute,REMOTE_ROOT,HOST
from gateway_forwarding_env import ensure_gateway_forwarding_env
from content_identity_env import ensure_content_identity_env
from identity_audit_env import ensure_identity_audit_env
from audit_ingestion_env import ensure_audit_receiver_env
from rocketmq_security import ensure_security, SECURITY
from identity_xxl_job import ensure_identity_xxl_job
from artifact_integrity import require_embedded_dependencies

ROOT=Path(__file__).resolve().parents[1]
sha=subprocess.check_output(['git','rev-parse','HEAD'],cwd=ROOT,text=True).strip()
if subprocess.check_output(['git','status','--porcelain','--','roamly-identity','roamly-clients','roamly-api','roamly-infrastructure','pom.xml','deploy','scripts/deploy_identity_auth.py','scripts/identity_xxl_job.py','scripts/xxl_job_env.py','scripts/gateway_forwarding_env.py','scripts/identity_security_scenarios.py','scripts/internal_service_env.py','scripts/internal_admin_env.py','scripts/platform_service_env.py','scripts/merchant_identity_env.py','scripts/platform_consumer_identity_env.py','scripts/content_identity_env.py','scripts/merchant_platform_audit_env.py','scripts/service_identity_keys.py','scripts/identity_audit_env.py','scripts/audit_ingestion_env.py','scripts/rocketmq_security.py','scripts/artifact_integrity.py'],cwd=ROOT,text=True).strip():
    raise SystemExit('Commit the service and deployment sources before deployment')
jar=ROOT/'roamly-identity/target/roamly-identity-1.0.0-SNAPSHOT.jar'
require_embedded_dependencies(jar, [
    ROOT/'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
    ROOT/'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
    ROOT/'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar'])
subprocess.run(['javac','--release','21','-d',str(ROOT/'.runtime'),str(ROOT/'deploy/Healthcheck.java')],check=True)

def request(method,path,body=None,token=None,expected=200):
    headers={'Content-Type':'application/json'}
    if token: headers['Authorization']='Bearer '+token
    req=urllib.request.Request(f'http://{HOST}:18080/api'+path,
        data=None if body is None else json.dumps(body).encode(),headers=headers,method=method)
    try: response=urllib.request.urlopen(req,timeout=20)
    except urllib.error.HTTPError as error: response=error
    raw=response.read()
    if response.status!=expected: raise RuntimeError(f'{method} {path}: expected {expected}, got {response.status}')
    return json.loads(raw) if raw else None

with connect() as client:
    audit_caller,_=ensure_identity_audit_env(client)
    mq_security=ensure_security(client)
    audit_receiver,_=ensure_audit_receiver_env(client)
    xxl_executor_env,xxl_group_id,xxl_job_id=ensure_identity_xxl_job(client)
    with client.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT+'/platform-verified.json') as stream: platform=json.loads(stream.read())
        with sftp.open(platform['release']+'/compose.yaml') as stream: platform_compose=yaml.safe_load(stream.read())
        assert audit_receiver in platform_compose['services']['platform']['env_file'], 'Deploy platform production trust before identity'
    forwarding_env=ensure_gateway_forwarding_env(client)
    internal_env,_,_=ensure_content_identity_env(client)
    with client.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT+'/gateway-verified.json') as f: gateway=json.loads(f.read())
        try:
            with sftp.open(REMOTE_ROOT+'/identity-verified.json') as f: previous=json.loads(f.read())
        except FileNotFoundError: previous=None
        with sftp.open(gateway['release']+'/compose.yaml') as f: compose=yaml.safe_load(f.read())
        release=REMOTE_ROOT+'/releases/'+sha+'/identity'
        for directory in [REMOTE_ROOT+'/releases/'+sha,release]:
            try: sftp.mkdir(directory,mode=0o700)
            except IOError: pass
        sftp.put(str(jar),release+'/application.jar')
        sftp.put(str(ROOT/'deploy/Dockerfile.runtime'),release+'/Dockerfile')
        sftp.put(str(ROOT/'.runtime/Healthcheck.class'),release+'/Healthcheck.class')
    base=gateway['baseImage']
    if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}',base): raise RuntimeError('Invalid base image reference')
    if execute(client,f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} --label org.opencontainers.image.revision={sha} -t roamly-identity:{sha} .'):
        raise SystemExit('Identity image build failed')
    _,out,_=client.exec_command(f"docker image inspect roamly-identity:{sha} --format '{{{{.Id}}}}'")
    image_id=out.read().decode().strip()
    if not re.fullmatch(r'sha256:[a-f0-9]{64}',image_id): raise RuntimeError('Invalid built image ID')
    compose['services']['gateway']['environment'].pop('RAY_GATEWAY_SERVICES_IDENTITY',None)
    compose['services']['identity']={
        'env_file':[forwarding_env,REMOTE_ROOT+'/nacos/client.env',internal_env,audit_caller,
            SECURITY+'/identity-audit.env',xxl_executor_env],
        'image':image_id,'pull_policy':'never','mem_limit':'512m','read_only':True,
        'expose':['9998'],
        'tmpfs':['/tmp:rw,noexec,nosuid,size=64m'],'cap_drop':['ALL'],
        'security_opt':['no-new-privileges:true'],'restart':'unless-stopped',
        'environment':{'JAVA_TOOL_OPTIONS':'-XX:MaxRAMPercentage=65 -XX:+ExitOnOutOfMemoryError -Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8 -Duser.home=/tmp',
            'SPRING_PROFILES_ACTIVE':'dev,discovery','DB_HOST':'mysql','REDIS_HOST':'redis',
            'IDENTITY_DB_PASSWORD':'${IDENTITY_DB_PASSWORD:?}','REDIS_PASSWORD':'${REDIS_PASSWORD:?}',
            'OTEL_SERVICE_NAME':'roamly-identity','OTEL_RESOURCE_ATTRIBUTES':'deployment.environment=test',
            'MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT':'http://alloy:4318/v1/traces',
            'MANAGEMENT_TRACING_EXPORT_ENABLED':'true','MANAGEMENT_TRACING_EXPORT_OTLP_ENABLED':'true',
            'MANAGEMENT_TRACING_SAMPLING_PROBABILITY':'1.0','MANAGEMENT_TRACING_PROPAGATION_TYPE':'W3C',
            },
        'healthcheck':{'test':['CMD','java','-Xmx32m','-cp','/app','Healthcheck'],
            'interval':'5s','timeout':'3s','retries':30,'start_period':'20s'}}
    with client.open_sftp() as sftp:
        with sftp.open(release+'/compose.yaml','w') as f: f.write(yaml.safe_dump(compose,sort_keys=False))
    command=f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    try:
        if execute(client,command+' config --quiet && '+command+' up -d --no-deps --wait --wait-timeout 180 identity gateway'):
            raise RuntimeError('Identity/gateway container health failed')
        phone='139'+str(time.time_ns())[-8:]
        request('POST','/v1/auth/sms-codes',{'phone':phone,'scene':'LOGIN'},expected=404)
        request('POST','/v1/auth/sms-codes',{'phone':'invalid','scene':'LOGIN'},expected=400)
        request('POST','/v1/auth/sms-codes',{'phone':phone,'scene':'REGISTRATION'},expected=204)
        session=request('POST','/v1/auth/registrations',{'phone':phone,'code':'123456','password':'VmTest123','confirmPassword':'VmTest123'})
        token=session['data']['accessToken']
        request('DELETE','/v1/auth/session',token=token,expected=204)
        request('DELETE','/v1/auth/session',token=token,expected=401)
        request('POST','/v1/auth/sms-codes',{'phone':phone,'scene':'REGISTRATION'},expected=409)
        request('GET','/internal/v1/users',expected=404)
        from identity_security_scenarios import exercise
        security_cases=exercise(request)
        baseline=json.loads((ROOT/'docs/baseline/identity-security-samples.json').read_text(encoding='utf-8'))
        if security_cases!=baseline['cases']:
            raise RuntimeError('Account-security behavior differs from the real monolith baseline')
    except Exception:
        restore=previous or gateway
        rollback=restore['release']
        if not rollback.startswith(REMOTE_ROOT+'/releases/'): raise RuntimeError('Invalid rollback release')
        execute(client,f'cd {rollback} && docker compose --env-file {REMOTE_ROOT}/core/.env up -d --no-deps --wait --wait-timeout 180')
        if not previous: execute(client,command+' stop identity')
        raise
    evidence=dict(previous or {})
    evidence.update({'gitSha':sha,'imageId':image_id,'gatewayGitSha':gateway['gitSha'],'release':release,
        'externalUrl':f'http://{HOST}:18080/api/v1/auth','publishedService':'gateway',
        'verified':['400 validation','404 unknown account','204 mock SMS','200 registration','204 logout','401 revoked token','409 duplicate registration','404 internal path'],
        'accountSecurityParityCases':len(security_cases),
        'adminAuditProducerEnabled':True,'adminAuditTransport':'ROCKETMQ_OUTBOX','fullIdentityDomainImplemented':False,
        'outboxStorageImplemented':True,'brokerPublishingImplemented':True,
        'adminSessionInvalidationProducerConfigured':True,
        'xxlJobExecutorConfigured':True,'xxlJobExecutorRegistered':False,
        'identityAuditDeliveryJobImplemented':True,'identityAuditDeliveryJobVerified':False,
        'consumerContentProfileImplemented':True,
        'consumerContentProfileScope':'identity.consumer.content-profile',
        'consumerContentProfileVerified':False,
        'xxlJobGroupId':xxl_group_id,'xxlJobId':xxl_job_id})
    evidence.setdefault('adminSessionInvalidationVerified',False)
    with client.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT+'/identity-verified.json','w') as f: f.write(json.dumps(evidence,indent=2))
    (ROOT/'docs/verification/identity-deployment.json').write_text(json.dumps(evidence,indent=2)+'\n',encoding='utf-8')
    (ROOT/'docs/verification/identity-security-parity.json').write_text(json.dumps(
        {'gitSha':sha,'baselineCommit':baseline['sourceCommit'],'transport':'VM_GATEWAY_HTTP',
         'cases':security_cases,'allMatched':True},ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    print('PASS: real registration through VM gateway, persisted account, session revocation and original error statuses.')
