"""Verify platform-owned audit exports on the authorized VM."""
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
    return json.loads(body) if body else {}


def export(resource, token):
    status, headers, body = request(f'/v1/admin/{resource}/export', token)
    if status != 200:
        raise AssertionError(f'export {resource}: expected 200, got {status}')
    if headers.get('content-type', '').split(';', 1)[0] != XLSX \
            or headers.get('content-disposition') \
            != f'attachment; filename=roamly-{resource}.xlsx':
        raise AssertionError(f'export {resource}: response headers differ')
    with ZipFile(BytesIO(body)) as workbook:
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
    trace = 'audit-export-' + suffix
    bulk_trace = 'audit-export-bulk-' + suffix
    names = {'platform': 'audit-export-' + suffix,
             'finance': 'audit-export-fin-' + suffix}
    admin_ids = []
    tokens = {}
    before_nonces = set()
    audit_id = None
    identity_stopped = False
    checks = []
    fixture_rows = {}
    platform_api = None
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                    if '=' in line)
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080) as platform_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True)
        root = pymysql.connect(**args, user='root', password=core['MYSQL_ROOT_PASSWORD'])
        identity = pymysql.connect(**args, user='roamly_identity',
            password=core['IDENTITY_DB_PASSWORD'], database='roamly_identity')
        platform = pymysql.connect(**args, user='roamly_platform',
            password=core['PLATFORM_DB_PASSWORD'], database='roamly_platform')
        try:
            with identity.cursor() as cursor:
                cursor.execute("SELECT idempotency_key FROM command_deduplication "
                               "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                before_nonces = {row[0] for row in cursor.fetchall()}
                for name, role in (('platform', 'PLATFORM_ADMIN'), ('finance', 'FINANCE')):
                    cursor.execute("""INSERT INTO admin_user(
                        username,password_hash,display_name,role,status,
                        force_password_change,version)
                        VALUES(%s,%s,%s,%s,'ACTIVE',0,0)""",
                        (names[name], PASSWORD_HASH, '审计导出验收' + name, role))
                    admin_ids.append(cursor.lastrowid)
            with platform.cursor() as cursor:
                cursor.execute("""INSERT INTO operation_audit_log(
                    actor_type,actor_id,action,object_type,object_id,result,trace_id,
                    create_time) VALUES('ADMIN',%s,'=FORMULA','SHOP','71','SUCCEEDED',
                    %s,'2037-10-27 16:00:00')""", (admin_ids[0], trace))
                audit_id = cursor.lastrowid
            tokens = {name: post('/v1/admin/auth/login',
                {'username': username, 'password': 'Roamly123'})['data']['token']
                for name, username in names.items()}

            if error('/v1/admin/audits/export', 401).get('code') != 'UNAUTHORIZED' \
                    or error('/v1/admin/audits/export', 403,
                             tokens['finance']).get('code') != 'ADMIN_FORBIDDEN':
                raise AssertionError('audit export authentication or permission differs')
            unsupported = error('/v1/admin/orders/export', 400)
            if unsupported.get('code') != 'EXPORT_RESOURCE_INVALID':
                raise AssertionError('unsupported resource did not fail before authentication')
            checks.append('authentication, AUDIT_READ and pre-auth resource validation')

            audits = export('audits', tokens['platform'])
            dashed = export('audit-logs', tokens['platform'])
            legacy = export('audit_logs', tokens['platform'])
            if str(audit_id) not in audits or "'=FORMULA" not in audits \
                    or '创建时间' not in audits or audits != dashed or audits != legacy:
                raise AssertionError('audit export data, aliases or formula guard differ')
            checks.append('three aliases return valid XLSX with authoritative audit fact')

            capture(ssh, 'docker stop -t 20 roamly-cloud-identity-1')
            identity_stopped = True
            if error('/v1/admin/audits/export', 503,
                     tokens['platform']).get('code') != 'ADMIN_AUTH_SERVICE_UNAVAILABLE':
                raise AssertionError('identity outage did not fail audit export closed')
            capture(ssh, 'docker start roamly-cloud-identity-1')
            identity_stopped = False
            wait_healthy(ssh, 'roamly-cloud-identity-1')
            export('audits', tokens['platform'])
            checks.append('identity outage fails closed and audit export recovers')

            with platform.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM operation_audit_log')
                needed = max(0, 10_001 - cursor.fetchone()[0])
                rows = [('SYSTEM', 'BULK_EXPORT', 'SYSTEM', 'SUCCEEDED', bulk_trace)
                        for _ in range(needed)]
                insert_many(cursor, """INSERT INTO operation_audit_log(
                    actor_type,action,object_type,result,trace_id)
                    VALUES(%s,%s,%s,%s,%s)""", rows)
            if error('/v1/admin/audits/export', 400,
                     tokens['platform']).get('code') != 'EXPORT_TOO_LARGE':
                raise AssertionError('10000-row audit export limit differs')
            with platform.cursor() as cursor:
                cursor.execute('DELETE FROM operation_audit_log WHERE trace_id=%s',
                               (bulk_trace,))
            checks.append('real MySQL 10001-row dataset is rejected without partial XLSX')

            platform_api = openapi(platform_port)
            verify_refs(platform_api)
            operation = platform_api.get('paths', {}).get(
                '/v1/admin/{resource}/export', {}).get('post', {})
            schema = operation.get('responses', {}).get('200', {}).get(
                'content', {}).get(XLSX, {}).get('schema', {})
            if operation.get('operationId') != 'exportAdminResource' \
                    or operation.get('security') != [{'BearerAuth': []}] \
                    or schema.get('format') != 'binary' \
                    or any(code not in operation.get('responses', {})
                           for code in ('200', '400', '401', '403', '503')):
                raise AssertionError('platform audit export OpenAPI differs')
            if request('/internal/v1/audits/export', tokens['platform'])[0] != 404:
                raise AssertionError('internal audit export path unexpectedly exposed')
            checks.append('actual OpenAPI binary response, security, errors and internal isolation')

            with root.cursor() as cursor:
                cursor.execute("SELECT version FROM roamly_platform.flyway_schema_history "
                               "WHERE success=1 ORDER BY installed_rank DESC LIMIT 1")
                if cursor.fetchone()[0] != '6':
                    raise AssertionError('audit export unexpectedly changed platform Flyway')
            try:
                with platform.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM roamly_identity.admin_user')
                raise AssertionError('platform account crossed into identity database')
            except pymysql.err.OperationalError as database_error:
                if database_error.args[0] != 1142:
                    raise
            checks.append('platform remains V6 and cross-database reads are denied')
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
            with platform.cursor() as cursor:
                cursor.execute('DELETE FROM operation_audit_log WHERE trace_id IN (%s,%s)',
                               (trace, bulk_trace))
                cursor.execute('SELECT COUNT(*) FROM operation_audit_log '
                               'WHERE trace_id IN (%s,%s)', (trace, bulk_trace))
                fixture_rows['auditLogs'] = cursor.fetchone()[0]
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
            platform.close(); identity.close(); root.close()
    if any(fixture_rows.values()):
        raise AssertionError('platform audit export verification fixtures remain')
    checks.append('administrator, nonce and audit export fixtures cleaned')
    return {'checks': checks, 'fixtureRows': fixture_rows,
            'platformOpenApi': platform_api,
            'verifiedAt': datetime.now(timezone.utc).isoformat()}
