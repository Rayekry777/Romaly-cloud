"""Verify administrator order list using isolated real-MySQL fixtures."""
import json
import secrets
import urllib.parse
import urllib.request

import pymysql

from remote import REMOTE_ROOT
from verify_finance_refund_query import PASSWORD_HASH, capture, openapi, post, request, verify_refs, wait_healthy
from vm_tunnel import container_ip, forward


def verify(ssh, detail_probe=None):
    suffix = secrets.token_hex(6)
    base = 8_700_000_000_000_000 + secrets.randbelow(100_000_000) * 10
    ids = [base + index for index in range(7)]
    statuses = ['PAID', 'PAID', 'CANCELED', 'COMPLETED', 'REFUNDING', 'REFUNDED', 'PENDING_PAYMENT']
    admins, tokens, checks = [], {}, []
    stopped = False
    api = None
    related_apis = {}
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True, charset='utf8mb4')
        identity = pymysql.connect(**args, user='roamly_identity', password=core['IDENTITY_DB_PASSWORD'], database='roamly_identity')
        trade = pymysql.connect(**args, user='roamly_trade', password=core['TRADE_DB_PASSWORD'], database='roamly_trade')
        marks = ','.join(['%s'] * len(ids))

        def facts():
            with trade.cursor() as cursor:
                cursor.execute('SELECT * FROM voucher_order WHERE id IN (' + marks + ') ORDER BY id', ids)
                return cursor.fetchall()

        def listing(query='', token=None, expected=200):
            return request('GET', '/v1/admin/orders' + query, token=token, expected=expected)

        try:
            with identity.cursor() as cursor:
                for role in ('FINANCE', 'MERCHANT_REVIEWER'):
                    username = 'ord-' + ('fin' if role == 'FINANCE' else 'review') + '-' + suffix
                    cursor.execute("""INSERT INTO admin_user(username,password_hash,display_name,role,status,
                        force_password_change,version) VALUES(%s,%s,'订单查询验收',%s,'ACTIVE',0,0)""",
                        (username, PASSWORD_HASH, role))
                    admins.append(cursor.lastrowid)
                    tokens[role] = post('/v1/admin/auth/login', {'username': username, 'password': 'Roamly123'})['data']['token']
            with trade.cursor() as cursor:
                for index, (order_id, status) in enumerate(zip(ids, statuses)):
                    cursor.execute("""INSERT INTO voucher_order(id,user_id,product_id,shop_id,product_title,
                        quantity,unit_price,total_amount,merchant_subsidy_amount,platform_discount_amount,
                        pay_amount,status,idempotency_key,request_fingerprint,create_time,update_time,
                        payment_expire_time) VALUES(%s,%s,%s,%s,%s,2,5000,10000,100,200,9700,%s,%s,%s,
                        '2037-01-01 10:00:00','2037-01-01 11:00:00','2037-01-02 10:00:00')""",
                        (order_id, base + 100, base + 200, base + 300, 'order-list-' + suffix,
                         status, 'order-list-' + str(order_id), 'a' * 64))
            before = facts()
            reader = tokens['FINANCE']
            if listing(expected=401)['code'] != 'UNAUTHORIZED':
                raise AssertionError('Missing authentication differs')
            if listing(token=tokens['MERCHANT_REVIEWER'], expected=403)['code'] != 'ADMIN_FORBIDDEN':
                raise AssertionError('TRADE_READ gate differs')
            checks.append('anonymous and unauthorized roles rejected')
            data = listing(token=reader)['data']
            if (data['page'], data['size']) != (1, 20) or [item['id'] for item in data['items'][:7]] != [str(value) for value in reversed(ids)]:
                raise AssertionError('Default pagination or same-time ID ordering differs')
            expected = {'orderNo': str(ids[-1]), 'quantity': 2, 'unitAmount': 5000,
                'totalAmount': 10000, 'payAmount': 9700, 'merchantSubsidyAmount': 0,
                'platformDiscountAmount': 0, 'status': 'PENDING_PAYMENT'}
            first = data['items'][0]
            if any(first.get(key) != value for key, value in expected.items()):
                raise AssertionError('Immutable admin summary projection differs')
            if any(first.get(key) is not None for key in ('productCover', 'productType', 'orderSource', 'dealChannel')):
                raise AssertionError('Admin summary unexpectedly includes product enrichment')
            checks.append('string IDs, exact snapshot amounts and original zero-subsidy summary')
            first_page = listing('?page=1&size=2', reader)['data']
            second_page = listing('?page=2&size=2', reader)['data']
            if [item['id'] for item in first_page['items'] + second_page['items']] != [str(value) for value in reversed(ids[-4:])]:
                raise AssertionError('Stable page boundary differs')
            for status in set(statuses):
                query = '?' + urllib.parse.urlencode({'status': ' ' + status.lower() + ' '})
                items = listing(query, reader)['data']['items']
                if not any(item['id'] in {str(value) for value in ids} for item in items) or any(item['status'] != status for item in items):
                    raise AssertionError('State filtering differs: ' + status)
                if status == 'CANCELED' and not items[0].get('cancelledTime'):
                    raise AssertionError('Canceled timestamp missing')
            if listing('?status=%20%20', reader)['data']['total'] != data['total']:
                raise AssertionError('Whitespace filter differs')
            extreme = listing('?page=2147483647&size=100', reader)['data']
            if extreme['items'] or extreme['page'] != 2147483647 or extreme['total'] != data['total']:
                raise AssertionError('Extreme valid page overflowed')
            checks.append('stable pages, six case-insensitive statuses, blank filter and long offset')
            if listing('?status=INVALID', reader, 400)['code'] != 'INVALID_STATUS':
                raise AssertionError('Invalid state error differs')
            for query in ('?page=0', '?size=101', '?size=0', '?page=abc'):
                listing(query, reader, 400)
            checks.append('invalid state and pagination fail without database writes')
            if detail_probe is not None:
                extra = detail_probe(ssh, reader, ids, base)
                checks.extend(extra['checks'])
                related_apis = extra['openApis']
            with identity.cursor() as cursor:
                cursor.execute('UPDATE admin_user SET force_password_change=1 WHERE id=%s', (admins[0],))
            if listing(token=reader, expected=403)['code'] != 'PASSWORD_CHANGE_REQUIRED':
                raise AssertionError('Current password-change authority was cached')
            with identity.cursor() as cursor:
                cursor.execute('UPDATE admin_user SET force_password_change=0 WHERE id=%s', (admins[0],))
            capture(ssh, 'docker stop -t 20 roamly-cloud-identity-1')
            stopped = True
            if listing(token=reader, expected=503)['code'] != 'ADMIN_AUTH_SERVICE_UNAVAILABLE':
                raise AssertionError('Identity outage did not fail closed')
            capture(ssh, 'docker start roamly-cloud-identity-1')
            stopped = False
            wait_healthy(ssh, 'roamly-cloud-identity-1')
            listing(token=reader)
            checks.append('current account restrictions and identity outage/recovery')
            with forward(ssh, container_ip(ssh, 'roamly-cloud-trade-1'), 8080) as port:
                api = openapi(port)
                verify_refs(api)
                operation = api['paths']['/v1/admin/orders']['get']
                if operation['operationId'] != 'listAdminOrders' or operation['security'] != [{'BearerAuth': []}]:
                    raise AssertionError('Order list OpenAPI identity differs')
                if not {'200', '400', '401', '403', '503'}.issubset(operation['responses']):
                    raise AssertionError('Order list error contract incomplete')
                with urllib.request.urlopen('http://127.0.0.1:' + str(port) + '/doc.html') as response:
                    if response.status != 200:
                        raise AssertionError('Knife4j unavailable')
            checks.append('actual OpenAPI refs, operationId, security, errors and Knife4j')
            if before != facts():
                raise AssertionError('Read-only query changed order facts')
            with trade.cursor() as cursor:
                cursor.execute("SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1")
                if cursor.fetchone()[0] != 5:
                    raise AssertionError('Unexpected trade migration')
                try:
                    cursor.execute('SELECT COUNT(*) FROM roamly_identity.admin_user')
                    raise AssertionError('Trade account crossed database boundary')
                except pymysql.err.OperationalError as error:
                    if error.args[0] != 1142:
                        raise
            checks.append('order facts unchanged, trade V5 and cross-database reads denied')
        finally:
            if stopped:
                capture(ssh, 'docker start roamly-cloud-identity-1')
                wait_healthy(ssh, 'roamly-cloud-identity-1')
            for token in tokens.values():
                try:
                    request('POST', '/v1/admin/auth/logout', token=token, expected=204)
                except Exception:
                    pass
            with trade.cursor() as cursor:
                cursor.execute('DELETE FROM voucher_order WHERE id IN (' + marks + ')', ids)
                cursor.execute('SELECT COUNT(*) FROM voucher_order WHERE id IN (' + marks + ')', ids)
                remaining_orders = cursor.fetchone()[0]
            with identity.cursor() as cursor:
                if admins:
                    admin_marks = ','.join(['%s'] * len(admins))
                    cursor.execute('DELETE FROM admin_user WHERE id IN (' + admin_marks + ')', admins)
                    cursor.execute('SELECT COUNT(*) FROM admin_user WHERE id IN (' + admin_marks + ')', admins)
                    remaining_admins = cursor.fetchone()[0]
                else:
                    remaining_admins = 0
            trade.close()
            identity.close()
        if remaining_orders or remaining_admins:
            raise AssertionError('Order-list fixtures remain')
        checks.append('only verification-owned order/admin fixtures cleaned')
    return {'checks': checks, 'tradeOpenApi': api, 'relatedOpenApis': related_apis,
            'fixtureRows': {'orders': remaining_orders, 'admins': remaining_admins}}
