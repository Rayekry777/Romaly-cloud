"""Verify four historical redemption reads and finance filters through the real Gateway."""
import hashlib
import secrets
import urllib.error
import urllib.parse
import urllib.request

import pymysql

from remote import REMOTE_ROOT
from verify_finance_refund_query import PASSWORD_HASH, capture, openapi, post, request, verify_refs, wait_healthy
from verify_merchant_orders import CheckLog
from vm_tunnel import container_ip, forward


def verify(ssh):
    base = 8_000_000_000_000_000 + secrets.randbelow(100_000_000) * 1000
    shops = [base + 10, base + 11]
    accounts = [base + 30 + index for index in range(5)]
    redemptions = [base + 100 + index for index in range(16)]
    vouchers = [base + 200 + index for index in range(16)]
    orders = [base + 300 + index for index in range(16)]
    bulk_redemptions = [base + 10000 + index for index in range(123)]
    bulk_vouchers = [base + 20000 + index for index in range(123)]
    bulk_orders = [base + 30000 + index for index in range(123)]
    bulk_label = '跨批核销' + secrets.token_hex(5)
    code_search = str(100_000_000_000 + secrets.randbelow(900_000_000_000))
    refunds, refund_items = [], []
    ledger, batch, settlement = base + 600, base + 601, base + 602
    phones, merchant_tokens, users, consumer_tokens, admins, admin_tokens = [], [], [], [], [], []
    checks, apis, stopped = CheckLog(), {}, set()
    fields = {'id', 'voucherId', 'orderId', 'productId', 'shopId', 'operatorId', 'status', 'statusLabel',
        'useCount', 'remainingUseCount', 'voucherCode', 'productTitle', 'productCover', 'shopName',
        'operatorName', 'redemptionMethod', 'merchantNote', 'income', 'canReverse', 'canAssistRefund',
        'refundId', 'orderSource', 'dealChannel', 'promoterRole', 'promoterName', 'contentAddress',
        'orderTime', 'paidTime', 'redeemedTime', 'reversedTime', 'reversalReason'}
    income_fields = ['saleAmount', 'merchantSubsidyAmount', 'platformDiscountAmount', 'customerPaidAmount',
        'serviceFeeBaseAmount', 'serviceFeeRateBps', 'serviceFeeAmount', 'estimatedIncomeAmount']
    amounts = (10000, 100, 200, 9700, 12345, 321, 101, 9599)
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        databases = {name: pymysql.connect(host='127.0.0.1', port=port, autocommit=True, charset='utf8mb4',
            user='roamly_' + name, password=core[name.upper() + '_DB_PASSWORD'], database='roamly_' + name)
            for name in ('merchant', 'trade', 'identity', 'finance')}

        def sql(name, statement, args=()):
            with databases[name].cursor() as cursor:
                cursor.execute(statement, args)
                return cursor.fetchall()

        def fixture_specs():
            return [('finance', 'voucher_refund_item', 'id', refund_items),
                ('finance', 'voucher_refund_attempt', 'refund_id', refunds),
                ('finance', 'voucher_refund', 'id', refunds),
                ('finance', 'settlement_item', 'id', [settlement]),
                ('finance', 'settlement_batch', 'id', [batch]),
                ('finance', 'fund_ledger_entry', 'id', [ledger]),
                ('finance', 'event_outbox', 'aggregate_id', list(map(str, [*refunds, batch]))),
                ('trade', 'event_outbox', 'aggregate_id', list(map(str, [*redemptions, *vouchers, *orders,
                    *bulk_redemptions, *bulk_vouchers, *bulk_orders]))),
                ('trade', 'user_voucher_qr_code', 'voucher_id', [*vouchers, *bulk_vouchers]),
                ('trade', 'voucher_redemption', 'id', [*redemptions, *bulk_redemptions]),
                ('trade', 'user_voucher', 'id', [*vouchers, *bulk_vouchers]),
                ('trade', 'voucher_order', 'id', [*orders, *bulk_orders]),
                ('merchant', 'merchant_account', 'id', accounts), ('merchant', 'shop', 'id', shops)]

        def facts():
            return [sql(name, 'SELECT * FROM ' + table + ' WHERE ' + column + ' IN ('
                    + ','.join(['%s'] * len(ids)) + ') ORDER BY ' + ('event_id' if table == 'event_outbox' else 'id'), ids)
                    if ids else [] for name, table, column, ids in fixture_specs()]

        def checked(path, token=None, expected=200):
            before = facts()
            result = request('GET', path, token=token, expected=expected)
            if before != facts():
                raise AssertionError('Redemption detail changed business facts or created QR/Outbox data')
            return result['data'] if expected == 200 else result

        def detail(value, token=None, expected=200, admin=False):
            return checked('/v1/' + ('admin' if admin else 'merchant') + '/redemptions/' + str(value), token, expected)

        def listing(params=None, token=None, expected=200, admin=False):
            query = '?' + urllib.parse.urlencode(params) if params else ''
            return checked('/v1/' + ('admin' if admin else 'merchant') + '/redemptions' + query, token, expected)

        def page_rows(result, wanted, total, page=1, size=20):
            if set(result) != {'items', 'page', 'size', 'total'}:
                raise AssertionError('Stable redemption page fields differ')
            if (result['page'], result['size'], result['total']) != (page, size, total):
                raise AssertionError('Redemption filter/count/page differs')
            if [row['id'] for row in result['items']] != list(map(str, wanted)):
                raise AssertionError('Redemption ordering or page selection differs')
            if any(set(row) != fields for row in result['items']):
                raise AssertionError('List record differs from 31-field detail contract')

        def login(index):
            token = post('/v1/merchant/auth/password-sessions', {'phone': phones[index], 'password': 'Roamly123'})['data']['accessToken']
            merchant_tokens.append(token)
            return token

        def insert_shop(index):
            sql('merchant', """INSERT INTO shop(id,name,type_id,address,x,y,sold,comments,score,status,
                source_application_id,business_hours_json,activated_at)
                VALUES(%s,'当前门店名称',1,'验收路',120.1,30.2,0,0,50,'ACTIVE',%s,'{}',NOW())""", (shops[index], shops[index]))

        def insert_refund(refund_id, item_id, voucher_id, order_id, status, execution):
            refunds.append(refund_id); refund_items.append(item_id)
            sql('finance', """INSERT INTO voucher_refund(id,voucher_id,order_id,user_id,shop_id,amount,status,
                execution_status,decision_status,idempotency_key,created_time)
                VALUES(%s,%s,%s,%s,%s,1,%s,%s,'PENDING_REVIEW',%s,'2037-01-01 10:00:00')""",
                (refund_id, base + 9999, order_id, base + 900, shops[0], status, execution, 'detail-refund-' + str(refund_id)))
            sql('finance', "INSERT INTO voucher_refund_item(id,refund_id,voucher_id,status) VALUES(%s,%s,%s,'PENDING')",
                (item_id, refund_id, voucher_id))
            return str(refund_id)

        def add_refund(index, status, execution, ordinal=0):
            return insert_refund(base + 1000 + index * 3 + ordinal, base + 2000 + index * 3 + ordinal,
                vouchers[index], orders[index], status, execution)

        def expected(index, refund_ids):
            latest_refunded = index in (3, 5)
            active_refund = index in (2, 14)
            reversed_record = index in (4, 5)
            voucher_present, order_present = index != 6, index != 7
            voucher_status = 'REFUNDING' if index == 9 else 'REFUNDED' if index == 10 else 'PARTIALLY_USED' if index == 12 else 'UNUSED'
            can_reverse = not reversed_record and not latest_refunded and not active_refund and index != 1
            can_assist = not latest_refunded and not active_refund and voucher_present and voucher_status not in ('REFUNDING', 'REFUNDED')
            label = '核销已退款' if latest_refunded else '核销已撤销' if reversed_record else '可撤销核销' if can_reverse else '已核销'
            income = dict(zip(income_fields, amounts))
            if index == 15: income = dict.fromkeys(income_fields, 0)
            if index == 4: income['estimatedIncomeAmount'] = -23
            result = {'id': str(redemptions[index]), 'voucherId': str(vouchers[index]), 'orderId': str(orders[index]),
                'productId': str(base + 400), 'shopId': str(shops[1] if index == 11 else shops[0]), 'operatorId': str(accounts[2]),
                'status': 'REFUNDED' if latest_refunded else 'REVERSED' if reversed_record else 'SUCCEEDED', 'statusLabel': label,
                'useCount': index % 3 + 1, 'remainingUseCount': (3 if index == 12 else 4) if voucher_present else None,
                'voucherCode': 'detail-code-' + str(vouchers[index]) if voucher_present else None,
                'productTitle': '历史商品标题', 'productCover': '/historical-cover', 'shopName': '历史门店名称',
                'operatorName': '历史核销员', 'redemptionMethod': 'QR_CODE' if index % 2 else 'MANUAL_CODE',
                'merchantNote': '历史备注', 'income': income, 'canReverse': can_reverse, 'canAssistRefund': can_assist,
                'refundId': refund_ids.get(index), 'orderSource': 'CONTENT' if order_present else None,
                'dealChannel': 'CONTENT' if order_present else None, 'promoterRole': 'CONSUMER' if order_present else None,
                'promoterName': '历史带货人' if order_present else None, 'contentAddress': '/posts/history' if order_present else None,
                'orderTime': '2037-01-01T10:00:00' if order_present else None, 'paidTime': '2037-01-01T10:01:00' if order_present else None,
                'redeemedTime': '2037-01-01T10:02:00', 'reversedTime': '2037-01-02T10:00:00' if reversed_record else None,
                'reversalReason': '历史撤销原因' if reversed_record else None}
            return result

        try:
            insert_shop(0); insert_shop(1)
            for index, role in enumerate(('TENANT', 'MANAGER', 'VERIFIER', 'TENANT', 'VISITOR')):
                phone = '139' + str(secrets.randbelow(100_000_000)).zfill(8); phones.append(phone)
                sql('merchant', """INSERT INTO merchant_account(id,phone,password_hash,nickname,role,status,shop_id,version)
                    VALUES(%s,%s,%s,'当前经营者名称',%s,%s,%s,0)""", (accounts[index], phone, PASSWORD_HASH, role,
                    'NOT_APPLIED' if index == 4 else 'ACTIVE', None if index == 4 else shops[1] if index == 3 else shops[0]))
            for index in range(len(redemptions)):
                if index != 7:
                    sql('trade', """INSERT INTO voucher_order(id,user_id,product_id,shop_id,product_title,quantity,
                        unit_price,total_amount,pay_amount,status,idempotency_key,request_fingerprint,create_time,pay_time,
                        order_source,deal_channel,promoter_role,promoter_name,content_address)
                        VALUES(%s,%s,%s,%s,'订单标题快照',1,1,1,1,'PAID',%s,%s,'2037-01-01 10:00:00',
                        '2037-01-01 10:01:00','CONTENT','CONTENT','CONSUMER','历史带货人','/posts/history')""",
                        (orders[index], base + 900, base + 400, shops[1] if index == 11 else shops[0], 'detail-order-' + str(orders[index]), 'f' * 64))
                if index != 6:
                    state = 'REFUNDING' if index == 9 else 'REFUNDED' if index == 10 else 'PARTIALLY_USED' if index == 12 else 'UNUSED'
                    sql('trade', """INSERT INTO user_voucher(id,user_id,order_id,sequence_no,product_id,shop_id,voucher_code,
                        voucher_code_hmac,voucher_code_last4,total_use_count,remaining_use_count,status,valid_begin_time,expire_time)
                        VALUES(%s,%s,%s,1,%s,%s,%s,%s,%s,5,%s,%s,'2020-01-01 10:00:00','2020-02-01 10:00:00')""",
                        (vouchers[index], base + 900, orders[index], base + 400, shops[1] if index == 11 else shops[0],
                         'detail-code-' + str(vouchers[index]), hashlib.sha256(code_search.encode()).hexdigest() if index == 0 else None,
                         code_search[-4:] if index == 0 else None, 3 if index == 12 else 4, state))
                income = dict(zip(income_fields, amounts))
                if index == 15: income = dict.fromkeys(income_fields, 0)
                if index == 4: income['estimatedIncomeAmount'] = -23
                reversed_record = index in (4, 5)
                sql('trade', """INSERT INTO voucher_redemption(id,voucher_id,order_id,product_id,shop_id,merchant_account_id,
                    product_title,product_cover,shop_name,operator_name,redemption_method,merchant_note,use_count,status,
                    sale_amount,merchant_subsidy_amount,platform_discount_amount,customer_paid_amount,
                    service_fee_base_amount,service_fee_rate_bps,service_fee_amount,estimated_income_amount,
                    idempotency_key,redeemed_time,reversed_time,reversal_reason)
                    VALUES(%s,%s,%s,%s,%s,%s,'历史商品标题','/historical-cover','历史门店名称','历史核销员',%s,'历史备注',%s,%s,
                    %s,%s,%s,%s,%s,%s,%s,%s,%s,'2037-01-01 10:02:00',%s,%s)""",
                    (redemptions[index], vouchers[index], orders[index], base + 400, shops[1] if index == 11 else shops[0], accounts[2],
                     'QR_CODE' if index % 2 else 'MANUAL_CODE', index % 3 + 1, 'REVERSED' if reversed_record else 'SUCCEEDED',
                     *[income[key] for key in income_fields], 'detail-redemption-' + str(redemptions[index]),
                     '2037-01-02 10:00:00' if reversed_record else None, '历史撤销原因' if reversed_record else None))
            refund_ids = {2: add_refund(2, 'REQUESTED', 'FAILED'), 3: add_refund(3, 'REJECTED', 'SUCCESS'),
                5: add_refund(5, 'SUCCEEDED', 'FAILED'), 13: add_refund(13, 'REJECTED', 'RETRY_WAITING'),
                14: add_refund(14, 'REJECTED', 'NOT_STARTED')}
            add_refund(8, 'SUCCEEDED', 'SUCCESS')
            refund_ids[8] = add_refund(8, 'REJECTED', 'FAILED', ordinal=1)
            for index, redemption_id in enumerate(bulk_redemptions):
                sql('trade', """INSERT INTO voucher_redemption(id,voucher_id,order_id,product_id,shop_id,merchant_account_id,
                    product_title,product_cover,shop_name,operator_name,redemption_method,merchant_note,use_count,status,
                    sale_amount,merchant_subsidy_amount,platform_discount_amount,customer_paid_amount,
                    service_fee_base_amount,service_fee_rate_bps,service_fee_amount,estimated_income_amount,
                    idempotency_key,redeemed_time)
                    VALUES(%s,%s,%s,%s,%s,%s,%s,'/historical-cover','历史门店名称','历史核销员','MANUAL_CODE','历史备注',1,
                    'SUCCEEDED',%s,%s,%s,%s,%s,%s,%s,%s,%s,'2037-02-01 10:02:00')""",
                    (redemption_id, bulk_vouchers[index], bulk_orders[index], base + 400, shops[0], accounts[2], bulk_label,
                     *amounts, 'detail-bulk-' + str(redemption_id)))
                if index >= 13:
                    insert_refund(base + 40000 + index, base + 50000 + index, bulk_vouchers[index], bulk_orders[index],
                        'SUCCEEDED', 'SUCCESS')
            sql('finance', """INSERT INTO fund_ledger_entry(id,shop_id,business_event_id,entry_type,account_side,amount,occurred_time)
                VALUES(%s,%s,%s,'REDEMPTION_RECOGNIZED','CREDIT',1,'2037-01-01 10:02:00')""",
                (ledger, shops[0], 'REDEMPTION-' + str(redemptions[1])))
            sql('finance', "INSERT INTO settlement_batch(id,shop_id,settlement_date,status,total_amount) VALUES(%s,%s,'2037-01-03','FAILED',1)", (batch, shops[0]))
            sql('finance', 'INSERT INTO settlement_item(id,batch_id,ledger_entry_id,amount) VALUES(%s,%s,%s,1)', (settlement, batch, ledger))
            tenant, manager, verifier, other, visitor = [login(index) for index in range(5)]
            phone = '138' + str(secrets.randbelow(100_000_000)).zfill(8)
            with databases['identity'].cursor() as cursor:
                cursor.execute("INSERT INTO user(phone,password_hash,nick_name,icon) VALUES(%s,%s,'核销详情跨域验收','')", (phone, PASSWORD_HASH)); users.append(cursor.lastrowid)
            consumer = post('/v1/auth/password-sessions', {'phone': phone, 'password': 'Roamly123'})['data']['accessToken']; consumer_tokens.append(consumer)
            admin_suffix = secrets.token_hex(6)
            for role in ('FINANCE', 'MERCHANT_REVIEWER'):
                username = 'redemption-' + role.lower() + '-' + admin_suffix
                with databases['identity'].cursor() as cursor:
                    cursor.execute("""INSERT INTO admin_user(username,password_hash,display_name,role,status,force_password_change,version)
                        VALUES(%s,%s,'核销详情验收',%s,'ACTIVE',0,0)""", (username, PASSWORD_HASH, role)); admins.append(cursor.lastrowid)
                admin_tokens.append(post('/v1/admin/auth/login', {'username': username, 'password': 'Roamly123'})['data']['token'])
            admin, denied_admin = admin_tokens
            for token in (None, consumer, admin):
                if detail(redemptions[0], token, 401)['code'] != 'UNAUTHORIZED': raise AssertionError('Non-merchant identity entered merchant detail')
                if listing(token=token, expected=401)['code'] != 'UNAUTHORIZED': raise AssertionError('Non-merchant identity entered merchant list')
            if detail('abc', visitor, 403)['code'] != 'MERCHANT_ACTIVATION_REQUIRED': raise AssertionError('Activation must precede merchant ID parsing')
            if listing({'size': 101}, visitor, 403)['code'] != 'MERCHANT_ACTIVATION_REQUIRED': raise AssertionError('Activation must precede list parameter validation')
            if listing({'size': 101}, expected=401)['code'] != 'UNAUTHORIZED': raise AssertionError('List operating gate follows invalid pagination')
            for token in (None, consumer, tenant):
                if detail(redemptions[0], token, 401, admin=True)['code'] != 'UNAUTHORIZED': raise AssertionError('Non-admin identity entered admin detail')
                if listing(token=token, expected=401, admin=True)['code'] != 'UNAUTHORIZED': raise AssertionError('Non-admin identity entered admin list')
                if detail('abc', token, 401, admin=True)['code'] != 'UNAUTHORIZED': raise AssertionError('Invalid ID bypassed admin session gate')
                if listing({'size': 101}, token, 401, admin=True)['code'] != 'UNAUTHORIZED': raise AssertionError('Invalid pagination bypassed admin session gate')
            if detail(redemptions[0], denied_admin, 403, admin=True)['code'] != 'ADMIN_FORBIDDEN': raise AssertionError('TRADE_READ not enforced')
            if listing(token=denied_admin, expected=403, admin=True)['code'] != 'ADMIN_FORBIDDEN': raise AssertionError('List TRADE_READ not enforced')
            if detail('abc', denied_admin, 400, admin=True)['code'] != 'INVALID_ID': raise AssertionError('Admin role denial preceded invalid ID binding')
            listing({'size': 101}, denied_admin, 400, admin=True)
            for value in ('abc', '0', '-1', '9223372036854775808'):
                for token, admin_mode in ((verifier, False), (admin, True)):
                    if detail(value, token, 400, admin=admin_mode)['code'] != 'INVALID_ID': raise AssertionError('Positive Long ID error differs')
            for value in (redemptions[11], base + 999):
                if detail(value, verifier, 404)['code'] != 'REDEMPTION_NOT_FOUND': raise AssertionError('Foreign resource existence leaked')
            detail(base + 999, admin, 404, admin=True)
            checks.append('separate merchant/admin identities, session-before-parameters-before-role denial, pre-ID activation, TRADE_READ, positive Long IDs and hidden cross-shop/missing resources')
            for index in range(len(redemptions)):
                actual = detail(redemptions[index], admin, admin=True)
                if set(actual) != fields or actual != expected(index, refund_ids): raise AssertionError('Admin 31-field legacy detail differs at fixture ' + str(index))
                for token in (tenant, manager, verifier) if index != 11 else (other,):
                    if detail(redemptions[index], token) != actual: raise AssertionError('Merchant/admin detail representation differs')
            checks.append('31 exact fields, historical use counts/money/names/order sources, missing associations and no voucher expiry or QR/event writes')
            checks.append('latest refund flags, historical-success/latest-rejection split, reversal refund precedence, settlement and assist-refund independence')
            native_indices = [index for index in reversed(range(16)) if index != 11]
            native_ids = [redemptions[index] for index in native_indices]
            all_ids = [*reversed(bulk_redemptions), *native_ids]
            for token in (tenant, manager, verifier):
                page_rows(listing(token=token), all_ids[:20], len(all_ids))
            page_rows(listing(token=other), [redemptions[11]], 1)
            page_rows(listing({'page': 2, 'size': 100}, verifier), all_ids[100:], len(all_ids), 2, 100)
            page_rows(listing({'page': 2147483647, 'size': 100}, verifier), [], len(all_ids), 2147483647, 100)
            for status, indices in (
                    ('ALL', native_indices),
                    ('REDEEMED', [index for index in native_indices if index not in (3, 4, 5, 8)]),
                    ('REVERSIBLE', [index for index in native_indices if index not in (1, 3, 4, 5, 8)]),
                    ('REVERSED', [5, 4]), ('REFUNDED', [8, 5, 3])):
                result = listing({'status': ' ' + status.lower() + ' ', 'keyword': ' 历史商品标题 '}, verifier)
                page_rows(result, [redemptions[index] for index in indices], len(indices))
                if result['items'] != [expected(index, refund_ids) for index in indices]:
                    raise AssertionError('List filter reinterpreted latest refund display or history fields')
            page_rows(listing({'status': ' ', 'keyword': '历史商品标题'}, verifier), native_ids, len(native_ids))
            page_rows(listing({'keyword': code_search}, verifier), [redemptions[0]], 1)
            page_rows(listing({'keyword': str(orders[4])}, verifier), [redemptions[4]], 1)
            page_rows(listing({'keyword': '历史核销员', 'size': 100}, verifier), all_ids[:100], len(all_ids), size=100)
            page_rows(listing({'keyword': '%', 'size': 100}, verifier), all_ids[:100], len(all_ids), size=100)
            for keyword in ('9223372036854775808', 'x' * 120):
                page_rows(listing({'keyword': keyword}, verifier), [], 0)
            page_rows(listing({'keyword': bulk_label, 'status': 'REVERSIBLE', 'page': 1, 'size': 7}, verifier),
                list(reversed(bulk_redemptions[:13]))[:7], 13, 1, 7)
            page_rows(listing({'keyword': bulk_label, 'status': 'REVERSIBLE', 'page': 2, 'size': 7}, verifier),
                list(reversed(bulk_redemptions[:13]))[7:], 13, 2, 7)
            page_rows(listing({'keyword': bulk_label, 'status': 'REVERSIBLE', 'page': 3, 'size': 7}, verifier), [], 13, 3, 7)
            page_rows(listing({'keyword': bulk_label, 'status': 'REFUNDED', 'page': 11, 'size': 10}, verifier),
                list(reversed(bulk_redemptions[13:]))[100:110], 110, 11, 10)
            checks.append('merchant roles/shop isolation, all five normalized statuses, latest-vs-any refund semantics and 123 candidates filtered before count/page across the 100-row boundary')
            page_rows(listing({'from': '2037-01-01T10:02:00', 'to': '2037-02-01T10:02:00'}, verifier), native_ids, len(native_ids))
            page_rows(listing({'to': '2037-01-01T10:02:00'}, verifier), [], 0)
            page_rows(listing({'from': '2037-02-01T10:02:00', 'size': 100}, verifier), list(reversed(bulk_redemptions))[:100], 123, size=100)
            for params in ({'page': 0}, {'size': 0}, {'size': 101}, {'page': 'abc'}, {'from': 'invalid'}, {'keyword': 'x' * 121}):
                listing(params, verifier, 400)
            for params, code in (({'from': '2037-02-01T10:02:00', 'to': '2037-02-01T10:02:00'}, 'INVALID_REDEMPTION_RANGE'),
                    ({'from': '2037-02-01T10:02:01', 'to': '2037-02-01T10:02:00'}, 'INVALID_REDEMPTION_RANGE'),
                    ({'status': 'SUCCEEDED'}, 'INVALID_REDEMPTION_STATUS')):
                if listing(params, verifier, 400)['code'] != code: raise AssertionError('Merchant list query business validation differs')
            admin_ids = [row[0] for row in sql('trade', 'SELECT id FROM voucher_redemption ORDER BY redeemed_time DESC,id DESC LIMIT 20')]
            admin_total = sql('trade', 'SELECT COUNT(*) FROM voucher_redemption')[0][0]
            page_rows(listing(token=admin, admin=True), admin_ids, admin_total)
            admin_second = [row[0] for row in sql('trade', 'SELECT id FROM voucher_redemption ORDER BY redeemed_time DESC,id DESC LIMIT 100 OFFSET 100')]
            page_rows(listing({'page': 2, 'size': 100}, admin, admin=True), admin_second, admin_total, 2, 100)
            for params in ({'page': 0}, {'size': 0}, {'size': 101}, {'page': 'abc'}): listing(params, admin, 400, admin=True)
            checks.append('inclusive-from/exclusive-to, title/operator/order/SHA256 voucher-code and LIKE searches, keyword/range/page errors and full-domain admin sorting/count')
            sql('merchant', "UPDATE shop SET name='更新当前门店' WHERE id=%s", (shops[0],))
            sql('merchant', "UPDATE merchant_account SET nickname='更新当前员工' WHERE id=%s", (accounts[2],))
            if detail(redemptions[0], verifier) != expected(0, refund_ids): raise AssertionError('Current owner names rewrote redemption snapshot')
            checked('/v1/merchant/redemptions/' + str(redemptions[0]) + '/income-breakdown', verifier)
            checked('/v1/merchant/orders', tenant)
            if checked('/v1/merchant/orders', verifier, 403)['code'] != 'MERCHANT_FORBIDDEN': raise AssertionError('Detail read elevated order permission')
            checked('/v1/admin/orders', admin)
            checks.append('owner renames do not rewrite snapshots; existing income/orders APIs and verifier ORDER_READ denial remain compatible')
            sql('identity', 'UPDATE admin_user SET force_password_change=1 WHERE id=%s', (admins[0],))
            if detail(redemptions[0], admin, 403, admin=True)['code'] != 'PASSWORD_CHANGE_REQUIRED': raise AssertionError('Admin password-change gate cached')
            if listing(token=admin, expected=403, admin=True)['code'] != 'PASSWORD_CHANGE_REQUIRED': raise AssertionError('Admin list bypassed password-change gate')
            if detail('abc', admin, 403, admin=True)['code'] != 'PASSWORD_CHANGE_REQUIRED': raise AssertionError('Invalid ID preceded forced password change')
            if listing({'size': 101}, admin, 403, admin=True)['code'] != 'PASSWORD_CHANGE_REQUIRED': raise AssertionError('Invalid page preceded forced password change')
            sql('identity', 'UPDATE admin_user SET force_password_change=0 WHERE id=%s', (admins[0],))
            sql('merchant', "UPDATE merchant_account SET status='DISABLED',disabled_source='STAFF_MANAGEMENT',disabled_reason='详情验收',disabled_at=NOW() WHERE id=%s", (accounts[0],))
            if detail('abc', tenant, 403)['code'] != 'MERCHANT_ACCOUNT_DISABLED': raise AssertionError('Disabled merchant gate lost precedence')
            detail(redemptions[0], tenant, 401)
            sql('merchant', "UPDATE merchant_account SET status='ACTIVE',disabled_source=NULL,disabled_reason=NULL,disabled_at=NULL WHERE id=%s", (accounts[0],)); tenant = login(0)
            sql('merchant', "UPDATE shop SET status='SUSPENDED',suspended_at=NOW(),suspension_reason='详情验收' WHERE id=%s", (shops[0],))
            if detail(redemptions[0], tenant, 403)['code'] != 'MERCHANT_SHOP_SUSPENDED': raise AssertionError('Suspended shop can read detail')
            detail(redemptions[0], tenant, 401)
            sql('merchant', "UPDATE shop SET status='ACTIVE',suspended_at=NULL,suspension_reason=NULL WHERE id=%s", (shops[0],)); tenant = login(0)
            checks.append('current admin password restrictions and merchant/shop disable revoke current sessions without business writes')
            for name, code in (('finance', 'FINANCE_AUTHORITY_UNAVAILABLE'), ('merchant', 'MERCHANT_AUTH_SERVICE_UNAVAILABLE'), ('identity', 'ADMIN_AUTH_SERVICE_UNAVAILABLE')):
                capture(ssh, 'docker stop -t 20 roamly-cloud-' + name + '-1'); stopped.add(name)
                if name == 'finance':
                    for token, admin_mode in ((tenant, False), (admin, True)):
                        if detail(redemptions[0], token, 503, admin=admin_mode)['code'] != code: raise AssertionError('Finance outage degraded detail into success')
                        detail(base + 999, token, 404, admin=admin_mode)
                    detail(redemptions[11], tenant, 404)
                    if detail(redemptions[5], admin, 503, admin=True)['code'] != code: raise AssertionError('Reversed detail skipped authoritative refund state')
                    for token, admin_mode in ((tenant, False), (admin, True)):
                        if listing(token=token, expected=503, admin=admin_mode)['code'] != code: raise AssertionError('Nonempty list skipped finance authority')
                    if listing({'keyword': bulk_label, 'status': 'REVERSIBLE'}, tenant, 503)['code'] != code: raise AssertionError('Financial filtering degraded to partial results')
                    page_rows(listing({'keyword': 'empty-' + bulk_label}, tenant), [], 0)
                    checked('/v1/merchant/redemptions/' + str(redemptions[0]) + '/income-breakdown', tenant)
                elif name == 'merchant':
                    if detail(redemptions[0], tenant, 503)['code'] != code: raise AssertionError('Merchant outage did not fail closed')
                    if listing(token=tenant, expected=503)['code'] != code: raise AssertionError('Merchant list outage did not fail closed')
                    detail(redemptions[0], admin, admin=True)
                    listing(token=admin, admin=True)
                else:
                    if detail(redemptions[0], admin, 503, admin=True)['code'] != code: raise AssertionError('Identity outage did not fail closed')
                    if listing(token=admin, expected=503, admin=True)['code'] != code: raise AssertionError('Admin list outage did not fail closed')
                    if detail('abc', admin, 503, admin=True)['code'] != code: raise AssertionError('Invalid ID preceded identity outage')
                    if listing({'size': 101}, admin, 503, admin=True)['code'] != code: raise AssertionError('Invalid page preceded identity outage')
                    detail(redemptions[0], tenant)
                    listing(token=tenant)
                capture(ssh, 'docker start roamly-cloud-' + name + '-1'); stopped.remove(name)
                wait_healthy(ssh, 'roamly-cloud-' + name + '-1')
                detail(redemptions[0], tenant); detail(redemptions[0], admin, admin=True)
            checks.append('finance/merchant/identity outages fail closed and recover; missing resources skip finance and unrelated authorities remain independent')
            with forward(ssh, container_ip(ssh, 'roamly-cloud-trade-1'), 8080) as app_port:
                api = openapi(app_port); verify_refs(api); apis['trade'] = api
                for path, operation_id in (('/v1/merchant/redemptions', 'listMerchantRedemptions'),
                        ('/v1/merchant/redemptions/{id}', 'getMerchantRedemption'),
                        ('/v1/admin/redemptions', 'listAdminRedemptions'),
                        ('/v1/admin/redemptions/{id}', 'getAdminRedemption')):
                    operation = api['paths'][path]['get']
                    if operation['operationId'] != operation_id or operation.get('security') != [{'BearerAuth': []}]: raise AssertionError('Detail operation identity/security differs')
                    if not {'200', '400', '401', '403', '404', '503'}.issubset(operation['responses']): raise AssertionError('Detail error contract incomplete')
                    if '{id}' not in path:
                        params = {value['name']: value['schema'] for value in operation['parameters']}
                        if params['page'].get('minimum') != 1 or params['page'].get('default') != 1 \
                                or params['size'].get('minimum') != 1 or params['size'].get('maximum') != 100 or params['size'].get('default') != 20:
                            raise AssertionError('Actual list pagination contract differs')
                        if 'merchant' in path and (params['keyword'].get('maxLength') != 120 or not {'status', 'from', 'to'}.issubset(params)):
                            raise AssertionError('Actual merchant list filters differ')
                properties = api['components']['schemas']['VoucherRedemptionVO']['properties']
                if set(properties) != fields: raise AssertionError('Actual redemption schema lost stable fields')
                if any(properties[key].get('type') != 'string' for key in ('id', 'voucherId', 'orderId', 'productId', 'shopId', 'operatorId')): raise AssertionError('Actual redemption IDs are not strings')
                operation_ids = [operation['operationId'] for item in api['paths'].values() for method, operation in item.items() if method in ('get', 'post', 'put', 'patch', 'delete')]
                if len(operation_ids) != len(set(operation_ids)): raise AssertionError('Duplicate operation IDs')
                for path, status in (('/doc.html', 200), ('/v3/api-docs', 200), ('/swagger-ui.html', 404), ('/swagger-ui/index.html', 404)):
                    try: response = urllib.request.urlopen(f'http://127.0.0.1:{app_port}' + path, timeout=20)
                    except urllib.error.HTTPError as error: response = error
                    with response:
                        if response.status != status: raise AssertionError('Actual document surface differs')
                        response.read()
            for name, version in (('trade', 5), ('finance', 8)):
                if sql(name, 'SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1')[0][0] != version: raise AssertionError('Migration changed')
            for owner, query in (('trade', 'SELECT COUNT(*) FROM roamly_finance.voucher_refund'), ('finance', 'SELECT COUNT(*) FROM roamly_trade.voucher_redemption')):
                try:
                    sql(owner, query); raise AssertionError('Cross-database read allowed')
                except pymysql.err.OperationalError as error:
                    if error.args[0] != 1142: raise
            request('POST', '/internal/v1/redemptions/financial-contexts', expected=404)
            checks.append('actual OpenAPI/UI/31-field schema, internal isolation, V5/V8 and both cross-database read denials')
        finally:
            try:
                for name in stopped:
                    capture(ssh, 'docker start roamly-cloud-' + name + '-1'); wait_healthy(ssh, 'roamly-cloud-' + name + '-1')
            finally:
                for token in merchant_tokens:
                    try: request('DELETE', '/v1/merchant/auth/session', token=token, expected=204)
                    except Exception: pass
                for token in admin_tokens:
                    try: request('POST', '/v1/admin/auth/logout', token=token, expected=204)
                    except Exception: pass
                for token in consumer_tokens:
                    try: request('POST', '/v1/auth/logout', token=token, expected=204)
                    except Exception: pass
                remaining = {}
                for name, table, column, ids in [*fixture_specs(), ('identity', 'admin_user', 'id', admins), ('identity', 'user', 'id', users)]:
                    if not ids: continue
                    where = column + ' IN (' + ','.join(['%s'] * len(ids)) + ')'
                    sql(name, 'DELETE FROM ' + table + ' WHERE ' + where, ids)
                    remaining[name + '.' + table] = sql(name, 'SELECT COUNT(*) FROM ' + table + ' WHERE ' + where, ids)[0][0]
                for database in databases.values(): database.close()
        if any(remaining.values()): raise AssertionError('Redemption detail fixtures remain')
        checks.append('trade/finance facts, owners, users and administrators cleaned; normal security nonce lifecycle retained')
    return {'checks': checks, 'tradeOpenApi': apis['trade'], 'relatedOpenApis': {}, 'fixtureRows': remaining}
