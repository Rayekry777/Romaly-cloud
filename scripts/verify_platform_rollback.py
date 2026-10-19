"""Restore a previously verified platform image and recover current image without database downgrade."""
import argparse
from datetime import datetime,timezone
import json
from pathlib import Path
import re
import subprocess
import urllib.request
import uuid
import pymysql
from remote import connect,execute,REMOTE_ROOT
from vm_tunnel import container_ip,forward
from verify_platform_audit import platform_revision,verify
from verify_audit_ingestion import signed,request
from verify_platform_operations import capture

ROOT=Path(__file__).resolve().parents[1]


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--previous-evidence-commit',required=True)
    args=parser.parse_args()
    assert re.fullmatch('[a-f0-9]{7,40}',args.previous_evidence_commit)
    previous=json.loads(subprocess.check_output(['git','show',args.previous_evidence_commit+':docs/verification/platform-deployment.json'],cwd=ROOT,text=True,encoding='utf-8'))
    assert re.fullmatch('[a-f0-9]{40}',previous['gitSha'])
    assert previous['deployedOpenApiVerified'] and previous['parityCases']==23
    previous_api=json.loads(subprocess.check_output(['git','show',previous['gitSha']+':docs/openapi/platform.json'],cwd=ROOT,text=True,encoding='utf-8'))
    env=dict(line.split('=',1) for line in (ROOT/'.runtime/cloud.env').read_text().splitlines() if '=' in line)
    with connect() as ssh:
        revision=platform_revision(ssh)
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT+'/platform-verified.json') as stream: current=json.loads(stream.read())
            with sftp.open(REMOTE_ROOT+'/audit-ingestion/credentials.json') as stream: credentials=json.loads(stream.read())
        assert previous['gitSha']!=current['gitSha']
        for record in [previous,current]:
            assert re.fullmatch(REMOTE_ROOT+r'/releases/[a-f0-9]{40}/platform',record['release'])
            assert record['release']==REMOTE_ROOT+'/releases/'+record['gitSha']+'/platform'
        key=str(uuid.uuid4())
        body=json.dumps(dict(actorType='ADMIN',actorId=None,action='ADMIN_LOGIN',objectType='ADMIN_USER',objectId=key,result='FAILED',reason='回滚恢复验收',traceId=key),ensure_ascii=False).encode()
        with forward(ssh,container_ip(ssh,'roamly-cloud-platform-1'),8080) as port:
            receipt=request(f'http://127.0.0.1:{port}',body,signed(credentials,body,key),200)
        with forward(ssh,container_ip(ssh,'roamly-cloud-mysql-1'),3306) as port, pymysql.connect(host='127.0.0.1',port=port,user='roamly_platform',
                password=env['PLATFORM_DB_PASSWORD'],database='roamly_platform',charset='utf8mb4',autocommit=True) as db:
            with db.cursor() as cur:
                cur.execute('SELECT * FROM operation_audit_log ORDER BY id');before=cur.fetchall()
                cur.execute('SELECT * FROM media_asset ORDER BY id');media_before=cur.fetchall()
                cur.execute('SELECT * FROM media_review_binding_state ORDER BY review_id');review_before=cur.fetchall()
                assert review_before, 'Expected committed platform V3 review recovery evidence'
            try:
                command=f"cd {previous['release']} && docker compose --env-file {REMOTE_ROOT}/core/.env up -d --no-deps --wait --wait-timeout 180 platform"
                assert execute(ssh,command)==0
                actual=capture(ssh,"docker inspect roamly-cloud-platform-1 --format '{{.Image}}'").strip()
                assert actual==previous['imageId']
                with forward(ssh,container_ip(ssh,'roamly-cloud-platform-1'),8080) as port:
                    with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs',timeout=15) as response: old_api=json.load(response)
                    assert old_api==previous_api
                    assert '/internal/v1/post-media/summaries' not in old_api['paths']
                with db.cursor() as cur:
                    cur.execute('SELECT * FROM operation_audit_log ORDER BY id');assert cur.fetchall()==before
                    cur.execute('SELECT * FROM media_asset ORDER BY id');assert cur.fetchall()==media_before
                    cur.execute('SELECT * FROM media_review_binding_state ORDER BY review_id');assert cur.fetchall()==review_before
            finally:
                command=f"cd {current['release']} && docker compose --env-file {REMOTE_ROOT}/core/.env up -d --no-deps --wait --wait-timeout 180 platform"
                assert execute(ssh,command)==0, 'Current platform recovery failed'
            assert platform_revision(ssh)==revision
            with forward(ssh,container_ip(ssh,'roamly-cloud-platform-1'),8080) as port:
                assert request(f'http://127.0.0.1:{port}',body,signed(credentials,body,key),200)==receipt
                with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs',timeout=15) as response:
                    recovered_api=json.load(response)
                assert '/v1/media/images' in recovered_api['paths']
                assert '/internal/v1/review-media/binding-snapshots' in recovered_api['paths']
                assert '/internal/v1/post-media/summaries' in recovered_api['paths']
            with db.cursor() as cur:
                cur.execute('SELECT * FROM operation_audit_log ORDER BY id');assert cur.fetchall()==before
                cur.execute('SELECT * FROM media_asset ORDER BY id');assert cur.fetchall()==media_before
                cur.execute('SELECT * FROM media_review_binding_state ORDER BY review_id');assert cur.fetchall()==review_before
        cases,_,_=verify(ssh)
        services=['mysql','redis','nacos','gateway','identity','platform']
        containers=json.loads(capture(ssh,'docker inspect '+' '.join('roamly-cloud-'+s+'-1' for s in services)))
        for item,name in zip(containers,services):
            assert item['State']['Health']['Status']=='healthy',name
            ports=item['HostConfig']['PortBindings'] or {}
            if name=='gateway': assert set(ports)=={'8080/tcp'} and all(p['HostPort']=='18080' for p in ports['8080/tcp'])
            else: assert not ports,name
        for name in ['platform','identity']:
            log=capture(ssh,f'docker logs --since 10m --tail 1200 roamly-cloud-{name}-1 2>&1')
            assert not re.search(r'\bERROR\b|(?i:authorization\s*[:=]\s*bearer|BEGIN PRIVATE KEY|INTERNAL_PRIVATE_KEY=)',log), 'Bounded runtime log check failed'
    result=dict(gitSha=revision[0],previousGitSha=previous['gitSha'],previousEvidenceCommit=args.previous_evidence_commit,
        verifiedAt=datetime.now(timezone.utc).isoformat(),oldImageAndActualOpenApiVerified=True,
        auditRowsPreservedAcrossBothVersions=len(before),idempotentReceiptPreserved=True,postRecoveryQueryParityCases=len(cases),
        mediaAssetRowsPreservedAcrossBothVersions=len(media_before),
        reviewRecoveryRowsPreservedAcrossBothVersions=len(review_before),
        oldPostMediaRouteAbsent=True,currentPostMediaRouteRecovered=True,databaseMigration='V4',
        healthyServices=services,publishedPorts={'gateway':[18080]},boundedRecentLogsChecked=True,databaseDowngraded=False,
        limitation='Rollback target predates post-media summary route; rollback preserves V4 data but cannot serve that route until current image is restored.')
    (ROOT/'docs/verification/platform-rollback.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    print('PASS: verified old platform restored and current recovered; facts and command receipt preserved.')


if __name__=='__main__': main()
