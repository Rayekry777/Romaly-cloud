"""Verify consumer order ownership, historical snapshots and read-only voucher presentation."""
import secrets
import urllib.request
import pymysql
from remote import REMOTE_ROOT
from verify_finance_refund_query import PASSWORD_HASH, capture, openapi, post, request, verify_refs, wait_healthy
from vm_tunnel import container_ip, forward


def verify(ssh):
    base = 8_500_000_000_000_000 + secrets.randbelow(100_000_000) * 1000
    products, shops = [base + 20, base + 21], [base + 30, base + 31]
    orders = [base + 100 + index for index in range(8)]
    vouchers = [base + 200 + index for index in range(5)]
    states = ['UNUSED', 'USED', 'EXPIRED', 'REFUNDING', 'REFUNDED']
    users, tokens, checks, apis, stopped = [], [], [], {}, set()
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        databases = {name: pymysql.connect(host='127.0.0.1', port=port, autocommit=True, charset='utf8mb4',
            user='roamly_' + name, password=core[name.upper() + '_DB_PASSWORD'], database='roamly_' + name)
            for name in ('identity', 'product', 'merchant', 'trade')}
        fixtures = [('trade', 'event_outbox', 'aggregate_id', list(map(str, [*orders, *vouchers]))),
            ('trade', 'user_voucher_qr_code', 'voucher_id', vouchers),
            ('trade', 'user_voucher', 'id', vouchers), ('trade', 'voucher_order', 'id', orders),
            ('product', 'voucher_product', 'id', products), ('merchant', 'shop', 'id', shops)]

        def facts():
            values = []
            for name, table, column, ids in fixtures:
                with databases[name].cursor() as cursor:
                    cursor.execute('SELECT * FROM ' + table + ' WHERE ' + column + ' IN ('
                        + ','.join(['%s'] * len(ids)) + ') ORDER BY '
                        + ('event_id' if table == 'event_outbox' else 'id'), ids)
                    values.append(cursor.fetchall())
            return values

        def detail(order_id, token=None, expected=200):
            before = facts()
            result = request('GET', '/v1/users/me/orders/' + str(order_id), token=token, expected=expected)
            if before != facts(): raise AssertionError('Detail changed owner facts or created QR code')
            return result['data'] if expected == 200 else result

        def insert_product(index):
            with databases['product'].cursor() as cursor:
                cursor.execute("""INSERT INTO voucher_product(id,shop_id,product_type,title,sub_title,cover_media_id,
                    detail_media_ids_json,price_amount,market_amount,total_use_count,total_stock,available_stock,
                    sold_count,purchase_limit,validity_type,valid_days,usage_rules_json,excluded_dates_json,
                    reservation_required,reservation_notice,stackable,refund_anytime,refund_expired,review_status,sale_status)
                    VALUES(%s,%s,'CASH',%s,'当前副标题',%s,'[]',8000,9000,1,10,0,10,2,
                    'DAYS_AFTER_PURCHASE',30,'[]','[]',1,'提前一天',0,1,1,'DRAFT','OFF_SALE')""",
                    (products[index], shops[index], '当前商品' + str(index), base + 40 + index))

        def insert_shop(index):
            with databases['merchant'].cursor() as cursor:
                cursor.execute("""INSERT INTO shop(id,name,type_id,images,address,x,y,sold,comments,score,
                    status,source_application_id,business_hours_json,suspended_at,suspension_reason)
                    VALUES(%s,%s,1,',,,','测试路',120.1,30.2,0,0,0,'SUSPENDED',%s,'[]',NOW(),'详情验收')""",
                    (shops[index], '停用门店' + str(index), shops[index]))
        try:
            for index in range(2):
                phone = ('139' if index == 0 else '138') + str(secrets.randbelow(100_000_000)).zfill(8)
                with databases['identity'].cursor() as cursor:
                    cursor.execute("INSERT INTO user(phone,password_hash,nick_name,icon) VALUES(%s,%s,'订单详情验收','')", (phone, PASSWORD_HASH))
                    users.append(cursor.lastrowid)
                tokens.append(post('/v1/auth/password-sessions', {'phone': phone, 'password': 'Roamly123'})['data']['accessToken'])
                insert_product(index); insert_shop(index)
            with databases['trade'].cursor() as cursor:
                for index, order_id in enumerate(orders):
                    status = ['PAID', 'PENDING_PAYMENT', 'CANCELED', 'COMPLETED', 'REFUNDING', 'REFUNDED', 'PAID', 'PAID'][index]
                    cursor.execute("""INSERT INTO voucher_order(id,user_id,product_id,shop_id,product_title,quantity,
                        unit_price,total_amount,merchant_subsidy_amount,platform_discount_amount,pay_amount,status,
                        idempotency_key,request_fingerprint,create_time,update_time,payment_expire_time,
                        order_source,deal_channel,promoter_role,promoter_name,content_address)
                        VALUES(%s,%s,%s,%s,'历史标题',5,1000,5000,100,50,4850,%s,%s,%s,
                        '2037-01-01 10:00:00','2037-01-01 11:00:00','2037-01-01 10:15:00',
                        'CONTENT','CONTENT','CONSUMER','带货人','/post/1')""",
                        (order_id, users[1] if index == 6 else users[0], None if index == 7 else products[0],
                         None if index == 7 else shops[0], status, 'consumer-detail-' + str(order_id), 'c' * 64))
                for index in (4, 1, 3, 0, 2):
                    relation = 1 if index == 4 else 0
                    cursor.execute("""INSERT INTO user_voucher(id,user_id,order_id,sequence_no,product_id,shop_id,
                        voucher_code,status,valid_begin_time,expire_time,use_time)
                        VALUES(%s,%s,%s,%s,%s,%s,%s,%s,'2020-01-01 10:00:00','2020-02-01 10:00:00',
                        IF(%s='USED','2020-01-02 10:00:00',NULL))""",
                        (vouchers[index], users[0], orders[0], index + 1, products[relation], shops[relation],
                         'detail-' + str(vouchers[index]), states[index], states[index]))
            reader = tokens[0]
            if detail(orders[0], expected=401)['code'] != 'UNAUTHORIZED': raise AssertionError('Anonymous gate differs')
            for value in (orders[6], base + 999):
                if detail(value, reader, 404)['code'] != 'ORDER_NOT_FOUND': raise AssertionError('Ownership leaks existence')
            if detail(orders[0], tokens[1], 404)['code'] != 'ORDER_NOT_FOUND': raise AssertionError('Other consumer can read voucher codes')
            for value in ('abc', '0', '-1', '9223372036854775808'):
                if detail(value, reader, 400)['code'] != 'INVALID_ID': raise AssertionError('Invalid ID differs')
            checks.append('consumer identity, hidden cross-user resources and strict Long ID errors')
            data = detail(orders[0], reader)
            expected_order = {'productTitle': '历史标题', 'unitAmount': 1000, 'totalAmount': 5000,
                'merchantSubsidyAmount': 100, 'platformDiscountAmount': 50, 'payAmount': 4850,
                'orderSource': 'CONTENT', 'promoterName': '带货人', 'productType': 'CASH', 'productTypeLabel': '代金券'}
            if any(data['order'].get(key) != value for key, value in expected_order.items()):
                raise AssertionError('Order historical monetary or source snapshot differs')
            product = data['product']
            rules = '请在商户设置的可用日期和时段内使用；需提前预约（提前一天）；不可与店内优惠叠加；支持随时退；支持过期退'
            cover = '/v1/voucher-products/' + str(products[0]) + '/media/' + str(base + 40) + '/content'
            if product['title'] != '当前商品0' or product['payAmount'] != 8000 or product['status'] != 'OFF_SALE' \
                    or product['cover'] != cover or product['validityText'] != '购买后 30 天内有效' or product['usageRules'] != rules:
                raise AssertionError('Current unpublished product presentation differs')
            if product.get('productTypeLabel') is not None or any(product[key] != [] for key in ('usageRuleRows','excludedDates','packageItems','details','tags')):
                raise AssertionError('Consumer compact product defaults differ')
            if data['shop']['cover'] != '' or data['shop']['name'] != '停用门店0': raise AssertionError('Inactive comma-image shop differs')
            if data['paymentStatus'] != 'SUCCEEDED' or data['paymentExpireTime'] != data['order']['expireTime'] or not data.get('serverTime'):
                raise AssertionError('Envelope or payment-presence semantics differ')
            checks.append('historical money/source stays separate from current cover/rules and inactive owner presentation')
            rows = data['vouchers']
            if [item['id'] for item in rows] != list(map(str, vouchers)) or [item['status'] for item in rows] != states:
                raise AssertionError('Voucher sequence or untouched expired status differs')
            for index, row in enumerate(rows):
                relation = 1 if index == 4 else 0
                if row['voucherCode'] != 'detail-' + str(vouchers[index]) or row['productTitle'] != '当前商品' + str(relation) \
                        or row['shop']['id'] != str(shops[relation]) or row['usageRules'] != rules:
                    raise AssertionError('Voucher own association or private code differs')
                if row['validFrom'] != '2020-01-01T10:00:00' or row['expireTime'] != '2020-02-01T10:00:00' \
                        or row.get('usedTime') != ('2020-01-02T10:00:00' if index == 1 else None):
                    raise AssertionError('Voucher validity or used timestamp differs')
            for index in range(1, 6):
                empty = detail(orders[index], reader)
                if empty.get('paymentStatus') is not None or empty['vouchers']:
                    raise AssertionError('Payment status inferred from order state instead of vouchers')
            checks.append('five voucher states, sequence ordering, own associations and no lazy expiration or QR writes')
            with databases['product'].cursor() as cursor:
                cursor.execute("UPDATE voucher_product SET title='更新当前标题',price_amount=7000 WHERE id=%s", (products[0],))
            changed = detail(orders[0], reader)
            if changed['product']['title'] != '更新当前标题' or changed['vouchers'][0]['productTitle'] != '更新当前标题' \
                    or changed['order'] != data['order']: raise AssertionError('Current owner change rewrote historical order')
            empty = detail(orders[7], reader)
            if empty.get('product') is not None or empty.get('shop') is not None: raise AssertionError('Null associations invented summaries')
            with databases['product'].cursor() as cursor: cursor.execute('DELETE FROM voucher_product WHERE id=%s', (products[0],))
            missing = detail(orders[0], reader)
            if missing.get('product') is not None or missing['vouchers'][0].get('productTitle') is not None \
                    or missing['vouchers'][-1]['productTitle'] != '当前商品1' or missing['paymentStatus'] != 'SUCCEEDED':
                raise AssertionError('Deleted product removed voucher or invented current summary')
            insert_product(0)
            with databases['merchant'].cursor() as cursor: cursor.execute('DELETE FROM shop WHERE id=%s', (shops[0],))
            missing = detail(orders[0], reader)
            if missing.get('shop') is not None or missing['vouchers'][0].get('shop') is not None: raise AssertionError('Deleted shop differs')
            insert_shop(0)
            checks.append('owner changes visible immediately; null/deleted associations retain historical orders and vouchers')
            for name, code in (('product', 'PRODUCT_AUTHORITY_UNAVAILABLE'), ('merchant', 'MERCHANT_AUTHORITY_UNAVAILABLE'),
                    ('identity', 'CONSUMER_AUTH_SERVICE_UNAVAILABLE')):
                capture(ssh, 'docker stop -t 20 roamly-cloud-' + name + '-1'); stopped.add(name)
                if detail(orders[0], reader, 503)['code'] != code: raise AssertionError(name + ' outage did not fail closed')
                if name != 'identity':
                    detail(orders[7], reader); detail(orders[6], reader, 404)
                capture(ssh, 'docker start roamly-cloud-' + name + '-1'); stopped.remove(name)
                wait_healthy(ssh, 'roamly-cloud-' + name + '-1'); detail(orders[0], reader)
            checks.append('product/merchant/identity outages fail closed, unrelated null reads skip owners and recovery succeeds')
            for name, version in (('product', 2), ('merchant', 4), ('trade', 5)):
                with forward(ssh, container_ip(ssh, 'roamly-cloud-' + name + '-1'), 8080) as app_port:
                    document = openapi(app_port); verify_refs(document); apis[name] = document
                    if name == 'trade':
                        operation = document['paths']['/v1/users/me/orders/{orderId}']['get']
                        if operation['operationId'] != 'getMyVoucherOrder' or not operation.get('security') \
                                or not {'200','400','401','404','503'}.issubset(operation['responses']):
                            raise AssertionError('Detail actual OpenAPI differs')
                        for path in ('/doc.html', '/v3/api-docs'):
                            with urllib.request.urlopen(f'http://127.0.0.1:{app_port}' + path, timeout=20) as response:
                                if response.status != 200: raise AssertionError('Actual document UI unavailable')
                                response.read()
                    if name == 'product':
                        schema = document['components']['schemas']['ProductOrderSummary']['properties']
                        if not {'cover','validityText','usageRules','productTypeLabel'}.issubset(schema):
                            raise AssertionError('Additive owner schema missing')
                with databases[name].cursor() as cursor:
                    cursor.execute('SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1')
                    if cursor.fetchone()[0] != version: raise AssertionError('Migration unexpectedly changed')
            request('GET', '/internal/v1/products/' + str(products[0]) + '/order-summary', token=reader, expected=404)
            try:
                with databases['trade'].cursor() as cursor: cursor.execute('SELECT COUNT(*) FROM roamly_product.voucher_product')
                raise AssertionError('Trade can read product database')
            except pymysql.err.OperationalError as error:
                if error.args[0] != 1142: raise
            checks.append('actual OpenAPI/UI, additive owner schema, V2/V4/V5, internal isolation and cross-database denial')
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
                    with databases[name].cursor() as cursor:
                        if not ids: continue
                        condition = column + ' IN (' + ','.join(['%s'] * len(ids)) + ')'
                        cursor.execute('DELETE FROM ' + table + ' WHERE ' + condition, ids)
                        cursor.execute('SELECT COUNT(*) FROM ' + table + ' WHERE ' + condition, ids)
                        remaining[name + '.' + table] = cursor.fetchone()[0]
                for database in databases.values(): database.close()
        if any(remaining.values()): raise AssertionError('Detail fixtures remain')
        checks.append('verification-owned users, orders, vouchers, products and shops cleaned')
    return {'checks': checks, 'tradeOpenApi': apis['trade'], 'relatedOpenApis': apis, 'fixtureRows': remaining}
