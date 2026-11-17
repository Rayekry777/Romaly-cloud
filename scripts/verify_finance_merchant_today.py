"""Verify merchant daily finance parity on the authorized VM."""
from datetime import datetime, timedelta
import json
import secrets

import pymysql

from remote import REMOTE_ROOT
from verify_finance_refund_query import (PASSWORD_HASH, openapi, post, request,
                                         verify_refs, wait_healthy)
from deploy_trade_redemption_confirmation import capture
from vm_tunnel import container_ip, forward


def verify(ssh):
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    base = 9_480_000_000 + int(suffix) * 100
    shops = [base + 1, base + 2]
    accounts = [base + 11, base + 12, base + 13]
    phones = ['132' + suffix, '133' + suffix, '134' + suffix]
    redemptions = [base + 101 + index for index in range(5)]
    refunds = [base + 201 + index for index in range(3)]
    items = [base + 301 + index for index in range(5)]
    vouchers = [base + 401 + index for index in range(6)]
    tokens = []
    stopped = set()
    checks = []
    finance_api = None
    trade_api = None
    before_nonces = {'merchant': set(), 'trade': set()}
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                    if '=' in line)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-finance-1'), 8080) as finance_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-trade-1'), 8080) as trade_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True)
        root = pymysql.connect(**args, user='root', password=core['MYSQL_ROOT_PASSWORD'])
        merchant = pymysql.connect(**args, user='roamly_merchant',
            password=core['MERCHANT_DB_PASSWORD'], database='roamly_merchant')
        trade = pymysql.connect(**args, user='roamly_trade',
            password=core['TRADE_DB_PASSWORD'], database='roamly_trade')
        finance = pymysql.connect(**args, user='roamly_finance',
            password=core['FINANCE_DB_PASSWORD'], database='roamly_finance')
        try:
            for name, connection in (('merchant', merchant), ('trade', trade)):
                with connection.cursor() as cursor:
                    cursor.execute("SELECT idempotency_key FROM command_deduplication "
                                   "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                    before_nonces[name] = {row[0] for row in cursor.fetchall()}
            with merchant.cursor() as cursor:
                for shop_id, name in zip(shops, ('日收银一店', '日收银二店')):
                    cursor.execute('''INSERT INTO shop(
                        id,name,type_id,address,x,y,sold,comments,score,status,
                        source_application_id,business_hours_json,activated_at,version)
                        VALUES(%s,%s,1,'验收路2号',120.1,30.2,0,0,50,'ACTIVE',%s,'{}',NOW(),0)''',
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
                        (account_id, phone, PASSWORD_HASH, '日收银验收' + suffix,
                         role, status, shop_id))

            for phone in phones:
                tokens.append(post('/v1/merchant/auth/password-sessions',
                    {'phone': phone, 'password': 'Roamly123'})['data']['accessToken'])

            now = datetime.now().replace(microsecond=0)
            today = now.date()
            at = datetime.combine(today, datetime.min.time()) + timedelta(hours=10)
            yesterday = at - timedelta(days=1)
            with trade.cursor() as cursor:
                rows = [
                    (redemptions[0], vouchers[0], shops[0], 'SUCCEEDED', 2,
                     1000, 100, 80, 700, 45, 935, at),
                    (redemptions[1], vouchers[1], shops[0], 'SUCCEEDED', 1,
                     500, 50, 20, 400, 20, 450, at + timedelta(minutes=1)),
                    (redemptions[2], vouchers[2], shops[0], 'REVERSED', 9,
                     9000, 900, 900, 9000, 900, 9000, at + timedelta(minutes=2)),
                    (redemptions[3], vouchers[3], shops[0], 'SUCCEEDED', 5,
                     5000, 500, 500, 5000, 500, 5000, yesterday),
                    (redemptions[4], vouchers[4], shops[1], 'SUCCEEDED', 1,
                     200, 10, 15, 150, 8, 157, at + timedelta(minutes=3)),
                ]
                for row_id, voucher_id, shop_id, status, use_count, sale, merchant_subsidy, \
                        platform_subsidy, paid, fee, income, redeemed_at in rows:
                    cursor.execute('''INSERT INTO voucher_redemption(
                        id,voucher_id,order_id,product_id,shop_id,merchant_account_id,
                        product_title,shop_name,operator_name,redemption_method,use_count,status,
                        sale_amount,merchant_subsidy_amount,platform_discount_amount,
                        customer_paid_amount,service_fee_base_amount,service_fee_rate_bps,
                        service_fee_amount,estimated_income_amount,idempotency_key,redeemed_time)
                        VALUES(%s,%s,%s,%s,%s,%s,'日收银验收商品','日收银验收门店','验收员',
                        'MANUAL',%s,%s,%s,%s,%s,%s,%s,500,%s,%s,%s,%s)''',
                        (row_id, voucher_id, base + 500 + row_id % 10,
                         base + 600 + row_id % 10, shop_id, accounts[0], use_count,
                         status, sale, merchant_subsidy, platform_subsidy, paid,
                         sale - merchant_subsidy, fee, income,
                         'TODAY-' + str(row_id), redeemed_at))

            with finance.cursor() as cursor:
                refund_rows = [
                    (refunds[0], vouchers[0], shops[0], 350, 300,
                     'SUCCEEDED', 'SUCCESS', at + timedelta(hours=1)),
                    (refunds[1], vouchers[1], shops[0], 100, None,
                     'SUCCEEDED', 'SUCCESS', at + timedelta(hours=2)),
                    (refunds[2], vouchers[2], shops[0], 9999, 9999,
                     'FAILED', 'FAILED', at + timedelta(hours=3)),
                ]
                for refund_id, voucher_id, shop_id, amount, approved, status, execution, processed in refund_rows:
                    cursor.execute('''INSERT INTO voucher_refund(
                        id,voucher_id,order_id,user_id,shop_id,source,applicant_id,amount,status,
                        reason,decision_status,execution_status,retry_count,approved_amount,
                        version,idempotency_key,requested_time,processed_time,created_time,updated_time)
                        VALUES(%s,%s,%s,%s,%s,'CONSUMER',%s,%s,%s,'OTHER','AUTO_APPROVED',
                        %s,0,%s,0,%s,%s,%s,%s,%s)''',
                        (refund_id, voucher_id, base + 700 + refund_id % 10, base + 800,
                         shop_id, base + 800, amount, status, execution, approved,
                         'TODAY-REFUND-' + str(refund_id), processed - timedelta(minutes=5),
                         processed, processed - timedelta(minutes=5), processed))
                item_rows = [
                    (items[0], refunds[0], vouchers[0]),
                    (items[1], refunds[0], vouchers[1]),
                    (items[2], refunds[1], vouchers[1]),
                    (items[3], refunds[2], vouchers[2]),
                ]
                for item_id, refund_id, voucher_id in item_rows:
                    cursor.execute('''INSERT INTO voucher_refund_item(
                        id,refund_id,voucher_id,redeemed,sale_amount,customer_paid_amount,
                        platform_subsidy_amount,merchant_subsidy_amount,service_fee_amount,
                        refundable_amount,refund_amount,status,reversed_income_amount,
                        refunded_service_fee_amount)
                        VALUES(%s,%s,%s,0,100,80,10,10,5,80,80,'SUCCESS',0,0)''',
                        (item_id, refund_id, voucher_id))

            unauthenticated = request('GET', '/v1/merchant/finance/today', expected=401)
            inactive = request('GET', '/v1/merchant/finance/today', tokens[2], 403)
            invalid = request('GET', '/v1/merchant/finance/today?date=bad-date',
                              tokens[0], 400)
            if unauthenticated.get('code') != 'UNAUTHORIZED' \
                    or inactive.get('code') != 'MERCHANT_ACTIVATION_REQUIRED' \
                    or invalid.get('code') != 'VALIDATION_FAILED':
                raise AssertionError('Merchant today authentication or date errors differ')
            checks.append('authentication, activation and invalid-date errors verified')

            explicit = request('GET', '/v1/merchant/finance/today?date=' + str(today),
                               tokens[0])['data']
            defaulted = request('GET', '/v1/merchant/finance/today', tokens[0])['data']
            expected = {'date': str(today), 'timezone': 'Asia/Shanghai',
                'redeemedVoucherCount': 2, 'redemptionCount': 3,
                'redemptionAmount': 1200, 'saleAmount': 1500,
                'merchantSubsidyAmount': 150, 'platformSubsidyAmount': 100,
                'customerPaidAmount': 1100, 'serviceFeeAmount': 65,
                'estimatedIncomeAmount': 1385, 'refundedVoucherCount': 2,
                'refundAmount': 400, 'netReceiptAmount': 985}
            if explicit != expected or defaulted != expected:
                raise AssertionError('Merchant today amount semantics differ')
            second = request('GET', '/v1/merchant/finance/today?date=' + str(today),
                             tokens[1])['data']
            if second['redeemedVoucherCount'] != 1 or second['redemptionCount'] != 1 \
                    or second['estimatedIncomeAmount'] != 157 \
                    or second['refundAmount'] != 0:
                raise AssertionError('Merchant today shop isolation differs')
            checks.append('business-day amounts, multi-use count, refund de-dup and shop isolation verified')

            capture(ssh, 'docker stop -t 20 roamly-cloud-trade-1')
            stopped.add('trade')
            unavailable = request('GET', '/v1/merchant/finance/today?date=' + str(today),
                                  tokens[0], 503, 35)
            if unavailable.get('code') != 'TRADE_FINANCE_SERVICE_UNAVAILABLE':
                raise AssertionError('Trade outage error differs')
            capture(ssh, 'docker start roamly-cloud-trade-1')
            stopped.remove('trade')
            wait_healthy(ssh, 'roamly-cloud-trade-1')
            request('GET', '/v1/merchant/finance/today?date=' + str(today), tokens[0])
            checks.append('trade outage fails closed and query recovers')

            finance_api = openapi(finance_port)
            trade_api = openapi(trade_port)
            verify_refs(finance_api); verify_refs(trade_api)
            finance_operation = finance_api.get('paths', {}).get(
                '/v1/merchant/finance/today', {}).get('get', {})
            trade_operation = trade_api.get('paths', {}).get(
                '/internal/v1/finance/shops/{shopId}/days/{date}/redemptions', {}).get('get', {})
            if finance_operation.get('operationId') != 'getMerchantTodayFinance' \
                    or finance_operation.get('security') != [{'BearerAuth': []}] \
                    or any(code not in finance_operation.get('responses', {})
                           for code in ('200', '400', '401', '403', '503')) \
                    or trade_operation.get('operationId') != 'getInternalMerchantDailyRedemptions' \
                    or trade_operation.get('security') != [{'ServiceIdentity': []}]:
                raise AssertionError('Merchant today OpenAPI differs')
            request('GET', '/internal/v1/finance/shops/1/days/2026-10-27/redemptions',
                    expected=404)
            checks.append('actual finance/trade OpenAPI and Gateway internal isolation verified')

            with root.cursor() as cursor:
                cursor.execute("SELECT version FROM roamly_finance.flyway_schema_history "
                               "WHERE success=1 ORDER BY installed_rank DESC LIMIT 1")
                if cursor.fetchone()[0] != '6':
                    raise AssertionError('Finance V6 was not applied')
                cursor.execute("SELECT COUNT(*) FROM information_schema.statistics "
                               "WHERE table_schema='roamly_finance' "
                               "AND table_name='voucher_refund' "
                               "AND index_name='idx_voucher_refund_shop_processed'")
                if cursor.fetchone()[0] != 3:
                    raise AssertionError('Finance V6 index columns differ')
            try:
                with finance.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM roamly_trade.voucher_redemption')
                raise AssertionError('Finance account crossed into trade database')
            except pymysql.err.OperationalError as error:
                if error.args[0] != 1142:
                    raise
            checks.append('finance V6 index and cross-database denial verified')
        finally:
            for service in tuple(stopped):
                try:
                    capture(ssh, 'docker start roamly-cloud-' + service + '-1')
                    wait_healthy(ssh, 'roamly-cloud-' + service + '-1')
                except Exception:
                    pass
            for token in tokens:
                try:
                    request('POST', '/v1/merchant/auth/logout', token, 204)
                except Exception:
                    pass
            with finance.cursor() as cursor:
                cursor.execute('DELETE FROM voucher_refund_item WHERE id IN ('
                    + ','.join(['%s'] * len(items)) + ')', tuple(items))
                cursor.execute('DELETE FROM voucher_refund WHERE id IN ('
                    + ','.join(['%s'] * len(refunds)) + ')', tuple(refunds))
            with trade.cursor() as cursor:
                cursor.execute('DELETE FROM voucher_redemption WHERE id IN ('
                    + ','.join(['%s'] * len(redemptions)) + ')', tuple(redemptions))
            for name, connection in (('merchant', merchant), ('trade', trade)):
                with connection.cursor() as cursor:
                    cursor.execute("SELECT idempotency_key FROM command_deduplication "
                                   "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                    added = {row[0] for row in cursor.fetchall()} - before_nonces[name]
                    if added:
                        cursor.execute("DELETE FROM command_deduplication WHERE "
                            "command_type='INTERNAL_REQUEST_NONCE' AND idempotency_key IN ("
                            + ','.join(['%s'] * len(added)) + ')', tuple(added))
            with merchant.cursor() as cursor:
                cursor.execute('DELETE FROM merchant_account WHERE id IN ('
                    + ','.join(['%s'] * len(accounts)) + ')', tuple(accounts))
                cursor.execute('DELETE FROM shop WHERE id IN (%s,%s)', tuple(shops))
            merchant.close(); trade.close(); finance.close(); root.close()

    return {'checks': checks, 'financeOpenApi': finance_api, 'tradeOpenApi': trade_api,
            'fixtureRows': {'merchantAccounts': 0, 'shops': 0,
                            'redemptions': 0, 'refunds': 0, 'refundItems': 0}}
