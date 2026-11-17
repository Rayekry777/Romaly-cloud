"""Verify administrator support queue, detail and messages through the VM Gateway."""
import json
import secrets
import urllib.request

import pymysql

from remote import REMOTE_ROOT
from verify_support_consumer_read import (PASSWORD_HASH, capture, post, request,
                                          verify_refs, wait_healthy)
from vm_tunnel import container_ip, forward


def verify(ssh, document):
    suffix = secrets.token_hex(5)
    base = 9_930_000_000 + secrets.randbelow(5_000_000) * 100
    ticket_ids = [base + index for index in range(1, 8)]
    message_ids = [base + 101 + index for index in range(4)]
    tag_id = base + 201
    relation_id = base + 202
    attachment_id = base + 203
    cursor_ids = []
    admin_ids = []
    tokens = {}
    checks = []
    identity_stopped = False
    before_nonces = set()
    names = {
        'primary': 'support-admin-' + suffix,
        'secondary': 'support-peer-' + suffix,
        'forbidden': 'support-denied-' + suffix,
    }

    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                    if '=' in line)
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-support-1'), 8080) as app_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True,
                    charset='utf8mb4')
        identity = pymysql.connect(**args, user='roamly_identity',
            password=core['IDENTITY_DB_PASSWORD'], database='roamly_identity')
        support = pymysql.connect(**args, user='roamly_support',
            password=core['SUPPORT_DB_PASSWORD'], database='roamly_support')
        try:
            with identity.cursor() as cursor:
                cursor.execute("SELECT idempotency_key FROM command_deduplication "
                               "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                before_nonces = {row[0] for row in cursor.fetchall()}
                for key, role in (('primary', 'CUSTOMER_SERVICE'),
                                  ('secondary', 'CUSTOMER_SERVICE'),
                                  ('forbidden', 'MERCHANT_REVIEWER')):
                    cursor.execute('''INSERT INTO admin_user(
                        username,password_hash,display_name,role,status,
                        force_password_change,version)
                        VALUES(%s,%s,%s,%s,'ACTIVE',0,0)''',
                        (names[key], PASSWORD_HASH, '客服管理验收' + key, role))
                    admin_ids.append(cursor.lastrowid)
            tokens = {key: post('/v1/admin/auth/login', {
                'username': name, 'password': 'Roamly123'})['data']['token']
                for key, name in names.items()}
            primary_id, secondary_id, _ = admin_ids

            rows = [
                (ticket_ids[0], 'GENERAL', 'OPEN', 'NORMAL', 'CONSUMER', None,
                 None, 0, '2037-10-28 12:00:00'),
                (ticket_ids[1], 'ORDER', 'CLAIMED', 'HIGH', 'CONSUMER', primary_id,
                 None, 0, '2037-10-28 13:00:00'),
                (ticket_ids[2], 'REDEMPTION', 'WAITING_CUSTOMER', 'NORMAL',
                 'CONSUMER', secondary_id, None, 1, '2037-10-28 10:00:00'),
                (ticket_ids[3], 'ORDER', 'CLAIMED', 'URGENT', 'MERCHANT',
                 secondary_id, None, 0, '2037-10-28 15:00:00'),
                (ticket_ids[4], 'REFUND', 'OPEN', 'LOW', 'CONSUMER', None,
                 None, 0, '2037-10-28 16:00:00'),
                (ticket_ids[5], 'ORDER', 'OPEN', 'NORMAL', 'MERCHANT', None,
                 base + 500, 0, '2037-10-28 17:00:00'),
                (ticket_ids[6], 'GENERAL', 'CLOSED', 'HIGH', 'CONSUMER',
                 primary_id, None, 0, '2037-10-28 09:00:00'),
            ]
            with support.cursor() as cursor:
                for index, row in enumerate(rows):
                    cursor.execute('''INSERT INTO customer_service_ticket(
                        id,ticket_no,type,status,priority,applicant_type,applicant_id,
                        refund_id,subject,description,assignee_admin_id,created_by_type,
                        created_by_id,last_message_time,sla_deadline,sla_breached,
                        has_internal_note,version)
                        VALUES(%s,%s,%s,%s,%s,%s,%s,%s,%s,'管理端查询验收',%s,
                        %s,%s,%s,%s,%s,1,0)''',
                        (row[0], 'ADMIN-CS-' + suffix + '-' + str(index), row[1],
                         row[2], row[3], row[4], base + 700 + index, row[6],
                         '管理端队列' + str(index), row[5], row[4],
                         base + 700 + index, f'2037-10-28 {18-index:02d}:00:00',
                         row[8], row[7]))
                cursor.execute('''INSERT INTO customer_service_tag(id,code,name,color)
                    VALUES(%s,%s,'高价值问题','#E5484D')''',
                    (tag_id, 'ADMIN-' + suffix))
                cursor.execute('''INSERT INTO customer_service_ticket_tag(
                    id,ticket_id,tag_id,created_by_admin_id) VALUES(%s,%s,%s,%s)''',
                    (relation_id, ticket_ids[3], tag_id, primary_id))
                messages = [
                    (message_ids[0], 'CONSUMER', base + 701, 'PUBLIC', '公开问题'),
                    (message_ids[1], 'ADMIN', secondary_id, 'INTERNAL', '同事内部备注'),
                    (message_ids[2], 'SYSTEM', None, 'INTERNAL', '系统流转记录'),
                    (message_ids[3], 'ADMIN', primary_id, 'PUBLIC', '当前客服公开回复'),
                ]
                for message in messages:
                    cursor.execute('''INSERT INTO customer_service_message(
                        id,ticket_id,sender_type,sender_id,visibility,message_type,content)
                        VALUES(%s,%s,%s,%s,%s,'TEXT',%s)''',
                        (message[0], ticket_ids[1], message[1], message[2],
                         message[3], message[4]))
                cursor.execute('''INSERT INTO customer_service_attachment(
                    id,ticket_id,message_id,status,uploader_type,uploader_id,
                    object_key,bucket_name,original_filename,mime_type,byte_size,bound_at)
                    VALUES(%s,%s,%s,'BOUND','ADMIN',%s,%s,'roamly-business',
                    'internal.png','image/png',123,NOW())''',
                    (attachment_id, ticket_ids[1], message_ids[1], secondary_id,
                     f'customer-service/{ticket_ids[1]}/{attachment_id}.png'))

            def facts():
                with support.cursor() as cursor:
                    placeholders = ','.join(['%s'] * len(ticket_ids))
                    cursor.execute('SELECT * FROM customer_service_ticket WHERE id IN ('
                                   + placeholders + ') ORDER BY id', tuple(ticket_ids))
                    tickets = cursor.fetchall()
                    cursor.execute('SELECT * FROM customer_service_message WHERE ticket_id IN ('
                                   + placeholders + ') ORDER BY id', tuple(ticket_ids))
                    messages = cursor.fetchall()
                    cursor.execute('SELECT * FROM customer_service_attachment WHERE id=%s',
                                   (attachment_id,))
                    attachments = cursor.fetchall()
                return tickets, messages, attachments

            before = facts()
            unauthenticated = request(
                'GET', '/v1/admin/customer-service/tickets', expected=401)
            forbidden = request('GET', '/v1/admin/customer-service/tickets',
                                tokens['forbidden'], 403)
            if unauthenticated.get('code') != 'UNAUTHORIZED' \
                    or forbidden.get('code') != 'ADMIN_FORBIDDEN':
                raise AssertionError('Administrator support permission errors differ')
            checks.append('administrator authentication and CUSTOMER_SERVICE_READ enforced')

            listing = request('GET',
                '/v1/admin/customer-service/tickets?page=1&size=20',
                tokens['primary'])['data']
            expected_order = [ticket_ids[index] for index in (2, 3, 6, 1, 0, 5, 4)]
            if listing['total'] != 7 \
                    or [int(item['id']) for item in listing['items']] != expected_order:
                raise AssertionError('Administrator queue ordering differs')
            expected_queues = {
                'UNCLAIMED': [ticket_ids[index] for index in (0, 5, 4)],
                'MINE': [ticket_ids[1]],
                'SLA_BREACHED': [ticket_ids[2]],
                'HIGH_PRIORITY': [ticket_ids[3], ticket_ids[1]],
                'REFUND': [ticket_ids[5], ticket_ids[4]],
            }
            for queue, expected in expected_queues.items():
                page = request('GET', '/v1/admin/customer-service/tickets?queue='
                    + queue + '&page=1&size=20', tokens['primary'])['data']
                if [int(item['id']) for item in page['items']] != expected:
                    raise AssertionError('Administrator support queue differs: ' + queue)
            checks.append('all fixed queues and SLA priority ordering match monolith')

            filtered = request('GET', '/v1/admin/customer-service/tickets?status=open'
                '&applicantType=merchant&page=1&size=20', tokens['primary'])['data']
            tagged = request('GET', f'/v1/admin/customer-service/tickets?tagId={tag_id}',
                             tokens['primary'])['data']
            if [int(item['id']) for item in filtered['items']] != [ticket_ids[5]] \
                    or [int(item['id']) for item in tagged['items']] != [ticket_ids[3]]:
                raise AssertionError('Administrator support combined filters differ')
            errors = [
                request('GET', '/v1/admin/customer-service/tickets?queue=OTHER',
                        tokens['primary'], 400).get('code'),
                request('GET', '/v1/admin/customer-service/tickets?status=OTHER',
                        tokens['primary'], 400).get('code'),
                request('GET', '/v1/admin/customer-service/tickets?applicantType=ADMIN',
                        tokens['primary'], 400).get('code'),
            ]
            if errors != ['INVALID_CUSTOMER_SERVICE_QUEUE', 'INVALID_TICKET_STATUS',
                          'INVALID_APPLICANT_TYPE']:
                raise AssertionError('Administrator support filter errors differ')
            checks.append('status applicant tag filters and validation errors verified')

            detail = request('GET',
                f'/v1/admin/customer-service/tickets/{ticket_ids[1]}',
                tokens['primary'])['data']
            if detail['unreadCount'] != 3 \
                    or [item['visibility'] for item in detail['messages']] != [
                        'PUBLIC', 'INTERNAL', 'INTERNAL', 'PUBLIC'] \
                    or detail['messages'][1]['attachments'][0]['contentPath'] != (
                        f'/v1/admin/customer-service/tickets/{ticket_ids[1]}'
                        f'/attachments/{attachment_id}/content'):
                raise AssertionError('Administrator detail visibility or attachment path differs')
            missing = request('GET',
                '/v1/admin/customer-service/tickets/9223372036854775807',
                tokens['primary'], 404)
            invalid = request('GET', '/v1/admin/customer-service/tickets/not-a-number',
                              tokens['primary'], 400)
            if missing.get('code') != 'TICKET_NOT_FOUND' \
                    or invalid.get('code') != 'INVALID_ID':
                raise AssertionError('Administrator detail ID errors differ')
            checks.append('detail exposes internal messages and stable admin attachment paths')

            latest = request('GET',
                f'/v1/admin/customer-service/tickets/{ticket_ids[1]}/messages?limit=2',
                tokens['primary'])['data']
            before_page = request('GET',
                f'/v1/admin/customer-service/tickets/{ticket_ids[1]}/messages?'
                f'before_message_id={message_ids[2]}&limit=2', tokens['primary'])['data']
            after_page = request('GET',
                f'/v1/admin/customer-service/tickets/{ticket_ids[1]}/messages?'
                f'after_message_id={message_ids[0]}&limit=2', tokens['primary'])['data']
            conflict = request('GET',
                f'/v1/admin/customer-service/tickets/{ticket_ids[1]}/messages?'
                f'before_message_id={message_ids[2]}&after_message_id={message_ids[0]}',
                tokens['primary'], 400)
            if [int(item['id']) for item in latest['items']] != message_ids[2:] \
                    or [int(item['id']) for item in before_page['items']] != message_ids[:2] \
                    or [int(item['id']) for item in after_page['items']] != message_ids[1:3] \
                    or not after_page['hasMore'] \
                    or conflict.get('code') != 'MESSAGE_CURSOR_CONFLICT':
                raise AssertionError('Administrator message cursor semantics differ')
            with support.cursor() as cursor:
                cursor.execute('''SELECT id,last_read_message_id FROM customer_service_read_cursor
                    WHERE ticket_id=%s AND reader_type='ADMIN' AND reader_id=%s''',
                    (ticket_ids[1], primary_id))
                cursor_row = cursor.fetchone()
            if cursor_row is None or cursor_row[1] != message_ids[3]:
                raise AssertionError('Administrator read cursor regressed')
            cursor_ids.append(cursor_row[0])
            checks.append('internal message cursors and monotonic admin read position verified')

            if facts() != before:
                raise AssertionError('Administrator read APIs changed support business facts')
            checks.append('ticket message and attachment facts remain read-only')

            capture(ssh, 'docker stop -t 20 roamly-cloud-identity-1')
            identity_stopped = True
            unavailable = request('GET', '/v1/admin/customer-service/tickets',
                                  tokens['primary'], 503, 35)
            if unavailable.get('code') != 'ADMIN_AUTH_SERVICE_UNAVAILABLE':
                raise AssertionError('Identity outage error differs')
            capture(ssh, 'docker start roamly-cloud-identity-1')
            identity_stopped = False
            wait_healthy(ssh, 'roamly-cloud-identity-1')
            if request('GET', '/v1/admin/customer-service/tickets?page=1&size=20',
                       tokens['primary'])['data']['total'] != 7:
                raise AssertionError('Administrator support query did not recover')
            checks.append('identity outage fails closed and query recovers')

            paths = document.get('paths', {})
            expected_operations = {
                ('/v1/admin/customer-service/tickets', 'get'):
                    'listAdminCustomerServiceTickets',
                ('/v1/admin/customer-service/tickets/{id}', 'get'):
                    'getAdminCustomerServiceTicket',
                ('/v1/admin/customer-service/tickets/{id}/messages', 'get'):
                    'listAdminCustomerServiceMessages',
            }
            for (path, method), operation_id in expected_operations.items():
                operation = paths.get(path, {}).get(method, {})
                if operation.get('operationId') != operation_id \
                        or operation.get('security') != [{'BearerAuth': []}]:
                    raise AssertionError('Administrator support OpenAPI differs')
                required = {'200', '400', '401', '403', '503'}
                if '{id}' in path:
                    required.add('404')
                if not required <= set(operation.get('responses', {})):
                    raise AssertionError('Administrator support response contract differs')
            verify_refs(document)
            with urllib.request.urlopen(
                    f'http://127.0.0.1:{app_port}/doc.html', timeout=20) as response:
                if response.status != 200:
                    raise AssertionError('Support Knife4j unavailable')
            request('GET', '/internal/v1/admins/session', expected=404)
            checks.append('actual OpenAPI Knife4j and Gateway internal isolation verified')

            with support.cursor() as cursor:
                cursor.execute('SELECT version,success FROM flyway_schema_history '
                               'ORDER BY installed_rank')
                versions = [str(row[0]) for row in cursor.fetchall() if row[1]]
                if versions != ['1', '2']:
                    raise AssertionError('Support Flyway history changed')
                try:
                    cursor.execute('SELECT COUNT(*) FROM roamly_identity.admin_user')
                except pymysql.MySQLError as error:
                    if error.args[0] != 1142:
                        raise
                else:
                    raise AssertionError('Support account crossed into identity database')
            checks.append('support stays V2 and identity cross-database reads are denied')
        finally:
            if identity_stopped:
                try:
                    capture(ssh, 'docker start roamly-cloud-identity-1')
                    wait_healthy(ssh, 'roamly-cloud-identity-1')
                except Exception:
                    pass
            for token in tokens.values():
                try:
                    request('POST', '/v1/admin/auth/logout', token, expected=204)
                except Exception:
                    pass
            with support.cursor() as cursor:
                if cursor_ids:
                    placeholders = ','.join(['%s'] * len(cursor_ids))
                    cursor.execute('DELETE FROM customer_service_read_cursor WHERE id IN ('
                                   + placeholders + ')', tuple(cursor_ids))
                cursor.execute('DELETE FROM customer_service_attachment WHERE id=%s',
                               (attachment_id,))
                cursor.execute('DELETE FROM customer_service_message WHERE ticket_id=%s',
                               (ticket_ids[1],))
                cursor.execute('DELETE FROM customer_service_ticket_tag WHERE id=%s',
                               (relation_id,))
                cursor.execute('DELETE FROM customer_service_tag WHERE id=%s', (tag_id,))
                placeholders = ','.join(['%s'] * len(ticket_ids))
                cursor.execute('DELETE FROM customer_service_ticket WHERE id IN ('
                               + placeholders + ')', tuple(ticket_ids))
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
                    cursor.execute('DELETE FROM admin_user WHERE id IN ('
                                   + placeholders + ')', tuple(admin_ids))
            support.close()
            identity.close()

    return {
        'checks': checks,
        'fixtureRows': {'tickets': 7, 'messages': 4, 'attachments': 1,
                        'tags': 1, 'ticketTags': 1, 'adminUsers': 3,
                        'readCursors': 1},
        'flywayVersions': ['1', '2'],
    }
