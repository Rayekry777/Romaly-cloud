"""Verify finance read authority, exact legacy refund semantics and immutable business facts."""
import base64
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import secrets
import time
import urllib.error
import urllib.request
import uuid
from cryptography.hazmat.primitives import serialization
import pymysql

from finance_redemption_read_identity import credentials,KEY_ID,DIRECTORY
from remote import REMOTE_ROOT
from service_request_trace import signed_trace_context
from verify_finance_refund_query import openapi,request,verify_refs
from verify_merchant_orders import CheckLog
from vm_tunnel import container_ip,forward

PATH='/internal/v1/redemptions/financial-contexts'
TRACE='00-12345678901234567890123456789012-1234567890123456-01'


def proof(private,body,path=PATH,method='POST',key_id=KEY_ID,caller='roamly-trade',seconds=0,xid=None,idem=None):
    request_id=str(uuid.uuid4()); prefix=f'v1.{key_id}.{int(time.time())+seconds}.{uuid.uuid4()}'
    fields=['roamly-service-request-v1',prefix,'roamly-finance',caller,method,path,'',request_id,
        signed_trace_context(TRACE),'',xid or '',idem or '',hashlib.sha256(body).hexdigest()]
    encoded=lambda text:base64.urlsafe_b64encode(text.encode()).decode().rstrip('=')
    signature=private.sign('.'.join(encoded(value) for value in fields).encode())
    headers={'Content-Type':'application/json','X-Roamly-Caller':caller,'X-Roamly-Request-Id':request_id,
        'traceparent':TRACE,'X-Roamly-Service-Token':prefix+'.'+base64.urlsafe_b64encode(signature).decode().rstrip('=')}
    if xid is not None: headers['TX_XID']=xid
    if idem is not None: headers['Idempotency-Key']=idem
    return headers


def verify(ssh):
    private=credentials(ssh)
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT+'/core/.env') as stream:
            core=dict(line.split('=',1) for line in stream.read().decode().splitlines() if '=' in line)
        with sftp.open(REMOTE_ROOT+'/trade-finance-redemption/credentials-v1.json') as stream:
            write=json.loads(stream.read())
    writer=serialization.load_der_private_key(base64.b64decode(write['privateKey']),password=None)
    base=8_100_000_000_000_000+secrets.randbelow(100_000_000)*1000
    voucher_ids=[base+i for i in range(16)]
    refund_ids=[]; item_ids=[]; ledger_ids=[base+300+i for i in range(4)]
    batches=[base+400+i for i in range(3)]; settlements=[base+500+i for i in range(3)]
    checks=CheckLog(); api=None
    with forward(ssh,container_ip(ssh,'roamly-cloud-mysql-1'),3306) as mysql_port, \
            forward(ssh,container_ip(ssh,'roamly-cloud-finance-1'),8080) as app_port:
        db=pymysql.connect(host='127.0.0.1',port=mysql_port,user='roamly_finance',password=core['FINANCE_DB_PASSWORD'],
            database='roamly_finance',autocommit=True,charset='utf8mb4')
        def sql(statement,args=()):
            with db.cursor() as cursor:
                cursor.execute(statement,args); return cursor.fetchall()

        def fixture_specs():
            return [('voucher_refund_item','id',item_ids),('voucher_refund','id',refund_ids),
                ('settlement_item','id',settlements),('settlement_batch','id',batches),
                ('fund_ledger_entry','id',ledger_ids),('voucher_refund_attempt','refund_id',refund_ids),
                ('event_outbox','aggregate_id',list(map(str,[*refund_ids,*batches])))]

        def facts():
            return [sql('SELECT * FROM '+table+' WHERE '+column+' IN ('+','.join(['%s']*len(ids))+') ORDER BY '
                +('event_id' if table=='event_outbox' else 'id'),ids) if ids else [] for table,column,ids in fixture_specs()]

        def http(body,headers=None,path=PATH,method='POST',expected=200):
            before=facts(); headers=proof(private,body,path=path,method=method) if headers is None else headers
            value=urllib.request.Request(f'http://127.0.0.1:{app_port}'+path,data=body,headers=headers,method=method)
            try: response=urllib.request.urlopen(value,timeout=25)
            except urllib.error.HTTPError as error: response=error
            with response:
                raw=response.read(); result=json.loads(raw) if raw else None
                status=response.status
            if before!=facts(): raise AssertionError('Read request changed finance business facts')
            if expected is not None and status!=expected:
                code=result.get('code') if isinstance(result,dict) else None
                raise AssertionError(f'Finance read expected {expected}, got {status} ({code})')
            return (status,result) if expected is None else result

        def body(items): return json.dumps({'items':items},separators=(',',':')).encode()
        def ref(index): return {'redemptionId':str(base+100+index),'voucherId':str(voucher_ids[index])}
        def add_refund(index,status,execution,ordinal=0,compat=None,created='2037-01-01 10:00:00'):
            refund_id=base+1000+index*3+ordinal; item_id=base+2000+index*3+ordinal
            refund_ids.append(refund_id); item_ids.append(item_id)
            sql("""INSERT INTO voucher_refund(id,voucher_id,order_id,user_id,shop_id,amount,status,execution_status,
                decision_status,idempotency_key,created_time) VALUES(%s,%s,%s,%s,%s,1,%s,%s,'PENDING_REVIEW',%s,%s)""",
                (refund_id,compat or base+9999,base+700,base+701,base+702,status,execution,'query-refund-'+str(refund_id),created))
            sql("INSERT INTO voucher_refund_item(id,refund_id,voucher_id,status) VALUES(%s,%s,%s,'PENDING')",(item_id,refund_id,voucher_ids[index]))
            return str(refund_id)

        try:
            latest={}; states={1:('REJECTED','SUCCESS'),2:('SUCCEEDED','FAILED'),3:('REQUESTED','FAILED'),
                4:('REJECTED','WAITING_EXECUTION'),5:('REJECTED','PROCESSING'),6:('REJECTED','NOT_STARTED'),
                7:('REJECTED','RETRY_WAITING'),8:('REJECTED','MANUAL_REQUIRED'),10:('PROCESSING','FAILED'),
                11:('REJECTED','SUCCEEDED'),12:('REJECTED','PARTIAL_SUCCESS'),13:('REJECTED','FAILED')}
            for index,(status,execution) in states.items(): latest[index]=add_refund(index,status,execution)
            add_refund(9,'SUCCEEDED','SUCCESS',created='2037-01-02 10:00:00')
            latest[9]=add_refund(9,'REJECTED','FAILED',ordinal=1,created='2037-01-01 10:00:00')
            # A compatibility voucher_id is insufficient: only refund items establish the original association.
            add_refund(15,'SUCCEEDED','SUCCESS',compat=voucher_ids[14])
            for index,ledger in enumerate(ledger_ids):
                sql("""INSERT INTO fund_ledger_entry(id,shop_id,business_event_id,entry_type,account_side,amount,occurred_time)
                    VALUES(%s,%s,%s,'REDEMPTION_RECOGNIZED','CREDIT',1,'2037-01-01 10:00:00')""",
                    (ledger,base+702,'REDEMPTION-'+str(base+100+index)))
                if index<3:
                    sql("""INSERT INTO settlement_batch(id,shop_id,settlement_date,status,total_amount)
                        VALUES(%s,%s,%s,%s,1)""",(batches[index],base+702,'2037-01-0'+str(index+1),['PROCESSING','FAILED','SUCCEEDED'][index]))
                    sql('INSERT INTO settlement_item(id,batch_id,ledger_entry_id,amount) VALUES(%s,%s,%s,1)',(settlements[index],batches[index],ledger))
            expected=[]
            for index in range(15):
                expected.append({**ref(index),'latestRefundId':latest.get(index),
                    'latestRefunded':index in (1,2,11),'latestRefundActive':index in (3,4,5,6,10),
                    'anyRefundSucceeded':index in (1,2,9,11),'settled':index<3})
            order=[9,0,3,1,14,7,5,2,13,11,8,6,4,12,10]
            result=http(body([ref(index) for index in order]))
            if result!=[expected[index] for index in order]: raise AssertionError('Latest/any refund, ordering or settlement semantics differ')
            checks.append('latest refund by ID, any historical success, all five active states and legacy success aliases remain distinct')
            shared={'redemptionId':str(base+999),'voucherId':str(voucher_ids[1])}
            result=http(body([shared,ref(1)]))
            if result[0]!={**expected[1],**shared,'settled':False} or result[1]!=expected[1]: raise AssertionError('Shared voucher aggregation differs')
            if not all(expected[index]['settled'] for index in range(3)) or expected[3]['settled']:
                raise AssertionError('Fixture settlement expectations invalid')
            checks.append('settlement-item existence ignores batch status; no item remains unsettled; repeated voucher and compatibility-column isolation')
            maximum={'redemptionId':'9223372036854775807','voucherId':'9007199254740993'}
            response=http(body([maximum]))
            if response!=[{**maximum,'latestRefundId':None,'latestRefunded':False,'latestRefundActive':False,'anyRefundSucceeded':False,'settled':False}]:
                raise AssertionError('Long string precision or missing facts differ')
            hundred=[{'redemptionId':str(base+4000+i),'voucherId':str(base+5000+i)} for i in range(100)]
            response=http(body(hundred))
            if len(response)!=100 or any({key:value[key] for key in maximum}!=item for item,value in zip(hundred,response)):
                raise AssertionError('Maximum batch order/precision differs')
            for payload in (b'{}',body([]),body(hundred+[{'redemptionId':str(base+4100),'voucherId':str(base+5100)}]),body([ref(0),ref(0)]),
                    body([{'redemptionId':'0','voucherId':'1'}]),body([{'redemptionId':'9223372036854775808','voucherId':'1'}])):
                http(payload,expected=400)
            http(b'x'*16385,expected=413)
            checks.append('Long max and above-2^53 precision, missing defaults, 100-item boundary and invalid/duplicate/oversized requests')
            payload=body([ref(0)]); headers=proof(private,payload)
            http(payload,headers); replay=http(payload,headers,expected=401)
            if replay['code']!='SERVICE_REQUEST_REPLAYED': raise AssertionError('Read proof replay accepted')
            concurrent=proof(private,payload)
            # Avoid sharing a PyMySQL cursor across threads; inspect facts around the whole pair.
            before=facts()
            def race(_):
                value=urllib.request.Request(f'http://127.0.0.1:{app_port}'+PATH,data=payload,headers=concurrent,method='POST')
                try: response=urllib.request.urlopen(value,timeout=25)
                except urllib.error.HTTPError as error: response=error
                with response: response.read(); return response.status
            with ThreadPoolExecutor(max_workers=2) as pool: statuses=sorted(pool.map(race,range(2)))
            if statuses!=[200,401] or before!=facts(): raise AssertionError('Concurrent nonce arbitration differs')
            for header in ('Authorization','TX_XID','Idempotency-Key'):
                extra=proof(private,payload); extra[header]='unexpected'; http(payload,extra,expected=403)
            http(payload,proof(private,payload),path=PATH+'?extra=1',expected=403)
            http(payload,proof(private,payload,method='GET'),method='GET',expected=403)
            http(payload+b' ',proof(private,payload),expected=401)
            http(payload,proof(private,payload,seconds=120),expected=401)
            http(payload,proof(private,payload,caller='roamly-product'),expected=401)
            http(payload,{'Content-Type':'application/json'},expected=401)
            http(payload,proof(writer,payload,key_id='trade-finance-redemption-v1'),expected=401)
            for path in ('/internal/v1/redemptions/recognitions','/internal/v1/redemptions/reversals','/internal/v1/payments/captures'):
                empty=b'{}'; headers=proof(private,empty,path=path,xid='probe:1:1',idem='read-cannot-write')
                http(empty,headers,path=path,expected=401)
            checks.append('real write credential cannot read; read identity cannot write; context/signature/expiry/caller and concurrent replay rejected')
            request('POST',PATH,expected=404)
            api=openapi(app_port); verify_refs(api)
            operation=api['paths'][PATH]['post']
            if operation['operationId']!='queryRedemptionFinancialContexts' or operation.get('security')!=[{'ServiceIdentity':[]}]:
                raise AssertionError('Read operation contract differs')
            if not {'200','400','401','403','413','503'}.issubset(operation['responses']): raise AssertionError('Read error contract missing')
            schemas=api['components']['schemas']; items=schemas['RedemptionFinancialContextQuery']['properties']['items']
            if items.get('minItems')!=1 or items.get('maxItems')!=100: raise AssertionError('Batch schema bounds differ')
            if set(schemas['RedemptionFinancialContext']['properties'])!=set(expected[0]): raise AssertionError('Minimal context schema differs')
            for path,status in (('/doc.html',200),('/v3/api-docs',200),('/swagger-ui.html',404),('/swagger-ui/index.html',404)):
                try: response=urllib.request.urlopen(f'http://127.0.0.1:{app_port}'+path,timeout=20)
                except urllib.error.HTTPError as error: response=error
                with response:
                    if response.status!=status: raise AssertionError('Actual document surface differs')
                    response.read()
            if sql('SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1')[0][0]!=8: raise AssertionError('Finance migration changed')
            try:
                sql('SELECT COUNT(*) FROM roamly_trade.voucher_redemption'); raise AssertionError('Finance can read trade database')
            except pymysql.err.OperationalError as error:
                if error.args[0]!=1142: raise
            checks.append('actual OpenAPI/UI/minimal schema and bounds, Gateway isolation, V8 and cross-database denial')
        finally:
            remaining={}
            for table,column,ids in fixture_specs():
                if not ids: continue
                where=column+' IN ('+','.join(['%s']*len(ids))+')'
                sql('DELETE FROM '+table+' WHERE '+where,ids)
                remaining[table]=sql('SELECT COUNT(*) FROM '+table+' WHERE '+where,ids)[0][0]
            db.close()
        if any(remaining.values()): raise AssertionError('Finance read fixtures remain')
        checks.append('refund/item/attempt, ledger/settlement and Outbox fixtures cleaned; security nonces retained for normal expiry')
    return {'checks':checks,'relatedOpenApis':{'finance':api},'fixtureRows':remaining}
