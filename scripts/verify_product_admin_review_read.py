"""Verify administrator voucher-review reads through the real VM Gateway and owned databases."""
from datetime import datetime, timedelta
import json
import secrets
import time
import urllib.error
import urllib.parse
import urllib.request

import pymysql

from remote import HOST, REMOTE_ROOT
from vm_tunnel import container_ip, forward


PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'


def request(method, path, body=None, token=None, expected=200, timeout=25):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    call = urllib.request.Request(
        f'http://{HOST}:18080/api{path}',
        data=None if body is None else json.dumps(body).encode(), headers=headers, method=method)
    try:
        response = urllib.request.urlopen(call, timeout=timeout)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw, status = response.read(), response.status
    value = json.loads(raw) if raw else None
    if status != expected:
        code = value.get('code') if isinstance(value, dict) else None
        raise AssertionError(f'{method} {path}: expected {expected}, got {status} ({code})')
    return value


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=150)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1200:] or 'Remote review-read check failed')
    return value


def verify(ssh):
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        environment = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    suffix = secrets.token_hex(4)
    base = 9_120_000_000 + secrets.randbelow(10_000_000)
    shop_ids = (base, base + 1)
    account_ids = (base + 10, base + 11)
    product_ids = tuple(base + 100 + value for value in range(6))
    media_ids = (base + 200, base + 201, base + 202)
    admin_ids = []
    tokens = {}
    checks = []
    product_openapi = merchant_openapi = None
    paused = set()

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-product-1'), 8080) as product_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-merchant-1'), 8080) as merchant_port:
        identity_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_identity',
            password=environment['IDENTITY_DB_PASSWORD'], database='roamly_identity', autocommit=True)
        merchant_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_merchant',
            password=environment['MERCHANT_DB_PASSWORD'], database='roamly_merchant', autocommit=True)
        product_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_product',
            password=environment['PRODUCT_DB_PASSWORD'], database='roamly_product', autocommit=True)
        platform_db = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_platform',
            password=environment['PLATFORM_DB_PASSWORD'], database='roamly_platform', autocommit=True)
        try:
            names = {'reviewer': 'review-read-' + suffix, 'finance': 'review-fin-' + suffix}
            with identity_db.cursor() as cursor:
                for key, role in (('reviewer', 'MERCHANT_REVIEWER'), ('finance', 'FINANCE')):
                    cursor.execute('''INSERT INTO admin_user(username,password_hash,display_name,role,status,
                        force_password_change,version) VALUES(%s,%s,%s,%s,'ACTIVE',0,0)''',
                        (names[key], PASSWORD_HASH, '审核查询' + key, role))
                    admin_ids.append(cursor.lastrowid)
            tokens = {key: request('POST', '/v1/admin/auth/login',
                {'username': name, 'password': 'Roamly123'})['data']['token']
                for key, name in names.items()}

            now = datetime.now()
            with merchant_db.cursor() as cursor:
                shop_sql = '''INSERT INTO shop(id,name,type_id,city_code,images,address,x,y,sold,comments,
                    score,status,source_application_id,business_hours_json,activated_at,suspended_at,
                    suspension_reason,version)
                    VALUES(%s,%s,1,'330100',%s,%s,120.1,30.2,0,0,%s,%s,%s,'[]',NOW(6),%s,%s,0)'''
                cursor.execute(shop_sql, (shop_ids[0], '审核门店甲', '/one.png,/two.png',
                    '审核路1号', 49, 'ACTIVE', base + 1000, None, None))
                cursor.execute(shop_sql, (shop_ids[1], '审核门店乙', '/closed.png',
                    '审核路2号', 40, 'SUSPENDED', base + 1001, now, '验收停用'))
                account_sql = '''INSERT INTO merchant_account(id,phone,password_hash,nickname,role,status,
                    shop_id,version) VALUES(%s,%s,%s,%s,'TENANT','ACTIVE',%s,0)'''
                cursor.execute(account_sql, (account_ids[0], '15' + str(base)[-9:], PASSWORD_HASH,
                    '甲店主账号', shop_ids[0]))
                cursor.execute(account_sql, (account_ids[1], '16' + str(base)[-9:], PASSWORD_HASH,
                    '乙店主账号', shop_ids[1]))

            def add_product(index, shop, product_type, title, subtitle, review, sale, stock,
                            begin, end, submitted, cover=None, details='[]'):
                product_id = product_ids[index]
                with product_db.cursor() as cursor:
                    cursor.execute('''INSERT INTO voucher_product(id,shop_id,product_type,title,sub_title,
                        cover_media_id,detail_media_ids_json,price_amount,market_amount,
                        merchant_subsidy_amount,platform_discount_amount,face_value_amount,
                        minimum_spend_amount,total_use_count,total_stock,available_stock,sold_count,
                        purchase_limit,sale_begin_time,sale_end_time,validity_type,valid_days,
                        usage_rules_json,excluded_dates_json,reservation_required,reservation_notice,
                        stackable,refund_anytime,refund_expired,review_status,sale_status,submitted_at,
                        reviewed_at,version,create_time,update_time)
                        VALUES(%s,%s,%s,%s,%s,%s,%s,3900,5000,300,200,5000,5000,5,20,%s,0,2,
                        %s,%s,'DAYS_AFTER_PURCHASE',30,'[]','[]',0,NULL,0,1,0,%s,%s,%s,%s,3,%s,%s)''',
                        (product_id, shop, product_type, title, subtitle, cover, details, stock,
                         begin, end, review, sale, submitted,
                         submitted + timedelta(hours=1) if review != 'PENDING' else None,
                         submitted - timedelta(days=1), submitted))
                return product_id

            add_product(0, shop_ids[0], 'PACKAGE', '秋季双人套餐', '周末审核券', 'APPROVED',
                'ON_SALE', 10, now - timedelta(days=1), now + timedelta(days=7),
                now - timedelta(minutes=1), media_ids[0], json.dumps([media_ids[2], media_ids[1]]))
            add_product(1, shop_ids[0], 'CASH', '秋季代金券', '午市通用', 'PENDING', None,
                10, now - timedelta(days=1), now + timedelta(days=7), now - timedelta(minutes=2))
            add_product(2, shop_ids[0], 'DISCOUNT', '冬季折扣券', '秋季副标题命中', 'APPROVED',
                'ON_SALE', 0, now - timedelta(days=1), now + timedelta(days=7),
                now - timedelta(minutes=3))
            add_product(3, shop_ids[0], 'MULTI_USE', '未来次卡', '五次使用', 'APPROVED',
                'ON_SALE', 10, now + timedelta(days=1), now + timedelta(days=7),
                now - timedelta(minutes=4))
            add_product(4, shop_ids[1], 'CASH', '停用店代金券', '历史审核', 'APPROVED',
                'ON_SALE', 10, now - timedelta(days=1), now + timedelta(days=7),
                now - timedelta(minutes=5))
            add_product(5, shop_ids[0], 'CASH', '同时间高ID券', '稳定排序', 'PENDING', None,
                10, now - timedelta(days=1), now + timedelta(days=7), now - timedelta(minutes=2))
            with product_db.cursor() as cursor:
                cursor.execute('''INSERT INTO voucher_package_item(product_id,name,quantity,unit,
                    unit_price_amount,sort_order) VALUES(%s,'双人套餐',1,'份',5000,1)''', (product_ids[0],))
                cursor.execute('''INSERT INTO voucher_product_detail(product_id,section_type,title,
                    content,sort_order) VALUES(%s,'NOTICE','购买须知','请预约使用',1)''', (product_ids[0],))
                cursor.execute('''INSERT INTO voucher_product_tag(product_id,text,icon_key,color_token,
                    sort_order) VALUES(%s,'热门','hot','red',1)''', (product_ids[0],))
                cursor.execute('''INSERT INTO voucher_product_cash_rule(product_id,face_value_amount,
                    minimum_spend_amount,description) VALUES(%s,5000,5000,'基线应隐藏')''',
                    (product_ids[0],))
            with platform_db.cursor() as cursor:
                media_sql = '''INSERT INTO business_media_asset(id,uploader_merchant_account_id,purpose,
                    status,bucket_name,object_key,original_filename,mime_type,byte_size,width,height,
                    owner_type,owner_id,sort_order,bound_at)
                    VALUES(%s,%s,%s,'BOUND','roamly-business',%s,%s,'image/png',16,320,320,
                    'VOUCHER_PRODUCT',%s,%s,NOW(6))'''
                cursor.execute(media_sql, (media_ids[0], account_ids[0], 'VOUCHER_COVER',
                    f'voucher/{media_ids[0]}.png', '封面.png', product_ids[0], 0))
                cursor.execute(media_sql, (media_ids[1], account_ids[0], 'VOUCHER_DETAIL',
                    f'voucher/{media_ids[1]}.png', '详情一.png', product_ids[0], 1))
                cursor.execute(media_sql, (media_ids[2], account_ids[0], 'VOUCHER_DETAIL',
                    f'voucher/{media_ids[2]}.png', '详情二.png', product_ids[0], 2))

            if request('GET', '/v1/admin/voucher-reviews', expected=401)['code'] != 'UNAUTHORIZED':
                raise AssertionError('Unauthenticated review-list result differs')
            if request('GET', '/v1/admin/voucher-reviews', token=tokens['finance'],
                       expected=403)['code'] != 'ADMIN_FORBIDDEN':
                raise AssertionError('Review-list permission result differs')
            checks.append('administrator authentication and VOUCHER_REVIEW permission')

            reviewer = tokens['reviewer']
            listing = request('GET', '/v1/admin/voucher-reviews?page=1&size=3',
                              token=reviewer)['data']
            if [item['id'] for item in listing['items']] != [str(product_ids[0]),
                    str(product_ids[5]), str(product_ids[1])] or listing['total'] != 6:
                raise AssertionError('Review list ordering or pagination differs')
            if listing['items'][0]['merchantAccountId'] != str(account_ids[0]) \
                    or listing['items'][0]['merchantName'] != '甲店主账号':
                raise AssertionError('Review list merchant summary differs')
            checks.append('stable submitted-time and ID ordering with page metadata')

            queries = (
                ({'status': 'PENDING'}, {product_ids[1], product_ids[5]}),
                ({'productType': 'DISCOUNT'}, {product_ids[2]}),
                ({'shopId': str(shop_ids[1])}, {product_ids[4]}),
                ({'keyword': ' 秋季 '}, {product_ids[0], product_ids[1], product_ids[2]}))
            for query, expected_ids in queries:
                path = '/v1/admin/voucher-reviews?' + urllib.parse.urlencode(query)
                values = request('GET', path, token=reviewer)['data']['items']
                if {int(item['id']) for item in values} != expected_ids:
                    raise AssertionError(f'Review filter differs: {query}')
            checks.append('status, type, shop and title/subtitle keyword filters')

            expected_sale = {product_ids[0]: 'ON_SALE', product_ids[1]: None,
                product_ids[2]: 'SOLD_OUT', product_ids[3]: 'SCHEDULED', product_ids[4]: None}
            all_items = request('GET', '/v1/admin/voucher-reviews?size=100', token=reviewer)['data']['items']
            actual_sale = {int(item['id']): item.get('saleStatus') for item in all_items}
            if any(actual_sale.get(key) != value for key, value in expected_sale.items()):
                raise AssertionError('Effective sale-status calculation differs')
            checks.append('effective sale status uses review, shop, stock and sale time')

            for query in ('status=UNKNOWN', 'productType=UNKNOWN', 'page=0', 'size=101',
                          'shopId=not-a-number'):
                request('GET', '/v1/admin/voucher-reviews?' + query, token=reviewer, expected=400)
            checks.append('enum, ID and pagination validation')

            detail = request('GET', f'/v1/admin/voucher-reviews/{product_ids[0]}',
                             token=reviewer)['data']
            product = detail['product']
            if detail['shop']['id'] != str(shop_ids[0]) \
                    or detail['shop']['cover'] != '/one.png' \
                    or detail['merchantAccountId'] != str(account_ids[0]) \
                    or product['packageItems'][0]['name'] != '双人套餐' \
                    or product['details'][0]['sectionType'] != 'NOTICE' \
                    or product['tags'][0]['text'] != '热门' \
                    or product['coverMedia']['id'] != str(media_ids[0]) \
                    or [int(value['id']) for value in product['detailMedia']] != [media_ids[2], media_ids[1]]:
                raise AssertionError('Complete review detail differs')
            if product.get('cashRule') is not None or product.get('discountRule') is not None \
                    or product.get('multiUseRule') is not None:
                raise AssertionError('Baseline-null specialized review fields changed')
            checks.append('complete product, shop, tenant and ordered media detail')

            invalid = request('GET', '/v1/admin/voucher-reviews/not-a-number',
                              token=reviewer, expected=400)
            missing = request('GET', '/v1/admin/voucher-reviews/9223372036854775807',
                              token=reviewer, expected=404)
            if invalid['code'] != 'INVALID_ID' or missing['code'] != 'VOUCHER_PRODUCT_NOT_FOUND':
                raise AssertionError('Invalid or missing review detail differs')
            checks.append('invalid and missing product errors')

            with product_db.cursor() as cursor:
                cursor.execute('''SELECT id,version,review_status,sale_status,update_time
                    FROM voucher_product WHERE id IN %s ORDER BY id''', (product_ids,))
                product_before = cursor.fetchall()
            with merchant_db.cursor() as cursor:
                cursor.execute('SELECT id,status,version,update_time FROM shop WHERE id IN %s ORDER BY id',
                               (shop_ids,))
                merchant_before = cursor.fetchall()
            with platform_db.cursor() as cursor:
                cursor.execute('SELECT id,status,owner_id,sort_order FROM business_media_asset '
                               'WHERE id IN %s ORDER BY id', (media_ids,))
                media_before = cursor.fetchall()

            for service, path, code in (
                    ('identity', '/v1/admin/voucher-reviews', 'ADMIN_AUTH_SERVICE_UNAVAILABLE'),
                    ('merchant', '/v1/admin/voucher-reviews', 'SHOP_SERVICE_UNAVAILABLE'),
                    ('platform', f'/v1/admin/voucher-reviews/{product_ids[0]}',
                     'PRODUCT_MEDIA_SERVICE_UNAVAILABLE')):
                capture(ssh, f'docker pause roamly-cloud-{service}-1')
                paused.add(service)
                try:
                    result = request('GET', path, token=reviewer, expected=503, timeout=35)
                    if result['code'] != code:
                        raise AssertionError(f'{service} outage error differs')
                finally:
                    capture(ssh, f'docker unpause roamly-cloud-{service}-1')
                    paused.remove(service)
                time.sleep(2)
                request('GET', path, token=reviewer)
            checks.append('identity, merchant and platform outages fail closed and recover')

            with product_db.cursor() as cursor:
                cursor.execute('''SELECT id,version,review_status,sale_status,update_time
                    FROM voucher_product WHERE id IN %s ORDER BY id''', (product_ids,))
                if cursor.fetchall() != product_before:
                    raise AssertionError('Review GET changed product facts')
            with merchant_db.cursor() as cursor:
                cursor.execute('SELECT id,status,version,update_time FROM shop WHERE id IN %s ORDER BY id',
                               (shop_ids,))
                if cursor.fetchall() != merchant_before:
                    raise AssertionError('Review GET changed merchant facts')
            with platform_db.cursor() as cursor:
                cursor.execute('SELECT id,status,owner_id,sort_order FROM business_media_asset '
                               'WHERE id IN %s ORDER BY id', (media_ids,))
                if cursor.fetchall() != media_before:
                    raise AssertionError('Review GET changed media facts')
            checks.append('review GET operations leave product, merchant and media facts unchanged')

            with urllib.request.urlopen(f'http://127.0.0.1:{product_port}/v3/api-docs', timeout=20) as response:
                product_openapi = json.loads(response.read())
            with urllib.request.urlopen(f'http://127.0.0.1:{merchant_port}/v3/api-docs', timeout=20) as response:
                merchant_openapi = json.loads(response.read())
            for port in (product_port, merchant_port):
                with urllib.request.urlopen(f'http://127.0.0.1:{port}/doc.html', timeout=20) as response:
                    if response.status != 200 or b'knife4j' not in response.read().lower():
                        raise AssertionError('Knife4j document entry differs')
                try:
                    urllib.request.urlopen(f'http://127.0.0.1:{port}/swagger-ui.html', timeout=20)
                except urllib.error.HTTPError as error:
                    if error.status != 404:
                        raise
                else:
                    raise AssertionError('Non-target Swagger UI remains exposed')
            expected_operations = {
                '/v1/admin/voucher-reviews': 'listAdminVoucherReviews',
                '/v1/admin/voucher-reviews/{productId}': 'getAdminVoucherReview'}
            for path, operation_id in expected_operations.items():
                operation = product_openapi['paths'][path]['get']
                if operation['operationId'] != operation_id \
                        or operation.get('security') != [{'BearerAuth': []}]:
                    raise AssertionError('Review OpenAPI operation or security differs')
                required = ('200', '400', '401', '403', '503') if path.endswith('reviews') \
                    else ('200', '400', '401', '403', '404', '503')
                if any(status not in operation['responses'] for status in required):
                    raise AssertionError('Review OpenAPI responses differ')
            internal = merchant_openapi['paths'][
                '/internal/v1/shops/product-review-snapshots']['get']
            if internal['operationId'] != 'InternalShopController_productReviewSnapshots' \
                    or internal.get('security') != [{'ServiceIdentity': []}]:
                raise AssertionError('Merchant batch snapshot OpenAPI differs')
            request('GET', '/internal/v1/shops/product-review-snapshots?shopIds=1', expected=404)
            checks.append('actual OpenAPI, Knife4j UI, disabled Swagger UI and Gateway internal isolation')

            with product_db.cursor() as cursor:
                cursor.execute('SELECT version,success FROM flyway_schema_history ORDER BY installed_rank')
                if [(str(version), bool(success)) for version, success in cursor.fetchall()] \
                        != [('1', True), ('2', True)]:
                    raise AssertionError('Product Flyway history differs')
            with merchant_db.cursor() as cursor:
                cursor.execute('SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1')
                if cursor.fetchone()[0] != 4:
                    raise AssertionError('Merchant Flyway history differs')
            with platform_db.cursor() as cursor:
                cursor.execute('SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1')
                if cursor.fetchone()[0] != 6:
                    raise AssertionError('Platform Flyway history differs')
            checks.append('product V1/V2, merchant V4 and platform V6 unchanged')
        finally:
            for service in tuple(paused):
                try:
                    capture(ssh, f'docker unpause roamly-cloud-{service}-1')
                except Exception:
                    pass
            for token in tokens.values():
                try:
                    request('POST', '/v1/admin/auth/logout', token=token, expected=204)
                except Exception:
                    pass
            with platform_db.cursor() as cursor:
                cursor.execute('DELETE FROM business_media_asset WHERE id IN %s', (media_ids,))
            with product_db.cursor() as cursor:
                for table in ('voucher_product_cash_rule', 'voucher_product_multi_use_rule',
                              'voucher_product_discount_rule', 'voucher_product_tag',
                              'voucher_product_detail', 'voucher_package_item'):
                    cursor.execute(f'DELETE FROM {table} WHERE product_id IN %s', (product_ids,))
                cursor.execute('DELETE FROM voucher_product WHERE id IN %s', (product_ids,))
            with merchant_db.cursor() as cursor:
                cursor.execute('DELETE FROM merchant_account WHERE id IN %s', (account_ids,))
                cursor.execute('DELETE FROM shop WHERE id IN %s', (shop_ids,))
            with identity_db.cursor() as cursor:
                if admin_ids:
                    cursor.execute('DELETE FROM admin_user WHERE id IN %s', (tuple(admin_ids),))
            identity_db.close(); merchant_db.close(); product_db.close(); platform_db.close()
    checks.append('identity, merchant, product and platform fixtures cleaned')
    return {'checks': checks, 'productOpenapi': product_openapi,
            'merchantOpenapi': merchant_openapi, 'fixtureProducts': len(product_ids)}

