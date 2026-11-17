"""消费认证点评场景；证据不保存Token、手机号、密码或媒体对象内容。"""
import json
import secrets


PASSWORD = 'Roamly123'
PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'


def exercise(request, database, identity_database=None, trade_database=None, content_cleared=False):
    """Run one contract suite against a monolith database or isolated service databases."""
    identity_database = identity_database or database
    trade_database = trade_database or database
    cases = []

    def record(name, method, path, expected=200, token=None, body=None):
        value = request(method, path, body=body, token=token, expected=expected)
        entry = {'name': name, 'status': expected}
        if isinstance(value, dict):
            entry['code'] = value.get('code')
        cases.append(entry)
        return value

    suffix = f'{secrets.randbelow(100_000_000):08d}'
    source_application_id = 7_000_000_000 + int(suffix) * 2
    phones = ['136' + suffix, '137' + suffix, '138' + suffix]
    hours = json.dumps([], separators=(',', ':'))
    with database.cursor() as cursor:
        cursor.execute("""
            INSERT INTO shop(name,type_id,city_code,district_code,images,area,address,x,y,
                             avg_price,sold,comments,score,open_hours,status,source_application_id,business_hours_json,
                             activated_at,version)
            VALUES(%s,101,'330100','330106','','点评商圈','点评测试地址',120.100000,30.200000,
                   80,0,0,0,'09:00-21:00','ACTIVE',%s,%s,CURRENT_TIMESTAMP,0)
            """, ('点评基线门店' + suffix, source_application_id, hours))
        shop_id = cursor.lastrowid
        cursor.execute("""
            INSERT INTO shop(name,type_id,city_code,district_code,images,area,address,x,y,
                             avg_price,sold,comments,score,open_hours,status,source_application_id,business_hours_json,
                             suspended_at,suspension_reason,version)
            VALUES(%s,101,'330100','330106','','点评商圈','停用地址',120.100000,30.200000,
                   80,0,0,0,'09:00-21:00','SUSPENDED',%s,%s,CURRENT_TIMESTAMP,'基线停用',0)
            """, ('停用点评门店' + suffix, source_application_id + 1, hours))
        suspended_shop_id = cursor.lastrowid
    user_ids = []
    with identity_database.cursor() as cursor:
        for index, phone in enumerate(phones):
            cursor.execute("""INSERT INTO user(phone,password_hash,nick_name,icon)
                              VALUES(%s,%s,%s,'')""",
                           (phone, PASSWORD_HASH, f'点评用户{index}{suffix}'[:16]))
            user_ids.append(cursor.lastrowid)
    with trade_database.cursor() as cursor:
        for index, user_id in enumerate(user_ids[1:]):
            cursor.execute("""
                INSERT INTO user_voucher(user_id,order_id,sequence_no,product_id,shop_id,voucher_code,
                                         total_use_count,remaining_use_count,status,use_time)
                VALUES(%s,%s,1,3001,%s,%s,1,0,'USED',CURRENT_TIMESTAMP)
                """, (user_id, 8_000_000_000 + int(suffix) + index, shop_id,
                      f'REVIEW-{suffix}-{index}'))
        cursor.execute("""
            INSERT INTO user_voucher(user_id,order_id,sequence_no,product_id,shop_id,voucher_code,
                                     total_use_count,remaining_use_count,status,use_time)
            VALUES(%s,%s,1,3001,%s,%s,1,0,'USED',DATE_ADD(CURRENT_TIMESTAMP,INTERVAL 1 SECOND))
            """, (user_ids[1], 8_100_000_000 + int(suffix), shop_id, f'REVIEW-{suffix}-LATEST'))
        latest_voucher_id = cursor.lastrowid

    tokens = []
    for phone in phones:
        tokens.append(request('POST', '/v1/auth/password-sessions', {
            'phone': phone, 'password': PASSWORD})['data']['accessToken'])

    invalid_id = record('invalid-shop-id', 'GET', '/v1/shops/not-a-number/reviews', 400)
    assert invalid_id['code'] == 'INVALID_ID'
    missing = record('missing-shop', 'GET', '/v1/shops/9223372036854775807/reviews', 404)
    assert missing['code'] == 'SHOP_NOT_FOUND'
    suspended = record('suspended-shop-hidden', 'GET', f'/v1/shops/{suspended_shop_id}/reviews', 404)
    assert suspended['code'] == 'SHOP_NOT_FOUND'
    invalid_page = record('invalid-page', 'GET', f'/v1/shops/{shop_id}/reviews?page=0', 400)
    assert invalid_page['code'] == 'VALIDATION_FAILED'
    invalid_sort = record('invalid-sort', 'GET', f'/v1/shops/{shop_id}/reviews?sort=POPULAR', 400)
    assert invalid_sort['code'] == 'INVALID_ARGUMENT'
    empty = record('empty-public-list', 'GET', f'/v1/shops/{shop_id}/reviews')
    assert empty['data']['items'] == [] and empty['data']['total'] == 0

    unauthenticated = record('unauthenticated-create', 'POST', f'/v1/shops/{shop_id}/reviews', 401,
                             body={'score': 5, 'content': '很好', 'mediaIds': []})
    assert unauthenticated['code'] == 'UNAUTHORIZED'
    no_consumption = record('create-requires-redemption', 'POST', f'/v1/shops/{shop_id}/reviews', 403,
                            tokens[0], {'score': 5, 'content': '很好', 'mediaIds': []})
    assert no_consumption['code'] == 'REVIEW_REQUIRES_REDEEMED_VOUCHER'
    invalid_score = record('invalid-score', 'POST', f'/v1/shops/{shop_id}/reviews', 400,
                           tokens[1], {'score': 6, 'content': '很好', 'mediaIds': []})
    assert invalid_score['code'] == 'VALIDATION_FAILED'
    blank_content = record('blank-content', 'POST', f'/v1/shops/{shop_id}/reviews', 400,
                           tokens[1], {'score': 5, 'content': ' ', 'mediaIds': []})
    assert blank_content['code'] == 'VALIDATION_FAILED'
    duplicate_media = record('duplicate-media', 'POST', f'/v1/shops/{shop_id}/reviews', 400,
                             tokens[1], {'score': 5, 'content': '很好', 'mediaIds': ['1', '1']})
    assert duplicate_media['code'] == 'INVALID_ARGUMENT'

    first = record('create-first-review', 'POST', f'/v1/shops/{shop_id}/reviews', 201, tokens[1],
                   {'score': 5, 'content': '  服务很好  ', 'mediaIds': []})
    first_data = first['data']
    assert first_data['shopId'] == str(shop_id) and first_data['score'] == 5
    assert first_data['content'] == '服务很好' and first_data['verifiedConsumption'] is True
    assert first_data['editable'] is True and first_data['media'] == [] and first_data['status'] == 'NORMAL'
    cases[-1]['result'] = {'stringIds': True, 'contentTrimmed': True, 'verifiedConsumption': True,
                           'editable': True, 'status': 'NORMAL'}
    with database.cursor() as cursor:
        cursor.execute('SELECT verified_user_voucher_id FROM shop_review WHERE id=%s', (first_data['id'],))
        assert cursor.fetchone()[0] == latest_voucher_id
    duplicate = record('duplicate-review-conflict', 'POST', f'/v1/shops/{shop_id}/reviews', 409,
                       tokens[1], {'score': 4, 'content': '重复', 'mediaIds': []})
    assert duplicate['code'] == 'REVIEW_ALREADY_EXISTS'

    second = record('create-second-review', 'POST', f'/v1/shops/{shop_id}/reviews', 201, tokens[2],
                    {'score': 2, 'content': '一般', 'mediaIds': []})
    second_id = second['data']['id']
    latest = record('latest-list', 'GET', f'/v1/shops/{shop_id}/reviews?sort=LATEST')
    assert [item['id'] for item in latest['data']['items']] == [second_id, first_data['id']]
    assert all(item['editable'] is False for item in latest['data']['items'])
    cases[-1]['result'] = {'order': ['second', 'first'], 'publicEditableFalse': True}
    highest = record('highest-score-list', 'GET', f'/v1/shops/{shop_id}/reviews?sort=HIGHEST_SCORE',
                     token=tokens[1])
    assert [item['id'] for item in highest['data']['items']] == [first_data['id'], second_id]
    assert highest['data']['items'][0]['editable'] is True
    cases[-1]['result'] = {'order': ['score5', 'score2'], 'ownerEditable': True}

    no_review_update = record('update-missing-review', 'PUT', f'/v1/shops/{shop_id}/reviews/me', 404,
                              tokens[0], {'score': 3, 'content': '不存在', 'mediaIds': []})
    assert no_review_update['code'] == 'REVIEW_NOT_FOUND'
    updated = record('update-review', 'PUT', f'/v1/shops/{shop_id}/reviews/me', token=tokens[1],
                     body={'score': 3, 'content': '  修改后  ', 'mediaIds': []})
    assert updated['data']['id'] == first_data['id'] and updated['data']['score'] == 3
    assert updated['data']['content'] == '修改后' and updated['data']['verifiedConsumption'] is True
    cases[-1]['result'] = {'sameId': True, 'contentTrimmed': True, 'score': 3}
    with database.cursor() as cursor:
        cursor.execute('SELECT comments,score FROM shop WHERE id=%s', (shop_id,))
        assert cursor.fetchone() == (2, 25)
    cases.append({'name': 'aggregate-after-update', 'status': 200, 'comments': 2, 'scoreTenths': 25})

    record('delete-missing-idempotent', 'DELETE', f'/v1/shops/{shop_id}/reviews/me', 204, tokens[0])
    record('delete-review', 'DELETE', f'/v1/shops/{shop_id}/reviews/me', 204, tokens[1])
    record('delete-review-replay', 'DELETE', f'/v1/shops/{shop_id}/reviews/me', 204, tokens[1])
    recreate = record('deleted-review-cannot-recreate', 'POST', f'/v1/shops/{shop_id}/reviews', 409,
                      tokens[1], {'score': 5, 'content': '重新点评', 'mediaIds': []})
    assert recreate['code'] == 'REVIEW_ALREADY_EXISTS'
    with database.cursor() as cursor:
        cursor.execute('SELECT status,content FROM shop_review WHERE id=%s', (first_data['id'],))
        # 单体保留正文；微服务按既定删除语义显式清空。
        expected_content = None if content_cleared else '修改后'
        assert cursor.fetchone() == (2, expected_content)
        cursor.execute('SELECT comments,score FROM shop WHERE id=%s', (shop_id,))
        assert cursor.fetchone() == (1, 20)
        if content_cleared:
            cursor.execute("""
                SELECT COUNT(*) FROM event_outbox
                WHERE event_type='ShopReviewChanged'
                  AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.shopId'))=%s
                """, (str(shop_id),))
            assert cursor.fetchone()[0] == 4
            cursor.execute("""
                SELECT COUNT(*) FROM command_deduplication c
                JOIN event_outbox e ON e.event_id=c.idempotency_key
                WHERE c.caller_service='roamly-merchant' AND c.command_type='ReviewMediaCommit'
                  AND e.event_type='ShopReviewChanged'
                  AND JSON_UNQUOTE(JSON_EXTRACT(e.payload,'$.shopId'))=%s
                """, (str(shop_id),))
            assert cursor.fetchone()[0] == 4
    cases.append({'name': 'delete-database-facts', 'status': 200, 'logicalDelete': True,
                  'contentCleared': content_cleared, 'monolithNullUpdateDefect': not content_cleared,
                  'comments': 1, 'scoreTenths': 20})
    return cases
