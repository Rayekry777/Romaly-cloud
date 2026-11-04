"""Verify frozen redemption income, verifier read access and owner-enforced operating gates."""
import secrets
import urllib.error
import urllib.request

import pymysql

from remote import REMOTE_ROOT
from verify_finance_refund_query import PASSWORD_HASH, capture, openapi, post, request, verify_refs, wait_healthy
from verify_merchant_orders import CheckLog
from vm_tunnel import container_ip, forward


def verify(ssh):
    base = 8_200_000_000_000_000 + secrets.randbelow(100_000_000)*1000
    shops, accounts = [base+10,base+11],[base+30+i for i in range(6)]
    redemptions, orders = [base+100+i for i in range(5)],[base+200+i for i in range(5)]
    fields = ['saleAmount','merchantSubsidyAmount','platformDiscountAmount','customerPaidAmount',
        'serviceFeeBaseAmount','serviceFeeRateBps','serviceFeeAmount','estimatedIncomeAmount']
    amounts = [(10000,100,200,9700,12345,321,101,9599), (800,50,10,740,800,125,10,-23),
        (900,10,20,870,800,200,16,854), (0,0,0,0,0,0,0,0),
        (5000000000,4,5,4999999991,3000000000,4321,131,1234567890)]
    phones, tokens, users, consumer_tokens, checks, apis = [],[],[],[],CheckLog(),{}
    stopped = False
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT+'/core/.env') as stream:
        core = dict(line.split('=',1) for line in stream.read().decode().splitlines() if '=' in line)
    with forward(ssh,container_ip(ssh,'roamly-cloud-mysql-1'),3306) as port:
        databases = {name:pymysql.connect(host='127.0.0.1',port=port,autocommit=True,charset='utf8mb4',
            user='roamly_'+name,password=core[name.upper()+'_DB_PASSWORD'],database='roamly_'+name)
            for name in ('merchant','trade','identity')}
        fixtures = [('trade','event_outbox','aggregate_id',list(map(str,[*redemptions,*orders]))),
            ('trade','user_voucher','order_id',orders),('trade','voucher_order','id',orders),
            ('trade','voucher_redemption','id',redemptions),('merchant','merchant_account','id',accounts),
            ('merchant','shop','id',shops)]

        def sql(name,statement,args=()):
            with databases[name].cursor() as cursor:
                cursor.execute(statement,args)
                return cursor.fetchall()

        def facts():
            return [sql(name,'SELECT * FROM '+table+' WHERE '+column+' IN ('+','.join(['%s']*len(ids))+') ORDER BY '
                    +('event_id' if table=='event_outbox' else 'id'),ids) for name,table,column,ids in fixtures]

        def checked(path,token=None,expected=200):
            before = facts()
            result = request('GET',path,token=token,expected=expected)
            if before != facts(): raise AssertionError('Redemption income query changed business facts')
            return result['data'] if expected==200 else result

        def income(value,token=None,expected=200):
            return checked('/v1/merchant/redemptions/'+str(value)+'/income-breakdown',token,expected)

        def login(index):
            token = post('/v1/merchant/auth/password-sessions',{'phone':phones[index],'password':'Roamly123'})['data']['accessToken']
            tokens.append(token)
            return token

        def insert_shop(index):
            sql('merchant',"""INSERT INTO shop(id,name,type_id,address,x,y,sold,comments,score,status,
                source_application_id,business_hours_json,activated_at)
                VALUES(%s,'核销收入验收',1,'验收路',120.1,30.2,0,0,50,'ACTIVE',%s,'{}',NOW())""",(shops[index],shops[index]))

        try:
            insert_shop(0); insert_shop(1)
            for index,role in enumerate(('TENANT','MANAGER','VERIFIER','TENANT','VISITOR','VISITOR')):
                phone = '139'+str(secrets.randbelow(100_000_000)).zfill(8); phones.append(phone)
                sql('merchant',"""INSERT INTO merchant_account(id,phone,password_hash,nickname,role,status,shop_id,version)
                    VALUES(%s,%s,%s,'核销收入验收',%s,%s,%s,0)""",(accounts[index],phone,PASSWORD_HASH,role,
                    'NOT_APPLIED' if index==4 else 'PENDING' if index==5 else 'ACTIVE',
                    None if index>=4 else shops[1] if index==3 else shops[0]))
            for index,redemption in enumerate(redemptions):
                sql('trade',"""INSERT INTO voucher_redemption(id,voucher_id,order_id,product_id,shop_id,merchant_account_id,
                    product_title,product_cover,shop_name,operator_name,redemption_method,use_count,status,
                    sale_amount,merchant_subsidy_amount,platform_discount_amount,customer_paid_amount,
                    service_fee_base_amount,service_fee_rate_bps,service_fee_amount,estimated_income_amount,
                    idempotency_key,redeemed_time,reversed_time,reversal_reason)
                    VALUES(%s,%s,%s,%s,%s,%s,'历史商品','/historical-cover','历史门店','历史核销员','MANUAL_CODE',2,%s,
                    %s,%s,%s,%s,%s,%s,%s,%s,%s,'2026-01-01 10:00:00',%s,%s)""",
                    (redemption,base+300+index,orders[index],base+400,shops[1] if index==2 else shops[0],accounts[2],
                     'REVERSED' if index==1 else 'SUCCEEDED',*amounts[index],'redemption-income-'+str(redemption),
                     '2026-01-02 10:00:00' if index==1 else None,'原撤销原因' if index==1 else None))
            tenant, manager, verifier, other, visitor, pending = [login(index) for index in range(6)]
            phone = '138'+str(secrets.randbelow(100_000_000)).zfill(8)
            with databases['identity'].cursor() as cursor:
                cursor.execute("INSERT INTO user(phone,password_hash,nick_name,icon) VALUES(%s,%s,'核销收入跨域验收','')",(phone,PASSWORD_HASH))
                users.append(cursor.lastrowid)
            consumer = post('/v1/auth/password-sessions',{'phone':phone,'password':'Roamly123'})['data']['accessToken']; consumer_tokens.append(consumer)
            for value in (redemptions[0],'abc'):
                if income(value,expected=401)['code']!='UNAUTHORIZED': raise AssertionError('Anonymous gate must precede ID parsing')
            if income(redemptions[0],consumer,401)['code']!='UNAUTHORIZED': raise AssertionError('Consumer entered merchant domain')
            for token in (visitor,pending):
                if income('abc',token,403)['code']!='MERCHANT_ACTIVATION_REQUIRED': raise AssertionError('Activation gate differs')
            for value in ('abc','0','-1','9223372036854775808'):
                if income(value,verifier,400)['code']!='INVALID_ID': raise AssertionError('Income ID error differs')
            checks.append('merchant domain, pre-ID activation gate and strict positive Long errors')
            for token in (tenant,manager,verifier):
                for index in (0,1,3,4):
                    if income(redemptions[index],token)!=dict(zip(fields,amounts[index])):
                        raise AssertionError('Frozen income snapshot differs')
            if income(redemptions[2],other)!=dict(zip(fields,amounts[2])): raise AssertionError('Other shop cannot read own income')
            for token,value in ((tenant,redemptions[2]),(other,redemptions[0]),(verifier,base+999)):
                if income(value,token,404)['code']!='REDEMPTION_NOT_FOUND': raise AssertionError('Cross-shop existence leaked')
            checked('/v1/merchant/orders',tenant)
            if checked('/v1/merchant/orders',verifier,403)['code']!='MERCHANT_FORBIDDEN': raise AssertionError('Redemption read elevated order permission')
            checks.append('tenant/manager/verifier read eight exact fields; reversed, zero and large snapshots; shop isolation and old ORDER_READ retained')
            sql('merchant',"UPDATE merchant_account SET role='VERIFIER' WHERE id=%s",(accounts[0],))
            income(redemptions[0],tenant)
            checked('/v1/merchant/orders',tenant,403)
            sql('merchant',"UPDATE merchant_account SET role='TENANT' WHERE id=%s",(accounts[0],))
            for source,code,message in (('STAFF_MANAGEMENT','MERCHANT_ACCOUNT_DISABLED','商户账号已停用'),
                    ('SHOP_SUSPENSION','MERCHANT_SHOP_SUSPENDED','所属门店已停用')):
                sql('merchant',"""UPDATE merchant_account SET status='DISABLED',disabled_source=%s,
                    disabled_reason='收入验收',disabled_at=NOW() WHERE id=%s""",(source,accounts[0]))
                result=income('abc',tenant,403)
                if result['code']!=code or result['message']!=message: raise AssertionError('Disabled source error differs')
                income(redemptions[0],tenant,401)
                sql('merchant',"""UPDATE merchant_account SET status='ACTIVE',disabled_source=NULL,
                    disabled_reason=NULL,disabled_at=NULL WHERE id=%s""",(accounts[0],))
                tenant=login(0)
            sql('merchant',"UPDATE shop SET status='SUSPENDED',suspended_at=NOW(),suspension_reason='收入验收' WHERE id=%s",(shops[0],))
            if income(redemptions[0],tenant,403)['code']!='MERCHANT_SHOP_SUSPENDED': raise AssertionError('Suspended shop accepted')
            income(redemptions[0],tenant,401)
            sql('merchant',"UPDATE shop SET status='ACTIVE',suspended_at=NULL,suspension_reason=NULL WHERE id=%s",(shops[0],)); tenant=login(0)
            sql('merchant','DELETE FROM shop WHERE id=%s',(shops[0],))
            if income(redemptions[0],tenant,409)['code']!='MERCHANT_SHOP_NOT_FOUND': raise AssertionError('Missing shop gate differs')
            income(redemptions[0],tenant,401); insert_shop(0); tenant=login(0)
            sql('merchant','DELETE FROM merchant_account WHERE id=%s',(accounts[4],))
            income(redemptions[0],visitor,401)
            checks.append('live role and disable sources, suspended/missing shop and deleted account enforce original errors and token revocation')
            capture(ssh,'docker stop -t 20 roamly-cloud-merchant-1'); stopped=True
            if income(redemptions[0],tenant,503)['code']!='MERCHANT_AUTH_SERVICE_UNAVAILABLE': raise AssertionError('Authority outage degraded to success')
            capture(ssh,'docker start roamly-cloud-merchant-1'); stopped=False
            wait_healthy(ssh,'roamly-cloud-merchant-1'); income(redemptions[0],tenant)
            checks.append('merchant outage fails closed without writes and recovers')
            for name,version in (('merchant',4),('trade',5)):
                with forward(ssh,container_ip(ssh,'roamly-cloud-'+name+'-1'),8080) as app_port:
                    api=openapi(app_port); verify_refs(api); apis[name]=api
                    path='/internal/v1/merchants/redemption-reader' if name=='merchant' else '/v1/merchant/redemptions/{id}/income-breakdown'
                    operation=api['paths'][path]['get']
                    expected_id='InternalMerchantController_redemptionReader' if name=='merchant' else 'getMerchantRedemptionIncomeBreakdown'
                    if operation['operationId']!=expected_id: raise AssertionError(name+' operation ID differs')
                    security=[{'ServiceIdentity':[],'BearerAuth':[]}] if name=='merchant' else [{'BearerAuth':[]}]
                    if operation.get('security')!=security: raise AssertionError('Actual security differs')
                    expected={'200','401','403','409','503'}|({'400','404'} if name=='trade' else set())
                    if not expected.issubset(operation['responses']): raise AssertionError('Actual error contract differs')
                    if name=='trade':
                        schema=api['components']['schemas']['RedemptionIncomeBreakdownVO']['properties']
                        if set(schema)!=set(fields) or any(value.get('type')!='integer' for value in schema.values()):
                            raise AssertionError('Eight integer income fields missing')
                    for doc_path,status in (('/doc.html',200),('/v3/api-docs',200),('/swagger-ui.html',404),('/swagger-ui/index.html',404)):
                        try: response=urllib.request.urlopen(f'http://127.0.0.1:{app_port}'+doc_path,timeout=20)
                        except urllib.error.HTTPError as error: response=error
                        with response:
                            if response.status!=status: raise AssertionError('Document surface differs')
                            response.read()
                    if name=='merchant':
                        value=urllib.request.Request(f'http://127.0.0.1:{app_port}'+path,headers={'Authorization':'Bearer '+tenant})
                        try: response=urllib.request.urlopen(value,timeout=20)
                        except urllib.error.HTTPError as error: response=error
                        with response:
                            if response.status!=401: raise AssertionError('External bearer can invoke internal authority')
                            response.read()
                if sql(name,'SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1')[0][0]!=version:
                    raise AssertionError('Migration unexpectedly changed')
            request('GET','/internal/v1/merchants/redemption-reader',token=tenant,expected=404)
            try:
                sql('trade','SELECT COUNT(*) FROM roamly_merchant.merchant_account')
                raise AssertionError('Trade has cross-database access')
            except pymysql.err.OperationalError as error:
                if error.args[0]!=1142: raise
            checks.append('actual OpenAPI/UI/eight-field schema, internal isolation, V4/V5 and cross-database denial')
        finally:
            try:
                if stopped:
                    capture(ssh,'docker start roamly-cloud-merchant-1'); wait_healthy(ssh,'roamly-cloud-merchant-1')
            finally:
                for token in tokens:
                    try: request('DELETE','/v1/merchant/auth/session',token=token,expected=204)
                    except Exception: pass
                for token in consumer_tokens:
                    try: request('POST','/v1/auth/logout',token=token,expected=204)
                    except Exception: pass
                remaining={}
                for name,table,column,ids in [*fixtures,('identity','user','id',users)]:
                    if not ids: continue
                    condition=column+' IN ('+','.join(['%s']*len(ids))+')'
                    sql(name,'DELETE FROM '+table+' WHERE '+condition,ids)
                    remaining[name+'.'+table]=sql(name,'SELECT COUNT(*) FROM '+table+' WHERE '+condition,ids)[0][0]
                for database in databases.values(): database.close()
        if any(remaining.values()): raise AssertionError('Income fixtures remain')
        checks.append('redemption/related trade facts, merchant scope and cross-domain fixtures cleaned')
    return {'checks':checks,'tradeOpenApi':apis['trade'],'relatedOpenApis':apis,'fixtureRows':remaining}
