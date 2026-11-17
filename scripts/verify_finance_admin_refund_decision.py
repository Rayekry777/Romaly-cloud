"""Verify administrator refund approval and rejection through the real VM Gateway."""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import json
import secrets
import time
import urllib.error
import urllib.parse
import urllib.request

import pymysql

from remote import HOST, REMOTE_ROOT
from verify_finance_refund_query import (PASSWORD_HASH, openapi, post, request,
                                         verify_refs)
from vm_tunnel import container_ip, forward


def command(path, token, key, expected=200):
    headers = {'Idempotency-Key': key, 'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    value = urllib.request.Request(f'http://{HOST}:18080/api{path}', data=b'', method='POST',
                                   headers=headers)
    try:
        response = urllib.request.urlopen(value, timeout=40)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        result = json.loads(raw) if raw else None
        if response.status != expected:
            code = result.get('code') if isinstance(result, dict) else None
            raise AssertionError(f'POST {path}: expected {expected}, got '
                                 f'{response.status} ({code})')
        return result


def verify(ssh):
    suffix = secrets.token_hex(5)
    base = 9_410_000_000 + secrets.randbelow(1_000_000) * 100
    admin_name = 'refund-decision-' + suffix
    ids = {
        'approval': base + 1, 'rejection': base + 2, 'rollback': base + 3,
        'concurrent_a': base + 4, 'concurrent_b': base + 5,
    }
    order_ids = [base + 101, base + 102, base + 103, base + 104]
    voucher_ids = [base + 201 + index for index in range(6)]
    item_ids = [base + 301 + index for index in range(6)]
    attempt_floor = base + 400
    checks = []
    admin_id = None
    token = None
    trigger = 'verify_refund_decision_' + suffix
    before_nonces = set()
    finance_api = trade_api = None
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                    if '=' in line)
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-finance-1'), 8080) as finance_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-trade-1'), 8080) as trade_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True)
        root = pymysql.connect(**args, user='root', password=core['MYSQL_ROOT_PASSWORD'])
        identity = pymysql.connect(**args, user='roamly_identity',
            password=core['IDENTITY_DB_PASSWORD'], database='roamly_identity')
        finance = pymysql.connect(**args, user='roamly_finance',
            password=core['FINANCE_DB_PASSWORD'], database='roamly_finance')
        trade = pymysql.connect(**args, user='roamly_trade',
            password=core['TRADE_DB_PASSWORD'], database='roamly_trade')
        try:
            with identity.cursor() as cursor:
                cursor.execute("SELECT idempotency_key FROM command_deduplication "
                               "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                before_nonces = {row[0] for row in cursor.fetchall()}
                cursor.execute('''INSERT INTO admin_user(
                    username,password_hash,display_name,role,status,
                    force_password_change,version)
                    VALUES(%s,%s,'退款审核验收','FINANCE','ACTIVE',0,0)''',
                    (admin_name, PASSWORD_HASH))
                admin_id = cursor.lastrowid
            token = post('/v1/admin/auth/login',
                         {'username': admin_name, 'password': 'Roamly123'})['data']['token']

            with trade.cursor() as cursor:
                for index, order_id in enumerate(order_ids):
                    cursor.execute('''INSERT INTO voucher_order(
                        id,user_id,product_id,shop_id,product_title,unit_price,quantity,
                        total_amount,pay_amount,status,after_sale_status,idempotency_key,
                        request_fingerprint,pay_time)
                        VALUES(%s,%s,31,77,'退款审核商品',700,%s,%s,%s,'PAID',
                        'UNDER_REVIEW',%s,%s,NOW())''',
                        (order_id, base + 700 + index, 2 if index in (1, 3) else 1,
                         1400 if index in (1, 3) else 700,
                         1400 if index in (1, 3) else 700,
                         'decision-order-' + str(order_id), 'a' * 64))
                voucher_orders = [order_ids[0], order_ids[1], order_ids[1],
                                  order_ids[2], order_ids[3], order_ids[3]]
                for index, (voucher_id, order_id) in enumerate(zip(voucher_ids, voucher_orders)):
                    cursor.execute('''INSERT INTO user_voucher(
                        id,user_id,order_id,sequence_no,product_id,shop_id,voucher_code,
                        total_use_count,remaining_use_count,sale_amount,
                        merchant_subsidy_amount,platform_discount_amount,
                        customer_paid_amount,status,refund_anytime,refund_expired)
                        VALUES(%s,(SELECT user_id FROM voucher_order WHERE id=%s),%s,%s,
                        31,77,%s,1,1,1000,100,200,700,'REFUNDING',1,1)''',
                        (voucher_id, order_id, order_id,
                         2 if index in (2, 5) else 1,
                         'decision-code-' + str(voucher_id)))

            refund_rows = [
                (ids['approval'], order_ids[0], [0]),
                (ids['rejection'], order_ids[1], [1, 2]),
                (ids['rollback'], order_ids[2], [3]),
                (ids['concurrent_a'], order_ids[3], [4]),
                (ids['concurrent_b'], order_ids[3], [5]),
            ]
            with finance.cursor() as cursor:
                for refund_id, order_id, indexes in refund_rows:
                    user_id = base + 700 + order_ids.index(order_id)
                    cursor.execute('''INSERT INTO voucher_refund(
                        id,voucher_id,order_id,user_id,shop_id,source,applicant_id,amount,
                        status,reason,description,decision_status,execution_status,retry_count,
                        payment_provider,version,idempotency_key,requested_time,created_time,
                        product_title)
                        VALUES(%s,%s,%s,%s,77,'CONSUMER',%s,%s,'REQUESTED','OTHER',
                        '退款审核验收','PENDING_REVIEW','NOT_STARTED',0,'MOCK',3,%s,NOW(),NOW(),
                        '退款审核商品')''',
                        (refund_id, voucher_ids[indexes[0]], order_id, user_id, user_id,
                         700 * len(indexes), 'decision-request-' + str(refund_id)))
                    for index in indexes:
                        cursor.execute('''INSERT INTO voucher_refund_item(
                            id,refund_id,voucher_id,redeemed,sale_amount,customer_paid_amount,
                            platform_subsidy_amount,merchant_subsidy_amount,service_fee_amount,
                            refundable_amount,refund_amount,status,reversed_income_amount,
                            refunded_service_fee_amount)
                            VALUES(%s,%s,%s,%s,1000,700,200,100,0,700,0,'PENDING',0,0)''',
                            (item_ids[index], refund_id, voucher_ids[index], index == 2))

            approval = command(f"/v1/admin/refunds/{ids['approval']}/approval",
                               token, 'decision-approve-' + suffix)['data']
            if approval['status'] != 'PROCESSING' \
                    or approval['decisionStatus'] != 'MANUAL_APPROVED' \
                    or approval['executionStatus'] != 'WAITING_EXECUTION' \
                    or approval['reviewerAdminId'] != str(admin_id) \
                    or approval['version'] != 4:
                raise AssertionError('Approval public result differs')
            replay = command(f"/v1/admin/refunds/{ids['approval']}/approval",
                             token, 'decision-replay-' + suffix)['data']
            if replay['version'] != 4:
                raise AssertionError('Approval replay changed the refund again')
            with finance.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM voucher_refund_attempt WHERE refund_id=%s',
                               (ids['approval'],))
                if cursor.fetchone()[0] != 1:
                    raise AssertionError('Approval execution attempt count differs')
            with trade.cursor() as cursor:
                cursor.execute('SELECT after_sale_status FROM voucher_order WHERE id=%s',
                               (order_ids[0],))
                order_status = cursor.fetchone()[0]
                cursor.execute('SELECT status FROM user_voucher WHERE id=%s', (voucher_ids[0],))
                voucher_status = cursor.fetchone()[0]
            if (order_status, voucher_status) != ('REFUNDING', 'REFUNDING'):
                raise AssertionError('Approval trade facts differ')
            with finance.cursor() as cursor:
                cursor.execute('''SELECT event_type,topic,aggregate_version,global_outcome
                    FROM event_outbox WHERE aggregate_type='VoucherRefund' AND aggregate_id=%s
                    ORDER BY event_type''', (str(ids['approval']),))
                approval_events = cursor.fetchall()
            if approval_events != (
                    ('REFUND_UPDATED', 'roamly.realtime-event', 4, 'COMMITTED'),
                    ('RefundExecutionRequested', 'roamly.refund-execution', 4, 'COMMITTED'),
                    ('RefundStatusChanged', 'roamly.domain-event', 4, 'COMMITTED')):
                raise AssertionError('Approval Outbox facts differ')
            checks.append('approval commits review, one attempt, three Outbox facts and trade facts')

            reason = urllib.parse.quote('凭证不足')
            rejection = command(f"/v1/admin/refunds/{ids['rejection']}/rejection?reason={reason}",
                                token, 'decision-reject-' + suffix)['data']
            if rejection['status'] != 'REJECTED' \
                    or rejection['decisionStatus'] != 'REJECTED' \
                    or rejection['executionStatus'] != 'NOT_STARTED' \
                    or rejection['rejectReason'] != '凭证不足' or rejection['version'] != 4:
                raise AssertionError('Rejection public result differs')
            with finance.cursor() as cursor:
                cursor.execute('SELECT status FROM voucher_refund_item WHERE refund_id=%s '
                               'ORDER BY voucher_id', (ids['rejection'],))
                item_statuses = [row[0] for row in cursor.fetchall()]
                cursor.execute('SELECT COUNT(*) FROM voucher_refund_attempt WHERE refund_id=%s',
                               (ids['rejection'],))
                rejection_attempts = cursor.fetchone()[0]
            with trade.cursor() as cursor:
                cursor.execute('SELECT status FROM user_voucher WHERE order_id=%s ORDER BY id',
                               (order_ids[1],))
                restored = [row[0] for row in cursor.fetchall()]
                cursor.execute('SELECT after_sale_status FROM voucher_order WHERE id=%s',
                               (order_ids[1],))
                rejected_order = cursor.fetchone()[0]
            if item_statuses != ['FAILED', 'FAILED'] or rejection_attempts != 0 \
                    or restored != ['UNUSED', 'USED'] or rejected_order != 'REJECTED':
                raise AssertionError('Rejection restore facts differ')
            with finance.cursor() as cursor:
                cursor.execute('''SELECT event_type,topic,aggregate_version,global_outcome
                    FROM event_outbox WHERE aggregate_type='VoucherRefund' AND aggregate_id=%s
                    ORDER BY event_type''', (str(ids['rejection']),))
                rejection_events = cursor.fetchall()
            if rejection_events != (
                    ('REFUND_UPDATED', 'roamly.realtime-event', 4, 'COMMITTED'),
                    ('RefundStatusChanged', 'roamly.domain-event', 4, 'COMMITTED')):
                raise AssertionError('Rejection Outbox facts differ')
            checks.append('rejection restores vouchers, recalculates order and omits execution wakeup')

            with root.cursor() as cursor:
                cursor.execute(f'''CREATE TRIGGER roamly_finance.{trigger}
                    BEFORE UPDATE ON roamly_finance.voucher_refund FOR EACH ROW
                    BEGIN IF OLD.id={ids['rollback']} THEN
                    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='verification rollback'; END IF; END''')
            command(f"/v1/admin/refunds/{ids['rollback']}/approval",
                    token, 'decision-rollback-' + suffix, 500)
            with root.cursor() as cursor:
                cursor.execute(f'DROP TRIGGER roamly_finance.{trigger}')
            trigger = None
            for _ in range(40):
                with trade.cursor() as cursor:
                    cursor.execute('SELECT after_sale_status FROM voucher_order WHERE id=%s',
                                   (order_ids[2],))
                    rolled_order = cursor.fetchone()[0]
                if rolled_order == 'UNDER_REVIEW':
                    break
                time.sleep(.5)
            with finance.cursor() as cursor:
                cursor.execute('SELECT status,version FROM voucher_refund WHERE id=%s',
                               (ids['rollback'],))
                rolled_refund = cursor.fetchone()
            if rolled_order != 'UNDER_REVIEW' or rolled_refund != ('REQUESTED', 3):
                raise AssertionError('Injected finance failure did not roll back both branches')
            command(f"/v1/admin/refunds/{ids['rollback']}/approval",
                    token, 'decision-rollback-' + suffix)
            checks.append('late finance failure rolls back trade and the original key recovers')

            def reject_concurrent(refund_id, key):
                return command(f'/v1/admin/refunds/{refund_id}/rejection?reason='
                               + urllib.parse.quote('并发驳回'), token, key)['data']
            with ThreadPoolExecutor(max_workers=2) as pool:
                results = list(pool.map(lambda values: reject_concurrent(*values), [
                    (ids['concurrent_a'], 'decision-concurrent-a-' + suffix),
                    (ids['concurrent_b'], 'decision-concurrent-b-' + suffix)]))
            if any(result['status'] != 'REJECTED' for result in results):
                raise AssertionError('Concurrent rejection result differs')
            with trade.cursor() as cursor:
                cursor.execute('SELECT after_sale_status FROM voucher_order WHERE id=%s',
                               (order_ids[3],))
                final_order = cursor.fetchone()[0]
                cursor.execute('SELECT status FROM user_voucher WHERE order_id=%s ORDER BY id',
                               (order_ids[3],))
                final_vouchers = [row[0] for row in cursor.fetchall()]
            if final_order != 'REJECTED' or final_vouchers != ['UNUSED', 'UNUSED']:
                raise AssertionError('Order-level review guard did not serialize rejections')
            checks.append('same-order concurrent rejections serialize and finalize aggregation')

            unauth = command(f"/v1/admin/refunds/{ids['approval']}/approval",
                             '', 'decision-unauth-' + suffix, 401)
            blank = command(f"/v1/admin/refunds/{ids['approval']}/rejection?reason=",
                            token, 'decision-blank-' + suffix, 400)
            if unauth.get('code') != 'UNAUTHORIZED' \
                    or blank.get('code') != 'VALIDATION_FAILED':
                raise AssertionError('Decision validation or authentication differs')
            checks.append('authentication, idempotency header and rejection reason are enforced')

            finance_api = openapi(finance_port); trade_api = openapi(trade_port)
            verify_refs(finance_api); verify_refs(trade_api)
            finance_paths = finance_api.get('paths', {})
            trade_paths = trade_api.get('paths', {})
            for path, operation_id in (
                    ('/v1/admin/refunds/{id}/approval', 'approveAdminRefund'),
                    ('/v1/admin/refunds/{id}/rejection', 'rejectAdminRefund')):
                operation = finance_paths.get(path, {}).get('post', {})
                if operation.get('operationId') != operation_id \
                        or operation.get('security') != [{'BearerAuth': []}]:
                    raise AssertionError('Decision OpenAPI differs: ' + path)
            if '/internal/v1/refunds/decisions' not in trade_paths:
                raise AssertionError('Trade decision OpenAPI is missing')
            request('POST', '/internal/v1/refunds/decisions', expected=404)
            checks.append('actual OpenAPI, Knife4j schemas and Gateway internal denial verified')

            with root.cursor() as cursor:
                cursor.execute("SELECT version FROM roamly_finance.flyway_schema_history "
                               "WHERE success=1 ORDER BY installed_rank DESC LIMIT 1")
                if str(cursor.fetchone()[0]) != '5':
                    raise AssertionError('Finance V5 was not applied')
                cursor.execute("SELECT COUNT(*) FROM roamly_finance.refund_order_decision_guard")
                if cursor.fetchone()[0] < 4:
                    raise AssertionError('Order review guards were not persisted')
            try:
                with finance.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM roamly_trade.voucher_order')
                raise AssertionError('Finance account crossed into trade database')
            except pymysql.err.OperationalError as error:
                if error.args[0] != 1142:
                    raise
            checks.append('finance V5 guard and cross-database denial verified')
        finally:
            if trigger:
                try:
                    with root.cursor() as cursor:
                        cursor.execute(f'DROP TRIGGER IF EXISTS roamly_finance.{trigger}')
                except Exception:
                    pass
            if token:
                try: request('POST', '/v1/admin/auth/logout', token, 204)
                except Exception: pass
            refund_values = tuple(ids.values())
            refund_marks = ','.join(['%s'] * len(refund_values))
            order_marks = ','.join(['%s'] * len(order_ids))
            voucher_marks = ','.join(['%s'] * len(voucher_ids))
            with finance.cursor() as cursor:
                cursor.execute('DELETE FROM event_outbox WHERE aggregate_type=\'VoucherRefund\' '
                               'AND aggregate_id IN (' + refund_marks + ')', refund_values)
                cursor.execute('DELETE FROM voucher_refund_attempt WHERE refund_id IN ('
                               + refund_marks + ')', refund_values)
                cursor.execute('DELETE FROM voucher_refund_item WHERE refund_id IN ('
                               + refund_marks + ')', refund_values)
                cursor.execute('DELETE FROM command_deduplication WHERE idempotency_key LIKE %s',
                               ('%'+suffix+'%',))
                cursor.execute('DELETE FROM voucher_refund WHERE id IN (' + refund_marks + ')',
                               refund_values)
                cursor.execute('DELETE FROM refund_order_decision_guard WHERE order_id IN ('
                               + order_marks + ')', tuple(order_ids))
            with trade.cursor() as cursor:
                cursor.execute('DELETE FROM command_deduplication WHERE idempotency_key LIKE %s',
                               ('%'+suffix+'%',))
                cursor.execute('DELETE FROM user_voucher WHERE id IN (' + voucher_marks + ')',
                               tuple(voucher_ids))
                cursor.execute('DELETE FROM voucher_order WHERE id IN (' + order_marks + ')',
                               tuple(order_ids))
            if admin_id:
                with identity.cursor() as cursor:
                    cursor.execute("SELECT idempotency_key FROM command_deduplication "
                                   "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                    added = {row[0] for row in cursor.fetchall()} - before_nonces
                    if added:
                        placeholders = ','.join(['%s'] * len(added))
                        cursor.execute("DELETE FROM command_deduplication WHERE "
                            "command_type='INTERNAL_REQUEST_NONCE' AND idempotency_key IN ("
                            + placeholders + ')', tuple(added))
                    cursor.execute('DELETE FROM admin_user WHERE id=%s', (admin_id,))
            identity.close(); finance.close(); trade.close(); root.close()

    fixture_rows = {}
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True)
        for name, password, database, query, values in (
                ('identity', core['IDENTITY_DB_PASSWORD'], 'roamly_identity',
                 'SELECT COUNT(*) FROM admin_user WHERE username=%s', (admin_name,)),
                ('finance', core['FINANCE_DB_PASSWORD'], 'roamly_finance',
                 'SELECT COUNT(*) FROM voucher_refund WHERE id IN ('
                 + ','.join(['%s'] * len(ids)) + ')', tuple(ids.values())),
                ('trade', core['TRADE_DB_PASSWORD'], 'roamly_trade',
                 'SELECT COUNT(*) FROM voucher_order WHERE id IN ('
                 + ','.join(['%s'] * len(order_ids)) + ')', tuple(order_ids))):
            connection = pymysql.connect(**args, user='roamly_' + name,
                password=password, database=database)
            with connection.cursor() as cursor:
                cursor.execute(query, values); fixture_rows[name] = cursor.fetchone()[0]
            connection.close()
    if any(fixture_rows.values()):
        raise AssertionError('Refund decision verification fixtures remain')
    checks.append('decision fixtures, guards and command records cleaned')
    return {'checks': checks, 'fixtureRows': fixture_rows,
            'financeOpenapi': finance_api, 'tradeOpenapi': trade_api,
            'verifiedAt': datetime.now(timezone.utc).isoformat()}


if __name__ == '__main__':
    from remote import connect
    with connect() as connection:
        print(json.dumps(verify(connection), ensure_ascii=False, indent=2))
