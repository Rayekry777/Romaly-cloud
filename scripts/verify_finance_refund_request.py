"""Verify consumer refund requests across identity, trade and finance on the test VM."""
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


def request(method, path, body=None, token=None, key=None, expected=200, timeout=25):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = token if token.startswith('Bearer ') else 'Bearer ' + token
    if key:
        headers['Idempotency-Key'] = key
    payload = None if body is None else json.dumps(body, separators=(',', ':')).encode()
    value = urllib.request.Request(f'http://{HOST}:18080/api{path}', data=payload,
                                   headers=headers, method=method)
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


def restart(ssh, container):
    capture(ssh, 'docker start ' + container)
    wait_healthy(ssh, container)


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
    fixture = 8_980_000_000 + int(suffix) * 10
    order_ids = {name: fixture + index for index, name in enumerate(
                 ('single', 'multi', 'blocked', 'rollback', 'identity-outage', 'outage'), 1)}
    voucher_ids = {name: fixture + 100 + index for index, name in enumerate(
                   ('single', 'multi-a', 'multi-b', 'blocked', 'rollback',
                    'identity-outage', 'outage'), 1)}
    payment_ids = {name: fixture + 200 + index for index, name in enumerate(order_ids, 1)}
    keys = {name: 'refund-' + name + '-' + suffix for name in
            ('single', 'multi', 'blocked', 'rollback', 'identity-outage', 'outage')}
    phone = '138' + suffix
    user_id = None
    token = None
    refund_ids = []
    trigger = 'verify_refund_' + suffix
    trigger_created = False
    checks = []
    finance_api = None
    trade_api = None
    before_nonces = {}
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-finance-1'), 8080) as finance_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-trade-1'), 8080) as trade_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True)
        root = pymysql.connect(**args, user='root', password=core['MYSQL_ROOT_PASSWORD'])
        identity = pymysql.connect(**args, user='roamly_identity',
            password=core['IDENTITY_DB_PASSWORD'], database='roamly_identity')
        trade = pymysql.connect(**args, user='roamly_trade',
            password=core['TRADE_DB_PASSWORD'], database='roamly_trade')
        finance = pymysql.connect(**args, user='roamly_finance',
            password=core['FINANCE_DB_PASSWORD'], database='roamly_finance')
        try:
            for name, connection in (('identity', identity), ('trade', trade)):
                with connection.cursor() as cursor:
                    cursor.execute("SELECT idempotency_key FROM command_deduplication "
                                   "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                    before_nonces[name] = {row[0] for row in cursor.fetchall()}
            with identity.cursor() as cursor:
                cursor.execute("INSERT INTO user(phone,password_hash,nick_name,icon) "
                               "VALUES(%s,%s,%s,'')",
                               (phone, PASSWORD_HASH, '退款申请验收'))
                user_id = cursor.lastrowid
            with trade.cursor() as cursor:
                for name, order_id in order_ids.items():
                    quantity = 2 if name == 'multi' else 1
                    total = 1400 if name == 'multi' else 700
                    cursor.execute('''INSERT INTO voucher_order(
                        id,user_id,product_id,shop_id,product_title,unit_price,quantity,
                        total_amount,pay_amount,status,after_sale_status,idempotency_key,
                        request_fingerprint,payment_expire_time)
                        VALUES(%s,%s,%s,77,'退款快照商品',1000,%s,%s,%s,'PAID','NONE',%s,%s,
                        DATE_ADD(NOW(),INTERVAL 1 DAY))''',
                        (order_id, user_id, fixture + 500, quantity, total, total,
                         'order-' + name + '-' + suffix, name[0] * 64))

                def voucher(name, order, sequence, paid, allowed=True):
                    cursor.execute('''INSERT INTO user_voucher(
                        id,user_id,order_id,sequence_no,product_id,shop_id,voucher_code,
                        total_use_count,remaining_use_count,sale_amount,merchant_subsidy_amount,
                        platform_discount_amount,customer_paid_amount,refund_anytime,refund_expired,
                        status,expire_time)
                        VALUES(%s,%s,%s,%s,%s,77,%s,1,1,1000,100,200,%s,%s,%s,'UNUSED',
                        DATE_ADD(NOW(),INTERVAL 2 DAY))''',
                        (voucher_ids[name], user_id, order_ids[order], sequence, fixture + 500,
                         'refund-' + name + '-' + suffix, paid, allowed, allowed))
                voucher('single', 'single', 1, 700)
                voucher('multi-a', 'multi', 1, 700)
                voucher('multi-b', 'multi', 2, 700)
                voucher('blocked', 'blocked', 1, 700, False)
                voucher('rollback', 'rollback', 1, 700)
                voucher('identity-outage', 'identity-outage', 1, 700)
                voucher('outage', 'outage', 1, 700)
            with finance.cursor() as cursor:
                for name, order_id in order_ids.items():
                    cursor.execute('''INSERT INTO payment_transaction(
                        id,order_id,user_id,idempotency_key,provider,status,amount)
                        VALUES(%s,%s,%s,%s,'MOCK','SUCCEEDED',%s)''',
                        (payment_ids[name], order_id, user_id,
                         'payment-' + name + '-' + suffix,
                         1400 if name == 'multi' else 700))

            token = request('POST', '/v1/auth/password-sessions',
                {'phone': phone, 'password': 'Roamly123'})['data']['accessToken']
            single_path = f"/v1/users/me/vouchers/{voucher_ids['single']}/refunds"
            single_body = {'reasonCode': 'PLAN_CHANGED', 'description': '行程变化', 'quantity': 1}
            single = request('POST', single_path, single_body, token, keys['single'])['data']
            refund_ids.append(int(single['id']))
            if single['voucherId'] != str(voucher_ids['single']) \
                    or single['orderId'] != str(order_ids['single']) \
                    or single['amount'] != 700 or single['status'] != 'REQUESTED' \
                    or single['decisionStatus'] != 'AUTO_APPROVED' \
                    or single['executionStatus'] != 'WAITING_EXECUTION' \
                    or single['productTitle'] != '退款快照商品' \
                    or single['paymentChannel'] != 'MOCK' or len(single['items']) != 1:
                raise AssertionError('Single refund response differs')
            replay = request('POST', single_path, single_body, token, keys['single'])['data']
            if replay != single:
                raise AssertionError('Same refund request did not replay the original fact')
            changed = request('POST', single_path,
                {'reasonCode': 'REGRET', 'quantity': 1}, token, keys['single'], 409)
            if changed.get('code') != 'REFUND_IDEMPOTENCY_CONFLICT':
                raise AssertionError('Changed refund replay did not conflict')
            checks.append('single refund, string IDs, immutable snapshots and fingerprint replay')

            invalid = request('POST', '/v1/users/me/refunds',
                {'orderId': -1, 'voucherIds': [voucher_ids['single']],
                 'reasonCode': 'FREE_TEXT'}, token, 'refund-invalid-' + suffix, 400)
            if invalid.get('code') != 'VALIDATION_FAILED':
                raise AssertionError('Refund input validation differs')
            blocked = request('POST', f"/v1/users/me/vouchers/{voucher_ids['blocked']}/refunds",
                {'reasonCode': 'REGRET', 'quantity': 1}, token, keys['blocked'], 409)
            if blocked.get('code') != 'VOUCHER_REFUND_NOT_ALLOWED':
                raise AssertionError('Refund policy snapshot was not enforced')
            checks.append('positive IDs, reason enum and issued refund policy fail closed')

            multi = request('POST', '/v1/users/me/refunds',
                {'orderId': order_ids['multi'],
                 'voucherIds': [voucher_ids['multi-b'], voucher_ids['multi-a']],
                 'reasonCode': 'BOUGHT_WRONG', 'description': '重复购买'},
                token, keys['multi'])['data']
            refund_ids.append(int(multi['id']))
            if multi['amount'] != 1400 or len(multi['items']) != 2 \
                    or [item['voucherId'] for item in multi['items']] != [
                        str(voucher_ids['multi-a']), str(voucher_ids['multi-b'])]:
                raise AssertionError('Multi-voucher refund snapshot differs')
            checks.append('order refund locks sorted vouchers and totals authoritative snapshots')

            with finance.cursor() as cursor:
                cursor.execute('''SELECT status,decision_status,execution_status,amount,product_title
                    FROM voucher_refund WHERE id=%s''', (refund_ids[0],))
                if cursor.fetchone() != ('REQUESTED', 'AUTO_APPROVED',
                        'WAITING_EXECUTION', 700, '退款快照商品'):
                    raise AssertionError('Finance refund fact differs')
                cursor.execute('''SELECT event_type,topic,global_outcome,delivery_state
                    FROM event_outbox WHERE aggregate_id=%s ORDER BY event_type''',
                    (str(refund_ids[0]),))
                events = cursor.fetchall()
                if len(events) != 3 or any(row[2:] != ('COMMITTED', 'PENDING') for row in events):
                    raise AssertionError('Refund Outbox commit state differs')
                cursor.execute('SELECT COUNT(*) FROM voucher_refund_attempt WHERE refund_id=%s',
                               (refund_ids[0],))
                if cursor.fetchone()[0] != 1:
                    raise AssertionError('Refund execution attempt count differs')
            with trade.cursor() as cursor:
                cursor.execute('SELECT status FROM user_voucher WHERE id=%s',
                               (voucher_ids['single'],))
                voucher_state = cursor.fetchone()
                cursor.execute('SELECT after_sale_status FROM voucher_order WHERE id=%s',
                               (order_ids['single'],))
                order_state = cursor.fetchone()
            if voucher_state != ('REFUNDING',) or order_state != ('REFUNDING',):
                raise AssertionError('Trade refund reservation state differs')
            checks.append('finance facts, execution attempt and three committed Outbox events')

            with root.cursor() as cursor:
                cursor.execute('USE roamly_finance')
                cursor.execute(f'''CREATE TRIGGER `{trigger}` BEFORE INSERT ON voucher_refund
                    FOR EACH ROW BEGIN IF NEW.idempotency_key='{keys['rollback']}' THEN
                    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='verification rollback'; END IF; END''')
                trigger_created = True
            rolled = request('POST', f"/v1/users/me/vouchers/{voucher_ids['rollback']}/refunds",
                {'reasonCode': 'OTHER', 'quantity': 1}, token, keys['rollback'], 500)
            if rolled.get('code') != 'INTERNAL_ERROR':
                raise AssertionError('Injected refund failure was not controlled')
            deadline = time.monotonic() + 40
            while time.monotonic() < deadline:
                with trade.cursor() as cursor:
                    cursor.execute('SELECT status FROM user_voucher WHERE id=%s',
                                   (voucher_ids['rollback'],))
                    if cursor.fetchone() == ('UNUSED',):
                        break
                time.sleep(1)
            else:
                raise AssertionError('Injected finance failure did not roll trade back')
            with root.cursor() as cursor:
                cursor.execute(f'DROP TRIGGER IF EXISTS roamly_finance.`{trigger}`')
                trigger_created = False
            recovered = request('POST', f"/v1/users/me/vouchers/{voucher_ids['rollback']}/refunds",
                {'reasonCode': 'OTHER', 'quantity': 1}, token, keys['rollback'])['data']
            refund_ids.append(int(recovered['id']))
            checks.append('final finance failure rolls trade branch back and same key recovers')

            capture(ssh, 'docker stop -t 20 roamly-cloud-identity-1')
            identity_unavailable = request('POST',
                f"/v1/users/me/vouchers/{voucher_ids['identity-outage']}/refunds",
                {'reasonCode': 'OTHER', 'quantity': 1}, token, keys['identity-outage'], 503)
            if identity_unavailable.get('code') != 'CONSUMER_AUTH_SERVICE_UNAVAILABLE':
                raise AssertionError('Identity outage error differs')
            restart(ssh, 'roamly-cloud-identity-1')
            identity_recovered = request('POST',
                f"/v1/users/me/vouchers/{voucher_ids['identity-outage']}/refunds",
                {'reasonCode': 'OTHER', 'quantity': 1}, token, keys['identity-outage'])['data']
            refund_ids.append(int(identity_recovered['id']))
            checks.append('identity outage fails closed and the original request recovers')

            capture(ssh, 'docker stop -t 20 roamly-cloud-trade-1')
            unavailable = request('POST', f"/v1/users/me/vouchers/{voucher_ids['outage']}/refunds",
                {'reasonCode': 'OTHER', 'quantity': 1}, token, keys['outage'], 503)
            if unavailable.get('code') != 'TRADE_AUTHORITY_UNAVAILABLE':
                raise AssertionError('Trade outage error differs')
            restart(ssh, 'roamly-cloud-trade-1')
            outage = request('POST', f"/v1/users/me/vouchers/{voucher_ids['outage']}/refunds",
                {'reasonCode': 'OTHER', 'quantity': 1}, token, keys['outage'])['data']
            refund_ids.append(int(outage['id']))
            checks.append('trade outage fails closed and the original request recovers')

            finance_api, trade_api = openapi(finance_port), openapi(trade_port)
            verify_refs(finance_api); verify_refs(trade_api)
            paths = finance_api.get('paths', {})
            if paths.get('/v1/users/me/refunds', {}).get('post', {}).get('operationId') \
                    != 'requestOrderRefund' \
                    or paths.get('/v1/users/me/vouchers/{voucherId}/refunds', {}).get(
                        'post', {}).get('operationId') != 'requestVoucherRefund' \
                    or '/internal/v1/refunds/reservations' not in trade_api.get('paths', {}):
                raise AssertionError('Deployed refund OpenAPI differs')
            for port in (finance_port, trade_port):
                with urllib.request.urlopen(f'http://127.0.0.1:{port}/doc.html', timeout=20) as response:
                    if response.status != 200:
                        raise AssertionError('Knife4j unavailable')
            request('POST', '/internal/v1/refunds/reservations', {},
                    key='internal-denied-' + suffix, expected=404)
            checks.append('actual OpenAPI, Knife4j and Gateway internal isolation')

            with root.cursor() as cursor:
                cursor.execute("SELECT version FROM roamly_trade.flyway_schema_history "
                               "WHERE success=1 ORDER BY installed_rank DESC LIMIT 1")
                trade_version = cursor.fetchone()[0]
                cursor.execute("SELECT version FROM roamly_finance.flyway_schema_history "
                               "WHERE success=1 ORDER BY installed_rank DESC LIMIT 1")
                finance_version = cursor.fetchone()[0]
            if trade_version != '5' or finance_version != '4':
                raise AssertionError('Refund Flyway versions differ')
            try:
                with trade.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM roamly_finance.voucher_refund')
                raise AssertionError('Trade account crossed into finance database')
            except pymysql.err.OperationalError as error:
                if error.args[0] != 1142:
                    raise
            checks.append('trade V5, finance V4 and cross-database denial')

            def seata_counts():
                with root.cursor() as cursor:
                    values = {}
                    for database in ('roamly_trade', 'roamly_finance'):
                        cursor.execute('SELECT COUNT(*) FROM ' + database + '.undo_log')
                        values[database + '.undo_log'] = cursor.fetchone()[0]
                    for table in ('global_table', 'branch_table', 'lock_table'):
                        cursor.execute('SELECT COUNT(*) FROM roamly_seata.' + table)
                        values['roamly_seata.' + table] = cursor.fetchone()[0]
                    return values
            deadline = time.monotonic() + 120
            counts = seata_counts()
            while any(counts.values()) and time.monotonic() < deadline:
                time.sleep(1)
                counts = seata_counts()
            if any(counts.values()):
                raise AssertionError('Seata retained refund transaction rows')
            checks.append('Seata undo and coordinator rows clean after commit and rollback')
        finally:
            for container in ('roamly-cloud-identity-1', 'roamly-cloud-trade-1'):
                try:
                    if capture(ssh, "docker inspect " + container
                               + " --format '{{.State.Running}}'") != 'true':
                        restart(ssh, container)
                except Exception:
                    pass
            if trigger_created:
                try:
                    with root.cursor() as cursor:
                        cursor.execute(f'DROP TRIGGER IF EXISTS roamly_finance.`{trigger}`')
                except Exception:
                    pass
            if token:
                try:
                    request('DELETE', '/v1/auth/session', token=token, expected=204)
                except Exception:
                    pass
            if refund_ids:
                placeholders = ','.join(['%s'] * len(refund_ids))
                with finance.cursor() as cursor:
                    cursor.execute(f'DELETE FROM event_outbox WHERE aggregate_id IN ({placeholders})',
                                   tuple(str(value) for value in refund_ids))
                    cursor.execute(f'DELETE FROM voucher_refund_attempt WHERE refund_id IN ({placeholders})',
                                   tuple(refund_ids))
                    cursor.execute(f'DELETE FROM voucher_refund_item WHERE refund_id IN ({placeholders})',
                                   tuple(refund_ids))
                    cursor.execute(f'DELETE FROM voucher_refund WHERE id IN ({placeholders})',
                                   tuple(refund_ids))
            with finance.cursor() as cursor:
                cursor.execute('DELETE FROM payment_transaction WHERE user_id=%s', (user_id,))
                cursor.execute("DELETE FROM command_deduplication WHERE caller_service='consumer' "
                               "AND command_type='CONSUMER_REFUND_REQUEST' "
                               "AND idempotency_key IN (%s,%s,%s,%s,%s,%s)", tuple(keys.values()))
            with trade.cursor() as cursor:
                cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-finance' "
                               "AND command_type='CONSUMER_REFUND_RESERVE' "
                               "AND idempotency_key IN (%s,%s,%s,%s,%s,%s)", tuple(keys.values()))
                cursor.execute('DELETE FROM user_voucher WHERE user_id=%s', (user_id,))
                cursor.execute('DELETE FROM voucher_order WHERE user_id=%s', (user_id,))
            for name, connection in (('identity', identity), ('trade', trade)):
                with connection.cursor() as cursor:
                    cursor.execute("SELECT idempotency_key FROM command_deduplication "
                                   "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                    added = {row[0] for row in cursor.fetchall()} - before_nonces.get(name, set())
                    if added:
                        placeholders = ','.join(['%s'] * len(added))
                        cursor.execute("DELETE FROM command_deduplication WHERE "
                                       "command_type='INTERNAL_REQUEST_NONCE' AND idempotency_key IN ("
                                       + placeholders + ')', tuple(added))
            if user_id:
                with identity.cursor() as cursor:
                    cursor.execute('DELETE FROM user_profile WHERE user_id=%s', (user_id,))
                    cursor.execute('DELETE FROM user WHERE id=%s', (user_id,))
            for connection in (identity, trade, finance, root):
                connection.close()

    fixture_rows = {}
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True)
        for name, password, database, query in (
                ('identity', core['IDENTITY_DB_PASSWORD'], 'roamly_identity',
                 'SELECT COUNT(*) FROM user WHERE id=%s'),
                ('trade', core['TRADE_DB_PASSWORD'], 'roamly_trade',
                 'SELECT COUNT(*) FROM voucher_order WHERE user_id=%s'),
                ('finance', core['FINANCE_DB_PASSWORD'], 'roamly_finance',
                 'SELECT COUNT(*) FROM voucher_refund WHERE user_id=%s')):
            connection = pymysql.connect(**args, user='roamly_' + name,
                password=password, database=database)
            with connection.cursor() as cursor:
                cursor.execute(query, (user_id,))
                fixture_rows[name] = cursor.fetchone()[0]
            connection.close()
    if any(fixture_rows.values()):
        raise AssertionError('Refund verification fixtures remain')
    checks.append('business fixtures and generated service nonces cleaned')
    return {'checks': checks, 'fixtureRows': fixture_rows,
            'financeOpenapi': finance_api, 'tradeOpenapi': trade_api,
            'verifiedAt': datetime.utcnow().isoformat() + 'Z'}
