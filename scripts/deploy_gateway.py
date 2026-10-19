"""Deploy a committed gateway SHA, verify externally, and restore the previous verified release on failure."""
import json
from pathlib import Path
import re
import subprocess
import urllib.request
import urllib.error
import yaml
from remote import connect,execute,REMOTE_ROOT,HOST
from gateway_forwarding_env import ensure_gateway_forwarding_env
from artifact_integrity import require_embedded_dependencies

ROOT=Path(__file__).resolve().parents[1]
sha=subprocess.check_output(['git','rev-parse','HEAD'],cwd=ROOT,text=True).strip()
if subprocess.check_output(['git','status','--porcelain','--','roamly-gateway','roamly-api','roamly-infrastructure','pom.xml','deploy/Dockerfile.runtime','deploy/Healthcheck.java','scripts/deploy_gateway.py','scripts/gateway_forwarding_env.py','scripts/artifact_integrity.py'],cwd=ROOT,text=True).strip():
    raise SystemExit('Gateway/build/deployment changes must be committed before tagging an image')
jar=ROOT/'roamly-gateway/target/roamly-gateway-1.0.0-SNAPSHOT.jar'
if not jar.exists(): raise SystemExit('Package the committed gateway before deployment')
require_embedded_dependencies(jar, [
    ROOT/'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
    ROOT/'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar'])
subprocess.run(['javac','--release','21','-d',str(ROOT/'.runtime'),str(ROOT/'deploy/Healthcheck.java')],check=True)

def check(path,expected):
    try: response=urllib.request.urlopen(f'http://{HOST}:18080'+path,timeout=20)
    except urllib.error.HTTPError as error: response=error
    if response.status!=expected: raise RuntimeError(f'{path}: expected {expected}, got {response.status}')

with connect() as client:
    forwarding_env=ensure_gateway_forwarding_env(client)
    _,out,err=client.exec_command("docker image inspect mcr.microsoft.com/openjdk/jdk:21-ubuntu --format '{{index .RepoDigests 0}}'")
    base=out.read().decode().strip()
    if out.channel.recv_exit_status()!=0 or not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}',base):
        raise SystemExit('Pull and verify the Java 21 runtime image first')
    release=REMOTE_ROOT+'/releases/'+sha+'/gateway'
    with client.open_sftp() as sftp:
        for directory in [REMOTE_ROOT+'/releases',REMOTE_ROOT+'/releases/'+sha,release]:
            try: sftp.mkdir(directory,mode=0o700)
            except IOError: pass
        sftp.put(str(jar),release+'/application.jar')
        sftp.put(str(ROOT/'deploy/Dockerfile.runtime'),release+'/Dockerfile')
        sftp.put(str(ROOT/'.runtime/Healthcheck.class'),release+'/Healthcheck.class')
        try:
            with sftp.open(REMOTE_ROOT+'/gateway-verified.json') as f: previous=json.loads(f.read())
        except FileNotFoundError: previous=None
        retained_routes={}
        try:
            with sftp.open(REMOTE_ROOT+'/identity-verified.json') as f: active=json.loads(f.read())
            with sftp.open(active['release']+'/compose.yaml') as f: active_compose=yaml.safe_load(f.read())
            retained_routes={key:value for key,value in active_compose['services']['gateway'].get('environment',{}).items()
                             if key.startswith('RAY_GATEWAY_SERVICES_')}
        except FileNotFoundError: pass
    code=execute(client,f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} --label org.opencontainers.image.revision={sha} -t roamly-gateway:{sha} .')
    if code: raise SystemExit(code)
    _,out,_=client.exec_command(f"docker image inspect roamly-gateway:{sha} --format '{{{{.Id}}}}'")
    image_id=out.read().decode().strip()
    if not re.fullmatch(r'sha256:[a-f0-9]{64}',image_id): raise RuntimeError('Invalid image ID')
    compose=f'''name: roamly-cloud
services:
  gateway:
    image: {image_id}
    pull_policy: never
    ports: ["18080:8080"]
    mem_limit: 384m
    environment:
      JAVA_TOOL_OPTIONS: -XX:MaxRAMPercentage=70 -XX:+ExitOnOutOfMemoryError -Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8
      OTEL_SERVICE_NAME: roamly-gateway
      OTEL_RESOURCE_ATTRIBUTES: deployment.environment=test
      MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT: http://alloy:4318/v1/traces
      MANAGEMENT_TRACING_EXPORT_ENABLED: "true"
      MANAGEMENT_TRACING_EXPORT_OTLP_ENABLED: "true"
      MANAGEMENT_TRACING_SAMPLING_PROBABILITY: "1.0"
      MANAGEMENT_TRACING_PROPAGATION_TYPE: W3C
    read_only: true
    tmpfs: ["/tmp:rw,noexec,nosuid,size=64m"]
    cap_drop: [ALL]
    security_opt: ["no-new-privileges:true"]
    healthcheck:
      test: ["CMD", "java", "-Xmx32m", "-cp", "/app", "Healthcheck"]
      interval: 5s
      timeout: 3s
      retries: 30
      start_period: 20s
    restart: unless-stopped
networks:
  default:
    external: true
    name: roamly-cloud_default
'''
    with client.open_sftp() as sftp:
        configuration=yaml.safe_load(compose)
        sftp.stat(REMOTE_ROOT+'/nacos/client.env')
        configuration['services']['gateway']['env_file']=[forwarding_env,REMOTE_ROOT+'/nacos/client.env']
        configuration['services']['gateway']['environment'].update(retained_routes)
        configuration['services']['gateway']['environment']['SPRING_PROFILES_ACTIVE']='discovery'
        # Retain a pre-discovery identity route until its own verified deployment
        # registers the service and removes this override from the combined Compose.
        with sftp.open(release+'/compose.yaml','w') as f: f.write(yaml.safe_dump(configuration,sort_keys=False))
    try:
        code=execute(client,f'cd {release} && docker compose config --quiet && docker compose up -d --no-deps --wait --wait-timeout 180 gateway')
        if code: raise RuntimeError('Gateway container failed health checks')
        check('/actuator/health/readiness',404)
        check('/actuator/prometheus',404)
        check('/internal/v1/users',404)
        check('/api/internal/v1/users',404)
        check('/api/v1/cities',200)
        check('/api/v1/merchant/voucher-products',503)
        check('/api/v1/cities/not-a-route',404)
    except Exception:
        if previous:
            rollback=previous['release']
            if not rollback.startswith(REMOTE_ROOT+'/releases/'): raise RuntimeError('Unsafe rollback path')
            execute(client,f'cd {rollback} && docker compose up -d --no-deps --wait --wait-timeout 180 gateway')
        else:
            execute(client,f'cd {release} && docker compose stop gateway')
        raise
    evidence=dict(previous or {})
    evidence.update(gitSha=sha,imageId=image_id,baseImage=base,release=release,gatewayPort=18080,
        checks={'publicActuator':404,'publicPrometheus':404,'internalPath':404,'migratedMerchantRoute':200,
                'missingProductUpstream':503,'unknownRoute':404},
        businessServicesMigrated=False,merchantWebSocketRouteImplemented=True)
    evidence.setdefault('rollbackDrillCompleted',False)
    evidence.setdefault('merchantWebSocketRouteVerified',False)
    with client.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT+'/gateway-verified.json','w') as f: f.write(json.dumps(evidence,indent=2))
    (ROOT/'docs/verification/gateway-deployment.json').write_text(json.dumps(evidence,indent=2)+'\n',encoding='utf-8')
    print('Gateway SHA deployed and externally verified; unavailable business upstream returns 503, not success.')
