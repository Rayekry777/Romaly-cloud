"""Verify consumer cancellation, Seata rollback and deterministic payment/expiry races."""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
import hashlib
import json
import secrets
import time
import urllib.error
import urllib.request
import pymysql
from remote import REMOTE_ROOT
from verify_finance_refund_query import PASSWORD_HASH, capture, openapi, post, request, verify_refs, wait_healthy
from verify_trade_payment_race import request as raw_request
from verify_trade_order_expiry import activate, wait_job_log, wait_executor_registration
from vm_tunnel import container_ip, forward


def verify(ssh):
    # Match trade's Asia/Shanghai LocalDateTime contract, independently of MySQL's UTC session.
    def business_now():
        return datetime.now(timezone(timedelta(hours=8))).replace(tzinfo=None, microsecond=0)
    base = 8_400_000_000_000_000 + secrets.randbelow(100_000_000) * 1000
    shop_id = base + 10
    orders = [base + 100 + index for index in range(19)]
    products = [base + 200 + index for index in range(19)]
    keys = ['cancel-pay-' + str(value) for value in orders]
    restore_keys = ['order-expiry-restore:' + hashlib.sha256(str(value).encode()).hexdigest() for value in orders]
    users, tokens, checks, triggers, guards, stopped = [], [], [], set(), set(), set()
    job_id, job_status, remaining = None, None, {}
    def record(message):
        checks.append(message)
        print('PASS: ' + message, flush=True)
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
            core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
        with sftp.open(REMOTE_ROOT + '/xxl-job/secrets.env') as stream:
            xxl_env = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        args = dict(host='127.0.0.1', port=port, autocommit=True, charset='utf8mb4')
        databases = {name: pymysql.connect(**args, user='roamly_' + name,
            password=core[name.upper() + '_DB_PASSWORD'], database='roamly_' + name)
            for name in ('identity','merchant','product','trade','finance')}
        root = pymysql.connect(**args, user='root', password=core['MYSQL_ROOT_PASSWORD'])
        xxl = pymysql.connect(**args, user='roamly_xxl_job', password=xxl_env['XXL_JOB_DB_PASSWORD'], database='roamly_xxl_job')

        def query(name, sql, values=()):
            with databases[name].cursor() as cursor:
                cursor.execute(sql, values); return cursor.fetchall()

        def wait_for(action, predicate, timeout=20):
            deadline = time.monotonic() + timeout
            while time.monotonic() < deadline:
                value = action()
                if predicate(value): return value
                time.sleep(.1)
            raise AssertionError('Cancellation verification condition timed out')

        def state(index):
            order_id, product_id = orders[index], products[index]
            return {
                'order': query('trade', 'SELECT status,product_title,quantity,unit_price,total_amount,merchant_subsidy_amount,platform_discount_amount,pay_amount,order_source,deal_channel FROM voucher_order WHERE id=%s', (order_id,)),
                'product': query('product', 'SELECT available_stock,sold_count,sale_status,version FROM voucher_product WHERE id=%s', (product_id,)),
                'vouchers': query('trade', 'SELECT COUNT(*) FROM user_voucher WHERE order_id=%s', (order_id,))[0][0],
                'payments': query('finance', 'SELECT status,COUNT(*) FROM payment_transaction WHERE order_id=%s GROUP BY status', (order_id,)),
                'ledger': query('finance', 'SELECT COUNT(*) FROM fund_ledger_entry WHERE order_id=%s', (order_id,))[0][0],
                'events': query('trade', "SELECT event_type,JSON_UNQUOTE(JSON_EXTRACT(payload,'$.reason')),global_outcome FROM event_outbox WHERE aggregate_id=%s ORDER BY event_type", (str(order_id),)),
                'restores': query('product', "SELECT COUNT(*) FROM command_deduplication WHERE caller_service='roamly-trade' AND command_type='PRODUCT_STOCK_RESTORE' AND idempotency_key=%s", (restore_keys[index],))[0][0]}

        def cancel(index, token=None, expected=204):
            before = state(index)
            result = request('DELETE', '/v1/users/me/orders/' + str(orders[index]), token=token, expected=expected, timeout=40)
            if expected != 204: wait_for(lambda: state(index), lambda value: value == before)
            elif result is not None: raise AssertionError('204 cancellation has a response body')
            return result

        def closed(index, reason='USER_CANCELED'):
            current = state(index)
            quantity = 1 if index in (7,8) else 2
            if current['order'][0][0] != 'CANCELED' or current['order'][0][1:] != ('历史取消标题',quantity,500,quantity*500,quantity*20,quantity*30,quantity*450,'ROAMLY','DIRECT'):
                raise AssertionError('Cancellation rewrote historical order fields')
            if current['events'] != (('OrderClosed',reason,'COMMITTED'),) or current['vouchers'] or current['payments'] or current['ledger']:
                raise AssertionError('Cancellation produced mixed payment, voucher or event facts')
            if index == 1:
                if current['restores']: raise AssertionError('Null product invented inventory command')
            elif current['product'] != ((quantity,0,'ON_SALE',5),) or current['restores'] != 1:
                raise AssertionError('Stock was not restored exactly once')

        def install_trigger(index, status=None, fail=False):
            name = 'verify_cancel_' + secrets.token_hex(6)
            guard = 'cancel_guard_' + secrets.token_hex(6)
            with root.cursor() as cursor:
                cursor.execute('USE roamly_trade')
                if fail:
                    cursor.execute(f"""CREATE TRIGGER `{name}` BEFORE INSERT ON event_outbox
                        FOR EACH ROW BEGIN IF NEW.aggregate_id='{orders[index]}' AND NEW.event_type='OrderClosed'
                        THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='verification late outbox failure'; END IF; END""")
                else:
                    cursor.execute('SELECT GET_LOCK(%s,0)', (guard,))
                    if cursor.fetchone()[0] != 1: raise AssertionError('Cannot acquire race guard')
                    guards.add(guard)
                    cursor.execute(f"""CREATE TRIGGER `{name}` BEFORE UPDATE ON voucher_order
                        FOR EACH ROW BEGIN IF NEW.id={orders[index]} AND NEW.status='{status}' THEN
                        SET @cancel_entered=GET_LOCK('entered_{guard}',0);
                        SET @cancel_guard=GET_LOCK('{guard}',8);
                        IF @cancel_guard=1 THEN DO RELEASE_LOCK('{guard}'); END IF;
                        IF @cancel_entered=1 THEN DO RELEASE_LOCK('entered_{guard}'); END IF; END IF; END""")
                triggers.add(name)
            return name, guard

        def drop(name, guard):
            with root.cursor() as cursor:
                cursor.execute('SELECT RELEASE_LOCK(%s)', (guard,)); guards.discard(guard)
                cursor.execute('DROP TRIGGER IF EXISTS roamly_trade.`' + name + '`'); triggers.discard(name)

        def blocked(guard):
            with root.cursor() as cursor:
                # Trigger-internal waits do not reliably surface as PROCESSLIST User lock.
                cursor.execute('SELECT IS_USED_LOCK(%s)', ('entered_' + guard,))
                return cursor.fetchone()[0] is not None

        def release(guard):
            with root.cursor() as cursor: cursor.execute('SELECT RELEASE_LOCK(%s)', (guard,))
            guards.discard(guard)

        def raw_cancel(index):
            return raw_request('DELETE', '/v1/users/me/orders/' + str(orders[index]), token=tokens[0])

        def raw_pay(index):
            return raw_request('POST', '/v1/users/me/orders/' + str(orders[index]) + '/payments',
                {'scenario':'MOCK_SUCCESS'}, tokens[0], keys[index])

        def disable_job():
            with xxl.cursor() as cursor:
                cursor.execute('UPDATE xxl_job_info SET trigger_status=0,trigger_next_time=0 WHERE id=%s', (job_id,))

        def job_after():
            with xxl.cursor() as cursor:
                cursor.execute('SELECT COALESCE(MAX(id),0) FROM xxl_job_log WHERE job_id=%s', (job_id,)); return cursor.fetchone()[0]

        try:
            wait_executor_registration(xxl)
            with xxl.cursor() as cursor:
                cursor.execute("SELECT id,trigger_status FROM xxl_job_info WHERE executor_handler='tradeOrderExpiry'")
                rows = cursor.fetchall()
                if len(rows) != 1: raise AssertionError('Expiry job definition is not unique')
                job_id, job_status = rows[0]
            disable_job(); time.sleep(2)
            for index in range(2):
                phone = ('139' if index == 0 else '138') + str(secrets.randbelow(100_000_000)).zfill(8)
                with databases['identity'].cursor() as cursor:
                    cursor.execute("INSERT INTO user(phone,password_hash,nick_name,icon) VALUES(%s,%s,'主动取消验收','')", (phone,PASSWORD_HASH)); users.append(cursor.lastrowid)
                tokens.append(post('/v1/auth/password-sessions', {'phone':phone,'password':'Roamly123'})['data']['accessToken'])
            query('merchant', """INSERT INTO shop(id,name,type_id,address,x,y,sold,comments,score,status,source_application_id,business_hours_json,activated_at)
                VALUES(%s,'主动取消验收门店',1,'测试路',120.1,30.2,0,0,50,'ACTIVE',%s,'{}',NOW())""", (shop_id,shop_id))
            for index, order_id in enumerate(orders):
                qty = 1 if index in (7,8) else 2
                if index not in (1,3):
                    query('product', """INSERT INTO voucher_product(id,shop_id,product_type,title,detail_media_ids_json,price_amount,market_amount,
                        merchant_subsidy_amount,platform_discount_amount,total_use_count,total_stock,available_stock,sold_count,purchase_limit,
                        validity_type,valid_days,usage_rules_json,excluded_dates_json,review_status,sale_status,version)
                        VALUES(%s,%s,'CASH','当前取消商品','[]',500,700,20,30,1,%s,0,0,99,'DAYS_AFTER_PURCHASE',30,'[]','[]','APPROVED','SOLD_OUT',4)""",
                        (products[index],shop_id,qty))
                status = ['PAID','CANCELED','COMPLETED','REFUNDING','REFUNDED'][index-12] if 12 <= index <= 16 else 'PENDING_PAYMENT'
                query('trade', """INSERT INTO voucher_order(id,user_id,product_id,shop_id,product_title,quantity,unit_price,total_amount,
                    merchant_subsidy_amount,platform_discount_amount,pay_amount,order_source,deal_channel,status,payment_expire_time,idempotency_key,request_fingerprint)
                    VALUES(%s,%s,%s,%s,'历史取消标题',%s,500,%s,%s,%s,%s,'ROAMLY','DIRECT',%s,
                    %s,%s,%s)""", (order_id,users[1] if index==17 else users[0],None if index==1 else products[index],
                    None if index==1 else shop_id,qty,qty*500,qty*20,qty*30,qty*450,status,business_now()+timedelta(hours=1),'cancel-fixture-'+str(order_id),'d'*64))
            query('trade','UPDATE voucher_order SET payment_expire_time=NULL WHERE id=%s',(orders[0],))
            query('trade','UPDATE voucher_order SET payment_expire_time=%s WHERE id=%s',(business_now()-timedelta(minutes=1),orders[2]))
            presentation=request('GET','/v1/users/me/orders/'+str(orders[7]),tokens[0])['data']
            interval=datetime.fromisoformat(presentation['paymentExpireTime'])-datetime.fromisoformat(presentation['serverTime'])
            if not timedelta(minutes=30)<interval<timedelta(minutes=90):
                raise AssertionError('Shanghai fixture deadline is not future relative to application serverTime')
            record('explicit Shanghai fixture deadlines round-trip as future relative to application serverTime')
            if cancel(0, expected=401)['code'] != 'UNAUTHORIZED': raise AssertionError('Anonymous cancellation differs')
            if cancel(17,tokens[0],404)['code'] != 'ORDER_NOT_FOUND': raise AssertionError('Other consumer order exposed')
            if cancel(0,tokens[1],404)['code'] != 'ORDER_NOT_FOUND': raise AssertionError('Cross-user cancellation allowed')
            request('DELETE','/v1/users/me/orders/'+str(base+999),tokens[0],404)
            for value in ('abc','0','-1','9223372036854775808'):
                if request('DELETE','/v1/users/me/orders/'+value,tokens[0],400)['code'] != 'INVALID_ID': raise AssertionError('ID error differs')
            for index in range(12,17):
                if cancel(index,tokens[0],409)['code'] != 'ORDER_STATUS_CONFLICT': raise AssertionError('Terminal cancellation allowed')
            record('consumer identity, hidden ownership, Long ID validation and five terminal-state conflicts')
            for index in (0,1,2,18):
                cancel(index,tokens[0]); closed(index)
                if cancel(index,tokens[0],409)['code'] != 'ORDER_STATUS_CONFLICT': raise AssertionError('Repeated cancellation changed contract')
            record('204 commit restores sold-out inventory once; null relationships and overdue pending orders retain baseline semantics')
            if cancel(3,tokens[0],500)['code'] != 'ORDER_STOCK_RESTORE_FAILED': raise AssertionError('Missing product error differs')
            for name,index,code in (('product',4,'PRODUCT_AUTHORITY_UNAVAILABLE'),('identity',11,'CONSUMER_AUTH_SERVICE_UNAVAILABLE')):
                capture(ssh,'docker stop -t 20 roamly-cloud-'+name+'-1'); stopped.add(name)
                if cancel(index,tokens[0],503)['code'] != code: raise AssertionError('Dependency failure became success')
                capture(ssh,'docker start roamly-cloud-'+name+'-1'); stopped.remove(name); wait_healthy(ssh,'roamly-cloud-'+name+'-1')
                cancel(index,tokens[0]); closed(index)
            record('missing-product 500 and identity/product outage rollback preserve facts; recovery permits one cancellation')
            name,guard = install_trigger(5,fail=True)
            try: cancel(5,tokens[0],500)
            finally: drop(name,guard)
            if state(5)['restores']: raise AssertionError('Late failure retained product command receipt')
            cancel(5,tokens[0]); closed(5)
            record('late trade Outbox failure compensates committed product branch and command receipt; retry commits once')
            with ThreadPoolExecutor(max_workers=2) as pool:
                results=list(pool.map(raw_cancel,[6,6]))
            if sorted(value[0] for value in results) != [204,409]: raise AssertionError('Concurrent cancellation returned invalid outcomes')
            closed(6)
            record('two concurrent cancellation requests yield one 204, one 409 and one inventory return')
            for index,winner_status,winner,loser in ((7,'CANCELED',raw_cancel,raw_pay),(8,'PAID',raw_pay,raw_cancel)):
                name,guard=install_trigger(index,winner_status)
                try:
                    with ThreadPoolExecutor(max_workers=2) as pool:
                        first=pool.submit(winner,index); wait_for(lambda: blocked(guard),bool,4)
                        second=pool.submit(loser,index); time.sleep(.3); release(guard)
                        success,failure=first.result(timeout=40),second.result(timeout=40)
                    if failure[0]!=409 or failure[1].get('code')!='ORDER_STATUS_CONFLICT':
                        raise AssertionError('Payment/cancel loser differs: ' + json.dumps({
                            'fixtureIndex':index, 'winnerHttp':success[0],
                            'winnerCode':success[1].get('code') if success[1] else None,
                            'loserHttp':failure[0], 'loserCode':failure[1].get('code') if failure[1] else None,
                            'orderState':state(index)['order'][0][0]}))
                    if index==7:
                        if success[0]!=204: raise AssertionError('Cancel winner failed')
                        closed(index)
                    else:
                        current=state(index)
                        if success[0]!=200 or success[1]['data']['status']!='SUCCEEDED' or current['order'][0][0]!='PAID' \
                                or current['vouchers']!=1 or current['payments']!=(('SUCCEEDED',1),) or current['ledger']!=1 \
                                or current['product']!=((0,1,'SOLD_OUT',5),) or current['restores'] \
                                or {row[0] for row in current['events']}!={'PaymentSucceeded','VoucherIssued','PAYMENT_UPDATED'}:
                            raise AssertionError('Payment winner produced mixed cancellation facts')
                finally: drop(name,guard)
            record('forced payment-first and cancellation-first races preserve exclusive payment/voucher/ledger or inventory outcomes')
            for index in (9,10):
                query('trade','UPDATE voucher_order SET payment_expire_time=%s WHERE id=%s',(business_now()-timedelta(minutes=1),orders[index]))
                before=job_after(); name,guard=install_trigger(index,'CANCELED')
                try:
                    with ThreadPoolExecutor(max_workers=1) as pool:
                        if index==9:
                            future=pool.submit(raw_cancel,index); wait_for(lambda: blocked(guard),bool,4); activate(xxl,job_id)
                            def triggered():
                                with xxl.cursor() as cursor:
                                    cursor.execute('SELECT COUNT(*) FROM xxl_job_log WHERE job_id=%s AND id>%s AND trigger_code=200',(job_id,before)); return cursor.fetchone()[0]>0
                            wait_for(triggered,bool,6); release(guard); result=future.result(timeout=40)
                            if result[0]!=204: raise AssertionError('Cancel-first expiry race failed')
                        else:
                            activate(xxl,job_id); wait_for(lambda: blocked(guard),bool,12)
                            future=pool.submit(raw_cancel,index); time.sleep(.3); release(guard); result=future.result(timeout=40)
                            if result[0]!=409 or result[1]['code']!='ORDER_STATUS_CONFLICT': raise AssertionError('Expiry-first cancellation did not lose')
                    wait_job_log(xxl,job_id,before,200,timeout=40)
                    closed(index,'USER_CANCELED' if index==9 else 'PAYMENT_EXPIRED')
                finally: drop(name,guard); disable_job()
            record('real XXL-JOB expiry and cancellation forced in both orders restore stock and append OrderClosed exactly once')
            with forward(ssh,container_ip(ssh,'roamly-cloud-trade-1'),8080) as app_port:
                document=openapi(app_port); verify_refs(document)
                operation=document['paths']['/v1/users/me/orders/{orderId}']['delete']
                if operation['operationId']!='cancelMyVoucherOrder' or not operation.get('security') \
                        or not {'204','400','401','404','409','500','503'}.issubset(operation['responses']) \
                        or operation['responses']['204'].get('content'):
                    raise AssertionError('Runtime cancellation contract differs')
                for path,expected in (('/doc.html',200),('/v3/api-docs',200),('/swagger-ui.html',404),('/swagger-ui/index.html',404)):
                    try: response=urllib.request.urlopen(f'http://127.0.0.1:{app_port}'+path,timeout=20)
                    except urllib.error.HTTPError as error: response=error
                    with response:
                        response.read()
                        if response.status!=expected: raise AssertionError('Document UI status differs')
            for owner,version in (('trade',5),('product',2),('finance',8)):
                if query(owner,'SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1')[0][0]!=version: raise AssertionError('Migration changed')
            try: query('trade','SELECT COUNT(*) FROM roamly_product.voucher_product'); raise AssertionError('Cross-database access allowed')
            except pymysql.err.OperationalError as error:
                if error.args[0]!=1142: raise
            request('DELETE','/internal/v1/orders/'+str(orders[0]),tokens[0],404)
            record('actual OpenAPI/UI, empty 204 schema, unchanged V5/V2/V8 and internal/database isolation')
        finally:
            try:
                for name in stopped:
                    capture(ssh,'docker start roamly-cloud-'+name+'-1'); wait_healthy(ssh,'roamly-cloud-'+name+'-1')
            finally:
                with root.cursor() as cursor:
                    for guard in guards: cursor.execute('SELECT RELEASE_LOCK(%s)',(guard,))
                    for name in triggers: cursor.execute('DROP TRIGGER IF EXISTS roamly_trade.`'+name+'`')
                if job_id is not None:
                    with xxl.cursor() as cursor:
                        cursor.execute('UPDATE xxl_job_info SET trigger_status=%s,trigger_next_time=%s WHERE id=%s',
                            (job_status,int(time.time()*1000)+30000 if job_status else 0,job_id))
                        cursor.execute('SELECT trigger_status FROM xxl_job_info WHERE id=%s',(job_id,))
                        if cursor.fetchone()[0]!=job_status: raise AssertionError('Expiry schedule not restored')
                for token in tokens:
                    try: request('POST','/v1/auth/logout',token,204)
                    except Exception: pass
                for owner,table,column,values in (
                        ('finance','fund_ledger_entry','order_id',orders),('finance','payment_transaction','order_id',orders),
                        ('trade','user_voucher','order_id',orders),('trade','event_outbox','aggregate_id',list(map(str,orders))),
                        ('trade','voucher_order','id',orders),('product','voucher_product','id',products),
                        ('merchant','shop','id',[shop_id]),('identity','user','id',users)):
                    if not values: continue
                    condition=column+' IN ('+','.join(['%s']*len(values))+')'
                    query(owner,'DELETE FROM '+table+' WHERE '+condition,values)
                    remaining[owner+'.'+table]=query(owner,'SELECT COUNT(*) FROM '+table+' WHERE '+condition,values)[0][0]
                for owner,command_keys in (('product',[*restore_keys,*['payment-sold-'+str(value) for value in orders]]),
                        ('finance',[hashlib.sha256((str(value)+'|'+key).encode()).hexdigest() for value,key in zip(orders,keys)])):
                    condition="caller_service='roamly-trade' AND idempotency_key IN ("+','.join(['%s']*len(command_keys))+')'
                    query(owner,'DELETE FROM command_deduplication WHERE '+condition,command_keys)
                    remaining[owner+'.command_deduplication']=query(owner,'SELECT COUNT(*) FROM command_deduplication WHERE '+condition,command_keys)[0][0]
                for database in databases.values(): database.close()
                root.close(); xxl.close()
        if any(remaining.values()): raise AssertionError('Cancellation fixture rows remain')
        record('owned business and command fixtures cleaned; temporary triggers/locks removed and original expiry schedule restored')
    return {'checks':checks,'tradeOpenApi':document,'relatedOpenApis':{},'fixtureRows':remaining}
