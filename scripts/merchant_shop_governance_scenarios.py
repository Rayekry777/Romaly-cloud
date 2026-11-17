"""管理端门店治理场景；证据不保存Token、手机号、密码或幂等键。"""
import json
import secrets
from urllib.parse import urlencode


PASSWORD = 'Roamly123'
PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'


def exercise(request, database, reviewer_username='reviewer.demo',
             finance_username='finance.demo', admin_password=PASSWORD,
             audit_database=None):
    audit_database = audit_database or database
    cases = []

    def record(name, method, path, expected=200, token=None, body=None, headers=None):
        value = request(method, path, body=body, token=token, expected=expected, headers=headers)
        entry = {'name': name, 'status': expected}
        if isinstance(value, dict):
            entry['code'] = value.get('code')
        cases.append(entry)
        return value

    suffix = f'{secrets.randbelow(100_000_000):08d}'
    source_application_id = 9_000_000_000 + secrets.randbelow(900_000_000)
    days = ('MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY', 'SUNDAY')
    hours = json.dumps([
        {'dayOfWeek': day, 'closed': day == 'SUNDAY',
         'periods': [] if day == 'SUNDAY' else [{'open': '09:00', 'close': '21:00'}]}
        for day in days
    ], ensure_ascii=False, separators=(',', ':'))
    phones = [prefix + suffix for prefix in ('131', '132', '133', '134', '135')]
    with database.cursor() as cursor:
        cursor.execute("""
            INSERT INTO shop(name,type_id,city_code,district_code,images,area,address,x,y,
                             avg_price,sold,comments,score,open_hours,status,source_application_id,
                             business_hours_json,activated_at,version)
            VALUES(%s,101,'330100','330106','','治理商圈','治理测试地址',120.100000,30.200000,
                   80,12,3,45,'09:00-21:00','ACTIVE',%s,%s,CURRENT_TIMESTAMP,0)
            """, ('治理基线门店' + suffix, source_application_id, hours))
        shop_id = cursor.lastrowid
        accounts = [
            (phones[0], '治理租户' + suffix, 'TENANT', 'ACTIVE', None, None),
            (phones[1], '治理店长' + suffix, 'MANAGER', 'ACTIVE', None, None),
            (phones[2], '治理核销员' + suffix, 'VERIFIER', 'ACTIVE', None, None),
            (phones[3], '员工治理停用' + suffix, 'MANAGER', 'DISABLED', 'STAFF_MANAGEMENT', '员工治理停用'),
            (phones[4], '账号治理停用' + suffix, 'VERIFIER', 'DISABLED', 'ACCOUNT_GOVERNANCE', '账号治理停用')
        ]
        ids = []
        for phone, nickname, role, status, disabled_source, disabled_reason in accounts:
            cursor.execute("""
                INSERT INTO merchant_account(phone,password_hash,nickname,role,status,shop_id,
                                             disabled_source,disabled_reason,disabled_at,version)
                VALUES(%s,%s,%s,%s,%s,%s,%s,%s,
                       CASE WHEN %s IS NULL THEN NULL ELSE CURRENT_TIMESTAMP END,0)
                """, (phone, PASSWORD_HASH, nickname, role, status, shop_id,
                      disabled_source, disabled_reason, disabled_source))
            ids.append(cursor.lastrowid)

    record('unauthenticated-list', 'GET', '/v1/admin/shops', 401)
    finance = request('POST', '/v1/admin/auth/login', {
        'username': finance_username, 'password': admin_password})['data']['token']
    forbidden = record('finance-forbidden', 'GET', '/v1/admin/shops', 403, finance)
    assert forbidden['code'] == 'ADMIN_FORBIDDEN'
    reviewer = request('POST', '/v1/admin/auth/login', {
        'username': reviewer_username, 'password': admin_password})['data']['token']

    invalid_status = record('invalid-status', 'GET', '/v1/admin/shops?status=ENABLED', 400, reviewer)
    assert invalid_status['code'] == 'INVALID_PARAMETER'
    invalid_page = record('invalid-page', 'GET', '/v1/admin/shops?page=0', 400, reviewer)
    assert invalid_page['code'] == 'VALIDATION_FAILED'
    invalid_type = record('invalid-shop-type-id', 'GET', '/v1/admin/shops?shopTypeId=invalid', 400, reviewer)
    assert invalid_type['code'] == 'INVALID_ID'

    query = urlencode({'status': 'ACTIVE', 'cityCode': '330100', 'shopTypeId': '1',
                       'keyword': suffix, 'page': 1, 'size': 20})
    listing = record('filtered-list', 'GET', '/v1/admin/shops?' + query, token=reviewer)
    items = [item for item in listing['data']['items'] if item['id'] == str(shop_id)]
    assert len(items) == 1
    item = items[0]
    assert item['status'] == 'ACTIVE' and item['shopTypeId'] == '101'
    assert item['shopTypeName'] == '美食 / 餐厅正餐' and item['cityName'] == '杭州'
    assert item['tenantPhoneMasked'] == phones[0][:3] + '****' + phones[0][-4:]
    assert (item['accountTotal'], item['activeAccountCount'], item['disabledAccountCount']) == (5, 3, 2)
    cases[-1]['result'] = {
        'onlyFixture': True, 'stringIds': True, 'tenantPhoneMasked': True,
        'categoryPath': True, 'accountCounts': [5, 3, 2]
    }

    phone_query = urlencode({'keyword': phones[0], 'page': 1, 'size': 20})
    phone_listing = record('exact-tenant-phone-keyword', 'GET', '/v1/admin/shops?' + phone_query,
                           token=reviewer)
    assert [row['id'] for row in phone_listing['data']['items']] == [str(shop_id)]
    cases[-1]['matchedOnlyFixture'] = True

    invalid_detail = record('invalid-detail-id', 'GET', '/v1/admin/shops/not-a-number', 400, reviewer)
    assert invalid_detail['code'] == 'INVALID_ID'
    missing_detail = record('missing-detail', 'GET', '/v1/admin/shops/9223372036854775807', 404, reviewer)
    assert missing_detail['code'] == 'SHOP_NOT_FOUND'
    detail = record('detail', 'GET', f'/v1/admin/shops/{shop_id}', token=reviewer)
    data = detail['data']
    assert data['id'] == str(shop_id) and data['sourceApplicationId'] == str(source_application_id)
    assert data['status'] == 'ACTIVE' and data['tenantAccountId'] == str(ids[0])
    assert len(data['businessHours']) == 7 and data.get('statusCommandType') is None
    assert (data['accountTotal'], data['activeAccountCount'], data['disabledAccountCount']) == (5, 3, 2)
    cases[-1]['result'] = {
        'stringIds': True, 'businessDayCount': 7, 'tenantPhoneMasked': True,
        'governanceInitiallyEmpty': True, 'accountCounts': [5, 3, 2]
    }

    tenant_token = request('POST', '/v1/merchant/auth/password-sessions', {
        'phone': phones[0], 'password': PASSWORD})['data']['accessToken']
    manager_token = request('POST', '/v1/merchant/auth/password-sessions', {
        'phone': phones[1], 'password': PASSWORD})['data']['accessToken']
    suspension_path = f'/v1/admin/shops/{shop_id}/suspension'
    missing_key = record('suspension-missing-key', 'POST', suspension_path, 400, reviewer,
                         {'version': 0, 'reason': '例行安全检查'})
    assert missing_key['code'] == 'INVALID_PARAMETER'
    malformed_key = record('suspension-malformed-key', 'POST', suspension_path, 400, reviewer,
                           {'version': 0, 'reason': '例行安全检查'}, {'Idempotency-Key': 'short'})
    assert malformed_key['code'] == 'VALIDATION_FAILED'
    blank_reason = record('suspension-blank-reason', 'POST', suspension_path, 400, reviewer,
                          {'version': 0, 'reason': ' '}, {'Idempotency-Key': 'shop-suspend-0001'})
    assert blank_reason['code'] == 'VALIDATION_FAILED'
    stale = record('suspension-stale-version', 'POST', suspension_path, 409, reviewer,
                   {'version': 1, 'reason': '例行安全检查'}, {'Idempotency-Key': 'shop-suspend-stale'})
    assert stale['code'] == 'SHOP_VERSION_CONFLICT'

    suspended = record('suspension', 'POST', suspension_path, token=reviewer,
                       body={'version': 0, 'reason': ' 例行安全检查 '},
                       headers={'Idempotency-Key': 'shop-suspend-0001'})
    suspended_data = suspended['data']
    assert suspended_data['status'] == 'SUSPENDED' and suspended_data['version'] == 1
    assert suspended_data['reason'] == '例行安全检查' and suspended_data['affectedAccountCount'] == 3
    cases[-1]['result'] = {'status': 'SUSPENDED', 'versionAdvanced': True,
                           'reasonTrimmed': True, 'affectedAccountCount': 3}
    assert record('suspension-invalidates-tenant-session', 'GET', '/v1/merchant/auth/me',
                  401, tenant_token)['code'] == 'UNAUTHORIZED'
    assert record('suspension-invalidates-manager-session', 'GET', '/v1/merchant/auth/me',
                  401, manager_token)['code'] == 'UNAUTHORIZED'
    replay = record('suspension-replay', 'POST', suspension_path, token=reviewer,
                    body={'version': 0, 'reason': '例行安全检查'},
                    headers={'Idempotency-Key': 'shop-suspend-0001'})
    assert replay['data'] == suspended_data
    cases[-1]['sameResult'] = True
    changed = record('suspension-same-key-changed-reason', 'POST', suspension_path, 409, reviewer,
                     {'version': 0, 'reason': '改变原因'}, {'Idempotency-Key': 'shop-suspend-0001'})
    assert changed['code'] == 'SHOP_GOVERNANCE_IDEMPOTENCY_CONFLICT'

    with database.cursor() as cursor:
        cursor.execute("SELECT status,version,suspension_reason,status_command_type FROM shop WHERE id=%s",
                       (shop_id,))
        assert cursor.fetchone() == ('SUSPENDED', 1, '例行安全检查', 'SUSPENSION')
        cursor.execute("""
            SELECT disabled_source,COUNT(*) FROM merchant_account WHERE shop_id=%s AND status='DISABLED'
            GROUP BY disabled_source ORDER BY disabled_source
            """, (shop_id,))
        assert cursor.fetchall() == (('ACCOUNT_GOVERNANCE', 1), ('SHOP_SUSPENSION', 3),
                                     ('STAFF_MANAGEMENT', 1))
    cases.append({'name': 'suspension-database-facts', 'status': 200,
                  'shopAndAccountsAtomic': True, 'selectiveDisablement': True})

    activation_path = f'/v1/admin/shops/{shop_id}/activation'
    stale_activation = record('activation-stale-version', 'POST', activation_path, 409, reviewer,
                              {'version': 0, 'reason': '复核完成'},
                              {'Idempotency-Key': 'shop-activate-stale'})
    assert stale_activation['code'] == 'SHOP_VERSION_CONFLICT'
    activated = record('activation', 'POST', activation_path, token=reviewer,
                       body={'version': 1, 'reason': ' 复核完成 '},
                       headers={'Idempotency-Key': 'shop-activate-0001'})
    activated_data = activated['data']
    assert activated_data['status'] == 'ACTIVE' and activated_data['version'] == 2
    assert activated_data['reason'] == '复核完成' and activated_data['affectedAccountCount'] == 3
    cases[-1]['result'] = {'status': 'ACTIVE', 'versionAdvanced': True,
                           'reasonTrimmed': True, 'affectedAccountCount': 3}
    activation_replay = record('activation-replay', 'POST', activation_path, token=reviewer,
                               body={'version': 1, 'reason': '复核完成'},
                               headers={'Idempotency-Key': 'shop-activate-0001'})
    assert activation_replay['data'] == activated_data
    cases[-1]['sameResult'] = True
    opposite = record('activation-key-reused-for-suspension', 'POST', suspension_path, 409, reviewer,
                      {'version': 1, 'reason': '复核完成'},
                      {'Idempotency-Key': 'shop-activate-0001'})
    assert opposite['code'] == 'SHOP_GOVERNANCE_IDEMPOTENCY_CONFLICT'

    tenant_after = request('POST', '/v1/merchant/auth/password-sessions', {
        'phone': phones[0], 'password': PASSWORD})['data']['accessToken']
    manager_after = request('POST', '/v1/merchant/auth/password-sessions', {
        'phone': phones[1], 'password': PASSWORD})['data']['accessToken']
    assert record('activation-restores-tenant-access', 'GET', '/v1/merchant/auth/me',
                  token=tenant_after)['data']['status'] == 'ACTIVE'
    assert record('activation-restores-manager-access', 'GET', '/v1/merchant/auth/me',
                  token=manager_after)['data']['status'] == 'ACTIVE'

    with database.cursor() as cursor:
        cursor.execute("""
            SELECT status,version,suspended_at,suspension_reason,status_command_type
            FROM shop WHERE id=%s
            """, (shop_id,))
        assert cursor.fetchone() == ('ACTIVE', 2, None, None, 'ACTIVATION')
        cursor.execute("""
            SELECT status,disabled_source,COUNT(*) FROM merchant_account WHERE shop_id=%s
            GROUP BY status,disabled_source ORDER BY status,disabled_source
            """, (shop_id,))
        assert cursor.fetchall() == (('ACTIVE', None, 3), ('DISABLED', 'ACCOUNT_GOVERNANCE', 1),
                                     ('DISABLED', 'STAFF_MANAGEMENT', 1))
    with audit_database.cursor() as cursor:
        cursor.execute("""
            SELECT action,COUNT(*) FROM operation_audit_log
            WHERE object_type='SHOP' AND object_id=%s
              AND action IN ('SHOP_SUSPENDED','SHOP_ACTIVATED')
            GROUP BY action ORDER BY action
            """, (str(shop_id),))
        assert cursor.fetchall() == (('SHOP_ACTIVATED', 1), ('SHOP_SUSPENDED', 1))
    cases.append({'name': 'activation-database-facts', 'status': 200,
                  'shopAndAccountsAtomic': True, 'onlyShopSuspensionAccountsRestored': True,
                  'auditFacts': 2})
    return cases
