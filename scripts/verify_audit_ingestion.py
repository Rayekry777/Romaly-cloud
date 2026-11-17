"""Verify signed audit commands over SSH-only service networking, using platform-owned fixtures."""
import base64
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime,timezone
import hashlib
import json
from pathlib import Path
import time
import urllib.request
import urllib.error
import uuid
from cryptography.hazmat.primitives.serialization import load_der_private_key
import pymysql
from remote import connect,REMOTE_ROOT,HOST
from service_request_trace import signed_trace_context
from vm_tunnel import container_ip,forward
from verify_platform_audit import platform_revision

ROOT=Path(__file__).resolve().parents[1]
PATH='/internal/v1/audit-logs'
CALLER='roamly-audit-verification'
TRACE='00-1234567890abcdef1234567890abcdef-1234567890abcdef-01'


def encoded(value):
    return base64.urlsafe_b64encode(value.encode()).decode().rstrip('=')


def signed(credentials,body,key,kind='allowed',audience='roamly-platform',seconds=0):
    request_id=str(uuid.uuid4());key_id='audit-'+kind+'-v1'
    prefix=f'v1.{key_id}.{int(time.time())+seconds}.{uuid.uuid4()}'
    fields=['roamly-service-request-v1',prefix,audience,CALLER,'POST',PATH,'',request_id,
        signed_trace_context(TRACE),'','',key,hashlib.sha256(body).hexdigest()]
    private=load_der_private_key(base64.b64decode(credentials[kind]['privateKey']),password=None)
    signature=base64.urlsafe_b64encode(private.sign('.'.join(encoded(v) for v in fields).encode())).decode().rstrip('=')
    return {'Content-Type':'application/json','X-Roamly-Caller':CALLER,'X-Roamly-Service-Token':prefix+'.'+signature,
        'X-Roamly-Request-Id':request_id,'traceparent':TRACE,'Idempotency-Key':key}


def request(base,body,headers,status):
    req=urllib.request.Request(base+PATH,data=body,headers=headers,method='POST')
    try: response=urllib.request.urlopen(req,timeout=15)
    except urllib.error.HTTPError as error: response=error
    with response:
        assert response.status==status, f'Audit command expected {status}, received {response.status}'
        raw=response.read()
        return json.loads(raw) if raw else None


def verify_ingestion(ssh):
    values=dict(line.split('=',1) for line in (ROOT/'.runtime/cloud.env').read_text().splitlines() if '=' in line)
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT+'/audit-ingestion/credentials.json') as stream:
        credentials=json.loads(stream.read())
    marker=str(uuid.uuid4());key=str(uuid.uuid4())
    payload=dict(actorType='ADMIN',actorId='9007199254740993',action='ADMIN_USER_CREATE',objectType='ADMIN_USER',objectId=marker,result='SUCCEEDED',reason=None,traceId=marker)
    body=json.dumps(payload,ensure_ascii=False).encode()
    checks=[]
    with forward(ssh,container_ip(ssh,'roamly-cloud-platform-1'),8080) as port:
        base=f'http://127.0.0.1:{port}'
        headers=signed(credentials,body,key)
        first=request(base,body,headers,200);assert isinstance(first['auditId'],str) and first['auditId'].isdigit()
        checks.append('signed body and string receipt')
        assert request(base,body,headers,401)['code']=='SERVICE_REQUEST_REPLAYED';checks.append('same proof replay rejected')
        pretty=json.dumps(payload,indent=2).encode()
        assert request(base,pretty,signed(credentials,pretty,key),200)==first;checks.append('semantic retry retains original receipt')
        changed=json.dumps(dict(payload,result='FAILED')).encode()
        assert request(base,changed,signed(credentials,changed,key),409)['code']=='AUDIT_IDEMPOTENCY_CONFLICT';checks.append('changed fact conflict')
        request(base,changed,signed(credentials,body,key),401);checks.append('body tampering rejected')
        request(base,body,dict(signed(credentials,body,key),**{'Idempotency-Key':str(uuid.uuid4())}),401);checks.append('idempotency header tampering rejected')
        request(base,body,signed(credentials,body,key,kind='denied'),403);checks.append('unscoped service rejected')
        request(base,body,signed(credentials,body,key,audience='roamly-identity'),401);checks.append('wrong audience rejected')
        request(base,body,signed(credentials,body,key,seconds=-120),401);checks.append('expired proof rejected')
        request(base,body,{'Content-Type':'application/json'},401);checks.append('external token is insufficient')
        request(base,body,dict(signed(credentials,body,key),TX_XID='forbidden'),403);checks.append('global transaction propagation rejected')
        invalid=json.dumps(dict(payload,action='REFUND_EXECUTE')).encode()
        request(base,invalid,signed(credentials,invalid,key),403);checks.append('foreign domain action denied')
        invalid=json.dumps(dict(payload,reason='x'*501)).encode()
        request(base,invalid,signed(credentials,invalid,key),400);checks.append('payload validation before persistence')
        concurrent_key=str(uuid.uuid4());concurrent_marker=str(uuid.uuid4())
        concurrent=json.dumps(dict(payload,objectId=concurrent_marker,traceId=concurrent_marker)).encode()
        with ThreadPoolExecutor(max_workers=6) as executor:
            results=list(executor.map(lambda _:request(base,concurrent,signed(credentials,concurrent,concurrent_key),200),range(6)))
        assert all(r==results[0] for r in results);checks.append('six concurrent calls return one receipt')
    for path_prefix in ['', '/api']:
        request(f'http://{HOST}:18080'+path_prefix,body,headers,404)
    checks.append('gateway rejects both internal entry paths')
    with forward(ssh,container_ip(ssh,'roamly-cloud-mysql-1'),3306) as port, pymysql.connect(host='127.0.0.1',port=port,
            user='roamly_platform',password=values['PLATFORM_DB_PASSWORD'],database='roamly_platform',autocommit=True) as db:
        with db.cursor() as cur:
            for trace in [marker,concurrent_marker]:
                cur.execute('SELECT COUNT(*) FROM operation_audit_log WHERE trace_id=%s',(trace,));assert cur.fetchone()[0]==1
            cur.execute('SELECT CAST(actor_id AS CHAR),result FROM operation_audit_log WHERE id=%s',(first['auditId'],))
            assert cur.fetchone()==('9007199254740993','SUCCEEDED')
            cur.execute("SELECT COUNT(*) FROM command_deduplication WHERE caller_service=%s AND command_type='AUDIT_APPEND' AND idempotency_key IN (%s,%s)",(CALLER,key,concurrent_key))
            assert cur.fetchone()[0]==2
    checks.append('own database has exactly two immutable facts and receipts')
    return dict(checks=checks,allPassed=True,businessProducerConnected=False,transport='SIGNED_HTTP_SSH_PRIVATE_NETWORK')


if __name__=='__main__':
    with connect() as ssh:
        revision=platform_revision(ssh);result=verify_ingestion(ssh);assert platform_revision(ssh)==revision
    result.update(gitSha=revision[0],imageId=revision[1],verifiedAt=datetime.now(timezone.utc).isoformat())
    (ROOT/'docs/verification/audit-ingestion.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    print(f"PASS: {len(result['checks'])} signed audit ingestion checks; business producer integration remains pending.")
