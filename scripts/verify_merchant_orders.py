"""Verify shop-scoped merchant order reads and authoritative operating/session gates."""
import secrets
import urllib.error
import urllib.parse
import urllib.request

import pymysql

from remote import REMOTE_ROOT
from verify_finance_refund_query import PASSWORD_HASH, capture, openapi, post, request, verify_refs, wait_healthy
from vm_tunnel import container_ip, forward


class CheckLog(list):
    """Emit only completed gate descriptions so a rollback retains useful bounded progress."""
    def append(self, item):
        super().append(item)
        print('PASS: ' + item, flush=True)


def verify(ssh):
    base = 8_300_000_000_000_000 + secrets.randbelow(100_000_000) * 1000
    shops, accounts = [base + 10, base + 11], [base + 30 + index for index in range(7)]
    orders = [base + 100 + index for index in range(27)]
    states = ['PENDING_PAYMENT','PAID','CANCELED','COMPLETED','REFUNDING','REFUNDED']
    phones, tokens, users, consumer_tokens, checks, apis = [], [], [], [], CheckLog(), {}
    stopped = False
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=',1) for line in stream.read().decode().splitlines() if '=' in line)
    with forward(ssh,container_ip(ssh,'roamly-cloud-mysql-1'),3306) as port:
        databases = {name:pymysql.connect(host='127.0.0.1',port=port,autocommit=True,charset='utf8mb4',
            user='roamly_' + name,password=core[name.upper() + '_DB_PASSWORD'],database='roamly_' + name)
            for name in ('merchant','trade','identity')}
        fixtures = [('trade','event_outbox','aggregate_id',list(map(str,orders))),
            ('trade','voucher_redemption','order_id',orders), ('trade','user_voucher','order_id',orders),
            ('trade','voucher_order','id',orders), ('merchant','merchant_account','id',accounts),
            ('merchant','shop','id',shops)]

        def sql(name,statement,args=()):
            with databases[name].cursor() as cursor:
                cursor.execute(statement,args)
                return cursor.fetchall()

        def facts():
            return [sql(name,'SELECT * FROM ' + table + ' WHERE ' + column + ' IN ('
                    + ','.join(['%s']*len(ids)) + ') ORDER BY ' + ('event_id' if table == 'event_outbox' else 'id'),ids)
                    for name,table,column,ids in fixtures]

        def listing(query='',token=None,expected=200):
            before = facts()
            result = request('GET','/v1/merchant/orders' + query,token=token,expected=expected)
            if before != facts(): raise AssertionError('Merchant order query changed business facts')
            return result['data'] if expected == 200 else result

        def login(index):
            token = post('/v1/merchant/auth/password-sessions',{'phone':phones[index],'password':'Roamly123'})['data']['accessToken']
            tokens.append(token)
            return token

        def shop(index):
            sql('merchant',"""INSERT INTO shop(id,name,type_id,address,x,y,sold,comments,score,status,
                source_application_id,business_hours_json,activated_at) VALUES(%s,%s,1,'验收路',120.1,30.2,
                0,0,50,'ACTIVE',%s,'{}',NOW())""",(shops[index],'商户订单验收' + str(index),shops[index]))

        def set_account(**values):
            allowed = {'status','role','shop_id','disabled_source','disabled_reason','disabled_at'}
            if not set(values).issubset(allowed): raise AssertionError('Unexpected fixture update')
            sql('merchant','UPDATE merchant_account SET ' + ','.join(name + '=%s' for name in values) + ' WHERE id=%s',
                (*values.values(),accounts[0]))

        try:
            shop(0); shop(1)
            roles = ['TENANT','MANAGER','VERIFIER','TENANT','VISITOR','VISITOR','TENANT']
            for index,account in enumerate(accounts):
                phone = '139' + str(secrets.randbelow(100_000_000)).zfill(8); phones.append(phone)
                sql('merchant',"""INSERT INTO merchant_account(id,phone,password_hash,nickname,role,status,shop_id,version)
                    VALUES(%s,%s,%s,'商户订单验收',%s,%s,%s,0)""",(account,phone,PASSWORD_HASH,roles[index],
                    'NOT_APPLIED' if index == 4 else 'PENDING' if index == 5 else 'ACTIVE',
                    None if index in (4,5) else shops[1] if index == 3 else shops[0]))
            for index,order in enumerate(orders):
                sql('trade',"""INSERT INTO voucher_order(id,user_id,product_id,shop_id,product_title,quantity,
                    unit_price,total_amount,merchant_subsidy_amount,platform_discount_amount,pay_amount,status,
                    after_sale_status,idempotency_key,request_fingerprint,create_time,update_time,pay_time,
                    payment_expire_time,order_source,deal_channel,promoter_role,promoter_name,content_address)
                    VALUES(%s,%s,%s,%s,'历史订单标题',2,5000,10000,100,200,9700,%s,%s,%s,%s,
                    '2037-01-01 10:00:00','2037-01-01 11:00:00','2037-01-01 10:01:00','2037-01-02 10:00:00',
                    'CONTENT','CONTENT','CONSUMER','历史带货人','/posts/1')""",(order,base+400+index,base+500,
                    shops[0] if index < 24 else shops[1],states[index % 6],'REJECTED' if index == 1 else 'NONE',
                    'merchant-orders-' + str(order),'e'*64))
            reader = login(0); manager = login(1); verifier = login(2); other = login(3)
            visitor = login(4); pending = login(5); deleted = login(6)
            phone = '138' + str(secrets.randbelow(100_000_000)).zfill(8)
            with databases['identity'].cursor() as cursor:
                cursor.execute("INSERT INTO user(phone,password_hash,nick_name,icon) VALUES(%s,%s,'商户查询跨域验收','')",(phone,PASSWORD_HASH))
                users.append(cursor.lastrowid)
            consumer = post('/v1/auth/password-sessions',{'phone':phone,'password':'Roamly123'})['data']['accessToken']; consumer_tokens.append(consumer)
            if listing(expected=401)['code'] != 'UNAUTHORIZED': raise AssertionError('Anonymous error differs')
            if listing('?size=101',expected=401)['code'] != 'UNAUTHORIZED': raise AssertionError('Merchant gate must precede invalid pagination')
            if listing(token=consumer,expected=401)['code'] != 'UNAUTHORIZED': raise AssertionError('Consumer token entered merchant domain')
            if listing(token=verifier,expected=403)['code'] != 'MERCHANT_FORBIDDEN': raise AssertionError('Verifier can read orders')
            if listing('?page=0',verifier,403)['code'] != 'MERCHANT_FORBIDDEN': raise AssertionError('Permission gate must precede pagination')
            for token in (visitor,pending):
                if listing(token=token,expected=403)['code'] != 'MERCHANT_ACTIVATION_REQUIRED': raise AssertionError('Unactivated scope accepted')
            before = facts()
            try:
                sql('merchant','UPDATE merchant_account SET shop_id=NULL WHERE id=%s',(accounts[0],))
                raise AssertionError('Invalid active-tenant binding accepted')
            except pymysql.err.OperationalError as error:
                if error.args[0] != 3819: raise
            if before != facts(): raise AssertionError('Rejected binding changed facts')
            checks.append('merchant-only authentication, verifier/visitor/pending denial and database rejection of invalid active-tenant binding')
            data = listing(token=reader)
            own_ids = [str(item) for item in reversed(orders[:24])]
            if (data['page'],data['size'],data['total']) != (1,20,24) or [row['id'] for row in data['items']] != own_ids[:20]:
                raise AssertionError('Default twenty, shop count or same-time ID sorting differs')
            if listing(token=manager) != data: raise AssertionError('Manager scope differs from tenant')
            if listing('?shopId=' + str(shops[1]) + '&userId=' + str(base+999),reader) != data:
                raise AssertionError('Caller can override authoritative shop')
            other_page = listing(token=other)
            if other_page['total'] != 3 or [row['id'] for row in other_page['items']] != list(map(str,reversed(orders[24:]))):
                raise AssertionError('Other shop isolation differs')
            for page in (1,2,3):
                result = listing('?size=10&page=' + str(page),reader)
                if result['total'] != 24 or [row['id'] for row in result['items']] != own_ids[(page-1)*10:page*10]:
                    raise AssertionError('Stable shop pagination differs')
            checks.append('two-shop isolation, ignored caller scope, exact count, default twenty and stable ID-tie pages')
            fields = {'id','orderNo','userId','shopId','productId','productTitle','quantity','unitAmount','totalAmount',
                'merchantSubsidyAmount','platformDiscountAmount','payAmount','status','createdTime','paidTime',
                'cancelledTime','expireTime','productCover','productType','productTypeLabel','orderSource','dealChannel',
                'promoterRole','promoterName','contentAddress'}
            for state in states:
                filtered = listing('?' + urllib.parse.urlencode({'status':' ' + state.lower() + ' ','size':100}),reader)
                ids = [str(orders[index]) for index in reversed(range(24)) if states[index % 6] == state]
                if filtered['total'] != len(ids) or [row['id'] for row in filtered['items']] != ids:
                    raise AssertionError('Exact order state differs: ' + state)
                row = filtered['items'][0]
                expected = {'orderNo':row['id'],'shopId':str(shops[0]),'productId':str(base+500),'productTitle':'历史订单标题',
                    'quantity':2,'unitAmount':5000,'totalAmount':10000,'payAmount':9700,'merchantSubsidyAmount':0,'platformDiscountAmount':0,
                    'createdTime':'2037-01-01T10:00:00','paidTime':'2037-01-01T10:01:00','expireTime':'2037-01-02T10:00:00'}
                if any(row.get(key) != value for key,value in expected.items()) or set(row) != fields:
                    raise AssertionError('Merchant historical compact summary differs')
                if row.get('cancelledTime') != ('2037-01-01T11:00:00' if state == 'CANCELED' else None):
                    raise AssertionError('Cancellation timestamp differs')
                if any(row.get(key) is not None for key in ('productCover','productType','productTypeLabel','orderSource','dealChannel','promoterRole','promoterName','contentAddress')):
                    raise AssertionError('Merchant summary unexpectedly enriched')
                if not isinstance(row['userId'],str): raise AssertionError('Consumer ID not string')
            if listing('?status=%20%20',reader) != data: raise AssertionError('Blank status differs')
            extreme = listing('?page=2147483647&size=100',reader)
            if extreme['items'] or extreme['total'] != 24: raise AssertionError('Extreme page overflowed')
            if listing('?status=invalid',reader,400)['code'] != 'INVALID_STATUS': raise AssertionError('Invalid status differs')
            for query in ('?page=0','?size=0','?size=101','?page=abc'):
                listing(query,reader,400)
            checks.append('six exact statuses exclude PAID after-sale history; historical zero-subsidy fields, times and Long pagination match')
            set_account(role='VERIFIER')
            if listing('?status=invalid',reader,403)['code'] != 'MERCHANT_FORBIDDEN': raise AssertionError('Authority must precede status parsing')
            set_account(role='TENANT'); listing(token=reader)
            set_account(status='NOT_APPLIED',role='VISITOR',shop_id=None)
            if listing(token=reader,expected=403)['code'] != 'MERCHANT_ACTIVATION_REQUIRED': raise AssertionError('Current account state cached')
            set_account(status='ACTIVE',role='TENANT',shop_id=shops[0]); listing(token=reader)
            for source,code,message in (('STAFF_MANAGEMENT','MERCHANT_ACCOUNT_DISABLED','商户账号已停用'),
                    ('SHOP_SUSPENSION','MERCHANT_SHOP_SUSPENDED','所属门店已停用')):
                set_account(status='DISABLED',disabled_source=source,disabled_reason='验收',
                    disabled_at=sql('merchant','SELECT NOW()')[0][0])
                error = listing('?size=101',token=reader,expected=403)
                if error['code'] != code or error['message'] != message: raise AssertionError('Disabled source mapping differs')
                if listing(token=reader,expected=401)['code'] != 'UNAUTHORIZED': raise AssertionError('Disabled current token not revoked')
                set_account(status='ACTIVE',disabled_source=None,disabled_reason=None,disabled_at=None); reader=login(0)
            checks.append('live role/account changes apply immediately; disable sources retain errors and revoke current token')
            sql('merchant',"UPDATE shop SET status='SUSPENDED',suspended_at=NOW(),suspension_reason='订单验收' WHERE id=%s",(shops[0],))
            error = listing(token=reader,expected=403)
            if error['code'] != 'MERCHANT_SHOP_SUSPENDED' or error['message'] != '所属门店当前不可经营':
                raise AssertionError('Suspended shop gate differs')
            listing(token=reader,expected=401)
            sql('merchant',"UPDATE shop SET status='ACTIVE',suspended_at=NULL,suspension_reason=NULL WHERE id=%s",(shops[0],)); reader=login(0)
            sql('merchant','DELETE FROM shop WHERE id=%s',(shops[0],))
            if listing(token=reader,expected=409)['code'] != 'MERCHANT_SHOP_NOT_FOUND': raise AssertionError('Missing shop gate differs')
            listing(token=reader,expected=401); shop(0); reader=login(0)
            sql('merchant','DELETE FROM merchant_account WHERE id=%s',(accounts[6],))
            if listing(token=deleted,expected=401)['code'] != 'UNAUTHORIZED': raise AssertionError('Deleted account accepted')
            listing(token=reader)
            checks.append('suspended/missing shop and deleted account preserve business errors and current-session revocation')
            capture(ssh,'docker stop -t 20 roamly-cloud-merchant-1'); stopped=True
            if listing(token=reader,expected=503)['code'] != 'MERCHANT_AUTH_SERVICE_UNAVAILABLE': raise AssertionError('Merchant outage did not fail closed')
            capture(ssh,'docker start roamly-cloud-merchant-1'); stopped=False
            wait_healthy(ssh,'roamly-cloud-merchant-1'); listing(token=reader)
            checks.append('merchant authority outage returns explicit 503 with unchanged facts and recovers')
            for name,version in (('merchant',4),('trade',5)):
                with forward(ssh,container_ip(ssh,'roamly-cloud-' + name + '-1'),8080) as app_port:
                    api = openapi(app_port); verify_refs(api); apis[name]=api
                    path = '/v1/merchant/orders' if name == 'trade' else '/internal/v1/merchants/order-reader'
                    op = api['paths'][path]['get']
                    required = {'200','401','403','409','503'} | ({'400'} if name == 'trade' else set())
                    if not required.issubset(op['responses']): raise AssertionError('Actual error contract missing')
                    expected_security = [{'BearerAuth':[]}] if name == 'trade' else [{'ServiceIdentity':[],'BearerAuth':[]}]
                    if op.get('security') != expected_security: raise AssertionError('Actual security differs')
                    if op['operationId'] != ('listMerchantOrders' if name == 'trade' else 'InternalMerchantController_orderReader'):
                        raise AssertionError(name + ' operation identity differs: ' + op['operationId'])
                    if name == 'trade':
                        params = {item['name']:item['schema'] for item in op['parameters']}
                        if params['page'].get('minimum') != 1 or params['page'].get('default') != 1 \
                                or params['size'].get('minimum') != 1 or params['size'].get('maximum') != 100 or params['size'].get('default') != 20:
                            raise AssertionError('Actual pagination schema differs')
                        schema = api['components']['schemas']['VoucherOrderVO']['properties']
                        if any(schema[key].get('type') != 'string' for key in ('id','orderNo','userId','shopId','productId')):
                            raise AssertionError('Actual ID schema differs')
                    for doc_path,expected in (('/doc.html',200),('/v3/api-docs',200),('/swagger-ui.html',404),('/swagger-ui/index.html',404)):
                        try: response = urllib.request.urlopen(f'http://127.0.0.1:{app_port}' + doc_path,timeout=20)
                        except urllib.error.HTTPError as error: response=error
                        with response:
                            if response.status != expected: raise AssertionError('Actual documentation surface differs')
                            response.read()
                    if name == 'merchant':
                        value = urllib.request.Request(f'http://127.0.0.1:{app_port}' + path,headers={'Authorization':'Bearer '+reader})
                        try: response=urllib.request.urlopen(value,timeout=20)
                        except urllib.error.HTTPError as error: response=error
                        with response:
                            if response.status != 401: raise AssertionError('Bearer alone can access internal authority')
                            response.read()
                if sql(name,'SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1')[0][0] != version:
                    raise AssertionError('Migration changed')
            request('GET','/internal/v1/merchants/order-reader',token=reader,expected=404)
            try:
                sql('trade','SELECT COUNT(*) FROM roamly_merchant.merchant_account')
                raise AssertionError('Trade can read merchant database')
            except pymysql.err.OperationalError as error:
                if error.args[0] != 1142: raise
            checks.append('actual OpenAPI/UI/Schema, bearer-only internal denial, Gateway isolation, V4/V5 and cross-database denial')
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
                    condition = column + ' IN (' + ','.join(['%s']*len(ids)) + ')'
                    sql(name,'DELETE FROM ' + table + ' WHERE ' + condition,ids)
                    remaining[name + '.' + table]=sql(name,'SELECT COUNT(*) FROM ' + table + ' WHERE ' + condition,ids)[0][0]
                for database in databases.values(): database.close()
        if any(remaining.values()): raise AssertionError('Merchant order fixtures remain')
        checks.append('orders/vouchers/redemptions/Outbox, merchant accounts/shops and cross-domain user fixtures cleaned')
    return {'checks':checks,'tradeOpenApi':apis['trade'],'relatedOpenApis':apis,'fixtureRows':remaining}
