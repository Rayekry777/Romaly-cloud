"""Compare real Gateway/platform/identity audit behavior with the isolated monolith."""
from datetime import datetime, timezone
import json
import time
from pathlib import Path
import urllib.request
import urllib.error
import pymysql
from platform_audit_scenarios import exercise
from remote import connect, REMOTE_ROOT
from verify_identity_profile_runtime import request, deployed_revision
from vm_tunnel import container_ip, forward

ROOT = Path(__file__).resolve().parents[1]


def platform_revision(ssh):
    _, out, _ = ssh.exec_command("docker inspect roamly-cloud-platform-1 --format '{{.Image}}'")
    image = out.read().decode().strip()
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT+'/platform-verified.json') as stream:
        evidence = json.loads(stream.read())
    assert image == evidence['imageId'], 'Platform image differs from deployment record'
    return evidence['gitSha'], image


def document(ssh):
    with forward(ssh,container_ip(ssh,'roamly-cloud-platform-1'),8080) as port:
        base=f'http://127.0.0.1:{port}'
        with urllib.request.urlopen(base+'/v3/api-docs') as response:
            value=json.load(response)
        for path, status in [('/doc.html',200),('/v3/api-docs/swagger-config',200),('/swagger-ui.html',404),
                             ('/swagger-ui/index.html',404),('/internal/v1/audits',404)]:
            try: response=urllib.request.urlopen(base+path)
            except urllib.error.HTTPError as error: response=error
            with response: assert response.status==status, path
    required = {
        '/internal/v1/post-media/summaries',
        '/internal/v1/post-media/binding-preparations',
        '/internal/v1/post-media/binding-commits',
        '/internal/v1/post-media/binding-rollbacks',
        '/internal/v1/post-media/binding-snapshots',
    }
    assert required <= set(value['paths']), 'Deployed platform OpenAPI misses post-media operations'
    assert value.get('servers') == [{'url': '/api'}], 'Deployed platform OpenAPI server differs'
    operations = [operation.get('operationId') for item in value['paths'].values()
                  for method, operation in item.items() if method.lower() in {
                      'get', 'put', 'post', 'delete', 'patch'}]
    assert all(operations) and len(operations) == len(set(operations)), \
        'Deployed platform OpenAPI operation IDs are missing or duplicated'
    return value


def verify(ssh):
    env=dict(line.split('=',1) for line in (ROOT/'.runtime/cloud.env').read_text().splitlines() if '=' in line)
    baseline=json.loads((ROOT/'docs/baseline/platform-audit-samples.json').read_text(encoding='utf-8'))
    identity=deployed_revision(ssh)
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT+'/identity-verified.json') as stream:
        producer_enabled=json.loads(stream.read()).get('adminAuditProducerEnabled',False)
    with forward(ssh,container_ip(ssh,'roamly-cloud-mysql-1'),3306) as port, \
            pymysql.connect(host='127.0.0.1',port=port,user='roamly_identity',password=env['IDENTITY_DB_PASSWORD'],
                database='roamly_identity',charset='utf8mb4',autocommit=True) as identity_db, \
            pymysql.connect(host='127.0.0.1',port=port,user='roamly_platform',password=env['PLATFORM_DB_PASSWORD'],
                database='roamly_platform',charset='utf8mb4',autocommit=True) as platform_db:
        def settle():
            deadline=time.monotonic()+45
            while True:
                with identity_db.cursor() as cur:
                    cur.execute("SELECT COUNT(*) FROM event_outbox WHERE producer_service='roamly-identity' AND event_type='AdminAuditRecorded' AND delivery_state<>'CONFIRMED'")
                    if cur.fetchone()[0]==0: return
                assert time.monotonic()<deadline,'Audit queue did not settle before snapshot comparison'
                time.sleep(0.25)
        cases=exercise(request,identity_db,platform_db,settle if producer_enabled else None)
    assert cases==baseline['cases'], 'Audit behavior differs from monolith baseline'
    api=document(ssh)
    assert deployed_revision(ssh)==identity
    return cases, api, identity


if __name__=='__main__':
    with connect() as ssh:
        revision=platform_revision(ssh)
        cases,api,identity=verify(ssh)
        assert platform_revision(ssh)==revision
    evidence=dict(gitSha=revision[0],imageId=revision[1],identityGitSha=identity[0],
        verifiedAt=datetime.now(timezone.utc).isoformat(),transport='GATEWAY_NACOS_PLATFORM_FEIGN_IDENTITY',
        cases=cases,allMatched=True,deployedOpenApiVerified=True,serviceOwnDatabaseAccounts=True,
        notImplemented=['other business-domain audit producers','full media lifecycle and cleanup scheduler','realtime'])
    (ROOT/'docs/verification/platform-audit.json').write_text(json.dumps(evidence,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    (ROOT/'docs/openapi/platform-deployed.json').write_text(json.dumps(api,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    print(f'PASS: {len(cases)} audit cases match monolith via Gateway/Nacos/Feign; actual OpenAPI matches.')
