"""Deploy platform with private ports and a dedicated caller; verify before recording success."""
import json
from datetime import datetime, timezone
from pathlib import Path
import re
import subprocess
import yaml
from platform_service_env import ensure_platform_service_env
from content_identity_env import ensure_content_identity_env
from platform_consumer_identity_env import ensure_platform_consumer_identity_env
from audit_ingestion_env import ensure_audit_receiver_env
from verify_audit_ingestion import verify_ingestion
from remote import connect, execute, REMOTE_ROOT
from verify_platform_audit import verify
from rocketmq_security import ensure_security, SECURITY
from seaweedfs_env import ensure_seaweedfs_env
from verify_business_media import verify_business_media
from merchant_platform_media_env import ensure_merchant_platform_media_env
from merchant_review_media_env import ensure_merchant_review_media_env
from content_post_media_env import ensure_content_post_media_env
from verify_platform_media_commands import verify_platform_media_commands
from verify_platform_review_media import verify_review_media
from verify_platform_post_media import verify_post_media
from product_media_write_env import ensure_product_media_write_env
from verify_platform_voucher_media import verify_voucher_media
from support_media_env import ensure_support_media_env
from verify_support_media import verify_support_media
from verify_merchant_audit_ingestion import run as verify_merchant_audit_ingestion
from platform_session_fanout_env import ensure_platform_session_fanout_env
from xxl_job_env import ensure_xxl_job_env
from artifact_integrity import require_embedded_dependencies

ROOT=Path(__file__).resolve().parents[1]
sha=subprocess.check_output(['git','rev-parse','HEAD'],cwd=ROOT,text=True).strip()
sources=['roamly-platform','roamly-api','roamly-clients','roamly-infrastructure','pom.xml','deploy',
         'scripts/deploy_platform.py','scripts/platform_service_env.py','scripts/verify_platform_audit.py','scripts/platform_audit_scenarios.py','scripts/identity_audit_env.py','scripts/audit_ingestion_env.py','scripts/verify_audit_ingestion.py','scripts/rocketmq_security.py']
sources += ['scripts/merchant_platform_audit_env.py','scripts/merchant_identity_env.py',
            'scripts/platform_consumer_identity_env.py','scripts/content_identity_env.py']
sources += ['scripts/verify_merchant_audit_ingestion.py']
sources += ['scripts/service_request_trace.py']
sources += ['scripts/artifact_integrity.py']
sources += ['scripts/platform_session_fanout_env.py']
sources += ['scripts/xxl_job_env.py']
sources += ['scripts/seaweedfs_env.py','scripts/verify_business_media.py',
            'scripts/business_media_scenarios.py','docs/baseline/business-media-samples.json']
sources += ['scripts/merchant_platform_media_env.py','scripts/merchant_review_media_env.py',
            'scripts/verify_platform_media_commands.py','scripts/verify_platform_review_media.py']
sources += ['scripts/content_post_media_env.py','scripts/verify_platform_post_media.py']
sources += ['scripts/product_media_env.py','scripts/product_media_write_env.py',
            'scripts/verify_platform_voucher_media.py']
sources += ['scripts/support_media_env.py','scripts/verify_support_media.py']
if subprocess.check_output(['git','status','--porcelain','--',*sources],cwd=ROOT,text=True).strip():
    raise SystemExit('Commit service/deployment sources before deployment')
platform_jar=ROOT/'roamly-platform/target/roamly-platform-1.0.0-SNAPSHOT.jar'
require_embedded_dependencies(platform_jar, [
    ROOT/'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
    ROOT/'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
    ROOT/'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar'])
with connect() as ssh:
    ensure_security(ssh)
    _,caller=ensure_platform_service_env(ssh)
    identity_receiver,_,_=ensure_content_identity_env(ssh)
    _,consumer_identity_caller,_=ensure_platform_consumer_identity_env(ssh)
    audit_receiver,_=ensure_audit_receiver_env(ssh)
    _,_,media_credentials=ensure_merchant_platform_media_env(ssh)
    _,_,review_media_credentials=ensure_merchant_review_media_env(ssh)
    _,_,post_media_credentials=ensure_content_post_media_env(ssh)
    media_receiver,_,voucher_media_credentials,legacy_product_media_credentials=ensure_product_media_write_env(ssh)
    support_media_receiver,_,support_media_credentials=ensure_support_media_env(ssh)
    _,storage_env=ensure_seaweedfs_env(ssh)
    fanout_env=ensure_platform_session_fanout_env(ssh)
    _,xxl_executor_env,_=ensure_xxl_job_env(ssh)
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT+'/identity-verified.json') as stream: identity=json.loads(stream.read())
        with sftp.open(REMOTE_ROOT+'/gateway-verified.json') as stream: gateway=json.loads(stream.read())
        with sftp.open(REMOTE_ROOT+'/seaweedfs-verified.json') as stream: seaweedfs=json.loads(stream.read())
        with sftp.open(REMOTE_ROOT+'/xxl-job-verified.json') as stream: xxl_job=json.loads(stream.read())
        if not seaweedfs.get('putGetDeleteVerified') or seaweedfs.get('bucket') != 'roamly-business':
            raise RuntimeError('Deploy and verify private object storage before platform media')
        if not xxl_job.get('healthy') or xxl_job.get('version') != '3.4.2':
            raise RuntimeError('Deploy and verify XXL-JOB 3.4.2 before platform executor')
        with sftp.open(identity['release']+'/compose.yaml') as stream: compose=yaml.safe_load(stream.read())
        assert identity_receiver in compose['services']['identity']['env_file'], 'Deploy current merged identity trust before platform'
        try:
            with sftp.open(REMOTE_ROOT+'/platform-verified.json') as stream: previous=json.loads(stream.read())
        except FileNotFoundError: previous=None
        release=REMOTE_ROOT+'/releases/'+sha+'/platform'
        for path in [REMOTE_ROOT+'/releases/'+sha,release]:
            try: sftp.mkdir(path,mode=0o700)
            except IOError: sftp.stat(path)
        for local,remote in [(platform_jar,'application.jar'),
                             (ROOT/'deploy/Dockerfile.runtime','Dockerfile'),(ROOT/'.runtime/Healthcheck.class','Healthcheck.class')]:
            sftp.put(str(local),release+'/'+remote)
    base=gateway['baseImage']; assert re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}',base)
    if execute(ssh,f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} --label org.opencontainers.image.revision={sha} -t roamly-platform:{sha} .'):
        raise RuntimeError('Platform image build failed')
    _,out,_=ssh.exec_command(f"docker image inspect roamly-platform:{sha} --format '{{{{.Id}}}}'")
    image=out.read().decode().strip(); assert re.fullmatch(r'sha256:[a-f0-9]{64}',image)
    compose['services']['platform']={
        'image':image,'pull_policy':'never','env_file':[caller,consumer_identity_caller,audit_receiver,REMOTE_ROOT+'/nacos/client.env',
            SECURITY+'/platform-audit.env',SECURITY+'/platform-dead-letter.env',
            SECURITY+'/platform-realtime.env',storage_env,support_media_receiver,fanout_env,xxl_executor_env],
        'mem_limit':'512m','read_only':True,'tmpfs':['/tmp:rw,noexec,nosuid,size=64m'],
        'cap_drop':['ALL'],'security_opt':['no-new-privileges:true'],'restart':'unless-stopped',
        'environment':{'JAVA_TOOL_OPTIONS':'-XX:MaxRAMPercentage=65 -XX:+ExitOnOutOfMemoryError -Duser.home=/tmp -Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8',
            'SPRING_PROFILES_ACTIVE':'dev,discovery','DB_HOST':'mysql',
            'PLATFORM_DB_PASSWORD':'${PLATFORM_DB_PASSWORD:?}','REDIS_HOST':'redis',
            'REDIS_PASSWORD':'${REDIS_PASSWORD:?}','S3_ENABLED':'true',
            'RAY_REALTIME_REDIS_FANOUT_ENABLED':'true',
            'OTEL_SERVICE_NAME':'roamly-platform','OTEL_RESOURCE_ATTRIBUTES':'deployment.environment=test',
            'MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT':'http://alloy:4318/v1/traces',
            'MANAGEMENT_TRACING_EXPORT_ENABLED':'true','MANAGEMENT_TRACING_EXPORT_OTLP_ENABLED':'true',
            'MANAGEMENT_TRACING_SAMPLING_PROBABILITY':'1.0','MANAGEMENT_TRACING_PROPAGATION_TYPE':'W3C'},
        'healthcheck':{'test':['CMD','java','-Xmx32m','-cp','/app','Healthcheck'],'interval':'5s','timeout':'3s','retries':30,'start_period':'20s'}}
    with ssh.open_sftp() as sftp, sftp.open(release+'/compose.yaml','w') as stream:
        stream.write(yaml.safe_dump(compose,sort_keys=False))
    command=f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    try:
        if execute(ssh,command+' config --quiet && '+command+' up -d --no-deps --wait --wait-timeout 180 platform'):
            raise RuntimeError('Platform failed readiness')
        cases,api,identity_revision=verify(ssh)
        ingestion=verify_ingestion(ssh)
        media=verify_business_media(ssh)
        media_commands=verify_platform_media_commands(ssh,media_credentials)
        review_media=verify_review_media(ssh,review_media_credentials,media_credentials)
        post_media=verify_post_media(ssh,post_media_credentials,media_credentials)
        voucher_media=verify_voucher_media(ssh,voucher_media_credentials,legacy_product_media_credentials)
        support_media=verify_support_media(ssh,support_media_credentials,api)
        merchant_audit=verify_merchant_audit_ingestion(ssh)
    except Exception:
        if previous:
            assert re.fullmatch(REMOTE_ROOT+r'/releases/[a-f0-9]{40}/platform',previous['release'])
            execute(ssh,f"cd {previous['release']} && docker compose --env-file {REMOTE_ROOT}/core/.env up -d --no-deps --wait --wait-timeout 180 platform")
        else:
            execute(ssh,command+' stop platform')
        raise
    verified_at=datetime.now(timezone.utc).isoformat()
    evidence=dict(previous or {})
    evidence.update(gitSha=sha,imageId=image,release=release,identityGitSha=identity_revision[0],
        gatewayGitSha=gateway['gitSha'],publishedPorts=[],parityCases=len(cases),deployedOpenApiVerified=True,
        verifiedAt=verified_at,databaseMigration='V6',auditIngestionImplemented=True,
        auditIngestionChecks=len(ingestion['checks']),fullPlatformImplemented=False,
        merchantAuditIngestionImplemented=True,merchantAuditScope=merchant_audit['merchantAuditScope'],
        merchantAuditChecks=len(merchant_audit['checks']),
        merchantAuditAllowedActionObjects=merchant_audit['allowedActionObjects'],
        rocketmqAuditConsumerConfigured=True,deadLetterPublishingConfigured=True,
        deadLetterTopic='roamly-dead-letter',rocketmqRealtimeConsumerConfigured=True,
        adminSessionInvalidationConsumerConfigured=True,
        adminSessionInvalidationRedisFanoutConfigured=True)
    evidence.setdefault('adminSessionInvalidationVerified',False)
    evidence.setdefault('rocketmqRealtimeConsumerImplemented',False)
    evidence['merchantRealtimeTracingVerified']=False
    evidence.setdefault('localAdminSseBroadcastImplemented',False)
    evidence.setdefault('businessRealtimeProducersImplemented',False)
    evidence.setdefault('crossInstanceRealtimeDeliveryImplemented',False)
    evidence.update(merchantWebSocketImplemented=True)
    evidence.setdefault('merchantWebSocketVerified',False)
    evidence.pop('merchantAuditAllowedActions',None)
    evidence.update(businessMediaTemporaryImplemented=True, businessMediaParityCases=len(media['cases']),
        businessMediaBaselineCommit=media['baselineCommit'], objectStorage='SEAWEEDFS_S3',
        businessMediaApplicationCommandsImplemented=True,businessMediaApplicationBindingImplemented=True,
        businessMediaApplicationContentImplemented=True,
        merchantAvatarInternalLifecycleImplemented=True,
        merchantAvatarPublicIntegrationImplemented=False,
        businessMediaBindingImplemented=False, businessMediaCleanupSchedulerImplemented=False,
        xxlJobExecutorConfigured=True, xxlJobExecutorRegistered=False,
        platformMediaCleanupJobImplemented=True, platformMediaCleanupJobVerified=False)
    media_evidence=dict(gitSha=sha,imageId=image,verifiedAt=verified_at,transport='VM_GATEWAY_NACOS_FEIGN_S3',
        cases=media['cases'],databaseChecks=media['databaseChecks'],objectChecks=media['objectChecks'],
        baselineCommit=media['baselineCommit'],allMatched=True,sensitiveDataStored=False,
        bindingImplemented=False,cleanupSchedulerImplemented=False)
    command_evidence=dict(gitSha=sha,imageId=image,verifiedAt=verified_at,
        transport='SIGNED_HTTP_VM_NETWORK_MYSQL',scopes=media_commands['scopes'],
        checks=media_commands['checks'],allPassed=True,
        temporaryCredentialsStored=media_commands['temporaryCredentialsStored'],
        applicationPrivateContentImplemented=True, merchantAvatarLifecyclePrepared=True,
        merchantAvatarPublicIntegrationImplemented=False,
        merchantApplicationIntegrationImplemented=True,
        merchantAdminContentIntegrationImplemented=False)
    evidence.update(consumerMediaUploadImplemented=True,
        reviewMediaRecoveryCommandsImplemented=True,
        reviewMediaChecks=len(review_media['checks']),
        reviewMediaPublicContentImplemented=True,
        reviewMediaCleanupSchedulerImplemented=False,
        merchantReviewIntegrationImplemented=False)
    evidence.update(postMediaSummaryImplemented=True,
        postMediaSummaryChecks=len(post_media['checks']),
        postMediaSummaryScope='platform.media.post-read',
        postMediaBindingRecoveryImplemented=True,
        postMediaBindingScope='platform.media.post-write')
    evidence.update(voucherMediaBindingRecoveryImplemented=True,
        voucherMediaBindingChecks=len(voucher_media['checks']),
        voucherMediaBindingScope='platform.media.product-write')
    evidence.update(supportMediaObjectOperationsImplemented=True,
        supportMediaObjectChecks=len(support_media['checks']),
        supportMediaObjectScope='platform.media.support',
        supportPublicAttachmentIntegrationImplemented=False)
    seaweedfs.update(businessIntegrationImplemented=True,platformGitSha=sha,
        businessIntegrationVerifiedAt=verified_at)
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT+'/platform-verified.json','w') as stream:
            stream.write(json.dumps(evidence,indent=2))
        with sftp.open(REMOTE_ROOT+'/seaweedfs-verified.json','w') as stream:
            stream.write(json.dumps(seaweedfs,indent=2))
    (ROOT/'docs/verification/platform-deployment.json').write_text(json.dumps(evidence,indent=2)+'\n',encoding='utf-8')
    (ROOT/'docs/verification/business-media.json').write_text(
        json.dumps(media_evidence,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    (ROOT/'docs/verification/seaweedfs-deployment.json').write_text(
        json.dumps(seaweedfs,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    (ROOT/'docs/verification/platform-media-commands.json').write_text(
        json.dumps(command_evidence,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    review_evidence=dict(gitSha=sha,imageId=image,verifiedAt=verified_at,
        transport='VM_GATEWAY_NACOS_FEIGN_S3_SIGNED_HTTP_MYSQL',
        checks=review_media['checks'],allPassed=True,
        ownerIdentifierIsString=review_media['ownerIdentifierIsString'],
        mediaIdentifierIsString=review_media['mediaIdentifierIsString'],
        temporaryCredentialsStored=review_media['temporaryCredentialsStored'],
        publicUploadDeleteImplemented=True,recoveryCommandsImplemented=True,
        publicContentImplemented=True,cleanupSchedulerImplemented=False,
        merchantReviewIntegrationImplemented=False)
    (ROOT/'docs/verification/platform-review-media.json').write_text(
        json.dumps(review_evidence,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    post_media_evidence=dict(gitSha=sha,imageId=image,verifiedAt=verified_at,
        transport='SIGNED_HTTP_VM_NETWORK_MYSQL',checks=post_media['checks'],allPassed=True,
        scopes=['platform.media.post-read','platform.media.post-write'],temporaryCredentialsStored=False,
        objectContentRead=False,mediaStateChanged=True,
        bindingRecoveryImplemented=True)
    (ROOT/'docs/verification/platform-post-media.json').write_text(
        json.dumps(post_media_evidence,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    voucher_media_evidence=dict(gitSha=sha,imageId=image,verifiedAt=verified_at,
        transport='SIGNED_HTTP_VM_NETWORK_MYSQL',checks=voucher_media['checks'],allPassed=True,
        scopes=['platform.media.product-read','platform.media.product-write'],
        temporaryCredentialsStored=False,mediaStateChanged=True,bindingRecoveryImplemented=True)
    (ROOT/'docs/verification/platform-voucher-media.json').write_text(
        json.dumps(voucher_media_evidence,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    support_media_evidence=dict(gitSha=sha,imageId=image,verifiedAt=verified_at,
        transport='SIGNED_HTTP_VM_NETWORK_SEAWEEDFS_S3',checks=support_media['checks'],
        allPassed=True,scope='platform.media.support',temporaryCredentialsStored=False,
        objectOperationsImplemented=True,supportPublicAttachmentIntegrationImplemented=False)
    (ROOT/'docs/verification/support-media-object.json').write_text(
        json.dumps(support_media_evidence,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    merchant_audit_evidence=dict(merchant_audit,gitSha=sha,imageId=image,verifiedAt=verified_at)
    (ROOT/'docs/verification/merchant-audit-ingestion.json').write_text(
        json.dumps(merchant_audit_evidence,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    (ROOT/'docs/openapi/platform-deployed.json').write_text(
        json.dumps(api,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    (ROOT/'docs/openapi/platform.json').write_text(
        json.dumps(api,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    print('PASS: platform deployed privately; actual Gateway/Nacos/Feign audit parity passed.')
