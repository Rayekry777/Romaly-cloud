"""Verify the read-only payment preparation slice through the real Gateway."""
from datetime import datetime, timedelta
import json
import secrets
import time
import urllib.error
import urllib.request

import pymysql

from remote import HOST, REMOTE_ROOT
from vm_tunnel import container_ip, forward


PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'


def request(method, path, body=None, token=None, expected=200, timeout=20):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = token if token.startswith('Bearer ') else 'Bearer ' + token
    payload = None if body is None else json.dumps(body).encode()
    value = urllib.request.Request(f'http://{HOST}:18080/api{path}', data=payload,
                                   headers=headers, method=method)
    try:
        response = urllib.request.urlopen(value, timeout=timeout)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        if response.status != expected:
            raise AssertionError(f'{method} {path}: expected {expected}, got {response.status}')
        return json.loads(raw) if raw else None


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=180)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1600:] or 'Remote verification command failed')
    return value


def wait_healthy(ssh, container):
    for _ in range(60):
        status = capture(ssh, "docker inspect " + container
                         + " --format '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}'")
        if status == 'healthy':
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
    operation_ids = []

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
    for item in document.get('paths', {}).values():
        for operation in item.values():
            if isinstance(operation, dict) and operation.get('operationId'):
                operation_ids.append(operation['operationId'])
    if missing or len(operation_ids) != len(set(operation_ids)):
        raise AssertionError('OpenAPI refs or operation IDs are invalid')


def verify(ssh):
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    phone = '139' + suffix
    fixture = 8_960_000_000 + int(suffix)
    pending_order = fixture
    paid_order = fixture + 1
    expired_order = fixture + 2
    foreign_order = fixture + 3
    token = None
    user_id = None
    checks = []
    trade_openapi = None
    identity_container = 'roamly-cloud-identity-1'
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-trade-1'), 8080) as trade_port:
        identity = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_identity',
            password=core['IDENTITY_DB_PASSWORD'], database='roamly_identity', autocommit=True)
        trade = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_trade',
            password=core['TRADE_DB_PASSWORD'], database='roamly_trade', autocommit=True)
        try:
            with identity.cursor() as cursor:
                cursor.execute('INSERT INTO user(phone,password_hash,nick_name,icon) VALUES(%s,%s,%s,\'\')',
                               (phone, PASSWORD_HASH, '支付准备验收'))
                user_id = cursor.lastrowid
            values = [
                (pending_order, user_id, 'PENDING_PAYMENT', datetime.now() + timedelta(minutes=10), None),
                (paid_order, user_id, 'PAID', datetime.now() + timedelta(minutes=10), datetime.now()),
                (expired_order, user_id, 'PENDING_PAYMENT', datetime.now() - timedelta(seconds=5), None),
                (foreign_order, user_id + 1, 'PENDING_PAYMENT', datetime.now() + timedelta(minutes=10), None),
            ]
            with trade.cursor() as cursor:
                for order_id, owner, status, expires, paid_at in values:
                    cursor.execute('''INSERT INTO voucher_order(
                        id,user_id,product_id,shop_id,product_title,unit_price,quantity,total_amount,
                        merchant_subsidy_amount,platform_discount_amount,pay_amount,order_source,
                        deal_channel,status,after_sale_status,payment_expire_time,idempotency_key,
                        request_fingerprint,pay_time)
                        VALUES(%s,%s,%s,%s,'支付准备商品',500,2,1000,40,60,900,'ROAMLY','DIRECT',
                        %s,'NONE',%s,%s,%s,%s)''',
                        (order_id, owner, fixture + 10, fixture + 11, status, expires,
                         'prepare-' + str(order_id), 'a' * 64, paid_at))

            login = request('POST', '/v1/auth/password-sessions',
                            {'phone': phone, 'password': 'Roamly123'})
            token = login['data']['accessToken']
            path = f'/v1/users/me/orders/{pending_order}/payments/prepare'
            before = facts(trade, pending_order, paid_order, expired_order, foreign_order)
            result = request('POST', path, token=token)['data']
            after = facts(trade, pending_order, paid_order, expired_order, foreign_order)
            if result.get('paymentMode') != 'MOCK' or result.get('paymentAvailable') is not True \
                    or result.get('orderId') != str(pending_order) or result.get('status') != 'PENDING' \
                    or result.get('amount') != 900 or not result.get('paymentExpireTime'):
                raise AssertionError('Payment preparation differs from monolith response')
            if before != after:
                raise AssertionError('Payment preparation changed trade facts')
            checks.append('real consumer session and monolith-compatible MOCK preparation')
            checks.append('preparation leaves orders, vouchers and Outbox unchanged')

            cases = [
                (f'/v1/users/me/orders/{paid_order}/payments/prepare', 409, 'ORDER_STATUS_CONFLICT'),
                (f'/v1/users/me/orders/{expired_order}/payments/prepare', 409, 'ORDER_PAYMENT_EXPIRED'),
                (f'/v1/users/me/orders/{foreign_order}/payments/prepare', 404, 'ORDER_NOT_FOUND'),
                ('/v1/users/me/orders/not-a-number/payments/prepare', 400, 'INVALID_ID'),
            ]
            for case_path, status, code in cases:
                failure = request('POST', case_path, token=token, expected=status)
                if failure.get('code') != code:
                    raise AssertionError(case_path + ' error differs')
            if request('POST', path, expected=401).get('code') != 'UNAUTHORIZED' \
                    or request('POST', path, token='Bearer invalid', expected=401).get('code') != 'UNAUTHORIZED':
                raise AssertionError('Consumer authentication error differs')
            checks.append('ownership, state, deadline, identifier and authentication errors')

            trade_openapi = openapi(trade_port)
            verify_refs(trade_openapi)
            operation = trade_openapi['paths'][
                '/v1/users/me/orders/{orderId}/payments/prepare']['post']
            if operation.get('operationId') != 'prepareMyVoucherPayment' \
                    or operation.get('security') != [{'BearerAuth': []}] \
                    or not {'200', '400', '401', '404', '409', '503'} <= set(operation['responses']):
                raise AssertionError('Payment preparation OpenAPI differs')
            success_content = operation['responses']['200'].get('content', {})
            if not success_content or not any('schema' in value for value in success_content.values()):
                raise AssertionError('Payment response schema is missing')
            response_schema = next(value['schema'] for value in success_content.values()
                                   if 'schema' in value)
            response_ref = response_schema.get('$ref', '').rsplit('/', 1)[-1]
            schemas = trade_openapi.get('components', {}).get('schemas', {})
            wrapper = schemas.get(response_ref, {})
            payment_ref = wrapper.get('properties', {}).get('data', {}).get('$ref', '').rsplit('/', 1)[-1]
            payment = schemas.get(payment_ref, {})
            required_fields = {'paymentMode', 'paymentAvailable', 'transactionId', 'orderId',
                               'status', 'amount', 'paidTime', 'paymentExpireTime'}
            if not response_ref or not payment_ref \
                    or not required_fields <= set(payment.get('properties', {})):
                raise AssertionError('Payment success envelope points to the wrong data schema')
            with urllib.request.urlopen(f'http://127.0.0.1:{trade_port}/doc.html', timeout=15) as response:
                if response.status != 200:
                    raise AssertionError('Trade Knife4j is unavailable')
            checks.append('actual OpenAPI and Knife4j contract')

            capture(ssh, 'docker stop ' + identity_container)
            try:
                failure = request('POST', path, token=token, expected=503, timeout=25)
                if failure.get('code') != 'CONSUMER_AUTH_SERVICE_UNAVAILABLE':
                    raise AssertionError('Identity outage error differs')
            finally:
                restart(ssh, identity_container)
            for attempt in range(10):
                try:
                    request('POST', path, token=token)
                    break
                except Exception:
                    if attempt == 9:
                        raise
                    time.sleep(2)
            checks.append('identity outage fails closed and recovers')

            with trade.cursor() as cursor:
                cursor.execute('SELECT version FROM flyway_schema_history ORDER BY installed_rank')
                if [row[0] for row in cursor.fetchall()] != ['1', '2', '3']:
                    raise AssertionError('Trade Flyway history changed')
            checks.append('trade remains at Flyway V3')
        finally:
            try:
                if capture(ssh, "docker inspect " + identity_container + " --format '{{.State.Running}}'") != 'true':
                    restart(ssh, identity_container)
            except Exception:
                pass
            if token:
                try:
                    request('DELETE', '/v1/auth/session', token=token, expected=204)
                except Exception:
                    pass
            with trade.cursor() as cursor:
                cursor.execute('DELETE FROM voucher_order WHERE id IN (%s,%s,%s,%s)',
                               (pending_order, paid_order, expired_order, foreign_order))
            if user_id:
                with identity.cursor() as cursor:
                    cursor.execute('DELETE FROM user_profile WHERE user_id=%s', (user_id,))
                    cursor.execute('DELETE FROM user WHERE id=%s', (user_id,))
            trade.close()
            identity.close()
    checks.append('all payment preparation fixtures cleaned')
    return {'checks': checks, 'tradeOpenapi': trade_openapi, 'fixtureRows': 5}


def facts(connection, *order_ids):
    with connection.cursor() as cursor:
        cursor.execute('''SELECT id,status,pay_time,update_time FROM voucher_order
            WHERE id IN (%s,%s,%s,%s) ORDER BY id''', order_ids)
        orders = cursor.fetchall()
        cursor.execute('SELECT COUNT(*) FROM user_voucher WHERE order_id IN (%s,%s,%s,%s)', order_ids)
        vouchers = cursor.fetchone()[0]
        cursor.execute('SELECT COUNT(*) FROM event_outbox WHERE aggregate_id IN (%s,%s,%s,%s)',
                       tuple(str(value) for value in order_ids))
        outbox = cursor.fetchone()[0]
    return orders, vouchers, outbox
