"""Verify trade-owned order and redemption exports on the authorized VM."""
from datetime import datetime, timezone
from io import BytesIO
import json
import secrets
import urllib.error
import urllib.request
from zipfile import ZipFile

import pymysql

from remote import HOST, REMOTE_ROOT
from verify_finance_refund_query import (PASSWORD_HASH, openapi, post,
                                         request as authenticated_request,
                                         verify_refs, wait_healthy)
from vm_tunnel import container_ip, forward


XLSX = 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'


def request(path, token=None, timeout=45):
    headers = {'Authorization': 'Bearer ' + token} if token else {}
    call = urllib.request.Request(f'http://{HOST}:18080/api{path}', headers=headers,
                                  method='POST')
    try:
        response = urllib.request.urlopen(call, timeout=timeout)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        return response.status, {name.lower(): value for name, value
                                 in response.headers.items()}, response.read()


def error(path, expected, token=None):
    status, _, body = request(path, token)
    if status != expected:
        raise AssertionError(f'{path}: expected {expected}, got {status}')
    try:
        return json.loads(body) if body else {}
    except json.JSONDecodeError:
        return {}


def exported(resource, token):
    status, headers, body = request(f'/v1/admin/{resource}/export', token)
    if status != 200:
        raise AssertionError(f'export {resource}: expected 200, got {status}')
    if headers.get('content-type', '').split(';', 1)[0] != XLSX \
            or headers.get('content-disposition') \
            != f'attachment; filename=roamly-{resource}.xlsx':
        raise AssertionError(f'export {resource}: response headers differ')
    with ZipFile(BytesIO(body)) as workbook:
        required = {'[Content_Types].xml', 'xl/workbook.xml',
                    'xl/worksheets/sheet1.xml'}
        if not required.issubset(set(workbook.namelist())):
            raise AssertionError(f'export {resource}: invalid XLSX package')
        return workbook.read('xl/worksheets/sheet1.xml').decode('utf-8')


def capture(ssh, command):
    _, stdout, stderr = ssh.exec_command(command, timeout=180)
    value = stdout.read().decode().strip()
    if stdout.channel.recv_exit_status():
        raise RuntimeError(stderr.read().decode().strip()[-1600:]
                           or 'Remote command failed')
    return value


def insert_many(cursor, sql, rows, size=1000):
    for offset in range(0, len(rows), size):
        cursor.executemany(sql, rows[offset:offset + size])


def verify(ssh):
    suffix = secrets.token_hex(5)
    base = 9_930_000_000 + secrets.randbelow(20_000) * 30_000
    order_id = base + 1
    redemption_id = base + 2
    bulk_start = base + 1000
    bulk_title = 'bulk-trade-export-' + suffix
    admin_names = {'reader': 'trade-export-' + suffix,
                   'reviewer': 'trade-export-denied-' + suffix}
    admin_ids = []
    tokens = {}
    before_nonces = set()
    identity_stopped = False
    checks = []
    fixture_rows = {}
    trade_api = None
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                    if '=' in line)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-trade-1'), 8080) as trade_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True)
        root = pymysql.connect(**args, user='root', password=core['MYSQL_ROOT_PASSWORD'])
        identity = pymysql.connect(**args, user='roamly_identity',
            password=core['IDENTITY_DB_PASSWORD'], database='roamly_identity')
        trade = pymysql.connect(**args, user='roamly_trade',
            password=core['TRADE_DB_PASSWORD'], database='roamly_trade')
        try:
            with identity.cursor() as cursor:
                cursor.execute("SELECT idempotency_key FROM command_deduplication "
                               "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                before_nonces = {row[0] for row in cursor.fetchall()}
                for name, role in (('reader', 'FINANCE'),
                                   ('reviewer', 'MERCHANT_REVIEWER')):
                    cursor.execute("""INSERT INTO admin_user(
                        username,password_hash,display_name,role,status,
                        force_password_change,version)
                        VALUES(%s,%s,%s,%s,'ACTIVE',0,0)""",
                        (admin_names[name], PASSWORD_HASH, '交易导出验收' + name, role))
                    admin_ids.append(cursor.lastrowid)
            with trade.cursor() as cursor:
                cursor.execute("""INSERT INTO voucher_order(
                    id,user_id,product_id,shop_id,product_title,quantity,pay_amount,
                    status,idempotency_key,request_fingerprint,create_time,pay_time)
                    VALUES(%s,%s,%s,%s,'=ORDER',2,8800,'PAID',%s,%s,
                           '2026-10-27 10:00:00','2026-10-27 10:01:00')""",
                    (order_id, base + 10, base + 11, base + 12,
                     'trade-export-' + suffix, 'a' * 64))
                cursor.execute("""INSERT INTO voucher_redemption(
                    id,voucher_id,order_id,product_id,shop_id,merchant_account_id,
                    product_title,shop_name,operator_name,use_count,status,
                    idempotency_key,redeemed_time,reversed_time,reversal_reason)
                    VALUES(%s,%s,%s,%s,%s,%s,'=REDEMPTION','验收门店','验收员',2,
                           'REVERSED',%s,'2026-10-27 11:00:00',
                           '2026-10-27 11:01:00','=REVERSAL')""",
                    (redemption_id, base + 20, order_id, base + 11, base + 12,
                     base + 13, 'trade-redemption-export-' + suffix))

            tokens = {name: post('/v1/admin/auth/login',
                {'username': username, 'password': 'Roamly123'})['data']['token']
                for name, username in admin_names.items()}
            if error('/v1/admin/orders/export', 401).get('code') != 'UNAUTHORIZED' \
                    or error('/v1/admin/orders/export', 403,
                             tokens['reviewer']).get('code') != 'ADMIN_FORBIDDEN':
                raise AssertionError('trade export authentication or permission differs')
            checks.append('authentication and TRADE_READ permission')

            orders = exported('orders', tokens['reader'])
            redemptions = exported('redemptions', tokens['reader'])
            if str(order_id) not in orders or "'=ORDER" not in orders \
                    or '创建时间' not in orders or 'productTitle' not in orders:
                raise AssertionError('order export data or formula guard differs')
            if str(redemption_id) not in redemptions \
                    or "'=REVERSAL" not in redemptions \
                    or 'merchantAccountId' not in redemptions \
                    or 'reversalReason' not in redemptions:
                raise AssertionError('redemption export data or formula guard differs')
            checks.append('two exact routes return valid XLSX with authoritative trade facts')

            fallback = error('/v1/admin/support-tickets/export', 400, tokens['reader'])
            if fallback.get('code') != 'EXPORT_RESOURCE_INVALID':
                raise AssertionError('platform generic export fallback differs')
            checks.append('unknown export resource remains on platform generic route')

            capture(ssh, 'docker stop -t 20 roamly-cloud-identity-1')
            identity_stopped = True
            if error('/v1/admin/orders/export', 503,
                     tokens['reader']).get('code') != 'ADMIN_AUTH_SERVICE_UNAVAILABLE':
                raise AssertionError('identity outage did not fail trade export closed')
            capture(ssh, 'docker start roamly-cloud-identity-1')
            identity_stopped = False
            wait_healthy(ssh, 'roamly-cloud-identity-1')
            exported('orders', tokens['reader'])
            checks.append('identity outage fails closed and trade export recovers')

            with trade.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM voucher_order')
                needed = max(0, 10_001 - cursor.fetchone()[0])
                rows = [(bulk_start + index, base + 100 + index, bulk_title,
                         f'bulk-{suffix}-{index}', 'b' * 64)
                        for index in range(needed)]
                insert_many(cursor, """INSERT INTO voucher_order(
                    id,user_id,product_title,idempotency_key,request_fingerprint)
                    VALUES(%s,%s,%s,%s,%s)""", rows)
            if error('/v1/admin/orders/export', 400,
                     tokens['reader']).get('code') != 'EXPORT_TOO_LARGE':
                raise AssertionError('10000-row trade export limit differs')
            with trade.cursor() as cursor:
                cursor.execute('DELETE FROM voucher_order WHERE product_title=%s',
                               (bulk_title,))
            checks.append('real MySQL 10001-row dataset is rejected without partial XLSX')

            trade_api = openapi(trade_port)
            verify_refs(trade_api)
            operation = trade_api.get('paths', {}).get(
                '/v1/admin/{resource}/export', {}).get('post', {})
            schema = operation.get('responses', {}).get('200', {}).get(
                'content', {}).get(XLSX, {}).get('schema', {})
            if operation.get('operationId') != 'exportAdminTradeResource' \
                    or operation.get('security') != [{'BearerAuth': []}] \
                    or schema.get('format') != 'binary' \
                    or any(code not in operation.get('responses', {})
                           for code in ('200', '400', '401', '403', '503')):
                raise AssertionError('trade export OpenAPI differs')
            if request('/internal/v1/orders/export', tokens['reader'])[0] != 404:
                raise AssertionError('internal trade export path unexpectedly exposed')
            with urllib.request.urlopen(
                    f'http://127.0.0.1:{trade_port}/doc.html', timeout=30) as response:
                if response.status != 200:
                    raise AssertionError('trade Knife4j page unavailable')
            checks.append('actual OpenAPI, Knife4j, security, errors and internal isolation')

            with root.cursor() as cursor:
                cursor.execute("SELECT version FROM roamly_trade.flyway_schema_history "
                               "WHERE success=1 ORDER BY installed_rank DESC LIMIT 1")
                if cursor.fetchone()[0] != '5':
                    raise AssertionError('trade export unexpectedly changed trade Flyway')
            try:
                with trade.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM roamly_identity.admin_user')
                raise AssertionError('trade account crossed into identity database')
            except pymysql.err.OperationalError as database_error:
                if database_error.args[0] != 1142:
                    raise
            checks.append('trade remains V5 and cross-database reads are denied')
        finally:
            if identity_stopped:
                try:
                    capture(ssh, 'docker start roamly-cloud-identity-1')
                    wait_healthy(ssh, 'roamly-cloud-identity-1')
                except Exception:
                    pass
            for token in tokens.values():
                try:
                    authenticated_request('POST', '/v1/admin/auth/logout',
                                          token=token, expected=204)
                except Exception:
                    pass
            with trade.cursor() as cursor:
                cursor.execute('DELETE FROM voucher_order WHERE product_title=%s',
                               (bulk_title,))
                cursor.execute('DELETE FROM voucher_redemption WHERE id=%s',
                               (redemption_id,))
                cursor.execute('DELETE FROM voucher_order WHERE id=%s', (order_id,))
                cursor.execute('SELECT COUNT(*) FROM voucher_order '
                               'WHERE id=%s OR product_title=%s',
                               (order_id, bulk_title))
                fixture_rows['orders'] = cursor.fetchone()[0]
                cursor.execute('SELECT COUNT(*) FROM voucher_redemption WHERE id=%s',
                               (redemption_id,))
                fixture_rows['redemptions'] = cursor.fetchone()[0]
            with identity.cursor() as cursor:
                cursor.execute("SELECT idempotency_key FROM command_deduplication "
                               "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                added = {row[0] for row in cursor.fetchall()} - before_nonces
                if added:
                    cursor.execute("DELETE FROM command_deduplication WHERE "
                        "command_type='INTERNAL_REQUEST_NONCE' AND idempotency_key IN ("
                        + ','.join(['%s'] * len(added)) + ')', tuple(added))
                if admin_ids:
                    marks = ','.join(['%s'] * len(admin_ids))
                    cursor.execute('DELETE FROM admin_user WHERE id IN (' + marks + ')',
                                   tuple(admin_ids))
                    cursor.execute('SELECT COUNT(*) FROM admin_user WHERE id IN ('
                                   + marks + ')', tuple(admin_ids))
                    fixture_rows['identityAdmins'] = cursor.fetchone()[0]
            trade.close(); identity.close(); root.close()

    if any(fixture_rows.values()):
        raise AssertionError('trade export verification fixtures remain')
    checks.append('administrator, nonce, order and redemption fixtures cleaned')
    return {'checks': checks, 'fixtureRows': fixture_rows,
            'tradeOpenApi': trade_api,
            'verifiedAt': datetime.now(timezone.utc).isoformat()}
