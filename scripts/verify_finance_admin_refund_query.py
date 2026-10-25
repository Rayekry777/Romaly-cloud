"""Verify administrator refund read APIs through the real VM Gateway."""
from datetime import datetime, timezone
import secrets
import urllib.parse
import urllib.request

import pymysql

from remote import REMOTE_ROOT
from verify_finance_refund_query import (PASSWORD_HASH, capture, openapi, post, request,
                                         verify_refs, wait_healthy)
from vm_tunnel import container_ip, forward


def verify(ssh):
    suffix = secrets.token_hex(5)
    base = 9_290_000_000 + secrets.randbelow(10_000_000) * 100
    names = {'finance': 'refund-fin-' + suffix, 'reviewer': 'refund-rev-' + suffix}
    admin_ids = []
    tokens = {}
    refund_ids = [base + index for index in range(1, 10)]
    item_ids = [base + 100 + index for index in range(1, 10)]
    attempt_id = base + 300
    checks = []
    finance_api = None
    identity_stopped = False
    before_nonces = set()
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                    if '=' in line)
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-finance-1'), 8080) as finance_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True)
        root = pymysql.connect(**args, user='root', password=core['MYSQL_ROOT_PASSWORD'])
        identity = pymysql.connect(**args, user='roamly_identity',
            password=core['IDENTITY_DB_PASSWORD'], database='roamly_identity')
        finance = pymysql.connect(**args, user='roamly_finance',
            password=core['FINANCE_DB_PASSWORD'], database='roamly_finance')
        try:
            with identity.cursor() as cursor:
                cursor.execute("SELECT idempotency_key FROM command_deduplication "
                               "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                before_nonces = {row[0] for row in cursor.fetchall()}
                for key, role in (('finance', 'FINANCE'), ('reviewer', 'MERCHANT_REVIEWER')):
                    cursor.execute('''INSERT INTO admin_user(
                        username,password_hash,display_name,role,status,
                        force_password_change,version)
                        VALUES(%s,%s,%s,%s,'ACTIVE',0,0)''',
                        (names[key], PASSWORD_HASH, '退款工作台验收' + key, role))
                    admin_ids.append(cursor.lastrowid)
            tokens = {key: post('/v1/admin/auth/login',
                {'username': name, 'password': 'Roamly123'})['data']['token']
                for key, name in names.items()}

            rows = [
                ('REQUESTED', 'PENDING_REVIEW', 'NOT_STARTED'),
                ('REQUESTED', 'AUTO_APPROVED', 'WAITING_EXECUTION'),
                ('PROCESSING', 'MANUAL_APPROVED', 'PROCESSING'),
                ('PROCESSING', 'MANUAL_APPROVED', 'RETRY_WAITING'),
                ('FAILED', 'MANUAL_APPROVED', 'FAILED'),
                ('FAILED', 'MANUAL_APPROVED', 'MANUAL_REQUIRED'),
                ('FAILED', 'MANUAL_APPROVED', 'PARTIAL_SUCCESS'),
                ('SUCCEEDED', 'AUTO_APPROVED', 'SUCCESS'),
                ('REJECTED', 'REJECTED', 'NOT_STARTED'),
            ]
            with finance.cursor() as cursor:
                for index, (status, decision, execution) in enumerate(rows):
                    requested = f'2026-10-25 10:{index + 1:02d}:00'
                    approved = None if decision in ('PENDING_REVIEW', 'REJECTED') else requested
                    processed = requested if decision == 'REJECTED' else None
                    cursor.execute('''INSERT INTO voucher_refund(
                        id,voucher_id,order_id,user_id,shop_id,source,applicant_id,amount,status,
                        reason,description,reject_reason,decision_status,execution_status,
                        retry_count,payment_provider,version,idempotency_key,requested_time,
                        approved_time,processed_time,created_time,product_title)
                        VALUES(%s,%s,%s,%s,77,'CONSUMER',%s,700,%s,'PLAN_CHANGED',%s,%s,
                        %s,%s,%s,'MOCK',%s,%s,%s,%s,%s,%s,%s)''',
                        (refund_ids[index], base + 500 + index, base + 600 + index,
                         8_000_000_000 + index, 8_000_000_000 + index, status,
                         '管理查询说明' + str(index), '证据不足' if decision == 'REJECTED' else None,
                         decision, execution, 2 if execution == 'RETRY_WAITING' else 0,
                         index, 'admin-query-' + str(refund_ids[index]), requested,
                         approved, processed, requested, '管理查询商品' + str(index)))
                    cursor.execute('''INSERT INTO voucher_refund_item(
                        id,refund_id,voucher_id,redeemed,sale_amount,customer_paid_amount,
                        platform_subsidy_amount,merchant_subsidy_amount,service_fee_amount,
                        refundable_amount,refund_amount,status,reversed_income_amount,
                        refunded_service_fee_amount)
                        VALUES(%s,%s,%s,0,1000,700,200,100,0,700,0,'PENDING',0,0)''',
                        (item_ids[index], refund_ids[index], base + 500 + index))
                cursor.execute('''INSERT INTO voucher_refund_attempt(
                    id,refund_id,idempotency_key,status,mock_scenario,request_amount,
                    failure_code,failure_message,retry_count,started_time,finished_time)
                    VALUES(%s,%s,%s,'RETRY_WAITING','FAIL_ONCE',700,'TIMEOUT','渠道超时',2,
                    '2026-10-25 10:04:10','2026-10-25 10:04:20')''',
                    (attempt_id, refund_ids[3], 'admin-attempt-' + suffix))

            def snapshot():
                placeholders = ','.join(['%s'] * len(refund_ids))
                with finance.cursor() as cursor:
                    cursor.execute('SELECT * FROM voucher_refund WHERE id IN (' + placeholders
                                   + ') ORDER BY id', tuple(refund_ids))
                    refunds = cursor.fetchall()
                    cursor.execute('SELECT * FROM voucher_refund_item WHERE refund_id IN ('
                                   + placeholders + ') ORDER BY id', tuple(refund_ids))
                    items = cursor.fetchall()
                    cursor.execute('SELECT * FROM voucher_refund_attempt WHERE id=%s',
                                   (attempt_id,))
                    attempts = cursor.fetchall()
                return refunds, items, attempts

            before = snapshot()
            unauthenticated = request('GET', '/v1/admin/refunds', expected=401)
            forbidden = request('GET', '/v1/admin/refunds', tokens['reviewer'], 403)
            if unauthenticated.get('code') != 'UNAUTHORIZED' \
                    or forbidden.get('code') != 'ADMIN_FORBIDDEN':
                raise AssertionError('Administrator refund permission errors differ')
            checks.append('admin domain authentication and REFUND_MANAGE permission enforced')

            page = request('GET', '/v1/admin/refunds?page=1&size=4', tokens['finance'])['data']
            second = request('GET', '/v1/admin/refunds?page=3&size=4', tokens['finance'])['data']
            if page['total'] != 9 or [item['id'] for item in page['items']] != \
                    [str(value) for value in reversed(refund_ids[5:9])] \
                    or [item['id'] for item in second['items']] != [str(refund_ids[0])]:
                raise AssertionError('Administrator stable pagination differs')
            checks.append('global list uses created time and ID stable descending pagination')

            expected_queues = {
                'PENDING_REVIEW': [refund_ids[0]],
                'WAITING_EXECUTION': [refund_ids[1]],
                'PROCESSING': [refund_ids[3], refund_ids[2]],
                'FAILED': [refund_ids[4]],
                'MANUAL_REQUIRED': [refund_ids[5]],
                'PARTIAL_SUCCESS': [refund_ids[6]],
                'SUCCESS': [refund_ids[7]],
                'REJECTED': [refund_ids[8]],
            }
            for queue, expected_ids in expected_queues.items():
                result = request('GET', '/v1/admin/refunds?queue=' + queue
                    + '&page=1&size=20', tokens['finance'])['data']
                if result['total'] != len(expected_ids) \
                        or [int(item['id']) for item in result['items']] != expected_ids:
                    raise AssertionError('Refund queue differs: ' + queue)
            encoded = urllib.parse.quote(' processing ')
            preferred = request('GET', '/v1/admin/refunds?status=REJECTED&queue=' + encoded,
                                tokens['finance'])['data']
            if [int(item['id']) for item in preferred['items']] != \
                    [refund_ids[3], refund_ids[2]]:
                raise AssertionError('Queue did not take precedence over status')
            checks.append('all review/execution queues and queue-over-status semantics verified')

            failed = request('GET', '/v1/admin/refunds?status=failed&page=1&size=20',
                             tokens['finance'])['data']
            if [int(item['id']) for item in failed['items']] != \
                    [refund_ids[6], refund_ids[5], refund_ids[4]]:
                raise AssertionError('Administrator status filter differs')
            invalid_queue = request('GET', '/v1/admin/refunds?queue=CONNECTED',
                                    tokens['finance'], 400)
            invalid_status = request('GET', '/v1/admin/refunds?status=%20FAILED%20',
                                     tokens['finance'], 400)
            if invalid_queue.get('code') != 'INVALID_REFUND_QUEUE' \
                    or invalid_status.get('code') != 'INVALID_STATUS':
                raise AssertionError('Administrator filter validation differs')
            checks.append('status compatibility and invalid queue validation verified')

            detail = request('GET', f'/v1/admin/refunds/{refund_ids[3]}',
                             tokens['finance'])['data']
            timeline = request('GET', f'/v1/admin/refunds/{refund_ids[3]}/timeline',
                               tokens['finance'])['data']
            if detail['id'] != str(refund_ids[3]) \
                    or detail['productTitle'] != '管理查询商品3' \
                    or [event['type'] for event in timeline] != [
                        'APPLICATION_CREATED', 'REVIEW_COMPLETED',
                        'EXECUTION_STARTED', 'EXECUTION_RESULT'] \
                    or timeline[-1]['description'] != '渠道超时':
                raise AssertionError('Administrator detail or timeline differs')
            missing = request('GET', '/v1/admin/refunds/9223372036854775807',
                              tokens['finance'], 404)
            invalid_id = request('GET', '/v1/admin/refunds/not-a-number/timeline',
                                 tokens['finance'], 400)
            overflow = request('GET', '/v1/admin/refunds/9999999999999999999',
                               tokens['finance'], 400)
            if missing.get('code') != 'REFUND_NOT_FOUND' \
                    or invalid_id.get('code') != 'INVALID_ID' \
                    or overflow.get('code') != 'INVALID_ID':
                raise AssertionError('Administrator refund ID errors differ')
            checks.append('detail, timeline, missing and invalid string IDs verified')

            capture(ssh, 'docker stop -t 20 roamly-cloud-identity-1')
            identity_stopped = True
            unavailable = request('GET', '/v1/admin/refunds', tokens['finance'], 503, 35)
            if unavailable.get('code') != 'ADMIN_AUTH_SERVICE_UNAVAILABLE':
                raise AssertionError('Identity outage error differs')
            capture(ssh, 'docker start roamly-cloud-identity-1')
            identity_stopped = False
            wait_healthy(ssh, 'roamly-cloud-identity-1')
            if request('GET', '/v1/admin/refunds?page=1&size=20',
                       tokens['finance'])['data']['total'] != 9:
                raise AssertionError('Administrator query did not recover with identity')
            checks.append('identity outage fails closed and administrator query recovers')

            if snapshot() != before:
                raise AssertionError('Administrator read APIs changed finance facts')
            checks.append('all administrator query paths leave finance business facts unchanged')

            finance_api = openapi(finance_port)
            verify_refs(finance_api)
            paths = finance_api.get('paths', {})
            operations = {
                ('/v1/admin/refunds', 'get'): 'listAdminRefunds',
                ('/v1/admin/refunds/{id}', 'get'): 'getAdminRefund',
                ('/v1/admin/refunds/{id}/timeline', 'get'): 'getAdminRefundTimeline',
            }
            for (path, method), operation_id in operations.items():
                operation = paths.get(path, {}).get(method, {})
                if operation.get('operationId') != operation_id \
                        or operation.get('security') != [{'BearerAuth': []}]:
                    raise AssertionError('Administrator refund OpenAPI differs')
            if any(code not in paths['/v1/admin/refunds/{id}']['get']['responses']
                   for code in ('200', '400', '401', '403', '404', '503')):
                raise AssertionError('Administrator detail response contract differs')
            with urllib.request.urlopen(f'http://127.0.0.1:{finance_port}/doc.html',
                                        timeout=20) as response:
                if response.status != 200:
                    raise AssertionError('Knife4j unavailable')
            request('GET', '/internal/v1/payments/orders/1/resolutions/abc', expected=404)
            checks.append('actual OpenAPI, Knife4j and Gateway internal isolation verified')

            with root.cursor() as cursor:
                cursor.execute("SELECT version FROM roamly_finance.flyway_schema_history "
                               "WHERE success=1 ORDER BY installed_rank DESC LIMIT 1")
                if cursor.fetchone()[0] != '4':
                    raise AssertionError('Finance migration version changed')
            try:
                with finance.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM roamly_identity.admin_user')
                raise AssertionError('Finance account crossed into identity database')
            except pymysql.err.OperationalError as error:
                if error.args[0] != 1142:
                    raise
            checks.append('finance remains V4 and cross-database reads are denied')
        finally:
            if identity_stopped:
                try:
                    capture(ssh, 'docker start roamly-cloud-identity-1')
                    wait_healthy(ssh, 'roamly-cloud-identity-1')
                except Exception:
                    pass
            for token in tokens.values():
                try:
                    request('POST', '/v1/admin/auth/logout', token, 204)
                except Exception:
                    pass
            with finance.cursor() as cursor:
                cursor.execute('DELETE FROM voucher_refund_attempt WHERE id=%s', (attempt_id,))
                placeholders = ','.join(['%s'] * len(refund_ids))
                cursor.execute('DELETE FROM voucher_refund_item WHERE refund_id IN ('
                               + placeholders + ')', tuple(refund_ids))
                cursor.execute('DELETE FROM voucher_refund WHERE id IN (' + placeholders + ')',
                               tuple(refund_ids))
            with identity.cursor() as cursor:
                cursor.execute("SELECT idempotency_key FROM command_deduplication "
                               "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                added = {row[0] for row in cursor.fetchall()} - before_nonces
                if added:
                    placeholders = ','.join(['%s'] * len(added))
                    cursor.execute("DELETE FROM command_deduplication WHERE "
                        "command_type='INTERNAL_REQUEST_NONCE' AND idempotency_key IN ("
                        + placeholders + ')', tuple(added))
                if admin_ids:
                    placeholders = ','.join(['%s'] * len(admin_ids))
                    cursor.execute('DELETE FROM admin_user WHERE id IN (' + placeholders + ')',
                                   tuple(admin_ids))
            identity.close(); finance.close(); root.close()

    fixture_rows = {}
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True)
        for name, password, database, query, values in (
                ('identity', core['IDENTITY_DB_PASSWORD'], 'roamly_identity',
                 'SELECT COUNT(*) FROM admin_user WHERE id IN (%s,%s)', tuple(admin_ids)),
                ('finance', core['FINANCE_DB_PASSWORD'], 'roamly_finance',
                 'SELECT COUNT(*) FROM voucher_refund WHERE id IN ('
                 + ','.join(['%s'] * len(refund_ids)) + ')', tuple(refund_ids))):
            connection = pymysql.connect(**args, user='roamly_' + name,
                password=password, database=database)
            with connection.cursor() as cursor:
                cursor.execute(query, values)
                fixture_rows[name] = cursor.fetchone()[0]
            connection.close()
    if any(fixture_rows.values()):
        raise AssertionError('Administrator refund verification fixtures remain')
    checks.append('administrator query fixtures and generated identity nonces cleaned')
    return {'checks': checks, 'fixtureRows': fixture_rows,
            'financeOpenapi': finance_api,
            'verifiedAt': datetime.now(timezone.utc).isoformat()}
