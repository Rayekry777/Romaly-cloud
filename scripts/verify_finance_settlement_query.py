"""Verify administrator and merchant settlement query parity on the authorized VM."""
from datetime import datetime, timezone
import secrets

import pymysql

from remote import REMOTE_ROOT
from verify_finance_refund_query import (PASSWORD_HASH, capture, openapi, post, request,
                                         verify_refs, wait_healthy)
from vm_tunnel import container_ip, forward


def verify(ssh):
    suffix = secrets.token_hex(5)
    base = 9_490_000_000 + secrets.randbelow(1_000_000) * 100
    shops = [base + 1, base + 2]
    accounts = [base + 11, base + 12, base + 13]
    phones = ['135' + str(base)[-8:], '136' + str(base)[-8:],
              '137' + str(base)[-8:]]
    batches = [base + 101 + index for index in range(5)]
    admin_ids = []
    admin_names = {'finance': 'settle-fin-' + suffix,
                   'reviewer': 'settle-rev-' + suffix}
    admin_tokens = {}
    merchant_tokens = []
    before_nonces = {'identity': set(), 'merchant': set()}
    checks = []
    fixture_rows = {}
    finance_api = None
    stopped = set()
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                    if '=' in line)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-finance-1'), 8080) as finance_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True)
        root = pymysql.connect(**args, user='root', password=core['MYSQL_ROOT_PASSWORD'])
        identity = pymysql.connect(**args, user='roamly_identity',
            password=core['IDENTITY_DB_PASSWORD'], database='roamly_identity')
        merchant = pymysql.connect(**args, user='roamly_merchant',
            password=core['MERCHANT_DB_PASSWORD'], database='roamly_merchant')
        finance = pymysql.connect(**args, user='roamly_finance',
            password=core['FINANCE_DB_PASSWORD'], database='roamly_finance')
        try:
            for name, connection in (('identity', identity), ('merchant', merchant)):
                with connection.cursor() as cursor:
                    cursor.execute("SELECT idempotency_key FROM command_deduplication "
                                   "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                    before_nonces[name] = {row[0] for row in cursor.fetchall()}
            with identity.cursor() as cursor:
                for name, role in (('finance', 'FINANCE'),
                                   ('reviewer', 'MERCHANT_REVIEWER')):
                    cursor.execute('''INSERT INTO admin_user(
                        username,password_hash,display_name,role,status,
                        force_password_change,version)
                        VALUES(%s,%s,%s,%s,'ACTIVE',0,0)''',
                        (admin_names[name], PASSWORD_HASH,
                         '结算查询验收' + name, role))
                    admin_ids.append(cursor.lastrowid)
            with merchant.cursor() as cursor:
                for shop_id, name in zip(shops, ('结算一店', '结算二店')):
                    cursor.execute('''INSERT INTO shop(
                        id,name,type_id,address,x,y,sold,comments,score,status,
                        source_application_id,business_hours_json,activated_at,version)
                        VALUES(%s,%s,1,'验收路18号',120.1,30.2,0,0,50,'ACTIVE',%s,'{}',NOW(),0)''',
                        (shop_id, name + suffix, shop_id))
                rows = [
                    (accounts[0], phones[0], 'TENANT', 'ACTIVE', shops[0]),
                    (accounts[1], phones[1], 'MANAGER', 'ACTIVE', shops[1]),
                    (accounts[2], phones[2], 'VISITOR', 'NOT_APPLIED', None),
                ]
                for account_id, phone, role, status, shop_id in rows:
                    cursor.execute('''INSERT INTO merchant_account(
                        id,phone,password_hash,nickname,role,status,shop_id,version)
                        VALUES(%s,%s,%s,%s,%s,%s,%s,0)''',
                        (account_id, phone, PASSWORD_HASH, '结算查询验收' + suffix,
                         role, status, shop_id))
            with finance.cursor() as cursor:
                rows = [
                    (batches[0], shops[0], '2099-12-31', 'SUCCEEDED', 8800, None,
                     '2099-12-31 02:03:00'),
                    (batches[1], shops[1], '2099-12-31', 'FAILED', -1200,
                     'MOCK_CHANNEL_FAILED', '2099-12-31 02:04:00'),
                    (batches[2], shops[0], '2099-12-30', 'PROCESSING', 7700, None, None),
                    (batches[3], shops[1], '2099-12-29', 'SUCCEEDED', 6600, None,
                     '2099-12-29 02:02:00'),
                    (batches[4], shops[0], '2099-12-28', 'SUCCEEDED', 5500, None,
                     '2099-12-28 02:01:00'),
                ]
                for row in rows:
                    cursor.execute('''INSERT INTO settlement_batch(
                        id,shop_id,settlement_date,status,total_amount,failure_reason,
                        version,processed_time) VALUES(%s,%s,%s,%s,%s,%s,0,%s)''', row)

            admin_tokens = {name: post('/v1/admin/auth/login',
                {'username': username, 'password': 'Roamly123'})['data']['token']
                for name, username in admin_names.items()}
            for phone in phones:
                merchant_tokens.append(post('/v1/merchant/auth/password-sessions',
                    {'phone': phone, 'password': 'Roamly123'})['data']['accessToken'])

            unauthenticated = request('GET', '/v1/admin/settlements', expected=401)
            forbidden = request('GET', '/v1/admin/settlements',
                                admin_tokens['reviewer'], 403)
            inactive = request('GET', '/v1/merchant/settlements',
                               merchant_tokens[2], 403)
            invalid = request('GET', '/v1/admin/settlements/not-a-number',
                              admin_tokens['finance'], 400)
            invalid_page = request('GET', '/v1/merchant/settlements?size=101',
                                   merchant_tokens[0], 400)
            if unauthenticated.get('code') != 'UNAUTHORIZED' \
                    or forbidden.get('code') != 'ADMIN_FORBIDDEN' \
                    or inactive.get('code') != 'MERCHANT_ACTIVATION_REQUIRED' \
                    or invalid.get('code') != 'INVALID_ID' \
                    or invalid_page.get('code') != 'VALIDATION_FAILED':
                raise AssertionError('Settlement authentication or parameter errors differ')
            checks.append('authentication, SETTLEMENT_MANAGE, activation and parameters verified')

            admin_page = request('GET', '/v1/admin/settlements?page=1&size=3',
                                 admin_tokens['finance'])['data']
            expected_admin = [str(batches[1]), str(batches[0]), str(batches[2])]
            if [item['id'] for item in admin_page['items']] != expected_admin \
                    or admin_page['page'] != 1 or admin_page['size'] != 3 \
                    or admin_page['total'] < 5:
                raise AssertionError('Administrator settlement paging differs')
            failed = request('GET', f'/v1/admin/settlements/{batches[1]}',
                             admin_tokens['finance'])['data']
            if failed != {'id': str(batches[1]), 'shopId': str(shops[1]),
                           'settlementDate': '2099-12-31', 'status': 'FAILED',
                           'totalAmount': -1200, 'failureReason': 'MOCK_CHANNEL_FAILED',
                           'processedTime': '2099-12-31T02:04:00'}:
                raise AssertionError('Administrator settlement detail differs')
            checks.append('administrator stable paging and seven-field detail verified')

            merchant_page = request('GET', '/v1/merchant/settlements?page=1&size=20',
                                    merchant_tokens[0])['data']
            expected_shop = [str(batches[0]), str(batches[2]), str(batches[4])]
            if [item['id'] for item in merchant_page['items']] != expected_shop \
                    or any(item['shopId'] != str(shops[0])
                           for item in merchant_page['items']):
                raise AssertionError('Merchant settlement isolation or ordering differs')
            own = request('GET', f'/v1/merchant/settlements/{batches[0]}',
                          merchant_tokens[0])['data']
            cross = request('GET', f'/v1/merchant/settlements/{batches[1]}',
                            merchant_tokens[0], 404)
            missing = request('GET', f'/v1/merchant/settlements/{base + 999}',
                              merchant_tokens[0], 404)
            if own['id'] != str(batches[0]) \
                    or cross.get('code') != 'SETTLEMENT_NOT_FOUND' \
                    or missing.get('code') != 'SETTLEMENT_NOT_FOUND':
                raise AssertionError('Merchant detail ownership hiding differs')
            checks.append('merchant shop isolation and cross-shop detail hiding verified')

            with finance.cursor() as cursor:
                cursor.execute('''SELECT id,shop_id,settlement_date,status,total_amount,
                    failure_reason,processed_time,version FROM settlement_batch
                    WHERE id IN (''' + ','.join(['%s'] * len(batches)) + ') ORDER BY id',
                    tuple(batches))
                facts_before_outage = cursor.fetchall()

            capture(ssh, 'docker stop -t 20 roamly-cloud-identity-1')
            stopped.add('identity')
            unavailable = request('GET', '/v1/admin/settlements',
                                  admin_tokens['finance'], 503, 35)
            if unavailable.get('code') != 'ADMIN_AUTH_SERVICE_UNAVAILABLE':
                raise AssertionError('Identity outage error differs')
            capture(ssh, 'docker start roamly-cloud-identity-1')
            stopped.remove('identity')
            wait_healthy(ssh, 'roamly-cloud-identity-1')
            request('GET', '/v1/admin/settlements?page=1&size=1',
                    admin_tokens['finance'])

            capture(ssh, 'docker stop -t 20 roamly-cloud-merchant-1')
            stopped.add('merchant')
            unavailable = request('GET', '/v1/merchant/settlements',
                                  merchant_tokens[0], 503, 35)
            if unavailable.get('code') != 'MERCHANT_AUTH_SERVICE_UNAVAILABLE':
                raise AssertionError('Merchant outage error differs')
            capture(ssh, 'docker start roamly-cloud-merchant-1')
            stopped.remove('merchant')
            wait_healthy(ssh, 'roamly-cloud-merchant-1')
            request('GET', '/v1/merchant/settlements?page=1&size=1', merchant_tokens[0])
            checks.append('identity and merchant outages fail closed and recover')

            finance_api = openapi(finance_port)
            verify_refs(finance_api)
            paths = finance_api.get('paths', {})
            operations = {
                ('/v1/admin/settlements', 'get'): 'listAdminSettlements',
                ('/v1/admin/settlements/{id}', 'get'): 'getAdminSettlement',
                ('/v1/merchant/settlements', 'get'): 'listMerchantSettlements',
                ('/v1/merchant/settlements/{id}', 'get'): 'getMerchantSettlement',
            }
            for (path, method), operation_id in operations.items():
                operation = paths.get(path, {}).get(method, {})
                if operation.get('operationId') != operation_id \
                        or operation.get('security') != [{'BearerAuth': []}]:
                    raise AssertionError('Settlement OpenAPI operation differs')
            if any(code not in paths['/v1/admin/settlements/{id}']['get']['responses']
                   for code in ('200', '400', '401', '403', '404', '503')) \
                    or any(code not in paths['/v1/merchant/settlements']['get']['responses']
                           for code in ('200', '400', '401', '403', '503')):
                raise AssertionError('Settlement OpenAPI response contract differs')
            request('GET', '/internal/v1/settlements/1', expected=404)
            checks.append('actual OpenAPI references, security and Gateway isolation verified')

            with root.cursor() as cursor:
                cursor.execute("SELECT version FROM roamly_finance.flyway_schema_history "
                               "WHERE success=1 ORDER BY installed_rank DESC LIMIT 1")
                if cursor.fetchone()[0] != '7':
                    raise AssertionError('Finance V7 was not applied')
                cursor.execute("SELECT column_name,seq_in_index "
                    "FROM information_schema.statistics "
                    "WHERE table_schema='roamly_finance' AND table_name='settlement_batch' "
                    "AND index_name='idx_settlement_batch_date_id' ORDER BY seq_in_index")
                if cursor.fetchall() != (('settlement_date', 1), ('id', 2)):
                    raise AssertionError('Finance V7 settlement index differs')
            try:
                with finance.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM roamly_merchant.merchant_account')
                raise AssertionError('Finance account crossed into merchant database')
            except pymysql.err.OperationalError as error:
                if error.args[0] != 1142:
                    raise
            with finance.cursor() as cursor:
                cursor.execute('''SELECT id,shop_id,settlement_date,status,total_amount,
                    failure_reason,processed_time,version FROM settlement_batch
                    WHERE id IN (''' + ','.join(['%s'] * len(batches)) + ') ORDER BY id',
                    tuple(batches))
                if cursor.fetchall() != facts_before_outage:
                    raise AssertionError('Read-only settlement queries changed business facts')
            checks.append('finance V7, cross-database denial and zero business writes verified')
        finally:
            for service in tuple(stopped):
                try:
                    capture(ssh, 'docker start roamly-cloud-' + service + '-1')
                    wait_healthy(ssh, 'roamly-cloud-' + service + '-1')
                except Exception:
                    pass
            for token in admin_tokens.values():
                try:
                    request('POST', '/v1/admin/auth/logout', token, 204)
                except Exception:
                    pass
            for token in merchant_tokens:
                try:
                    request('POST', '/v1/merchant/auth/logout', token, 204)
                except Exception:
                    pass
            with finance.cursor() as cursor:
                cursor.execute('DELETE FROM settlement_batch WHERE id IN ('
                    + ','.join(['%s'] * len(batches)) + ')', tuple(batches))
            for name, connection in (('identity', identity), ('merchant', merchant)):
                with connection.cursor() as cursor:
                    cursor.execute("SELECT idempotency_key FROM command_deduplication "
                                   "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                    added = {row[0] for row in cursor.fetchall()} - before_nonces[name]
                    if added:
                        cursor.execute("DELETE FROM command_deduplication WHERE "
                            "command_type='INTERNAL_REQUEST_NONCE' AND idempotency_key IN ("
                            + ','.join(['%s'] * len(added)) + ')', tuple(added))
            with identity.cursor() as cursor:
                if admin_ids:
                    cursor.execute('DELETE FROM admin_user WHERE id IN ('
                        + ','.join(['%s'] * len(admin_ids)) + ')', tuple(admin_ids))
            with merchant.cursor() as cursor:
                cursor.execute('DELETE FROM merchant_account WHERE id IN ('
                    + ','.join(['%s'] * len(accounts)) + ')', tuple(accounts))
                cursor.execute('DELETE FROM shop WHERE id IN (%s,%s)', tuple(shops))
            with identity.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM admin_user WHERE id IN ('
                    + ','.join(['%s'] * len(admin_ids)) + ')', tuple(admin_ids))
                fixture_rows['identityAdmins'] = cursor.fetchone()[0]
            with merchant.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM merchant_account WHERE id IN ('
                    + ','.join(['%s'] * len(accounts)) + ')', tuple(accounts))
                fixture_rows['merchantAccounts'] = cursor.fetchone()[0]
                cursor.execute('SELECT COUNT(*) FROM shop WHERE id IN (%s,%s)', tuple(shops))
                fixture_rows['shops'] = cursor.fetchone()[0]
            with finance.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM settlement_batch WHERE id IN ('
                    + ','.join(['%s'] * len(batches)) + ')', tuple(batches))
                fixture_rows['settlementBatches'] = cursor.fetchone()[0]
            identity.close(); merchant.close(); finance.close(); root.close()

    if any(fixture_rows.values()):
        raise AssertionError('Settlement query verification fixtures remain')
    checks.append('administrator, merchant, shop, settlement and nonce fixtures cleaned')
    return {'checks': checks, 'fixtureRows': fixture_rows,
            'financeOpenApi': finance_api,
            'verifiedAt': datetime.now(timezone.utc).isoformat()}
