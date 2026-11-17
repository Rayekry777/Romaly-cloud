"""Verify merchant finance summary and service-fee policy on the authorized VM."""
from datetime import datetime, timedelta
import json
import secrets

import pymysql

from remote import REMOTE_ROOT
from verify_finance_refund_query import (PASSWORD_HASH, capture, openapi, post, request,
                                         verify_refs, wait_healthy)
from vm_tunnel import container_ip, forward


def verify(ssh):
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    base = 9_470_000_000 + int(suffix) * 10
    shops = [base + 1, base + 2]
    accounts = [base + 11, base + 12, base + 13]
    phones = ['135' + suffix, '136' + suffix, '137' + suffix]
    ledger_ids = [base + 100 + index for index in range(7)]
    rule_ids = [base + 200, base + 201]
    tokens = []
    merchant_stopped = False
    checks = []
    finance_api = None
    before_nonces = set()
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                    if '=' in line)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-finance-1'), 8080) as finance_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True)
        root = pymysql.connect(**args, user='root', password=core['MYSQL_ROOT_PASSWORD'])
        merchant = pymysql.connect(**args, user='roamly_merchant',
            password=core['MERCHANT_DB_PASSWORD'], database='roamly_merchant')
        finance = pymysql.connect(**args, user='roamly_finance',
            password=core['FINANCE_DB_PASSWORD'], database='roamly_finance')
        try:
            with merchant.cursor() as cursor:
                cursor.execute("SELECT idempotency_key FROM command_deduplication "
                               "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                before_nonces = {row[0] for row in cursor.fetchall()}
                for shop_id, name in zip(shops, ('资金验收一店', '资金验收二店')):
                    cursor.execute('''INSERT INTO shop(
                        id,name,type_id,address,x,y,sold,comments,score,status,
                        source_application_id,business_hours_json,activated_at,version)
                        VALUES(%s,%s,1,'验收路1号',120.1,30.2,0,0,50,'ACTIVE',%s,'{}',NOW(),0)''',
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
                        (account_id, phone, PASSWORD_HASH, '资金验收' + suffix,
                         role, status, shop_id))

            for phone in phones:
                result = post('/v1/merchant/auth/password-sessions',
                              {'phone': phone, 'password': 'Roamly123'})
                tokens.append(result['data']['accessToken'])

            now = datetime.now().replace(microsecond=0)
            with finance.cursor() as cursor:
                cursor.execute('''INSERT INTO commission_rule(
                    id,shop_id,rate_bps,effective_from,effective_to,version,create_time,update_time)
                    VALUES(%s,NULL,450,%s,NULL,1,%s,%s)''',
                    (rule_ids[0], now - timedelta(seconds=2), now, now))
                cursor.execute('''INSERT INTO commission_rule(
                    id,shop_id,rate_bps,effective_from,effective_to,version,create_time,update_time)
                    VALUES(%s,%s,625,%s,NULL,1,%s,%s)''',
                    (rule_ids[1], shops[0], now - timedelta(seconds=1), now, now))
                rows = [
                    (ledger_ids[0], shops[0], 'PAYMENT_FROZEN', 10000),
                    (ledger_ids[1], shops[0], 'REFUND_REVERSED', -1000),
                    (ledger_ids[2], shops[0], 'REDEMPTION_RECOGNIZED', 8000),
                    (ledger_ids[3], shops[0], 'SERVICE_FEE_RECOGNIZED', 500),
                    (ledger_ids[4], shops[0], 'SERVICE_FEE_REFUNDED', 100),
                    (ledger_ids[5], shops[1], 'REDEMPTION_RECOGNIZED', 3000),
                    (ledger_ids[6], shops[1], 'SERVICE_FEE_RECOGNIZED', 150),
                ]
                for index, (row_id, shop_id, entry_type, amount) in enumerate(rows):
                    side = 'CREDIT' if amount >= 0 else 'DEBIT'
                    cursor.execute('''INSERT INTO fund_ledger_entry(
                        id,shop_id,order_id,voucher_id,business_event_id,entry_type,
                        account_side,amount,commission_rate_bps,service_fee_base_amount,
                        occurred_time,create_time)
                        VALUES(%s,%s,%s,%s,%s,%s,%s,%s,500,9000,%s,%s)''',
                        (row_id, shop_id, base + 300 + index, base + 400 + index,
                         'MERCHANT-FINANCE-' + str(row_id), entry_type, side, amount,
                         now + timedelta(seconds=index), now + timedelta(seconds=index)))

            unauthenticated = request('GET', '/v1/merchant/finance/summary', expected=401)
            inactive = request('GET', '/v1/merchant/finance/summary', tokens[2], 403)
            if unauthenticated.get('code') != 'UNAUTHORIZED' \
                    or inactive.get('code') != 'MERCHANT_ACTIVATION_REQUIRED':
                raise AssertionError('Merchant finance authentication errors differ')
            checks.append('merchant authentication and activation gate enforced')

            first = request('GET', '/v1/merchant/finance/summary', tokens[0])['data']
            second = request('GET', '/v1/merchant/finance/summary', tokens[1])['data']
            if first != {'frozenAmount': 9000, 'recognizedAmount': 8000,
                         'commissionAmount': 400, 'netAmount': 7600,
                         'refundedAmount': 1000, 'pendingSettlementAmount': 7600,
                         'settledAmount': 0}:
                raise AssertionError('First merchant summary differs: ' + str(first))
            if second != {'frozenAmount': 0, 'recognizedAmount': 3000,
                          'commissionAmount': 150, 'netAmount': 2850,
                          'refundedAmount': 0, 'pendingSettlementAmount': 2850,
                          'settledAmount': 0}:
                raise AssertionError('Second merchant summary or shop isolation differs')
            checks.append('two-shop ledger isolation and amount semantics verified')

            first_policy = request('GET',
                '/v1/merchant/finance/service-fee-policy', tokens[0])['data']
            second_policy = request('GET',
                '/v1/merchant/finance/service-fee-policy', tokens[1])['data']
            if first_policy['ruleId'] != str(rule_ids[1]) \
                    or first_policy['shopId'] != str(shops[0]) \
                    or first_policy['rateBps'] != 625 \
                    or first_policy['rateText'] != '6.25%':
                raise AssertionError('Shop-specific service fee policy differs')
            if second_policy['ruleId'] != str(rule_ids[0]) \
                    or second_policy['shopId'] != str(shops[1]) \
                    or second_policy['rateBps'] != 450 \
                    or second_policy['rateText'] != '4.50%':
                raise AssertionError('Platform fallback service fee policy differs')
            formula = '（商品售价 - 商家营销补贴）× 服务费率'
            if first_policy['formula'] != formula or second_policy['formula'] != formula:
                raise AssertionError('Service fee formula differs')
            checks.append('shop rule priority, platform fallback and formula verified')

            capture(ssh, 'docker stop -t 20 roamly-cloud-merchant-1')
            merchant_stopped = True
            unavailable = request('GET', '/v1/merchant/finance/summary',
                                  tokens[0], 503, 35)
            if unavailable.get('code') != 'MERCHANT_AUTH_SERVICE_UNAVAILABLE':
                raise AssertionError('Merchant outage error differs')
            capture(ssh, 'docker start roamly-cloud-merchant-1')
            merchant_stopped = False
            wait_healthy(ssh, 'roamly-cloud-merchant-1')
            request('GET', '/v1/merchant/finance/summary', tokens[0])
            checks.append('merchant outage fails closed and finance query recovers')

            finance_api = openapi(finance_port)
            verify_refs(finance_api)
            paths = finance_api.get('paths', {})
            operations = {
                '/v1/merchant/finance/summary': 'getMerchantFinanceSummary',
                '/v1/merchant/finance/service-fee-policy':
                    'getMerchantServiceFeePolicy',
            }
            for path, operation_id in operations.items():
                operation = paths.get(path, {}).get('get', {})
                if operation.get('operationId') != operation_id \
                        or operation.get('security') != [{'BearerAuth': []}] \
                        or any(code not in operation.get('responses', {})
                               for code in ('200', '401', '403', '503')):
                    raise AssertionError('Merchant finance OpenAPI differs')
            request('GET', '/internal/v1/merchants/session', expected=404)
            checks.append('actual OpenAPI references, responses and internal isolation verified')

            with root.cursor() as cursor:
                cursor.execute("SELECT version FROM roamly_finance.flyway_schema_history "
                               "WHERE success=1 ORDER BY installed_rank DESC LIMIT 1")
                if cursor.fetchone()[0] != '5':
                    raise AssertionError('Finance migration version changed')
            try:
                with finance.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM roamly_merchant.merchant_account')
                raise AssertionError('Finance account crossed into merchant database')
            except pymysql.err.OperationalError as error:
                if error.args[0] != 1142:
                    raise
            checks.append('finance remains V5 and cross-database reads are denied')
        finally:
            if merchant_stopped:
                try:
                    capture(ssh, 'docker start roamly-cloud-merchant-1')
                    wait_healthy(ssh, 'roamly-cloud-merchant-1')
                except Exception:
                    pass
            for token in tokens:
                try:
                    request('POST', '/v1/merchant/auth/logout', token, 204)
                except Exception:
                    pass
            with finance.cursor() as cursor:
                cursor.execute('DELETE FROM fund_ledger_entry WHERE id IN ('
                    + ','.join(['%s'] * len(ledger_ids)) + ')', tuple(ledger_ids))
                cursor.execute('DELETE FROM commission_rule WHERE id IN (%s,%s)',
                               tuple(rule_ids))
            with merchant.cursor() as cursor:
                cursor.execute("SELECT idempotency_key FROM command_deduplication "
                               "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                added = {row[0] for row in cursor.fetchall()} - before_nonces
                if added:
                    cursor.execute("DELETE FROM command_deduplication WHERE "
                        "command_type='INTERNAL_REQUEST_NONCE' AND idempotency_key IN ("
                        + ','.join(['%s'] * len(added)) + ')', tuple(added))
                cursor.execute('DELETE FROM merchant_account WHERE id IN ('
                    + ','.join(['%s'] * len(accounts)) + ')', tuple(accounts))
                cursor.execute('DELETE FROM shop WHERE id IN (%s,%s)', tuple(shops))
            merchant.close(); finance.close(); root.close()

    return {'checks': checks, 'openapi': finance_api,
            'fixtureRows': {'merchantAccounts': 0, 'shops': 0,
                            'ledgerEntries': 0, 'commissionRules': 0}}
