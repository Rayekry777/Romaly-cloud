"""Compare real identity auth audit production, and exercise transport outage/restart recovery."""
from datetime import datetime,timezone
import json
from pathlib import Path
import re
import secrets
import time
import pymysql
from identity_admin_audit_scenarios import exercise
from remote import connect,execute,REMOTE_ROOT
from vm_tunnel import container_ip,forward
from verify_identity_profile_runtime import request,deployed_revision,verify_deployed_document
from verify_platform_audit import platform_revision

ROOT=Path(__file__).resolve().parents[1]


def wait_for(read,condition,label):
    deadline=time.monotonic()+45
    while True:
        value=read()
        if condition(value): return value
        assert time.monotonic()<deadline,label
        time.sleep(0.25)


def main():
    values=dict(line.split('=',1) for line in (ROOT/'.runtime/cloud.env').read_text().splitlines() if '=' in line)
    baseline=json.loads((ROOT/'docs/baseline/identity-admin-audit-samples.json').read_text(encoding='utf-8'))
    with connect() as ssh, forward(ssh,container_ip(ssh,'roamly-cloud-mysql-1'),3306) as port, pymysql.connect(
            host='127.0.0.1',port=port,user='roamly_identity',password=values['IDENTITY_DB_PASSWORD'],database='roamly_identity',charset='utf8mb4',autocommit=True) as identity_db, pymysql.connect(
            host='127.0.0.1',port=port,user='roamly_platform',password=values['PLATFORM_DB_PASSWORD'],database='roamly_platform',charset='utf8mb4',autocommit=True) as platform_db:
        identity_revision=deployed_revision(ssh);platform_version=platform_revision(ssh)
        cases=exercise(request,identity_db,platform_db);assert cases==baseline['cases'],'Auth/audit baseline differs'
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT+'/identity-verified.json') as stream: identity=json.loads(stream.read())
            with sftp.open(REMOTE_ROOT+'/platform-verified.json') as stream: platform=json.loads(stream.read())
        for record,service in [(identity,'identity'),(platform,'platform')]:
            assert re.fullmatch(REMOTE_ROOT+r'/releases/[a-f0-9]{40}/'+service,record['release'])
        name='recovery-'+secrets.token_hex(8)
        with identity_db.cursor() as cur:
            cur.execute('INSERT INTO admin_user(username,password_hash,display_name,role,status,force_password_change,version) VALUES (%s,%s,%s,%s,%s,0,0)',
                (name,'$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO','审计恢复验收','PLATFORM_ADMIN','ACTIVE'))
            admin_id=str(cur.lastrowid)
        platform_command=f"cd {platform['release']} && docker compose --env-file {REMOTE_ROOT}/core/.env"
        identity_command=f"cd {identity['release']} && docker compose --env-file {REMOTE_ROOT}/core/.env"
        def event():
            with identity_db.cursor() as cur:
                cur.execute("SELECT event_id,delivery_state,attempts,payload FROM event_outbox WHERE event_type='AdminAuditRecorded' AND payload->>'$.objectId'=%s",(admin_id,))
                rows=cur.fetchall();assert len(rows)<=1,'Recovery fixture produced multiple events'
                return rows[0] if rows else None
        try:
            assert execute(ssh,platform_command+' stop platform')==0
            token=request('POST','/v1/admin/auth/login',dict(username=name,password='Roamly123'))['data']['token']
            pending=wait_for(event,lambda row:row is not None and row[2]>=1 and row[1]!='CONFIRMED','Transport outage did not retain retryable event')
            assert execute(ssh,identity_command+' up -d --no-deps --force-recreate --wait --wait-timeout 180 identity')==0
            restored=event();assert restored[0]==pending[0] and restored[3]==pending[3] and restored[1]!='CONFIRMED'
            assert request('GET','/v1/admin/auth/me',token=token)['data']['id']==admin_id
        finally:
            assert execute(ssh,platform_command+' up -d --no-deps --wait --wait-timeout 180 platform')==0, 'Platform recovery failed'
        delivered=wait_for(event,lambda row:row is not None and row[1]=='CONFIRMED','Pending event did not recover')
        def receipt():
            with platform_db.cursor() as cur:
                cur.execute("SELECT response_json FROM command_deduplication WHERE caller_service='roamly-identity' AND command_type='AUDIT_APPEND' AND idempotency_key=%s",(delivered[0],))
                value=json.loads(cur.fetchone()[0])
                cur.execute("SELECT COUNT(*) FROM operation_audit_log WHERE actor_type='ADMIN' AND object_type='ADMIN_USER' AND object_id=%s AND action='ADMIN_LOGIN'",(admin_id,))
                assert cur.fetchone()[0]==1,'Duplicate audit fact after retry'
                return value
        original_receipt=receipt()
        # Simulate loss of the local acknowledgement for this freshly created test event only.
        with identity_db.cursor() as cur:
            cur.execute("UPDATE event_outbox SET delivery_state='PENDING',confirmed_at=NULL,lease_token=NULL,lease_until=NULL,available_at=CURRENT_TIMESTAMP(6) WHERE event_id=%s AND payload->>'$.objectId'=%s AND delivery_state='CONFIRMED'",(delivered[0],admin_id))
            assert cur.rowcount==1
        wait_for(event,lambda row:row is not None and row[1]=='CONFIRMED' and row[2]>delivered[2],'Lost-ack replay did not confirm')
        assert receipt()==original_receipt
        verify_deployed_document(ssh)
        assert deployed_revision(ssh)==identity_revision and platform_revision(ssh)==platform_version
    result=dict(identityGitSha=identity_revision[0],platformGitSha=platform_version[0],verifiedAt=datetime.now(timezone.utc).isoformat(),baselineCommit=baseline['sourceCommit'],
        cases=cases,allMatched=True,transport='IDENTITY_OUTBOX_NACOS_FEIGN_PLATFORM',
        recoveryChecks=['platform stopped but admin login succeeds','outbox retains failed attempt','identity restart preserves event and session',
            'platform restore delivers pending event','test-only lost-ack replay keeps original receipt and one fact'],
        outboxFailureGap='Business completion to afterCompletion persistence and local persistence failures retain original monolith loss risk.',
        scheduler='TEMPORARY_SPRING_SCHEDULING_NOT_XXL_JOB',brokerIntegrated=False)
    (ROOT/'docs/verification/identity-audit.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    print('PASS: 16 auth/audit baseline cases (14 facts) and 5 transport recovery checks; no duplicate audit.')


if __name__=='__main__': main()
