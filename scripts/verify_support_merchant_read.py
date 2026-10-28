"""Verify merchant support ticket list/detail parity on the authorized VM."""
import json
import secrets
import time
import urllib.request

import pymysql

from remote import REMOTE_ROOT
from verify_support_consumer_read import (
    PASSWORD_HASH, capture, post, request, verify_refs, wait_healthy)
from vm_tunnel import container_ip, forward


def verify(ssh):
    """Exercise account isolation, operating gates and read-only projections."""
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    base = 9_490_000_000 + int(suffix) * 20
    shop_id = base + 1
    account_ids = [base + 11, base + 12, base + 13]
    phones = ['132' + suffix, '133' + suffix, '134' + suffix]
    ticket_ids = [base + 101, base + 102, base + 103]
    message_ids = [base + 201, base + 202, base + 203, base + 204]
    attachment_ids = [base + 301, base + 302]
    cursor_id = base + 401
    tokens = []
    checks = []
    document = None
    merchant_stopped = False
    before_nonces = set()

    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                    if '=' in line)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-support-1'), 8080) as app_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True,
                    charset='utf8mb4')
        root = pymysql.connect(**args, user='root',
                               password=core['MYSQL_ROOT_PASSWORD'])
        merchant = pymysql.connect(**args, user='roamly_merchant',
            password=core['MERCHANT_DB_PASSWORD'], database='roamly_merchant')
        support = pymysql.connect(**args, user='roamly_support',
            password=core['SUPPORT_DB_PASSWORD'], database='roamly_support')
        try:
            with merchant.cursor() as cursor:
                cursor.execute("SELECT idempotency_key FROM command_deduplication "
                               "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                before_nonces = {row[0] for row in cursor.fetchall()}
                cursor.execute('''INSERT INTO shop(
                    id,name,type_id,address,x,y,sold,comments,score,status,
                    source_application_id,business_hours_json,activated_at,version)
                    VALUES(%s,%s,1,'客服验收路1号',120.1,30.2,0,0,50,'ACTIVE',
                    %s,'{}',NOW(),0)''',
                    (shop_id, '客服商户验收店' + suffix, shop_id))
                rows = [
                    (account_ids[0], phones[0], 'TENANT', 'ACTIVE', shop_id),
                    (account_ids[1], phones[1], 'MANAGER', 'ACTIVE', shop_id),
                    (account_ids[2], phones[2], 'VISITOR', 'NOT_APPLIED', None),
                ]
                cursor.executemany('''INSERT INTO merchant_account(
                    id,phone,password_hash,nickname,role,status,shop_id,version)
                    VALUES(%s,%s,%s,%s,%s,%s,%s,0)''', [
                        (account_id, phone, PASSWORD_HASH, '客服验收' + suffix,
                         role, status, bound_shop)
                        for account_id, phone, role, status, bound_shop in rows])

            for phone in phones:
                tokens.append(post('/v1/merchant/auth/password-sessions', {
                    'phone': phone, 'password': 'Roamly123'})['data']['accessToken'])

            with support.cursor() as cursor:
                tickets = [
                    (ticket_ids[0], 'MSUP-' + suffix + '-A', 'MERCHANT',
                     account_ids[0], shop_id, '账号A工单', '账号A详情',
                     '2026-10-28 10:04:00'),
                    (ticket_ids[1], 'MSUP-' + suffix + '-B', 'MERCHANT',
                     account_ids[1], shop_id, '同店账号B工单', '不可共享',
                     '2026-10-28 10:05:00'),
                    (ticket_ids[2], 'MSUP-' + suffix + '-C', 'CONSUMER',
                     account_ids[0], None, '消费者工单', '不可跨申请人类型',
                     '2026-10-28 10:06:00')]
                cursor.executemany('''INSERT INTO customer_service_ticket(
                    id,ticket_no,type,status,priority,applicant_type,applicant_id,
                    related_shop_id,shop_id,subject,description,created_by_type,
                    created_by_id,last_message_time,sla_deadline,sla_breached,
                    has_internal_note,version,create_time,update_time)
                    VALUES(%s,%s,'GENERAL','CLAIMED','NORMAL',%s,%s,%s,%s,
                    %s,%s,%s,%s,%s,'2037-10-28 12:00:00',0,1,1,
                    '2026-10-28 10:00:00',%s)''', [
                        (ticket_id, ticket_no, applicant_type, applicant_id,
                         related_shop, related_shop, subject, description,
                         applicant_type, applicant_id, last_message, last_message)
                        for ticket_id, ticket_no, applicant_type, applicant_id,
                        related_shop, subject, description, last_message in tickets])
                cursor.executemany('''INSERT INTO customer_service_message(
                    id,ticket_id,sender_type,sender_id,visibility,message_type,
                    content,create_time) VALUES(%s,%s,%s,%s,%s,%s,%s,%s)''', [
                        (message_ids[0], ticket_ids[0], 'MERCHANT', account_ids[0],
                         'PUBLIC', 'TEXT', '商户首条消息', '2026-10-28 10:01:00'),
                        (message_ids[1], ticket_ids[0], 'ADMIN', base + 900,
                         'PUBLIC', 'TEXT', '客服公开回复', '2026-10-28 10:02:00'),
                        (message_ids[2], ticket_ids[0], 'ADMIN', base + 900,
                         'INTERNAL', 'TEXT', '商户不可见内部备注',
                         '2026-10-28 10:03:00'),
                        (message_ids[3], ticket_ids[0], 'ADMIN', base + 900,
                         'PUBLIC', 'ATTACHMENT', '客服公开附件',
                         '2026-10-28 10:04:00')])
                cursor.executemany('''INSERT INTO customer_service_attachment(
                    id,ticket_id,message_id,status,uploader_type,uploader_id,
                    object_key,bucket_name,original_filename,mime_type,byte_size,
                    bound_at) VALUES(%s,%s,%s,%s,'ADMIN',%s,%s,'private',%s,%s,%s,
                    '2026-10-28 10:04:00')''', [
                        (attachment_ids[0], ticket_ids[0], message_ids[3], 'BOUND',
                         base + 900, 'support/' + suffix + '/merchant-bound',
                         'merchant-proof.png', 'image/png', 456),
                        (attachment_ids[1], ticket_ids[0], message_ids[3], 'TEMPORARY',
                         base + 900, 'support/' + suffix + '/merchant-temp',
                         'merchant-hidden.txt', 'text/plain', 12)])
                cursor.execute('''INSERT INTO customer_service_read_cursor(
                    id,ticket_id,reader_type,reader_id,last_read_message_id)
                    VALUES(%s,%s,'MERCHANT',%s,%s)''',
                    (cursor_id, ticket_ids[0], account_ids[0], message_ids[0]))

            def snapshot():
                with support.cursor() as cursor:
                    result = []
                    for table, column, identifiers in (
                            ('customer_service_ticket', 'id', ticket_ids),
                            ('customer_service_message', 'id', message_ids),
                            ('customer_service_attachment', 'id', attachment_ids),
                            ('customer_service_read_cursor', 'id', [cursor_id])):
                        placeholders = ','.join(['%s'] * len(identifiers))
                        cursor.execute(
                            f'SELECT * FROM {table} WHERE {column} IN ({placeholders}) '
                            f'ORDER BY {column}', tuple(identifiers))
                        result.append((table, cursor.fetchall()))
                    return result

            before = snapshot()
            unauthenticated = request(
                'GET', '/v1/merchant/customer-service/tickets', expected=401)
            invalid = request('GET', '/v1/merchant/customer-service/tickets',
                              'invalid-token', 401)
            inactive = request('GET', '/v1/merchant/customer-service/tickets',
                               tokens[2], 403)
            if unauthenticated.get('code') != 'UNAUTHORIZED' \
                    or invalid.get('code') != 'UNAUTHORIZED' \
                    or inactive.get('code') != 'MERCHANT_ACTIVATION_REQUIRED':
                raise AssertionError('Merchant support authentication gate differs')
            checks.append('merchant authentication and activation gate enforced')

            listing = request('GET',
                '/v1/merchant/customer-service/tickets?page=1&size=20',
                tokens[0])['data']
            if listing['total'] != 1 or len(listing['items']) != 1:
                raise AssertionError('Merchant account ownership list differs')
            item = listing['items'][0]
            if item['id'] != str(ticket_ids[0]) or item['messages'] != [] \
                    or item['unreadCount'] != 2:
                raise AssertionError('Merchant list projection differs')
            huge = request('GET',
                '/v1/merchant/customer-service/tickets?page=2147483647&size=100',
                tokens[0])['data']
            if huge['items'] != [] or huge['total'] != 1:
                raise AssertionError('Large merchant page overflow handling differs')
            checks.append('account-scoped list unread count and large page verified')

            detail = request('GET',
                f'/v1/merchant/customer-service/tickets/{ticket_ids[0]}',
                tokens[0])['data']
            if [message['id'] for message in detail['messages']] != [
                    str(message_ids[0]), str(message_ids[1]), str(message_ids[3])]:
                raise AssertionError('Merchant public message ordering differs')
            if '商户不可见内部备注' in json.dumps(detail, ensure_ascii=False):
                raise AssertionError('Merchant detail exposed an internal note')
            attachments = detail['messages'][-1]['attachments']
            expected_path = (f'/v1/merchant/customer-service/tickets/{ticket_ids[0]}'
                             f'/attachments/{attachment_ids[0]}/content')
            if len(attachments) != 1 \
                    or attachments[0].get('contentPath') != expected_path:
                raise AssertionError('Merchant attachment projection differs')
            checks.append('detail exposes latest public messages and merchant path only')

            for hidden_id in (ticket_ids[1], ticket_ids[2], base + 999):
                hidden = request('GET',
                    f'/v1/merchant/customer-service/tickets/{hidden_id}',
                    tokens[0], 404)
                if hidden.get('code') != 'TICKET_NOT_FOUND':
                    raise AssertionError('Foreign merchant support ticket was not hidden')
            checks.append('same-shop account and applicant-type boundaries return 404')

            invalid_id = request('GET',
                '/v1/merchant/customer-service/tickets/0', tokens[0], 400)
            invalid_page = request('GET',
                '/v1/merchant/customer-service/tickets?page=0&size=20',
                tokens[0], 400)
            invalid_size = request('GET',
                '/v1/merchant/customer-service/tickets?page=1&size=101',
                tokens[0], 400)
            if invalid_id.get('code') != 'INVALID_ID':
                raise AssertionError('Merchant support invalid ID error differs')
            if invalid_page.get('code') != 'VALIDATION_FAILED':
                raise AssertionError('Merchant support invalid page error differs')
            if invalid_size.get('code') != 'VALIDATION_FAILED':
                raise AssertionError('Merchant support invalid size error differs')
            checks.append('merchant support ID and paging validation enforced')

            with merchant.cursor() as cursor:
                cursor.execute('''UPDATE merchant_account SET status='DISABLED',
                    disabled_source='ACCOUNT_GOVERNANCE',disabled_reason='验收停用',
                    disabled_at=NOW() WHERE id=%s''', (account_ids[0],))
            disabled = request('GET', '/v1/merchant/customer-service/tickets',
                               tokens[0], 403)
            if disabled.get('code') != 'MERCHANT_ACCOUNT_DISABLED':
                raise AssertionError('Disabled merchant account error differs')
            with merchant.cursor() as cursor:
                cursor.execute('''UPDATE merchant_account SET status='ACTIVE',
                    disabled_source=NULL,disabled_reason=NULL,disabled_at=NULL
                    WHERE id=%s''', (account_ids[0],))
                cursor.execute('''UPDATE shop SET status='SUSPENDED',
                    suspended_at=NOW(),suspension_reason='验收停业' WHERE id=%s''',
                    (shop_id,))
            suspended = request('GET', '/v1/merchant/customer-service/tickets',
                                tokens[0], 403)
            if suspended.get('code') != 'MERCHANT_SHOP_SUSPENDED':
                raise AssertionError('Suspended merchant shop error differs')
            with merchant.cursor() as cursor:
                cursor.execute('''UPDATE shop SET status='ACTIVE',suspended_at=NULL,
                    suspension_reason=NULL WHERE id=%s''', (shop_id,))
                cursor.execute('UPDATE merchant_account SET shop_id=%s WHERE id=%s',
                               (base + 999, account_ids[0]))
            missing = request('GET', '/v1/merchant/customer-service/tickets',
                              tokens[0], 409)
            if missing.get('code') != 'MERCHANT_SHOP_NOT_FOUND':
                raise AssertionError('Missing bound shop error differs')
            with merchant.cursor() as cursor:
                cursor.execute('UPDATE merchant_account SET shop_id=%s WHERE id=%s',
                               (shop_id, account_ids[0]))
            request('GET', '/v1/merchant/customer-service/tickets', tokens[0])
            checks.append('account disabled suspended shop and missing shop gates verified')

            capture(ssh, 'docker stop -t 20 roamly-cloud-merchant-1')
            merchant_stopped = True
            unavailable = request('GET', '/v1/merchant/customer-service/tickets',
                                  tokens[0], 503, 40)
            if unavailable.get('code') != 'MERCHANT_AUTH_SERVICE_UNAVAILABLE':
                raise AssertionError('Merchant dependency outage error differs')
            capture(ssh, 'docker start roamly-cloud-merchant-1')
            merchant_stopped = False
            wait_healthy(ssh, 'roamly-cloud-merchant-1')
            request('GET', '/v1/merchant/customer-service/tickets', tokens[0])
            checks.append('merchant outage fails closed and support recovers')

            after = snapshot()
            if after != before:
                raise AssertionError('Merchant support reads mutated support facts')
            checks.append('merchant list and detail remain read-only')

            with urllib.request.urlopen(
                    f'http://127.0.0.1:{app_port}/v3/api-docs', timeout=20) as response:
                document = json.loads(response.read())
            verify_refs(document)
            paths = document.get('paths', {})
            operations = {
                '/v1/merchant/customer-service/tickets':
                    'listMerchantCustomerServiceTickets',
                '/v1/merchant/customer-service/tickets/{id}':
                    'getMerchantCustomerServiceTicket'}
            for path, operation_id in operations.items():
                operation = paths.get(path, {}).get('get', {})
                required = {'200', '400', '401', '403', '409', '503'}
                if path.endswith('{id}'):
                    required.add('404')
                if operation.get('operationId') != operation_id \
                        or operation.get('security') != [{'BearerAuth': []}] \
                        or not required <= set(operation.get('responses', {})):
                    raise AssertionError('Merchant support OpenAPI differs')
            request('GET', '/internal/v1/merchants/session', expected=404)
            checks.append('actual OpenAPI contract and internal Gateway isolation verified')

            with root.cursor() as cursor:
                for database, expected in (('roamly_support', '2'),
                                           ('roamly_merchant', '4')):
                    cursor.execute(f'''SELECT version FROM {database}.flyway_schema_history
                        WHERE success=1 ORDER BY installed_rank DESC LIMIT 1''')
                    if str(cursor.fetchone()[0]) != expected:
                        raise AssertionError(database + ' Flyway version changed')
            try:
                with support.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM roamly_merchant.merchant_account')
                raise AssertionError('Support account crossed into merchant database')
            except pymysql.err.OperationalError as error:
                if error.args[0] != 1142:
                    raise
            checks.append('support V2 merchant V4 and cross-database denial verified')
        finally:
            if merchant_stopped:
                try:
                    capture(ssh, 'docker start roamly-cloud-merchant-1')
                    wait_healthy(ssh, 'roamly-cloud-merchant-1')
                except Exception:
                    pass
            for token in tokens:
                try:
                    request('POST', '/v1/merchant/auth/logout', token, 204)
                except Exception:
                    pass
            with support.cursor() as cursor:
                cursor.execute('DELETE FROM customer_service_read_cursor WHERE id=%s',
                               (cursor_id,))
                cursor.execute('DELETE FROM customer_service_attachment WHERE id IN (%s,%s)',
                               tuple(attachment_ids))
                cursor.execute('DELETE FROM customer_service_message WHERE id IN ('
                    + ','.join(['%s'] * len(message_ids)) + ')', tuple(message_ids))
                cursor.execute('DELETE FROM customer_service_ticket WHERE id IN ('
                    + ','.join(['%s'] * len(ticket_ids)) + ')', tuple(ticket_ids))
            with merchant.cursor() as cursor:
                cursor.execute("SELECT idempotency_key FROM command_deduplication "
                               "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                added = {row[0] for row in cursor.fetchall()} - before_nonces
                if added:
                    cursor.execute("DELETE FROM command_deduplication WHERE "
                        "command_type='INTERNAL_REQUEST_NONCE' AND idempotency_key IN ("
                        + ','.join(['%s'] * len(added)) + ')', tuple(added))
                cursor.execute('DELETE FROM merchant_account WHERE id IN ('
                    + ','.join(['%s'] * len(account_ids)) + ')', tuple(account_ids))
                cursor.execute('DELETE FROM shop WHERE id=%s', (shop_id,))
            support.close()
            merchant.close()
            root.close()

    return {
        'checks': checks,
        'openApi': document,
        'fixtureRows': {
            'merchantAccounts': 0, 'shops': 0, 'tickets': 0,
            'messages': 0, 'attachments': 0, 'readCursors': 0},
        'flywayVersions': {'support': ['1', '2'], 'merchant': ['1', '2', '3', '4']}
    }
