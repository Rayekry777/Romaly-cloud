"""Verify current owner summaries without rewriting historical order facts."""
import pymysql
from remote import REMOTE_ROOT
from verify_finance_refund_query import capture, openapi, request, verify_refs, wait_healthy
from verify_trade_admin_orders import verify as verify_list
from vm_tunnel import container_ip, forward


def verify_details(ssh, token, order_ids, base):
    product_id, shop_id, null_order = base + 200, base + 300, base + 9
    checks, documents, databases, stopped = [], {}, {}, set()
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        for name in ('product', 'merchant', 'trade'):
            databases[name] = pymysql.connect(host='127.0.0.1', port=port, autocommit=True,
                charset='utf8mb4', user='roamly_' + name, password=core[name.upper() + '_DB_PASSWORD'],
                database='roamly_' + name)
        def facts():
            values = []
            for name, table, ids in (('product', 'voucher_product', [product_id]),
                    ('merchant', 'shop', [shop_id]), ('trade', 'voucher_order', [*order_ids, null_order])):
                with databases[name].cursor() as cursor:
                    cursor.execute('SELECT * FROM ' + table + ' WHERE id IN (' + ','.join(['%s'] * len(ids)) + ') ORDER BY id', ids)
                    values.append(cursor.fetchall())
            return values

        def detail(value, expected=200):
            before = facts()
            result = request('GET', '/v1/admin/orders/' + str(value), token=token, expected=expected)
            if before != facts():
                raise AssertionError('Order detail changed owner business facts')
            return result.get('data') if expected == 200 else result

        def insert_product():
            with databases['product'].cursor() as cursor:
                cursor.execute("""INSERT INTO voucher_product(id,shop_id,product_type,title,sub_title,
                    detail_media_ids_json,price_amount,market_amount,total_use_count,total_stock,
                    available_stock,sold_count,purchase_limit,validity_type,valid_days,usage_rules_json,
                    excluded_dates_json,review_status,sale_status,version)
                    VALUES(%s,%s,'CASH','当前商品','当前副标题','[]',8000,9000,1,10,0,10,2,
                    'DAYS_AFTER_PURCHASE',30,'[]','[]','DRAFT','OFF_SALE',4)""", (product_id, shop_id))

        def insert_shop(images=' raw cover ,second'):
            with databases['merchant'].cursor() as cursor:
                cursor.execute("""INSERT INTO shop(id,name,type_id,images,address,x,y,sold,comments,score,
                    status,source_application_id,business_hours_json,suspended_at,suspension_reason)
                    VALUES(%s,'停用门店',1,%s,'测试路',120.1,30.2,0,0,0,'SUSPENDED',%s,'[]',NOW(),'订单详情验收停用')""",
                    (shop_id, images, shop_id))
        try:
            insert_product()
            insert_shop()
            with databases['trade'].cursor() as cursor:
                cursor.execute("""INSERT INTO voucher_order(id,user_id,product_title,status,idempotency_key,request_fingerprint)
                    VALUES(%s,%s,'无关联订单','PAID',%s,%s)""", (null_order, base + 101, 'detail-' + str(null_order), 'b' * 64))
            data = detail(order_ids[0])
            if data['order']['payAmount'] != 9700 or data['order']['productTitle'] == '当前商品':
                raise AssertionError('Current summary overwrote order snapshot')
            product = data['product']
            expected = {'id': str(product_id), 'shopId': str(shop_id), 'title': '当前商品', 'subtitle': '当前副标题',
                        'payAmount': 8000, 'originalAmount': 9000, 'stock': 0, 'soldCount': 10,
                        'perUserLimit': 2, 'productType': 'CASH', 'status': 'OFF_SALE'}
            if any(product.get(key) != value for key, value in expected.items()):
                raise AssertionError('Unpublished product summary fields differ')
            for key in ('usageRuleRows', 'excludedDates', 'packageItems', 'details', 'tags'):
                if product.get(key) != []:
                    raise AssertionError('Original empty product array differs: ' + key)
            if data['shop']['cover'] != ' raw cover ' or data['shop']['score'] != 0:
                raise AssertionError('Inactive shop or raw cover summary differs')
            if data['vouchers'] != [] or data.get('paymentStatus') is not None or not data.get('serverTime') \
                    or data['paymentExpireTime'] != data['order']['expireTime']:
                raise AssertionError('Order detail envelope differs')
            checks.append('order historical snapshot and current unpublished product/inactive shop summary stay separate')
            with databases['product'].cursor() as cursor:
                cursor.execute("UPDATE voucher_product SET title='更新后商品',price_amount=7000 WHERE id=%s", (product_id,))
            changed = detail(order_ids[0])
            if changed['product']['title'] != '更新后商品' or changed['order'] != data['order']:
                raise AssertionError('Owner summary was cached or rewrote history')
            for images in (',,,', '', None):
                with databases['merchant'].cursor() as cursor:
                    cursor.execute('UPDATE shop SET images=%s WHERE id=%s', (images, shop_id))
                expected_cover = None if images is None else ''
                if detail(order_ids[0])['shop'].get('cover') != expected_cover:
                    raise AssertionError('Comma-only or empty historical cover handling differs')
            checks.append('current owner changes visible immediately and comma-only images do not fail')
            missing = detail(null_order)
            if missing.get('product') is not None or missing.get('shop') is not None:
                raise AssertionError('Absent relationship invented summaries')
            with databases['product'].cursor() as cursor:
                cursor.execute('DELETE FROM voucher_product WHERE id=%s', (product_id,))
            if detail(order_ids[0]).get('product') is not None:
                raise AssertionError('Deleted product not returned as missing summary')
            insert_product()
            with databases['merchant'].cursor() as cursor:
                cursor.execute('DELETE FROM shop WHERE id=%s', (shop_id,))
            if detail(order_ids[0]).get('shop') is not None:
                raise AssertionError('Deleted shop not returned as missing summary')
            insert_shop()
            if detail(base + 99, 404)['code'] != 'ORDER_NOT_FOUND' or detail('abc', 400)['code'] != 'INVALID_ID':
                raise AssertionError('Order ID error differs')
            checks.append('absent and deleted relationships preserve null summaries; order errors remain exact')
            for name, expected_code in (('product', 'PRODUCT_AUTHORITY_UNAVAILABLE'), ('merchant', 'MERCHANT_AUTHORITY_UNAVAILABLE')):
                capture(ssh, 'docker stop -t 20 roamly-cloud-' + name + '-1')
                stopped.add(name)
                if detail(order_ids[0], 503)['code'] != expected_code:
                    raise AssertionError(name + ' outage did not fail closed')
                detail(null_order)
                detail(base + 99, 404)
                capture(ssh, 'docker start roamly-cloud-' + name + '-1')
                stopped.remove(name)
                wait_healthy(ssh, 'roamly-cloud-' + name + '-1')
                detail(order_ids[0])
            checks.append('each owner outage returns 503; null/missing orders skip unavailable owners and recovery succeeds')
            for name, path, operation_id, version in (
                    ('product', '/internal/v1/products/{productId}/order-summary', 'getProductOrderSummary', 2),
                    ('merchant', '/internal/v1/shops/{shopId}/trade-summary', 'InternalShopController_tradeSummary', 4),
                    ('trade', '/v1/admin/orders/{id}', 'getAdminOrder', 5)):
                with forward(ssh, container_ip(ssh, 'roamly-cloud-' + name + '-1'), 8080) as app_port:
                    document = openapi(app_port)
                    verify_refs(document)
                    operation = document['paths'][path]['get']
                    if operation['operationId'] != operation_id:
                        raise AssertionError(name + ' runtime operationId differs')
                    documents[name] = document
                with databases[name].cursor() as cursor:
                    cursor.execute('SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1')
                    if cursor.fetchone()[0] != version:
                        raise AssertionError(name + ' migration unexpectedly changed')
                request('GET', '/internal/v1/products/' + str(product_id) + '/order-summary', token=token, expected=404)
            checks.append('three actual OpenAPI documents and references, unchanged V2/V4/V5 and Gateway internal isolation')
        finally:
            try:
                for name in stopped:
                    capture(ssh, 'docker start roamly-cloud-' + name + '-1')
                    wait_healthy(ssh, 'roamly-cloud-' + name + '-1')
            finally:
                for name, table, value in (('trade', 'voucher_order', null_order),
                        ('product', 'voucher_product', product_id), ('merchant', 'shop', shop_id)):
                    with databases[name].cursor() as cursor:
                        cursor.execute('DELETE FROM ' + table + ' WHERE id=%s', (value,))
                        cursor.execute('SELECT COUNT(*) FROM ' + table + ' WHERE id=%s', (value,))
                        if cursor.fetchone()[0]:
                            raise AssertionError(name + ' detail fixture remains')
                for database in databases.values():
                    database.close()
        checks.append('detail fixtures in all three owner databases cleaned')
    return {'checks': checks, 'openApis': documents}


def verify(ssh):
    return verify_list(ssh, detail_probe=verify_details)
