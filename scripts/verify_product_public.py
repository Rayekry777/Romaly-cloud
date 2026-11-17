"""Verify public voucher-product reads through Gateway and service-owned MySQL databases."""
from datetime import datetime, timedelta
import json
import time
import urllib.error
import urllib.request

import pymysql

from remote import HOST, REMOTE_ROOT
from vm_tunnel import container_ip, forward


def request(path, expected=200):
    try:
        response = urllib.request.urlopen(f'http://{HOST}:18080/api{path}', timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        if response.status != expected:
            raise AssertionError(f'GET {path}: expected {expected}, got {response.status}')
        return json.loads(raw) if raw else None


def direct(base, path, expected=200):
    try:
        response = urllib.request.urlopen(base + path, timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        if response.status != expected:
            raise AssertionError(f'{path}: expected {expected}, got {response.status}')
        return json.loads(raw) if raw and response.headers.get_content_type() == 'application/json' else raw


def wait_healthy(ssh, container, timeout=90):
    deadline = time.time() + timeout
    while time.time() < deadline:
        _, out, _ = ssh.exec_command(f"docker inspect {container} --format '{{{{.State.Health.Status}}}}'")
        value = out.read().decode().strip()
        if out.channel.recv_exit_status() == 0 and value == 'healthy':
            return
        time.sleep(2)
    raise AssertionError(f'{container} did not become healthy')


def verify(ssh):
    checks = []
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    fixture = 8_000_000_000 + time.time_ns() % 100_000_000
    active_shop = fixture
    inactive_shop = fixture + 1
    product_ids = [fixture + index for index in range(10, 18)]
    source_ids = [fixture + 100, fixture + 101]
    future_sale_begin = datetime.now() + timedelta(days=7)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        merchant = pymysql.connect(host='127.0.0.1', port=port, user='roamly_merchant',
            password=core['MERCHANT_DB_PASSWORD'], database='roamly_merchant', autocommit=True)
        product = pymysql.connect(host='127.0.0.1', port=port, user='roamly_product',
            password=core['PRODUCT_DB_PASSWORD'], database='roamly_product', autocommit=True)
        try:
            with merchant.cursor() as cursor:
                shop_sql = '''INSERT INTO shop(id,name,type_id,city_code,images,address,x,y,sold,comments,score,
                    status,source_application_id,business_hours_json,activated_at)
                    VALUES(%s,%s,1,'330100','/shop-cover.png,/second.png','测试路1号',120.1,30.2,0,0,49,
                    %s,%s,'[]',CURRENT_TIMESTAMP)'''
                cursor.execute(shop_sql, (active_shop, '商品公开测试门店', 'ACTIVE', source_ids[0]))
                cursor.execute(shop_sql, (inactive_shop, '停用测试门店', 'CLOSED', source_ids[1]))
            with product.cursor() as cursor:
                base_sql = '''INSERT INTO voucher_product(id,shop_id,product_type,title,sub_title,cover_media_id,
                    detail_media_ids_json,price_amount,market_amount,face_value_amount,minimum_spend_amount,
                    total_use_count,total_stock,available_stock,sold_count,purchase_limit,sale_begin_time,sale_end_time,
                    validity_type,valid_days,usage_rules_json,excluded_dates_json,reservation_required,
                    reservation_notice,stackable,refund_anytime,refund_expired,review_status,sale_status)
                    VALUES(%s,%s,%s,%s,'副标题',7001,'[]',3900,5000,%s,%s,%s,20,%s,3,2,%s,%s,
                    'DAYS_AFTER_PURCHASE',30,%s,'[\"2026-10-01\"]',1,'提前一天预约',0,1,0,%s,%s)'''
                rows = [
                    (product_ids[0], active_shop, 'PACKAGE', '套餐券', None, None, None, 10, None, None,
                     '[{\"dayOfWeek\":\"MONDAY\",\"closed\":false,\"periods\":[{\"open\":\"09:00\",\"close\":\"18:00\"}]}]',
                     'APPROVED', 'ON_SALE'),
                    (product_ids[1], active_shop, 'CASH', '代金券', 5000, 10000, None, 10, None, None, '[]', 'APPROVED', 'ON_SALE'),
                    (product_ids[2], active_shop, 'DISCOUNT', '折扣券', None, None, None, 10, None, None, '[]', 'APPROVED', 'ON_SALE'),
                    (product_ids[3], active_shop, 'MULTI_USE', '次卡', None, None, 8, 10, None, None, '[]', 'APPROVED', 'ON_SALE'),
                    (product_ids[4], active_shop, 'PACKAGE', '售罄券', None, None, None, 0, None, None, '[]', 'APPROVED', 'ON_SALE'),
                    (product_ids[5], active_shop, 'PACKAGE', '待售券', None, None, None, 10,
                     future_sale_begin, None, '[]', 'APPROVED', 'ON_SALE'),
                    (product_ids[6], active_shop, 'PACKAGE', '待审核券', None, None, None, 10, None, None, '[]', 'PENDING', 'ON_SALE'),
                    (product_ids[7], inactive_shop, 'PACKAGE', '停用门店券', None, None, None, 10, None, None, '[]', 'APPROVED', 'ON_SALE'),
                ]
                cursor.executemany(base_sql, rows)
                cursor.execute('''INSERT INTO voucher_package_item(product_id,name,quantity,unit,unit_price_amount,sort_order)
                    VALUES(%s,'双人套餐',1,'份',5000,1)''', (product_ids[0],))
                cursor.execute('''INSERT INTO voucher_product_detail(product_id,section_type,title,content,sort_order)
                    VALUES(%s,'NOTICE','购买须知','请预约使用',1)''', (product_ids[0],))
                cursor.execute('''INSERT INTO voucher_product_tag(product_id,text,icon_key,color_token,sort_order)
                    VALUES(%s,'热门','hot','red',1)''', (product_ids[0],))
                cursor.execute('''INSERT INTO voucher_product_cash_rule(product_id,face_value_amount,minimum_spend_amount,description)
                    VALUES(%s,5000,10000,'满100元可用')''', (product_ids[1],))
                cursor.execute('''INSERT INTO voucher_product_discount_rule(product_id,discount_text,applicable_scope,usage_period_text,description)
                    VALUES(%s,'8.5折','全场','全天','不与其他优惠同享')''', (product_ids[2],))
                cursor.execute('''INSERT INTO voucher_product_multi_use_rule(product_id,total_use_count,use_unit,description)
                    VALUES(%s,8,'次','共八次')''', (product_ids[3],))

            listed = request(f'/v1/shops/{active_shop}/voucher-products')['data']
            if [item['id'] for item in listed] != [str(value) for value in product_ids[:4]]:
                raise AssertionError('Public product visibility or ordering differs')
            if request(f'/v1/shops/{active_shop}/voucher-products?status=ON_SALE')['data'] != listed:
                raise AssertionError('Explicit ON_SALE filter differs')
            checks.append('shop list visibility, status filter and ID ordering')

            invalid_status = request(
                f'/v1/shops/{active_shop}/voucher-products?status=OFF_SALE', 400)
            missing_shop = request('/v1/shops/7999999999/voucher-products', 404)
            invalid_id = request('/v1/shops/not-a-number/voucher-products', 400)
            inactive = request(f'/v1/shops/{inactive_shop}/voucher-products')['data']
            if invalid_status['code'] != 'INVALID_STATUS' or missing_shop['code'] != 'SHOP_NOT_FOUND' \
                    or invalid_id['code'] != 'INVALID_ID' or inactive != []:
                raise AssertionError('Shop list error or inactive-shop behavior differs')
            checks.append('invalid status, invalid ID, missing and inactive shop behavior')

            package = request(f'/v1/voucher-products/{product_ids[0]}')['data']
            cash = request(f'/v1/voucher-products/{product_ids[1]}')['data']
            discount = request(f'/v1/voucher-products/{product_ids[2]}')['data']
            multi = request(f'/v1/voucher-products/{product_ids[3]}')['data']
            if package['product']['packageItems'][0]['name'] != '双人套餐' \
                    or package['product']['details'][0]['sectionType'] != 'NOTICE' \
                    or package['product']['tags'][0]['text'] != '热门' \
                    or package['product']['usageRuleRows'][0]['dayOfWeek'] != 'MONDAY' \
                    or package['product']['excludedDates'] != ['2026-10-01'] \
                    or 'status' in package['shop']:
                raise AssertionError('Package presentation or minimal shop summary differs')
            if cash['product']['voucherLabel'] != '50元代金券' \
                    or cash['product']['cashRule']['minimumSpendAmount'] != 10000:
                raise AssertionError('Cash voucher presentation differs')
            if discount['product']['voucherLabel'] != '8.5折' \
                    or discount['product']['discountRule']['applicableScope'] != '全场':
                raise AssertionError('Discount voucher presentation differs')
            if multi['product']['voucherLabel'] != '8次卡' \
                    or multi['product']['multiUseRule']['totalUseCount'] != 8:
                raise AssertionError('Multi-use voucher presentation differs')
            if package['product']['cover'] != \
                    f'/v1/voucher-products/{product_ids[0]}/media/7001/content':
                raise AssertionError('Cover path compatibility differs')
            checks.append('four product types and complete structured presentation')

            for hidden in product_ids[4:7]:
                if request(f'/v1/voucher-products/{hidden}', 404)['code'] != 'VOUCHER_PRODUCT_NOT_FOUND':
                    raise AssertionError('Unavailable detail was exposed')
            checks.append('sold-out, scheduled and unapproved detail hiding')

            with product.cursor() as cursor:
                cursor.execute('SELECT version,success FROM flyway_schema_history ORDER BY installed_rank')
                flyway = [(str(version), bool(success)) for version, success in cursor.fetchall()]
                cursor.execute("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='roamly_product'")
                table_count = cursor.fetchone()[0]
            if flyway != [('1', True), ('2', True)] or table_count != 12:
                raise AssertionError('Product Flyway history or owned table count differs')
            checks.append('Flyway V1/V2 and twelve owned tables')

            try:
                pymysql.connect(host='127.0.0.1', port=port, user='roamly_merchant',
                    password=core['MERCHANT_DB_PASSWORD'], database='roamly_product')
                raise AssertionError('Merchant account opened product database')
            except pymysql.err.OperationalError:
                pass
            try:
                pymysql.connect(host='127.0.0.1', port=port, user='roamly_product',
                    password=core['PRODUCT_DB_PASSWORD'], database='roamly_merchant')
                raise AssertionError('Product account opened merchant database')
            except pymysql.err.OperationalError:
                pass
            checks.append('bidirectional database account isolation')

            with forward(ssh, container_ip(ssh, 'roamly-cloud-product-1'), 8080) as direct_port:
                base = f'http://127.0.0.1:{direct_port}'
                openapi = direct(base, '/v3/api-docs')
                direct(base, '/doc.html')
                direct(base, '/swagger-ui.html', 404)
            operations = {(path, method, value['operationId'])
                for path, item in openapi['paths'].items() for method, value in item.items()}
            expected = {
                ('/v1/shops/{shopId}/voucher-products', 'get', 'listShopVoucherProducts'),
                ('/v1/voucher-products/{productId}', 'get', 'getVoucherProduct')}
            if operations != expected or openapi['servers'] != [{'url': '/api'}]:
                raise AssertionError('Deployed product OpenAPI differs')
            for path, _, _ in expected:
                operation = openapi['paths'][path]['get']
                if operation.get('security', []) != [] \
                        or not {'200', '400', '404', '500', '503'} <= set(operation['responses']):
                    raise AssertionError('Product public OpenAPI contract differs')
            if openapi['components']['schemas']['VoucherProductVO']['properties']['id']['type'] != 'string':
                raise AssertionError('Product ID OpenAPI is not a string')
            checks.append('deployed OpenAPI and Knife4j documentation')

            request(f'/internal/v1/shops/{active_shop}/product-snapshot', 404)
            checks.append('Gateway internal-path isolation')

            _, out, _ = ssh.exec_command('docker pause roamly-cloud-merchant-1')
            out.channel.recv_exit_status()
            try:
                unavailable = request(f'/v1/shops/{active_shop}/voucher-products', 503)
                if unavailable['code'] != 'SHOP_SERVICE_UNAVAILABLE':
                    raise AssertionError('Merchant outage did not fail closed')
            finally:
                _, out, _ = ssh.exec_command('docker unpause roamly-cloud-merchant-1')
                out.channel.recv_exit_status()
            wait_healthy(ssh, 'roamly-cloud-merchant-1')
            if len(request(f'/v1/shops/{active_shop}/voucher-products')['data']) != 4:
                raise AssertionError('Product query did not recover after merchant resume')
            checks.append('merchant outage fail-closed and recovery')
        finally:
            with product.cursor() as cursor:
                ids = tuple(product_ids)
                cursor.execute('DELETE FROM voucher_product_multi_use_rule WHERE product_id IN %s', (ids,))
                cursor.execute('DELETE FROM voucher_product_discount_rule WHERE product_id IN %s', (ids,))
                cursor.execute('DELETE FROM voucher_product_cash_rule WHERE product_id IN %s', (ids,))
                cursor.execute('DELETE FROM voucher_product_tag WHERE product_id IN %s', (ids,))
                cursor.execute('DELETE FROM voucher_product_detail WHERE product_id IN %s', (ids,))
                cursor.execute('DELETE FROM voucher_package_item WHERE product_id IN %s', (ids,))
                cursor.execute('DELETE FROM voucher_product WHERE id IN %s', (ids,))
            with merchant.cursor() as cursor:
                cursor.execute('DELETE FROM shop WHERE id IN %s', ((active_shop, inactive_shop),))
            product.close()
            merchant.close()
    checks.append('cross-database fixtures cleaned')
    return {'checks': checks, 'openapi': openapi}
