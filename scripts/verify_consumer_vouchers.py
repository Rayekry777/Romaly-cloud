"""Verify voucher query parity, narrowly allowed lazy expiration and owner fault boundaries."""
from concurrent.futures import ThreadPoolExecutor
import secrets
import urllib.parse
import urllib.error
import urllib.request

import pymysql

from remote import REMOTE_ROOT
from verify_finance_refund_query import PASSWORD_HASH, capture, openapi, post, request, verify_refs, wait_healthy
from vm_tunnel import container_ip, forward


def verify(ssh):
    base = 8_400_000_000_000_000 + secrets.randbelow(100_000_000) * 1000
    products, shops = [base + 20, base + 21], [base + 30, base + 31]
    orders, vouchers = [base + 100, base + 101], [base + 200 + index for index in range(12)]
    states = ['UNUSED', 'UNUSED', 'UNUSED', 'PARTIALLY_USED', 'USED', 'EXPIRED', 'REFUNDING', 'REFUNDED',
              'UNUSED', 'USED', 'USED', 'USED']
    users, tokens, checks, stopped, apis = [], [], [], set(), {}
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        databases = {name: pymysql.connect(host='127.0.0.1', port=port, autocommit=True, charset='utf8mb4',
            user='roamly_' + name, password=core[name.upper() + '_DB_PASSWORD'], database='roamly_' + name,
            cursorclass=pymysql.cursors.DictCursor) for name in ('identity', 'product', 'merchant', 'trade')}
        fixtures = [('trade', 'event_outbox', 'aggregate_id', list(map(str, [*orders, *vouchers]))),
            ('trade', 'user_voucher_qr_code', 'voucher_id', vouchers),
            ('trade', 'voucher_redemption', 'voucher_id', vouchers),
            ('trade', 'user_voucher', 'id', vouchers), ('trade', 'voucher_order', 'id', orders),
            ('product', 'voucher_product', 'id', products), ('merchant', 'shop', 'id', shops)]

        def sql(name, statement, args=()):
            with databases[name].cursor() as cursor:
                cursor.execute(statement, args)
                return cursor.fetchall()

        def facts():
            return {name + '.' + table: sql(name, 'SELECT * FROM ' + table + ' WHERE ' + column + ' IN ('
                    + ','.join(['%s'] * len(ids)) + ') ORDER BY ' + ('event_id' if table == 'event_outbox' else 'id'), ids)
                    for name, table, column, ids in fixtures}

        def validate_delta(before, after, expires):
            old_rows = before.pop('trade.user_voucher'); new_rows = after.pop('trade.user_voucher')
            if before != after: raise AssertionError('Voucher query changed unrelated owner facts')
            changed = set()
            for old, new in zip(old_rows, new_rows, strict=True):
                if old['id'] in expires:
                    if old['status'] != 'UNUSED' or new['status'] != 'EXPIRED':
                        raise AssertionError('Expected lazy expiration missing')
                    old = dict(old); old['status'] = 'EXPIRED'; old['update_time'] = new['update_time']
                    changed.add(old['id'])
                if old != new: raise AssertionError('Voucher query changed non-expiration facts')
            if changed != set(expires): raise AssertionError('Expiration set differs')

        def query(path='', token=None, expected=200, expires=()):
            before = facts()
            result = request('GET', '/v1/users/me/vouchers' + path, token=token, expected=expected)
            validate_delta(before, facts(), expires)
            return result['data'] if expected == 200 else result

        def reset_expired_candidate():
            sql('trade', "UPDATE user_voucher SET status='UNUSED',expire_time='2020-02-01 10:00:00' WHERE id=%s", (vouchers[0],))

        def insert_product(index):
            sql('product', """INSERT INTO voucher_product(id,shop_id,product_type,title,detail_media_ids_json,price_amount,market_amount,
                total_stock,available_stock,sold_count,purchase_limit,validity_type,valid_days,usage_rules_json,
                excluded_dates_json,reservation_required,reservation_notice,stackable,refund_anytime,refund_expired,
                review_status,sale_status) VALUES(%s,%s,'CASH',%s,'[]',8000,9000,10,0,10,2,'DAYS_AFTER_PURCHASE',30,
                '[]','[]',1,'提前一天',0,1,1,'DRAFT','OFF_SALE')""", (products[index], shops[index], '当前商品' + str(index)))

        def insert_shop(index):
            sql('merchant', """INSERT INTO shop(id,name,type_id,images,address,x,y,sold,comments,score,status,
                source_application_id,business_hours_json,suspended_at,suspension_reason)
                VALUES(%s,%s,1,',,,','测试路',120.1,30.2,0,0,0,'SUSPENDED',%s,'[]',NOW(),'券包验收')""",
                (shops[index], '停用门店' + str(index), shops[index]))

        try:
            for index in range(2):
                phone = ('139' if index == 0 else '138') + str(secrets.randbelow(100_000_000)).zfill(8)
                with databases['identity'].cursor() as cursor:
                    cursor.execute("INSERT INTO user(phone,password_hash,nick_name,icon) VALUES(%s,%s,'券包验收','')", (phone, PASSWORD_HASH))
                    users.append(cursor.lastrowid)
                tokens.append(post('/v1/auth/password-sessions', {'phone': phone, 'password': 'Roamly123'})['data']['accessToken'])
                insert_product(index); insert_shop(index)
                sql('trade', """INSERT INTO voucher_order(id,user_id,product_id,shop_id,product_title,quantity,
                    unit_price,total_amount,pay_amount,status,idempotency_key,request_fingerprint)
                    VALUES(%s,%s,%s,%s,'历史标题',12,1000,12000,12000,'PAID',%s,%s)""",
                    (orders[index], users[index], products[index], shops[index], 'consumer-vouchers-' + str(orders[index]), 'd' * 64))
            for index, voucher in enumerate(vouchers):
                relation = 1 if index == 11 else 0
                expiry = None if index == 2 else ('2037-02-01 10:00:00' if index == 1 else '2020-02-01 10:00:00')
                # V1券关联非空，缺失展示使用不存在的ID；null模型分支由本地测试覆盖。
                product = base + 22 if index in (9, 10) else products[relation]
                shop = base + 32 if index in (9, 10) else shops[relation]
                sql('trade', """INSERT INTO user_voucher(id,user_id,order_id,sequence_no,product_id,shop_id,
                    voucher_code,status,valid_begin_time,expire_time,use_time,total_use_count,remaining_use_count,
                    create_time,update_time) VALUES(%s,%s,%s,%s,%s,%s,%s,%s,'2020-01-01 10:00:00',%s,
                    IF(%s='USED','2020-01-02 10:00:00',NULL),5,3,%s,'2020-01-01 10:00:00')""",
                    (voucher, users[1] if index == 8 else users[0], orders[1] if index == 8 else orders[0], index + 1,
                     product, shop, 'voucher-' + str(voucher), states[index], expiry, states[index],
                     '2030-01-01 10:00:' + str(index).zfill(2)))
            reader = tokens[0]
            query(token=None, expected=401)
            for value in ('abc', '0', '-1', '9223372036854775808'):
                if query('/' + value, reader, 400)['code'] != 'INVALID_ID': raise AssertionError('Long validation differs')
            for params in ('page=0', 'size=0', 'size=101', 'page=abc'):
                query('?' + params, reader, 400)
            checks.append('anonymous/Long/pagination rejection leaves all voucher facts unchanged')
            first = query(token=reader, expires=(vouchers[0],))
            expected_ids = [str(item) for index, item in reversed(list(enumerate(vouchers))) if index != 8]
            if first['page'] != 1 or first['size'] != 10 or first['total'] != 11 \
                    or [row['id'] for row in first['items']] != expected_ids[:10]:
                raise AssertionError('Default page or create-time ordering differs')
            all_rows = query('?size=100', reader)['items']
            if [row['id'] for row in all_rows] != expected_ids: raise AssertionError('Full candidate page differs')
            for index, state in enumerate(states):
                if index == 8: continue
                row = next(item for item in all_rows if item['id'] == str(vouchers[index]))
                if row['status'] != ('EXPIRED' if index == 0 else state): raise AssertionError('Expiration touched protected state')
                if row['voucherCode'] != 'voucher-' + str(vouchers[index]) or row['orderId'] != str(orders[0]):
                    raise AssertionError('String ID or private code differs')
                if row['validFrom'] != '2020-01-01T10:00:00' or row.get('expireTime') != \
                        (None if index == 2 else ('2037-02-01T10:00:00' if index == 1 else '2020-02-01T10:00:00')):
                    raise AssertionError('Voucher timestamps differ')
                if row.get('usedTime') != ('2020-01-02T10:00:00' if state == 'USED' else None):
                    raise AssertionError('Used timestamp differs')
                if set(row) - {'id','voucherCode','orderId','productId','productTitle','shop','status','validFrom','expireTime','usedTime','usageRules'}:
                    raise AssertionError('Unexpected private fields exposed')
            checks.append('only current-user overdue UNUSED expires; partial/refund/used/null/future and other user unchanged')
            for state in ('UNUSED','PARTIALLY_USED','USED','EXPIRED','REFUNDING','REFUNDED'):
                filtered = query('?status=' + state.lower() + '&size=100', reader)
                rows = [row for row in all_rows if row['status'] == state]
                if filtered['items'] != rows or filtered['total'] != len(rows): raise AssertionError('Filter before pagination differs')
            for page in (1, 2, 3):
                result = query('?status=used&size=2&page=' + str(page), reader)
                used = [row for row in all_rows if row['status'] == 'USED']
                if result['items'] != used[(page-1)*2:page*2] or result['total'] != len(used): raise AssertionError('Filtered page differs')
            if query('?page=2147483647&size=100', reader)['items']: raise AssertionError('Long offset overflow')
            if query('?status=%20%20%20&size=100', reader)['items'] != all_rows: raise AssertionError('Blank filter differs')
            for status in ('bad', ' UNUSED '):
                reset_expired_candidate()
                if query('?status=' + urllib.parse.quote(status, safe=''), reader, 400, (vouchers[0],))['code'] != 'INVALID_STATUS':
                    raise AssertionError('Invalid status normalization differs')
            checks.append('six case-insensitive states, blank/no-trim semantics, filtered count/pages and overflow-safe offset')
            for target in (vouchers[8], base + 999):
                reset_expired_candidate()
                if query('/' + str(target), reader, 404, (vouchers[0],))['code'] != 'USER_VOUCHER_NOT_FOUND':
                    raise AssertionError('Ownership leaked')
            if query('/' + str(vouchers[1]), tokens[1], 404, (vouchers[8],))['code'] != 'USER_VOUCHER_NOT_FOUND':
                raise AssertionError('Other consumer leaked private voucher')
            rules = '请在商户设置的可用日期和时段内使用；需提前预约（提前一天）；不可与店内优惠叠加；支持随时退；支持过期退'
            for index in (1, 3, 4, 11):
                row = query('/' + str(vouchers[index]), reader)
                relation = 1 if index == 11 else 0
                if row['productTitle'] != '当前商品' + str(relation) or row['usageRules'] != rules \
                        or row['shop']['id'] != str(shops[relation]) or row['shop']['cover'] != '':
                    raise AssertionError('Current unpublished product/inactive shop presentation differs')
            checks.append('detail hides foreign/missing vouchers after own expiration; own product/shop/rules and code preserved')
            sql('product', "UPDATE voucher_product SET title='更新标题' WHERE id=%s", (products[0],))
            if query('/' + str(vouchers[1]), reader)['productTitle'] != '更新标题': raise AssertionError('Current title stale')
            for index in (9, 10):
                row = query('/' + str(vouchers[index]), reader)
                if row.get('productTitle') is not None or row.get('usageRules') is not None or row.get('shop') is not None:
                    raise AssertionError('Missing association synthesized')
            sql('product', 'DELETE FROM voucher_product WHERE id=%s', (products[0],))
            if query('/' + str(vouchers[1]), reader).get('productTitle') is not None: raise AssertionError('Deleted product not empty')
            insert_product(0)
            sql('merchant', 'DELETE FROM shop WHERE id=%s', (shops[0],))
            if query('/' + str(vouchers[1]), reader).get('shop') is not None: raise AssertionError('Deleted shop not empty')
            insert_shop(0)
            checks.append('current owner updates visible and missing/deleted owner records retain voucher facts')
            reset_expired_candidate()
            before = facts()
            with ThreadPoolExecutor(max_workers=2) as pool:
                results = list(pool.map(lambda _: request('GET', '/v1/users/me/vouchers/' + str(vouchers[0]), token=reader), range(2)))
            validate_delta(before, facts(), (vouchers[0],))
            if any(result['data']['status'] != 'EXPIRED' for result in results): raise AssertionError('Concurrent refresh regressed status')
            query('/' + str(vouchers[0]), reader)
            sql('trade', "UPDATE user_voucher SET status='UNUSED',expire_time=NOW() WHERE id=%s", (vouchers[0],))
            query('/' + str(vouchers[0]), reader, expires=(vouchers[0],))
            checks.append('concurrent repeat queries converge and database NOW equality expires without QR/event writes')
            for name, code in (('product','PRODUCT_AUTHORITY_UNAVAILABLE'), ('merchant','MERCHANT_AUTHORITY_UNAVAILABLE'),
                    ('identity','CONSUMER_AUTH_SERVICE_UNAVAILABLE')):
                reset_expired_candidate()
                capture(ssh, 'docker stop -t 20 roamly-cloud-' + name + '-1'); stopped.add(name)
                expected_changes = () if name == 'identity' else (vouchers[0],)
                if query('/' + str(vouchers[1]), reader, 503, expected_changes)['code'] != code:
                    raise AssertionError(name + ' did not fail closed')
                if name != 'identity':
                    query('?status=UNUSED&page=2147483647', reader)
                    query('/' + str(vouchers[8]), reader, 404)
                capture(ssh, 'docker start roamly-cloud-' + name + '-1'); stopped.remove(name)
                wait_healthy(ssh, 'roamly-cloud-' + name + '-1')
                query('/' + str(vouchers[1]), reader, expires=(vouchers[0],) if name == 'identity' else ())
            checks.append('three owner outages fail closed; committed lazy expiry survives display failure; recovery succeeds')
            with forward(ssh, container_ip(ssh, 'roamly-cloud-trade-1'), 8080) as app_port:
                document = openapi(app_port); verify_refs(document); apis['trade'] = document
                for path, op_id in (('/v1/users/me/vouchers','listMyVouchers'), ('/v1/users/me/vouchers/{userVoucherId}','getMyVoucher')):
                    operation = document['paths'][path]['get']
                    required = {'200','400','401','503'} | ({'404'} if op_id == 'getMyVoucher' else set())
                    if operation['operationId'] != op_id or not operation.get('security') or not required.issubset(operation['responses']):
                        raise AssertionError('Actual voucher OpenAPI differs')
                operations = [op['operationId'] for item in document['paths'].values() for method, op in item.items()
                              if method in ('get','post','put','patch','delete')]
                if len(operations) != len(set(operations)): raise AssertionError('Duplicate operation IDs')
                for path, expected in (('/doc.html',200),('/v3/api-docs',200),('/swagger-ui.html',404),('/swagger-ui/index.html',404)):
                    try: response = urllib.request.urlopen(f'http://127.0.0.1:{app_port}' + path, timeout=20)
                    except urllib.error.HTTPError as error: response = error
                    with response:
                        if response.status != expected: raise AssertionError('Document surface differs')
                        response.read()
            for name, version in (('product',2),('merchant',4),('trade',5)):
                row = sql(name, 'SELECT MAX(CAST(version AS UNSIGNED)) AS version FROM flyway_schema_history WHERE success=1')[0]
                if row['version'] != version: raise AssertionError('Migration unexpectedly changed')
            try:
                sql('trade', 'SELECT COUNT(*) FROM roamly_product.voucher_product')
                raise AssertionError('Trade has cross-database access')
            except pymysql.err.OperationalError as error:
                if error.args[0] != 1142: raise
            request('GET', '/internal/v1/products/' + str(products[0]) + '/order-summary', token=reader, expected=404)
            checks.append('actual OpenAPI/UI/unique IDs, V2/V4/V5 and internal/cross-database isolation')
        finally:
            try:
                for name in stopped:
                    capture(ssh, 'docker start roamly-cloud-' + name + '-1'); wait_healthy(ssh, 'roamly-cloud-' + name + '-1')
            finally:
                for token in tokens:
                    try: request('POST', '/v1/auth/logout', token=token, expected=204)
                    except Exception: pass
                remaining = {}
                for name, table, column, ids in [*fixtures, ('identity','user','id',users)]:
                    if not ids: continue
                    condition = column + ' IN (' + ','.join(['%s'] * len(ids)) + ')'
                    sql(name, 'DELETE FROM ' + table + ' WHERE ' + condition, ids)
                    remaining[name + '.' + table] = sql(name, 'SELECT COUNT(*) AS count FROM ' + table + ' WHERE ' + condition, ids)[0]['count']
                for database in databases.values(): database.close()
        if any(remaining.values()): raise AssertionError('Voucher fixtures remain')
        checks.append('verification-owned vouchers, orders, owners, users, QR/redemption and Outbox fixtures cleaned')
    return {'checks': checks, 'tradeOpenApi': apis['trade'], 'relatedOpenApis': {}, 'fixtureRows': remaining}
