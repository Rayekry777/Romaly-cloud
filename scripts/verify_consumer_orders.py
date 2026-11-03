"""Verify consumer ownership, after-sale tabs and pre-pagination current-type filtering."""
import secrets
import urllib.parse
import pymysql
from remote import REMOTE_ROOT
from verify_finance_refund_query import PASSWORD_HASH, capture, openapi, post, request, verify_refs, wait_healthy
from vm_tunnel import container_ip, forward


def verify(ssh):
    base = 8_600_000_000_000_000 + secrets.randbelow(100_000_000) * 1000
    product_ids = [base + 1000 + index for index in range(102)]
    order_ids = [base + 2000 + index for index in range(102)]
    deleted_index = 5
    users, tokens, checks, apis = [], [], [], {}
    stopped = set()
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        args = dict(host='127.0.0.1', port=port, autocommit=True, charset='utf8mb4')
        databases = {name: pymysql.connect(**args, user='roamly_' + name,
            password=core[name.upper() + '_DB_PASSWORD'], database='roamly_' + name)
            for name in ('identity', 'product', 'trade')}
        def snapshot():
            result = []
            for name, table, ids in (('product', 'voucher_product', product_ids),
                    ('trade', 'voucher_order', [*order_ids, base + 3000, base + 3001])):
                with databases[name].cursor() as cursor:
                    cursor.execute('SELECT * FROM ' + table + ' WHERE id IN (' + ','.join(['%s'] * len(ids)) + ') ORDER BY id', ids)
                    result.append(cursor.fetchall())
            return result
        def listing(query='', token=None, expected=200):
            before = snapshot()
            result = request('GET', '/v1/users/me/orders' + query, token=token, expected=expected)
            if before != snapshot():
                raise AssertionError('Consumer query modified product or order facts')
            return result['data'] if expected == 200 else result
        try:
            for index in range(2):
                phone = ('139' if index == 0 else '138') + str(secrets.randbelow(100_000_000)).zfill(8)
                with databases['identity'].cursor() as cursor:
                    cursor.execute("INSERT INTO user(phone,password_hash,nick_name,icon) VALUES(%s,%s,'订单列表验收','')", (phone, PASSWORD_HASH))
                    users.append(cursor.lastrowid)
                tokens.append(post('/v1/auth/password-sessions', {'phone': phone, 'password': 'Roamly123'})['data']['accessToken'])
            with databases['product'].cursor() as cursor:
                for index, product_id in enumerate(product_ids):
                    kind = 'CASH' if index in (0, 101) else 'DISCOUNT' if index == 3 else 'MULTI_USE' if index == 4 else 'PACKAGE'
                    cursor.execute("""INSERT INTO voucher_product(id,shop_id,product_type,title,cover_media_id,
                        detail_media_ids_json,price_amount,market_amount,total_use_count,total_stock,available_stock,
                        sold_count,purchase_limit,validity_type,valid_days,usage_rules_json,excluded_dates_json,review_status,sale_status)
                        VALUES(%s,%s,%s,'当前商品',%s,'[]',8000,9000,1,10,0,10,2,'DAYS_AFTER_PURCHASE',30,'[]','[]','DRAFT','OFF_SALE')""",
                        (product_id, base + 10, kind, base + 4000 + index))
            with databases['trade'].cursor() as cursor:
                for index, order_id in enumerate(order_ids):
                    state = {2: 'COMPLETED', 3: 'CANCELED', 4: 'REFUNDING', 5: 'REFUNDED'}.get(index, 'PAID')
                    after_sale = {1: 'APPLYING', 6: 'REJECTED'}.get(index, 'NONE')
                    cursor.execute("""INSERT INTO voucher_order(id,user_id,product_id,shop_id,product_title,quantity,
                        unit_price,total_amount,merchant_subsidy_amount,platform_discount_amount,pay_amount,status,after_sale_status,
                        idempotency_key,request_fingerprint,create_time,update_time,order_source,deal_channel,promoter_role,promoter_name,content_address)
                        VALUES(%s,%s,%s,%s,'历史订单标题',1,1000,1000,20,10,970,%s,%s,%s,%s,
                        '2037-01-01 10:00:00','2037-01-01 11:00:00','CONTENT','CONTENT','CONSUMER','带货人','/post/1')""",
                        (order_id, users[0], product_ids[index], base + 10, state, after_sale, 'consumer-list-' + str(order_id), 'a' * 64))
                for owner, value, product_id in ((users[1], base + 3000, product_ids[0]), (users[0], base + 3001, None)):
                    cursor.execute("""INSERT INTO voucher_order(id,user_id,product_id,product_title,status,idempotency_key,request_fingerprint,create_time)
                        VALUES(%s,%s,%s,'隔离或空关联订单','PAID',%s,%s,'2037-01-02 10:00:00')""",
                        (value, owner, product_id, 'consumer-list-' + str(value), 'b' * 64))
            with databases['product'].cursor() as cursor:
                cursor.execute('DELETE FROM voucher_product WHERE id=%s', (product_ids[deleted_index],))
            if listing(expected=401)['code'] != 'UNAUTHORIZED':
                raise AssertionError('Anonymous consumer gate differs')
            reader = tokens[0]
            data = listing(token=reader)
            if (data['page'], data['size'], data['total']) != (1, 10, 103) or data['items'][0]['id'] != str(base + 3001):
                raise AssertionError('Default pagination or stable sorting differs')
            first = next(item for item in data['items'] if item['id'] == str(order_ids[-1]))
            for key, value in {'userId': str(users[0]), 'productTitle': '历史订单标题', 'payAmount': 970,
                    'merchantSubsidyAmount': 20, 'platformDiscountAmount': 10, 'orderSource': 'CONTENT',
                    'promoterName': '带货人', 'productType': 'CASH', 'productTypeLabel': '代金券',
                    'productCover': '/v1/voucher-products/' + str(product_ids[-1]) + '/media/' + str(base + 4101) + '/content'}.items():
                if first.get(key) != value:
                    raise AssertionError('Snapshot or presentation differs: ' + key)
            if listing(token=tokens[1])['total'] != 1 or any(item['userId'] != str(users[0]) for item in data['items']):
                raise AssertionError('Consumer ownership isolation differs')
            checks.append('consumer auth, ownership, default ten-item page, stable IDs and exact historical money/source')
            for page, expected_id in ((1, order_ids[101]), (2, order_ids[0])):
                result = listing('?productType=%20cash%20&page=' + str(page) + '&size=1', reader)
                if result['total'] != 2 or [item['id'] for item in result['items']] != [str(expected_id)]:
                    raise AssertionError('Current type was filtered after pagination or lost second product batch')
            for kind, total in (('PACKAGE', 97), ('DISCOUNT', 1), ('MULTI_USE', 1)):
                if listing('?productType=' + kind, reader)['total'] != total:
                    raise AssertionError('Product type count differs: ' + kind)
            checks.append('102 candidate products traverse multiple signed batches before count and pagination')
            refunding = listing('?status=%20refunding%20&size=100', reader)
            if {item['id'] for item in refunding['items']} != {str(order_ids[index]) for index in (1, 4, 5, 6)}:
                raise AssertionError('Refund tab lost after-sale or legacy states')
            deleted = next(item for item in refunding['items'] if item['id'] == str(order_ids[5]))
            if deleted.get('productType') is not None or deleted.get('productCover') is not None:
                raise AssertionError('Deleted product invented presentation')
            if listing('?status=REFUNDING&productType=CASH', reader)['total'] != 0:
                raise AssertionError('Combined status/type filter differs')
            if listing('?status=REFUNDED', reader)['total'] != 1:
                raise AssertionError('Exact legacy refunded state filter differs')
            checks.append('after-sale aggregate includes rejected history and legacy refund states; deleted product keeps unfiltered order')
            for query, code in (('?status=bad', 'INVALID_STATUS'), ('?productType=bad', 'INVALID_PRODUCT_TYPE')):
                if listing(query, reader, 400)['code'] != code:
                    raise AssertionError('Invalid filter error differs')
            for query in ('?page=0', '?size=101', '?page=abc'):
                listing(query, reader, 400)
            extreme = listing('?page=2147483647&size=100', reader)
            if extreme['items'] or extreme['total'] != 103 or extreme['page'] != 2147483647:
                raise AssertionError('Extreme page overflowed')
            checks.append('invalid filters/pagination and extreme valid page preserve errors and totals')
            capture(ssh, 'docker stop -t 20 roamly-cloud-product-1'); stopped.add('product')
            if listing(token=reader, expected=503)['code'] != 'PRODUCT_AUTHORITY_UNAVAILABLE':
                raise AssertionError('Product outage did not fail closed')
            listing('?page=2147483647&size=100', reader)
            capture(ssh, 'docker start roamly-cloud-product-1'); stopped.remove('product')
            wait_healthy(ssh, 'roamly-cloud-product-1')
            listing('?productType=CASH', reader)
            capture(ssh, 'docker stop -t 20 roamly-cloud-identity-1'); stopped.add('identity')
            if listing(token=reader, expected=503)['code'] != 'CONSUMER_AUTH_SERVICE_UNAVAILABLE':
                raise AssertionError('Identity outage did not fail closed')
            capture(ssh, 'docker start roamly-cloud-identity-1'); stopped.remove('identity')
            wait_healthy(ssh, 'roamly-cloud-identity-1')
            listing(token=reader)
            checks.append('product/identity outage fail closed; empty page skips product; both recover')
            for name, path, operation_id, version in (
                    ('product', '/internal/v1/products/order-presentations/{productIds}', 'getProductOrderPresentations', 2),
                    ('trade', '/v1/users/me/orders', 'listMyVoucherOrders', 5)):
                with forward(ssh, container_ip(ssh, 'roamly-cloud-' + name + '-1'), 8080) as app_port:
                    document = openapi(app_port); verify_refs(document)
                    if document['paths'][path]['get']['operationId'] != operation_id:
                        raise AssertionError('Runtime operationId differs: ' + name)
                    apis[name] = document
                with databases[name].cursor() as cursor:
                    cursor.execute('SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1')
                    if cursor.fetchone()[0] != version:
                        raise AssertionError('Migration unexpectedly changed')
            request('GET', '/internal/v1/products/order-presentations/' + str(product_ids[0]), token=reader, expected=404)
            try:
                with databases['trade'].cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM roamly_product.voucher_product')
                raise AssertionError('Trade account can read product database')
            except pymysql.err.OperationalError as error:
                if error.args[0] != 1142: raise
            checks.append('actual OpenAPI refs, exact internal path isolation, V2/V5 and cross-database read denial')
        finally:
            try:
                for name in stopped:
                    capture(ssh, 'docker start roamly-cloud-' + name + '-1')
                    wait_healthy(ssh, 'roamly-cloud-' + name + '-1')
            finally:
                for token in tokens:
                    try: request('POST', '/v1/auth/logout', token=token, expected=204)
                    except Exception: pass
                remaining = {}
                for name, table, column, ids in (('trade', 'voucher_order', 'id', [*order_ids, base + 3000, base + 3001]),
                        ('product', 'voucher_product', 'id', product_ids), ('identity', 'user', 'id', users)):
                    with databases[name].cursor() as cursor:
                        if ids:
                            condition = column + ' IN (' + ','.join(['%s'] * len(ids)) + ')'
                            cursor.execute('DELETE FROM ' + table + ' WHERE ' + condition, ids)
                            cursor.execute('SELECT COUNT(*) FROM ' + table + ' WHERE ' + condition, ids)
                            remaining[name] = cursor.fetchone()[0]
                for database in databases.values(): database.close()
        if any(remaining.values()): raise AssertionError('Consumer order fixtures remain')
        checks.append('only verification-owned users, products and orders cleaned')
    return {'checks': checks, 'tradeOpenApi': apis['trade'], 'relatedOpenApis': apis, 'fixtureRows': remaining}
