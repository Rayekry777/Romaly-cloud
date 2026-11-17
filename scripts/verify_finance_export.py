"""Verify finance-owned synchronous exports on the authorized VM."""
from datetime import datetime, timezone
from io import BytesIO
import json
import secrets
import time
import urllib.error
import urllib.request
from zipfile import ZipFile

import pymysql

from remote import HOST, REMOTE_ROOT
from verify_finance_refund_query import (PASSWORD_HASH, openapi, post, verify_refs,
                                         wait_healthy)
from vm_tunnel import container_ip, forward


XLSX = 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'


def request(method, path, token=None, timeout=45):
    headers = {}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    call = urllib.request.Request(f'http://{HOST}:18080/api{path}', headers=headers,
                                  method=method)
    try:
        response = urllib.request.urlopen(call, timeout=timeout)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        headers = {name.lower(): value for name, value in response.headers.items()}
        return response.status, headers, response.read()


def error(method, path, expected, token=None):
    status, _, body = request(method, path, token)
    if status != expected:
        raise AssertionError(f'{method} {path}: expected {expected}, got {status}')
    try:
        return json.loads(body) if body else {}
    except json.JSONDecodeError:
        return {}


def exported(resource, token):
    status, headers, body = request('POST', f'/v1/admin/{resource}/export', token)
    if status != 200:
        raise AssertionError(f'export {resource}: expected 200, got {status}')
    media = headers.get('content-type', '').split(';', 1)[0]
    expected_name = f'attachment; filename=roamly-{resource}.xlsx'
    if media != XLSX or headers.get('content-disposition') != expected_name:
        raise AssertionError(f'export {resource}: response headers differ')
    with ZipFile(BytesIO(body)) as workbook:
        names = set(workbook.namelist())
        required = {'[Content_Types].xml', 'xl/workbook.xml',
                    'xl/worksheets/sheet1.xml'}
        if not required.issubset(names):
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
    base = 9_940_000_000 + secrets.randbelow(300_000) * 30
    refund_id, ledger_id, settlement_id = base + 1, base + 2, base + 3
    admin_names = {'finance': 'finance-export-' + suffix,
                   'reviewer': 'export-reviewer-' + suffix}
    admin_ids = []
    tokens = {}
    before_nonces = set()
    bulk_start = base + 1000
    bulk_end = bulk_start + 10_000
    identity_stopped = False
    checks = []
    fixture_rows = {}
    finance_api = None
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
                for name, role in (('finance', 'FINANCE'),
                                   ('reviewer', 'MERCHANT_REVIEWER')):
                    cursor.execute("""INSERT INTO admin_user(
                        username,password_hash,display_name,role,status,
                        force_password_change,version)
                        VALUES(%s,%s,%s,%s,'ACTIVE',0,0)""",
                        (admin_names[name], PASSWORD_HASH, '同步导出验收' + name, role))
                    admin_ids.append(cursor.lastrowid)
            with finance.cursor() as cursor:
                cursor.execute("""INSERT INTO voucher_refund(
                    id,voucher_id,order_id,user_id,shop_id,amount,status,reason,
                    decision_status,execution_status,idempotency_key,requested_time)
                    VALUES(%s,%s,%s,%s,%s,8800,'SUCCEEDED','export-refund',
                    'MANUAL_APPROVED','SUCCESS',%s,'2037-10-20 12:00:00')""",
                    (refund_id, base + 11, base + 12, base + 13, base + 14,
                     'export-refund-' + suffix))
                cursor.execute("""INSERT INTO fund_ledger_entry(
                    id,shop_id,order_id,business_event_id,entry_type,account_side,
                    amount,occurred_time) VALUES(%s,%s,%s,%s,
                    'REDEMPTION_RECOGNIZED','CREDIT',6600,'2037-10-20 12:01:00')""",
                    (ledger_id, base + 14, base + 12, 'EXPORT-' + suffix))
                cursor.execute("""INSERT INTO settlement_batch(
                    id,shop_id,settlement_date,status,total_amount,failure_reason,
                    version,processed_time) VALUES(%s,%s,'2037-10-21','FAILED',
                    6600,'=FORMULA',1,'2037-10-21 02:00:00')""",
                    (settlement_id, base + 14))

            tokens = {name: post('/v1/admin/auth/login',
                {'username': username, 'password': 'Roamly123'})['data']['token']
                for name, username in admin_names.items()}
            unauthorized = error('POST', '/v1/admin/refunds/export', 401)
            forbidden = error('POST', '/v1/admin/refunds/export', 403,
                              tokens['reviewer'])
            if unauthorized.get('code') != 'UNAUTHORIZED' \
                    or forbidden.get('code') != 'ADMIN_FORBIDDEN':
                raise AssertionError('export authentication or permission differs')
            checks.append('authentication and per-resource administrator permission')

            refunds = exported('refunds', tokens['finance'])
            ledger = exported('ledger', tokens['finance'])
            ledger_alias = exported('ledger-entries', tokens['finance'])
            ledger_legacy = exported('ledger_entries', tokens['finance'])
            settlements = exported('settlements', tokens['finance'])
            settlement_alias = exported('settlement', tokens['finance'])
            if str(refund_id) not in refunds or 'export-refund' not in refunds:
                raise AssertionError('refund export does not contain authoritative fact')
            if str(ledger_id) not in ledger or 'REDEMPTION_RECOGNIZED' not in ledger \
                    or ledger != ledger_alias or ledger != ledger_legacy:
                raise AssertionError('ledger export or aliases differ')
            if str(settlement_id) not in settlements \
                    or "'=FORMULA" not in settlements \
                    or settlements != settlement_alias:
                raise AssertionError('settlement export, alias or formula guard differs')
            checks.append('six exact routes return valid XLSX with authoritative rows and aliases')

            generic_status, _, generic_body = request(
                'POST', '/v1/admin/orders/export', tokens['finance'])
            if generic_status not in (400, 404):
                raise AssertionError('unmigrated order export unexpectedly succeeded')
            if generic_status == 400 \
                    and json.loads(generic_body).get('code') != 'EXPORT_RESOURCE_INVALID':
                raise AssertionError('unmigrated order export error differs')
            checks.append('unmigrated order export remains outside finance ownership')

            capture(ssh, 'docker stop -t 20 roamly-cloud-identity-1')
            identity_stopped = True
            unavailable = error('POST', '/v1/admin/ledger/export', 503,
                                tokens['finance'])
            if unavailable.get('code') != 'ADMIN_AUTH_SERVICE_UNAVAILABLE':
                raise AssertionError('identity outage did not fail export closed')
            capture(ssh, 'docker start roamly-cloud-identity-1')
            identity_stopped = False
            wait_healthy(ssh, 'roamly-cloud-identity-1')
            exported('ledger', tokens['finance'])
            checks.append('identity outage fails closed and export recovers')

            with finance.cursor() as cursor:
                rows = [(bulk_start + index, bulk_start + index,
                         '2037-11-01') for index in range(10_001)]
                insert_many(cursor, """INSERT INTO settlement_batch(
                    id,shop_id,settlement_date,status,total_amount,version)
                    VALUES(%s,%s,%s,'SUCCEEDED',1,1)""", rows)
            too_large = error('POST', '/v1/admin/settlements/export', 400,
                              tokens['finance'])
            if too_large.get('code') != 'EXPORT_TOO_LARGE':
                raise AssertionError('10000-row export limit differs')
            with finance.cursor() as cursor:
                cursor.execute('DELETE FROM settlement_batch WHERE id BETWEEN %s AND %s',
                               (bulk_start, bulk_end))
            checks.append('real MySQL 10001-row dataset is rejected without partial XLSX')

            finance_api = openapi(finance_port)
            verify_refs(finance_api)
            operation = finance_api.get('paths', {}).get(
                '/v1/admin/{resource}/export', {}).get('post', {})
            success = operation.get('responses', {}).get('200', {}).get(
                'content', {}).get(XLSX, {}).get('schema', {})
            if operation.get('operationId') != 'exportAdminResource' \
                    or operation.get('security') != [{'BearerAuth': []}] \
                    or success.get('format') != 'binary' \
                    or any(code not in operation.get('responses', {})
                           for code in ('200', '400', '401', '403', '503')):
                raise AssertionError('finance export OpenAPI differs')
            error('POST', '/internal/v1/refunds/export', 404, tokens['finance'])
            checks.append('actual OpenAPI binary response, security, errors and internal isolation')

            with root.cursor() as cursor:
                cursor.execute("SELECT version FROM roamly_finance.flyway_schema_history "
                               "WHERE success=1 ORDER BY installed_rank DESC LIMIT 1")
                if cursor.fetchone()[0] != '8':
                    raise AssertionError('finance export unexpectedly changed Flyway')
            try:
                with finance.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM roamly_trade.voucher_order')
                raise AssertionError('finance account crossed into trade database')
            except pymysql.err.OperationalError as database_error:
                if database_error.args[0] != 1142:
                    raise
            checks.append('finance remains V8 and cross-database reads are denied')
        finally:
            if identity_stopped:
                try:
                    capture(ssh, 'docker start roamly-cloud-identity-1')
                    wait_healthy(ssh, 'roamly-cloud-identity-1')
                except Exception:
                    pass
            for token in tokens.values():
                try:
                    error('POST', '/v1/admin/auth/logout', 204, token)
                except Exception:
                    pass
            with finance.cursor() as cursor:
                cursor.execute('DELETE FROM settlement_batch WHERE id BETWEEN %s AND %s',
                               (bulk_start, bulk_end))
                cursor.execute('DELETE FROM settlement_batch WHERE id=%s',
                               (settlement_id,))
                cursor.execute('DELETE FROM fund_ledger_entry WHERE id=%s', (ledger_id,))
                cursor.execute('DELETE FROM voucher_refund WHERE id=%s', (refund_id,))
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
            with finance.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM voucher_refund WHERE id=%s',
                               (refund_id,))
                fixture_rows['refunds'] = cursor.fetchone()[0]
                cursor.execute('SELECT COUNT(*) FROM fund_ledger_entry WHERE id=%s',
                               (ledger_id,))
                fixture_rows['ledgerEntries'] = cursor.fetchone()[0]
                cursor.execute('SELECT COUNT(*) FROM settlement_batch WHERE id=%s '
                               'OR id BETWEEN %s AND %s',
                               (settlement_id, bulk_start, bulk_end))
                fixture_rows['settlementBatches'] = cursor.fetchone()[0]
            finance.close(); identity.close(); root.close()

    if any(fixture_rows.values()):
        raise AssertionError('finance export verification fixtures remain')
    checks.append('administrator, nonce and all finance export fixtures cleaned')
    return {'checks': checks, 'fixtureRows': fixture_rows,
            'financeOpenApi': finance_api,
            'verifiedAt': datetime.now(timezone.utc).isoformat()}
