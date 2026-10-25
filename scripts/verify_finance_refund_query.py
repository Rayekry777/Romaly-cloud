"""Verify consumer refund read APIs against the deployed finance service."""
from datetime import datetime
import json
import secrets
import time
import urllib.error
import urllib.request

import pymysql

from remote import HOST, REMOTE_ROOT
from vm_tunnel import container_ip, forward


PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'


def request(method, path, token=None, expected=200, timeout=25):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = token if token.startswith('Bearer ') else 'Bearer ' + token
    value = urllib.request.Request(f'http://{HOST}:18080/api{path}', headers=headers,
                                   method=method)
    try:
        response = urllib.request.urlopen(value, timeout=timeout)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        result = json.loads(raw) if raw else None
        if response.status != expected:
            code = result.get('code') if isinstance(result, dict) else None
            raise AssertionError(f'{method} {path}: expected {expected}, got '
                                 f'{response.status} ({code})')
        return result


def post(path, body, expected=200):
    value = urllib.request.Request(f'http://{HOST}:18080/api{path}',
        data=json.dumps(body, separators=(',', ':')).encode(),
        headers={'Content-Type': 'application/json'}, method='POST')
    try:
        response = urllib.request.urlopen(value, timeout=25)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        result = json.loads(response.read())
        if response.status != expected:
            raise AssertionError(f'POST {path}: expected {expected}, got {response.status}')
        return result


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=180)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1600:] or 'Remote command failed')
    return value


def wait_healthy(ssh, container):
    for _ in range(70):
        state = capture(ssh, "docker inspect " + container
                        + " --format '{{if .State.Health}}{{.State.Health.Status}}"
                          "{{else}}{{.State.Status}}{{end}}'")
        if state == 'healthy':
            time.sleep(6)
            return
        time.sleep(2)
    raise RuntimeError(container + ' did not become healthy')


def openapi(port):
    with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
        return json.loads(response.read())


def verify_refs(document):
    schemas = document.get('components', {}).get('schemas', {})
    missing = []

    def walk(value):
        if isinstance(value, dict):
            reference = value.get('$ref')
            if reference and reference.startswith('#/components/schemas/') \
                    and reference.rsplit('/', 1)[-1] not in schemas:
                missing.append(reference)
            for nested in value.values():
                walk(nested)
        elif isinstance(value, list):
            for nested in value:
                walk(nested)
    walk(document)
    if missing:
        raise AssertionError('Missing OpenAPI schemas')


def verify(ssh):
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    base = 9_180_000_000 + int(suffix) * 10
    phone = '139' + suffix
    other_phone = '137' + suffix
    user_id = None
    other_user_id = None
    tokens = []
    refund_ids = [base + index for index in range(1, 5)]
    item_ids = [base + 101 + index for index in range(4)]
    attempt_id = base + 201
    checks = []
    finance_api = None
    before_nonces = set()
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)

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
                cursor.execute("INSERT INTO user(phone,password_hash,nick_name,icon) "
                               "VALUES(%s,%s,%s,'')", (phone, PASSWORD_HASH, '退款查询验收'))
                user_id = cursor.lastrowid
                cursor.execute("INSERT INTO user(phone,password_hash,nick_name,icon) "
                               "VALUES(%s,%s,%s,'')", (other_phone, PASSWORD_HASH, '归属隔离验收'))
                other_user_id = cursor.lastrowid
            rows = [
                (refund_ids[0], user_id, 'REQUESTED', 'AUTO_APPROVED',
                 'WAITING_EXECUTION', '第一笔说明', None, '2026-10-25 10:00:00',
                 '2026-10-25 10:01:00', None, '查询商品一'),
                (refund_ids[1], user_id, 'FAILED', 'MANUAL_APPROVED', 'FAILED',
                 '第二笔说明', None, '2026-10-25 11:00:00',
                 '2026-10-25 11:01:00', '2026-10-25 11:03:00', '查询商品二'),
                (refund_ids[2], user_id, 'REJECTED', 'REJECTED', 'NOT_STARTED',
                 '第三笔说明', '证据不足', '2026-10-25 11:00:00', None,
                 '2026-10-25 11:02:00', '查询商品三'),
                (refund_ids[3], other_user_id, 'REQUESTED', 'AUTO_APPROVED',
                 'WAITING_EXECUTION', '他人说明', None, '2026-10-25 12:00:00',
                 '2026-10-25 12:01:00', None, '他人商品')]
            with finance.cursor() as cursor:
                for index, row in enumerate(rows):
                    refund_id, owner, status, decision, execution, description, reject_reason, \
                        requested, approved, processed, title = row
                    cursor.execute('''INSERT INTO voucher_refund(
                        id,voucher_id,order_id,user_id,shop_id,source,applicant_id,amount,status,
                        reason,description,reject_reason,decision_status,execution_status,
                        retry_count,payment_provider,version,idempotency_key,requested_time,
                        approved_time,processed_time,created_time,product_title)
                        VALUES(%s,%s,%s,%s,77,'CONSUMER',%s,700,%s,'PLAN_CHANGED',%s,%s,
                        %s,%s,0,'MOCK',%s,%s,%s,%s,%s,%s,%s)''',
                        (refund_id, base + 300 + index, base + 400 + index, owner, owner,
                         status, description, reject_reason, decision, execution, index,
                         'query-' + str(refund_id), requested, approved, processed, requested, title))
                    cursor.execute('''INSERT INTO voucher_refund_item(
                        id,refund_id,voucher_id,redeemed,sale_amount,customer_paid_amount,
                        platform_subsidy_amount,merchant_subsidy_amount,service_fee_amount,
                        refundable_amount,refund_amount,status,reversed_income_amount,
                        refunded_service_fee_amount)
                        VALUES(%s,%s,%s,0,1000,700,200,100,0,700,%s,%s,0,0)''',
                        (item_ids[index], refund_id, base + 300 + index,
                         700 if status == 'FAILED' else 0,
                         'FAILED' if status == 'FAILED' else 'PENDING'))
                cursor.execute('''INSERT INTO voucher_refund_attempt(
                    id,refund_id,idempotency_key,status,mock_scenario,request_amount,
                    failure_code,failure_message,retry_count,started_time,finished_time)
                    VALUES(%s,%s,%s,'FAILED','ALWAYS_FAIL',700,'TIMEOUT','渠道超时',2,
                    '2026-10-25 11:02:00','2026-10-25 11:03:00')''',
                    (attempt_id, refund_ids[1], 'attempt-' + suffix))

            tokens.append(post('/v1/auth/password-sessions',
                {'phone': phone, 'password': 'Roamly123'})['data']['accessToken'])
            tokens.append(post('/v1/auth/password-sessions',
                {'phone': other_phone, 'password': 'Roamly123'})['data']['accessToken'])

            def snapshot():
                with finance.cursor() as cursor:
                    cursor.execute('SELECT * FROM voucher_refund WHERE id IN (%s,%s,%s,%s) '
                                   'ORDER BY id', tuple(refund_ids))
                    refunds = cursor.fetchall()
                    cursor.execute('SELECT * FROM voucher_refund_item WHERE refund_id IN '
                                   '(%s,%s,%s,%s) ORDER BY id', tuple(refund_ids))
                    items = cursor.fetchall()
                    cursor.execute('SELECT * FROM voucher_refund_attempt WHERE id=%s',
                                   (attempt_id,))
                    attempts = cursor.fetchall()
                return refunds, items, attempts

            before = snapshot()
            first = request('GET', '/v1/users/me/refunds?page=1&size=2', tokens[0])['data']
            second = request('GET', '/v1/users/me/refunds?page=2&size=2', tokens[0])['data']
            if first['total'] != 3 or [item['id'] for item in first['items']] != \
                    [str(refund_ids[2]), str(refund_ids[1])] \
                    or [item['id'] for item in second['items']] != [str(refund_ids[0])]:
                raise AssertionError('Refund stable pagination differs')
            checks.append('owned list uses created time and ID stable descending pagination')

            filtered = request('GET', '/v1/users/me/refunds?status=requested&page=1&size=20',
                               tokens[0])['data']
            if filtered['total'] != 1 or filtered['items'][0]['id'] != str(refund_ids[0]):
                raise AssertionError('Case-insensitive refund status filter differs')
            invalid = request('GET', '/v1/users/me/refunds?status=%20REQUESTED%20',
                              tokens[0], 400)
            if invalid.get('code') != 'INVALID_STATUS':
                raise AssertionError('Whitespace status unexpectedly accepted')
            checks.append('status filter is case-insensitive without broad whitespace coercion')

            detail = request('GET', f'/v1/users/me/refunds/{refund_ids[1]}', tokens[0])['data']
            if detail['id'] != str(refund_ids[1]) or detail['orderId'] != str(base + 401) \
                    or detail['productTitle'] != '查询商品二' \
                    or detail['items'][0]['voucherId'] != str(base + 301):
                raise AssertionError('Refund detail snapshot differs')
            timeline = request('GET', f'/v1/users/me/refunds/{refund_ids[1]}/timeline',
                               tokens[0])['data']
            if [event['type'] for event in timeline] != ['APPLICATION_CREATED',
                    'REVIEW_COMPLETED', 'EXECUTION_STARTED', 'EXECUTION_RESULT'] \
                    or timeline[-1]['title'] != '退款执行失败' \
                    or timeline[-1]['description'] != '渠道超时':
                raise AssertionError('Refund timeline differs')
            rejected = request('GET', f'/v1/users/me/refunds/{refund_ids[2]}/timeline',
                               tokens[0])['data']
            if [event['type'] for event in rejected] != \
                    ['APPLICATION_CREATED', 'REVIEW_REJECTED']:
                raise AssertionError('Rejected timeline differs')
            checks.append('detail snapshots and chronological approval execution timeline')

            for path in (f'/v1/users/me/refunds/{refund_ids[0]}',
                         f'/v1/users/me/refunds/{refund_ids[0]}/timeline'):
                hidden = request('GET', path, tokens[1], 404)
                if hidden.get('code') != 'REFUND_NOT_FOUND':
                    raise AssertionError('Foreign refund was not hidden')
            overflow = request('GET', '/v1/users/me/refunds/9999999999999999999',
                               tokens[0], 400)
            page = request('GET', '/v1/users/me/refunds?page=0&size=20', tokens[0], 400)
            size = request('GET', '/v1/users/me/refunds?page=1&size=101', tokens[0], 400)
            request('GET', '/v1/users/me/refunds', expected=401)
            if overflow.get('code') != 'INVALID_ID' \
                    or page.get('code') != 'VALIDATION_FAILED' \
                    or size.get('code') != 'VALIDATION_FAILED':
                raise AssertionError('Refund query validation differs')
            checks.append('ownership hiding, string ID, pagination and authentication errors')

            capture(ssh, 'docker stop -t 20 roamly-cloud-identity-1')
            unavailable = request('GET', '/v1/users/me/refunds', tokens[0], 503)
            if unavailable.get('code') != 'CONSUMER_AUTH_SERVICE_UNAVAILABLE':
                raise AssertionError('Identity outage error differs')
            capture(ssh, 'docker start roamly-cloud-identity-1')
            wait_healthy(ssh, 'roamly-cloud-identity-1')
            recovered = request('GET', '/v1/users/me/refunds?page=1&size=20', tokens[0])
            if recovered['data']['total'] != 3:
                raise AssertionError('Refund query did not recover with identity')
            checks.append('identity outage fails closed and read query recovers')

            if snapshot() != before:
                raise AssertionError('Refund read APIs changed business facts')
            checks.append('all refund query paths leave finance business facts unchanged')

            finance_api = openapi(finance_port)
            verify_refs(finance_api)
            paths = finance_api.get('paths', {})
            expected_operations = {
                ('/v1/users/me/refunds', 'get'): 'listMyVoucherRefunds',
                ('/v1/users/me/refunds/{id}', 'get'): 'getMyVoucherRefund',
                ('/v1/users/me/refunds/{id}/timeline', 'get'): 'getMyVoucherRefundTimeline'}
            for (path, method), operation in expected_operations.items():
                if paths.get(path, {}).get(method, {}).get('operationId') != operation:
                    raise AssertionError('Deployed refund query OpenAPI differs')
            schema = finance_api.get('components', {}).get('schemas', {}).get(
                'RefundTimelineEventVO', {}).get('properties', {})
            if set(schema) != {'type', 'title', 'status', 'description', 'occurredAt'}:
                raise AssertionError('Timeline OpenAPI schema differs')
            with urllib.request.urlopen(f'http://127.0.0.1:{finance_port}/doc.html',
                                        timeout=20) as response:
                if response.status != 200:
                    raise AssertionError('Knife4j unavailable')
            request('GET', '/internal/v1/payments/orders/1/resolutions/abc', expected=404)
            checks.append('actual OpenAPI schemas, Knife4j and Gateway internal isolation')

            with root.cursor() as cursor:
                cursor.execute("SELECT version FROM roamly_finance.flyway_schema_history "
                               "WHERE success=1 ORDER BY installed_rank DESC LIMIT 1")
                if cursor.fetchone()[0] != '4':
                    raise AssertionError('Finance migration version changed')
            try:
                with finance.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM roamly_trade.voucher_order')
                raise AssertionError('Finance account crossed into trade database')
            except pymysql.err.OperationalError as error:
                if error.args[0] != 1142:
                    raise
            checks.append('finance remains V4 and cross-database reads are denied')
        finally:
            try:
                if capture(ssh, "docker inspect roamly-cloud-identity-1 "
                           "--format '{{.State.Running}}'") != 'true':
                    capture(ssh, 'docker start roamly-cloud-identity-1')
                    wait_healthy(ssh, 'roamly-cloud-identity-1')
            except Exception:
                pass
            for token in tokens:
                try:
                    request('DELETE', '/v1/auth/session', token)
                except Exception:
                    pass
            with finance.cursor() as cursor:
                cursor.execute('DELETE FROM voucher_refund_attempt WHERE id=%s', (attempt_id,))
                cursor.execute('DELETE FROM voucher_refund_item WHERE refund_id IN (%s,%s,%s,%s)',
                               tuple(refund_ids))
                cursor.execute('DELETE FROM voucher_refund WHERE id IN (%s,%s,%s,%s)',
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
                if user_id and other_user_id:
                    cursor.execute('DELETE FROM user_profile WHERE user_id IN (%s,%s)',
                                   (user_id, other_user_id))
                    cursor.execute('DELETE FROM user WHERE id IN (%s,%s)',
                                   (user_id, other_user_id))
            for connection in (identity, finance, root):
                connection.close()

    fixture_rows = {}
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True)
        for name, password, database, query, values in (
                ('identity', core['IDENTITY_DB_PASSWORD'], 'roamly_identity',
                 'SELECT COUNT(*) FROM user WHERE id IN (%s,%s)', (user_id, other_user_id)),
                ('finance', core['FINANCE_DB_PASSWORD'], 'roamly_finance',
                 'SELECT COUNT(*) FROM voucher_refund WHERE id IN (%s,%s,%s,%s)',
                 tuple(refund_ids))):
            connection = pymysql.connect(**args, user='roamly_' + name,
                password=password, database=database)
            with connection.cursor() as cursor:
                cursor.execute(query, values)
                fixture_rows[name] = cursor.fetchone()[0]
            connection.close()
    if any(fixture_rows.values()):
        raise AssertionError('Refund query verification fixtures remain')
    checks.append('query fixtures and generated identity nonces cleaned')
    return {'checks': checks, 'fixtureRows': fixture_rows,
            'financeOpenapi': finance_api,
            'verifiedAt': datetime.utcnow().isoformat() + 'Z'}
