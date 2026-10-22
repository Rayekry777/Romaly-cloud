"""Verify merchant voucher-product reads through Gateway and three service-owned databases."""
from datetime import datetime, timedelta
import json
import time
import urllib.error
import urllib.request

import pymysql

from remote import HOST, REMOTE_ROOT
from vm_tunnel import container_ip, forward


def request(method, path, body=None, token=None, expected=200, timeout=20):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    payload = None if body is None else json.dumps(body).encode()
    value = urllib.request.Request(
        f'http://{HOST}:18080/api{path}', data=payload, headers=headers, method=method)
    try:
        response = urllib.request.urlopen(value, timeout=timeout)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        status = response.status
    if status != expected:
        raise AssertionError(f'{method} {path}: expected {expected}, got {status}')
    return json.loads(raw) if raw else None


def register(phone):
    request('POST', '/v1/merchant/auth/sms-codes',
            {'phone': phone, 'scene': 'REGISTRATION'}, expected=204)
    session = request('POST', '/v1/merchant/auth/registrations', {
        'phone': phone, 'code': '123456', 'password': 'Roamly123',
        'confirmPassword': 'Roamly123'})['data']
    current = request('GET', '/v1/merchant/auth/me', token=session['accessToken'])['data']
    return int(current['id']), session['accessToken']


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=120)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1200:] or 'Remote merchant-product check failed')
    return value


def verify(ssh):
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    suffix = str(time.time_ns())[-8:]
    fixture = 8_300_000_000 + int(suffix)
    shops = (fixture, fixture + 1)
    products = (fixture + 10, fixture + 11, fixture + 12, fixture + 13)
    media = (fixture + 20, fixture + 21, fixture + 22)
    accounts = {}
    checks = []
    openapi = None
    platform_openapi = None

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-product-1'), 8080) as product_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080) as platform_port:
        merchant_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_merchant',
            password=core['MERCHANT_DB_PASSWORD'], database='roamly_merchant', autocommit=True)
        product_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_product',
            password=core['PRODUCT_DB_PASSWORD'], database='roamly_product', autocommit=True)
        platform_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_platform',
            password=core['PLATFORM_DB_PASSWORD'], database='roamly_platform', autocommit=True)
        try:
            for name, prefix in {'tenant': '130', 'manager': '131', 'verifier': '132',
                                 'inactive': '133'}.items():
                accounts[name] = register(prefix + suffix)
            with merchant_db.cursor() as cursor:
                shop_sql = '''INSERT INTO shop(id,name,type_id,city_code,images,address,x,y,sold,comments,score,
                    status,source_application_id,business_hours_json,activated_at)
                    VALUES(%s,%s,1,'330100','/shop.png','商品管理测试路',120.1,30.2,0,0,49,
                    'ACTIVE',%s,'[]',CURRENT_TIMESTAMP)'''
                cursor.execute(shop_sql, (shops[0], '商户商品测试门店', fixture + 100))
                cursor.execute(shop_sql, (shops[1], '其他商户测试门店', fixture + 101))
                for name, role, status, shop in (
                        ('tenant', 'TENANT', 'ACTIVE', shops[0]),
                        ('manager', 'MANAGER', 'ACTIVE', shops[0]),
                        ('verifier', 'VERIFIER', 'ACTIVE', shops[0]),
                        ('inactive', 'TENANT', 'DISABLED', shops[0])):
                    cursor.execute('''UPDATE merchant_account SET role=%s,status=%s,shop_id=%s,
                        disabled_source=IF(%s='DISABLED','ACCOUNT_GOVERNANCE',NULL),
                        disabled_reason=IF(%s='DISABLED','验收停用账号',NULL),
                        disabled_at=IF(%s='DISABLED',CURRENT_TIMESTAMP,NULL),version=version+1
                        WHERE id=%s''', (role, status, shop, status, status, status, accounts[name][0]))

            now = datetime.now()
            with product_db.cursor() as cursor:
                sql = '''INSERT INTO voucher_product(id,shop_id,product_type,title,sub_title,cover_media_id,
                    detail_media_ids_json,price_amount,market_amount,merchant_subsidy_amount,
                    platform_discount_amount,total_stock,available_stock,sold_count,purchase_limit,
                    sale_begin_time,sale_end_time,validity_type,valid_days,usage_rules_json,
                    excluded_dates_json,reservation_required,reservation_notice,stackable,
                    refund_anytime,refund_expired,review_status,sale_status,version,create_time,update_time)
                    VALUES(%s,%s,%s,%s,'商户只读副标题',%s,%s,3900,5000,300,200,20,15,5,2,
                    %s,%s,'DAYS_AFTER_PURCHASE',30,%s,'["2026-10-01"]',1,'提前一天预约',0,
                    1,0,%s,%s,3,%s,%s)'''
                cursor.execute(sql, (products[0], shops[0], 'PACKAGE', '秋季双人套餐', media[0],
                    json.dumps([media[2], media[1]]), now - timedelta(days=1), now + timedelta(days=7),
                    '[{"dayOfWeek":"MONDAY","closed":false,"periods":[]}]', 'APPROVED',
                    'ON_SALE', now - timedelta(days=2), now - timedelta(minutes=1)))
                cursor.execute(sql, (products[1], shops[0], 'CASH', '秋季代金券', None, '[]',
                    now - timedelta(days=1), now + timedelta(days=7), '[]', 'PENDING', 'OFF_SALE',
                    now - timedelta(days=2), now - timedelta(minutes=2)))
                cursor.execute(sql, (products[2], shops[0], 'DISCOUNT', '春季折扣券', None, '[]',
                    now - timedelta(days=1), now + timedelta(days=7), '[]', 'DRAFT', None,
                    now - timedelta(days=2), now - timedelta(minutes=3)))
                cursor.execute(sql, (products[3], shops[1], 'MULTI_USE', '其他门店次卡', None, '[]',
                    now - timedelta(days=1), now + timedelta(days=7), '[]', 'APPROVED', 'ON_SALE',
                    now - timedelta(days=2), now - timedelta(minutes=4)))
                cursor.execute('''INSERT INTO voucher_package_item(product_id,name,quantity,unit,
                    unit_price_amount,sort_order) VALUES(%s,'双人套餐',1,'份',5000,1)''', (products[0],))
                cursor.execute('''INSERT INTO voucher_product_detail(product_id,section_type,title,content,
                    sort_order) VALUES(%s,'NOTICE','购买须知','请预约使用',1)''', (products[0],))
                cursor.execute('''INSERT INTO voucher_product_tag(product_id,text,icon_key,color_token,
                    sort_order) VALUES(%s,'热门','hot','red',1)''', (products[0],))
            with platform_db.cursor() as cursor:
                sql = '''INSERT INTO business_media_asset(id,uploader_merchant_account_id,purpose,status,
                    bucket_name,object_key,original_filename,mime_type,byte_size,width,height,
                    owner_type,owner_id,sort_order,bound_at)
                    VALUES(%s,%s,%s,'BOUND','roamly-business',%s,%s,'image/png',16,320,320,
                    'VOUCHER_PRODUCT',%s,%s,NOW(6))'''
                cursor.execute(sql, (media[0], accounts['tenant'][0], 'VOUCHER_COVER',
                    f'voucher/cover/{media[0]}.png', '封面.png', products[0], 0))
                cursor.execute(sql, (media[1], accounts['tenant'][0], 'VOUCHER_DETAIL',
                    f'voucher/detail/{media[1]}.png', '详情一.png', products[0], 1))
                cursor.execute(sql, (media[2], accounts['tenant'][0], 'VOUCHER_DETAIL',
                    f'voucher/detail/{media[2]}.png', '详情二.png', products[0], 2))

            unauth = request('GET', '/v1/merchant/voucher-products', expected=401)
            verifier = request('GET', '/v1/merchant/voucher-products',
                               token=accounts['verifier'][1], expected=403)
            inactive = request('GET', '/v1/merchant/voucher-products',
                               token=accounts['inactive'][1], expected=403)
            if unauth['code'] != 'UNAUTHORIZED' or verifier['code'] != 'MERCHANT_FORBIDDEN' \
                    or inactive['code'] != 'MERCHANT_ACTIVATION_REQUIRED':
                raise AssertionError('Merchant authorization result differs')
            checks.append('missing, verifier and inactive merchant authorization')

            tenant = accounts['tenant'][1]
            manager = accounts['manager'][1]
            listing = request('GET', '/v1/merchant/voucher-products?page=1&size=2', token=tenant)['data']
            if [item['id'] for item in listing['items']] != [str(products[0]), str(products[1])] \
                    or listing['total'] != 3 or listing['page'] != 1 or listing['size'] != 2:
                raise AssertionError('Merchant product ordering or pagination differs')
            manager_list = request('GET', '/v1/merchant/voucher-products?reviewStatus=APPROVED',
                                   token=manager)['data']
            if [item['id'] for item in manager_list['items']] != [str(products[0])]:
                raise AssertionError('Manager access or review filter differs')
            filtered = request('GET', '/v1/merchant/voucher-products?productType=CASH&keyword=%E7%A7%8B%E5%AD%A3',
                               token=tenant)['data']
            if [item['id'] for item in filtered['items']] != [str(products[1])]:
                raise AssertionError('Product type or keyword filter differs')
            checks.append('tenant/manager list, filters, ordering and pagination')

            for path in ('?reviewStatus=UNKNOWN', '?productType=UNKNOWN', '?page=0', '?size=101'):
                request('GET', '/v1/merchant/voucher-products' + path, token=tenant, expected=400)
            checks.append('enum and pagination validation')

            detail = request('GET', f'/v1/merchant/voucher-products/{products[0]}', token=tenant)['data']
            if detail['id'] != str(products[0]) or detail['shopId'] != str(shops[0]) \
                    or detail['packageItems'][0]['name'] != '双人套餐' \
                    or detail['details'][0]['sectionType'] != 'NOTICE' \
                    or detail['tags'][0]['text'] != '热门' \
                    or detail['coverMedia']['id'] != str(media[0]) \
                    or [item['id'] for item in detail['detailMedia']] != [str(media[2]), str(media[1])] \
                    or detail['detailMediaIds'] != [str(media[2]), str(media[1])]:
                raise AssertionError('Complete merchant product or ordered media differs')
            if detail['priceAmount'] != 3900 or detail['merchantSubsidyAmount'] != 300 \
                    or detail['platformDiscountAmount'] != 200 or detail['version'] != 3:
                raise AssertionError('Product amount or version facts differ')
            checks.append('complete product facts, string IDs and ordered media summaries')

            hidden = request('GET', f'/v1/merchant/voucher-products/{products[3]}',
                             token=tenant, expected=404)
            missing = request('GET', '/v1/merchant/voucher-products/8999999999',
                              token=tenant, expected=404)
            invalid = request('GET', '/v1/merchant/voucher-products/not-a-number',
                              token=tenant, expected=400)
            if hidden['code'] != 'VOUCHER_PRODUCT_NOT_FOUND' \
                    or missing['code'] != 'VOUCHER_PRODUCT_NOT_FOUND' or invalid['code'] != 'INVALID_ID':
                raise AssertionError('Cross-shop, missing or invalid ID behavior differs')
            checks.append('cross-shop hiding, missing and invalid product IDs')

            request('GET', f'/internal/v1/business-media/voucher-products/{products[0]}/summaries',
                    expected=404)
            checks.append('Gateway internal summary isolation')

            with urllib.request.urlopen(f'http://127.0.0.1:{product_port}/v3/api-docs', timeout=20) as response:
                openapi = json.loads(response.read())
            with urllib.request.urlopen(f'http://127.0.0.1:{platform_port}/v3/api-docs', timeout=20) as response:
                platform_openapi = json.loads(response.read())
            expected = {
                '/v1/merchant/voucher-products': 'listMerchantVoucherProducts',
                '/v1/merchant/voucher-products/{productId}': 'getMerchantVoucherProduct'}
            for path, operation_id in expected.items():
                operation = openapi['paths'][path]['get']
                if operation['operationId'] != operation_id \
                        or operation.get('security') != [{'BearerAuth': []}]:
                    raise AssertionError('Merchant product OpenAPI security or operation differs')
                for status in ('400', '401', '403', '500', '503'):
                    if status not in operation['responses']:
                        raise AssertionError('Merchant product OpenAPI response differs')
            summary_path = '/internal/v1/business-media/voucher-products/{productId}/summaries'
            if summary_path not in platform_openapi['paths']:
                raise AssertionError('Platform product summary OpenAPI missing')
            checks.append('deployed product/platform OpenAPI and Bearer security')

            capture(ssh, 'docker pause roamly-cloud-merchant-1')
            try:
                failure = request('GET', '/v1/merchant/voucher-products',
                                  token=tenant, expected=503, timeout=30)
                if failure['code'] != 'MERCHANT_AUTH_SERVICE_UNAVAILABLE':
                    raise AssertionError('Merchant outage did not fail closed')
            finally:
                capture(ssh, 'docker unpause roamly-cloud-merchant-1')
            time.sleep(2)
            request('GET', '/v1/merchant/voucher-products', token=tenant)
            checks.append('merchant outage fail-closed and recovery')

            capture(ssh, 'docker pause roamly-cloud-platform-1')
            try:
                failure = request('GET', f'/v1/merchant/voucher-products/{products[0]}',
                                  token=tenant, expected=503, timeout=30)
                if failure['code'] != 'PRODUCT_MEDIA_SERVICE_UNAVAILABLE':
                    raise AssertionError('Platform outage did not fail closed')
            finally:
                capture(ssh, 'docker unpause roamly-cloud-platform-1')
            time.sleep(2)
            request('GET', f'/v1/merchant/voucher-products/{products[0]}', token=tenant)
            checks.append('platform outage fail-closed and recovery')

            with product_db.cursor() as cursor:
                cursor.execute('SELECT version,success FROM flyway_schema_history ORDER BY installed_rank')
                if [(str(version), bool(success)) for version, success in cursor.fetchall()] \
                        != [('1', True), ('2', True)]:
                    raise AssertionError('Product Flyway history differs')
            checks.append('product Flyway V1/V2 unchanged')
        finally:
            for _, token in accounts.values():
                try:
                    request('POST', '/v1/merchant/auth/logout', token=token, expected=204)
                except Exception:
                    pass
            with platform_db.cursor() as cursor:
                cursor.execute('DELETE FROM business_media_asset WHERE id IN %s', (media,))
            with product_db.cursor() as cursor:
                cursor.execute('DELETE FROM voucher_product_tag WHERE product_id IN %s', (products,))
                cursor.execute('DELETE FROM voucher_product_detail WHERE product_id IN %s', (products,))
                cursor.execute('DELETE FROM voucher_package_item WHERE product_id IN %s', (products,))
                cursor.execute('DELETE FROM voucher_product WHERE id IN %s', (products,))
            with merchant_db.cursor() as cursor:
                if accounts:
                    cursor.execute('DELETE FROM merchant_account WHERE id IN %s',
                                   (tuple(value[0] for value in accounts.values()),))
                cursor.execute('DELETE FROM shop WHERE id IN %s', (shops,))
            merchant_db.close()
            product_db.close()
            platform_db.close()
    checks.append('merchant, product and platform fixtures cleaned')
    return {'checks': checks, 'openapi': openapi, 'platformOpenapi': platform_openapi}
