"""Verify merchant-owned application exports on the authorized VM."""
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
    base = 9_970_000_000 + secrets.randbelow(20_000) * 20_000
    application_id = base + 1
    bulk_start = base + 1000
    bulk_name = 'bulk-export-' + suffix
    admin_names = {'reviewer': 'merchant-export-' + suffix,
                   'finance': 'merchant-export-fin-' + suffix}
    admin_ids = []
    tokens = {}
    before_nonces = set()
    identity_stopped = False
    checks = []
    fixture_rows = {}
    merchant_api = None
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                    if '=' in line)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-merchant-1'), 8080) as merchant_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True)
        root = pymysql.connect(**args, user='root', password=core['MYSQL_ROOT_PASSWORD'])
        identity = pymysql.connect(**args, user='roamly_identity',
            password=core['IDENTITY_DB_PASSWORD'], database='roamly_identity')
        merchant = pymysql.connect(**args, user='roamly_merchant',
            password=core['MERCHANT_DB_PASSWORD'], database='roamly_merchant')
        try:
            with identity.cursor() as cursor:
                cursor.execute("SELECT idempotency_key FROM command_deduplication "
                               "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                before_nonces = {row[0] for row in cursor.fetchall()}
                for name, role in (('reviewer', 'MERCHANT_REVIEWER'),
                                   ('finance', 'FINANCE')):
                    cursor.execute("""INSERT INTO admin_user(
                        username,password_hash,display_name,role,status,
                        force_password_change,version)
                        VALUES(%s,%s,%s,%s,'ACTIVE',0,0)""",
                        (admin_names[name], PASSWORD_HASH, '入驻导出验收' + name, role))
                    admin_ids.append(cursor.lastrowid)
            with merchant.cursor() as cursor:
                cursor.execute("""INSERT INTO merchant_application(
                    id,merchant_account_id,status,shop_name,city_code,
                    submission_idempotency_key,submitted_at)
                    VALUES(%s,%s,'PENDING','=FORMULA','330100',%s,
                    '2037-10-27 16:00:00')""",
                    (application_id, base + 2, 'merchant-export-' + suffix))

            tokens = {name: post('/v1/admin/auth/login',
                {'username': username, 'password': 'Roamly123'})['data']['token']
                for name, username in admin_names.items()}
            if error('/v1/admin/applications/export', 401).get('code') != 'UNAUTHORIZED' \
                    or error('/v1/admin/applications/export', 403,
                             tokens['finance']).get('code') != 'ADMIN_FORBIDDEN':
                raise AssertionError('application export authentication or permission differs')
            checks.append('authentication and MERCHANT_APPLICATION_REVIEW permission')

            dashed = exported('merchant-applications', tokens['reviewer'])
            legacy = exported('merchant_applications', tokens['reviewer'])
            short = exported('applications', tokens['reviewer'])
            if str(application_id) not in dashed or "'=FORMULA" not in dashed \
                    or 'merchantAccountId' not in dashed \
                    or dashed != legacy or dashed != short:
                raise AssertionError('application export data, aliases or formula guard differ')
            checks.append('three exact routes return valid XLSX with authoritative application')

            order_error = error('/v1/admin/orders/export', 400, tokens['reviewer'])
            if order_error.get('code') != 'EXPORT_RESOURCE_INVALID':
                raise AssertionError('unmigrated order export ownership differs')
            checks.append('unmigrated order export remains on platform generic route')

            capture(ssh, 'docker stop -t 20 roamly-cloud-identity-1')
            identity_stopped = True
            if error('/v1/admin/applications/export', 503,
                     tokens['reviewer']).get('code') != 'ADMIN_AUTH_SERVICE_UNAVAILABLE':
                raise AssertionError('identity outage did not fail application export closed')
            capture(ssh, 'docker start roamly-cloud-identity-1')
            identity_stopped = False
            wait_healthy(ssh, 'roamly-cloud-identity-1')
            exported('applications', tokens['reviewer'])
            checks.append('identity outage fails closed and application export recovers')

            with merchant.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM merchant_application')
                needed = max(0, 10_001 - cursor.fetchone()[0])
                rows = [(bulk_start + index, bulk_start + index,
                         bulk_name) for index in range(needed)]
                insert_many(cursor, """INSERT INTO merchant_application(
                    id,merchant_account_id,status,shop_name,city_code)
                    VALUES(%s,%s,'DRAFT',%s,'330100')""", rows)
            if error('/v1/admin/applications/export', 400,
                     tokens['reviewer']).get('code') != 'EXPORT_TOO_LARGE':
                raise AssertionError('10000-row application export limit differs')
            with merchant.cursor() as cursor:
                cursor.execute('DELETE FROM merchant_application WHERE shop_name=%s',
                               (bulk_name,))
            checks.append('real MySQL 10001-row dataset is rejected without partial XLSX')

            merchant_api = openapi(merchant_port)
            verify_refs(merchant_api)
            operation = merchant_api.get('paths', {}).get(
                '/v1/admin/{resource}/export', {}).get('post', {})
            schema = operation.get('responses', {}).get('200', {}).get(
                'content', {}).get(XLSX, {}).get('schema', {})
            if operation.get('operationId') != 'MerchantApplicationExportController_export' \
                    or operation.get('security') != [{'BearerAuth': []}] \
                    or schema.get('format') != 'binary' \
                    or any(code not in operation.get('responses', {})
                           for code in ('200', '400', '401', '403', '503')):
                raise AssertionError('merchant application export OpenAPI differs')
            if request('/internal/v1/applications/export', tokens['reviewer'])[0] != 404:
                raise AssertionError('internal application export path unexpectedly exposed')
            checks.append('actual OpenAPI binary response, security, errors and internal isolation')

            with root.cursor() as cursor:
                cursor.execute("SELECT version FROM roamly_merchant.flyway_schema_history "
                               "WHERE success=1 ORDER BY installed_rank DESC LIMIT 1")
                if cursor.fetchone()[0] != '4':
                    raise AssertionError('application export unexpectedly changed merchant Flyway')
            try:
                with merchant.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM roamly_identity.admin_user')
                raise AssertionError('merchant account crossed into identity database')
            except pymysql.err.OperationalError as database_error:
                if database_error.args[0] != 1142:
                    raise
            checks.append('merchant remains V4 and cross-database reads are denied')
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
            with merchant.cursor() as cursor:
                cursor.execute('DELETE FROM merchant_application WHERE shop_name=%s',
                               (bulk_name,))
                cursor.execute('DELETE FROM merchant_application WHERE id=%s',
                               (application_id,))
                cursor.execute('SELECT COUNT(*) FROM merchant_application '
                               'WHERE id=%s OR shop_name=%s',
                               (application_id, bulk_name))
                fixture_rows['applications'] = cursor.fetchone()[0]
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
            merchant.close(); identity.close(); root.close()

    if any(fixture_rows.values()):
        raise AssertionError('merchant application export verification fixtures remain')
    checks.append('administrator, nonce and application export fixtures cleaned')
    return {'checks': checks, 'fixtureRows': fixture_rows,
            'merchantOpenApi': merchant_api,
            'verifiedAt': datetime.now(timezone.utc).isoformat()}
