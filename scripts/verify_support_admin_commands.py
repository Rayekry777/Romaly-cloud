"""Verify support administrator commands, attachments and reliable audit recovery."""
from concurrent.futures import ThreadPoolExecutor
import json
import secrets
import time

import pymysql

from remote import REMOTE_ROOT
from verify_support_attachments import _call, _upload
from verify_support_consumer_read import (PASSWORD_HASH, post, request,
                                          request_body_status, request_status,
                                          verify_refs, wait_healthy)
from verify_support_media import _png
from vm_tunnel import container_ip, forward


def verify(ssh, support_document):
    suffix = secrets.token_hex(5)
    base = 9_960_000_000 + secrets.randbelow(2_000_000) * 100
    ticket_ids = [base + index for index in range(1, 24)]
    tag_ids = [base + 10_001, base + 10_002, base + 10_003]
    quick_reply_ids = [base + 30_001, base + 30_002,
                       base + 30_003, base + 30_004]
    names = {
        'primary': 'support-command-' + suffix,
        'secondary': 'support-peer-' + suffix,
        'platform': 'support-platform-' + suffix,
        'forbidden': 'support-forbidden-' + suffix,
        'disabled': 'support-disabled-' + suffix,
    }
    admin_ids = []
    tokens = {}
    attachment_ids = []
    event_ids = []
    created_quick_ids = []
    checks = []
    platform_stopped = False
    identity_stopped = False

    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                    if '=' in line)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True,
                    charset='utf8mb4')
        identity = pymysql.connect(**args, user='roamly_identity',
            password=core['IDENTITY_DB_PASSWORD'], database='roamly_identity')
        support = pymysql.connect(**args, user='roamly_support',
            password=core['SUPPORT_DB_PASSWORD'], database='roamly_support')
        platform = pymysql.connect(**args, user='roamly_platform',
            password=core['PLATFORM_DB_PASSWORD'], database='roamly_platform')
        try:
            with identity.cursor() as cursor:
                for key, role, status in (
                        ('primary', 'CUSTOMER_SERVICE', 'ACTIVE'),
                        ('secondary', 'CUSTOMER_SERVICE', 'ACTIVE'),
                        ('platform', 'PLATFORM_ADMIN', 'ACTIVE'),
                        ('forbidden', 'MERCHANT_REVIEWER', 'ACTIVE'),
                        ('disabled', 'CUSTOMER_SERVICE', 'DISABLED')):
                    cursor.execute('''INSERT INTO admin_user(
                        username,password_hash,display_name,role,status,
                        force_password_change,version)
                        VALUES(%s,%s,%s,%s,%s,0,0)''',
                        (names[key], PASSWORD_HASH, '客服命令验收' + key,
                         role, status))
                    admin_ids.append(cursor.lastrowid)
            tokens = {key: post('/v1/admin/auth/login', {
                'username': names[key], 'password': 'Roamly123'})['data']['token']
                for key in ('primary', 'secondary', 'platform', 'forbidden')}
            primary_id, secondary_id, platform_id, forbidden_id, disabled_id = admin_ids

            rows = [
                ('OPEN', 'CONSUMER', None),
                ('CLAIMED', 'CONSUMER', primary_id),
                ('CLAIMED', 'MERCHANT', primary_id),
                ('WAITING_CUSTOMER', 'CONSUMER', primary_id),
                ('CLOSED', 'CONSUMER', primary_id),
                ('CLAIMED', 'CONSUMER', secondary_id),
                ('OPEN', 'CONSUMER', None),
                ('CLAIMED', 'CONSUMER', primary_id),
                ('WAITING_MERCHANT', 'MERCHANT', primary_id),
                ('OPEN', 'CONSUMER', None),
                ('CLAIMED', 'CONSUMER', primary_id),
                ('WAITING_CUSTOMER', 'CONSUMER', primary_id),
                ('CLAIMED', 'CONSUMER', primary_id),
                ('RESOLVED', 'CONSUMER', primary_id),
                ('CLOSED', 'CONSUMER', primary_id),
                ('CLAIMED', 'CONSUMER', secondary_id),
                ('CLAIMED', 'CONSUMER', primary_id),
                ('WAITING_CUSTOMER', 'CONSUMER', primary_id),
                ('CLAIMED', 'CONSUMER', primary_id),
                ('RESOLVED', 'CONSUMER', primary_id),
                ('CLAIMED', 'CONSUMER', secondary_id),
                ('OPEN', 'CONSUMER', None),
                ('CLAIMED', 'CONSUMER', primary_id),
            ]
            if len(rows) != len(ticket_ids):
                raise AssertionError('Administrator command fixture mapping differs')
            with support.cursor() as cursor:
                for index, (status, applicant, assignee) in enumerate(rows):
                    cursor.execute('''INSERT INTO customer_service_ticket(
                        id,ticket_no,type,status,priority,applicant_type,applicant_id,
                        subject,description,assignee_admin_id,created_by_type,
                        created_by_id,last_message_time,sla_deadline,
                        sla_breached,has_internal_note,version)
                        VALUES(%s,%s,'GENERAL',%s,'NORMAL',%s,%s,%s,
                        '管理端命令验收',%s,%s,%s,NOW(),DATE_ADD(NOW(),INTERVAL 4 HOUR),
                        0,0,3)''',
                        (ticket_ids[index], f'ADMIN-CMD-{suffix}-{index}', status,
                         applicant, base + 100 + index, '命令工单' + str(index),
                         assignee, applicant, base + 100 + index))
                cursor.execute('''UPDATE customer_service_ticket
                    SET waiting_customer_since=DATE_SUB(NOW(),INTERVAL 10 MINUTE)
                    WHERE id IN (%s,%s)''', (ticket_ids[11], ticket_ids[17]))
                cursor.execute('''UPDATE customer_service_ticket
                    SET resolved_time=DATE_SUB(NOW(),INTERVAL 10 MINUTE)
                    WHERE id=%s''', (ticket_ids[13],))
                cursor.executemany('''INSERT INTO customer_service_tag(
                    id,code,name,color,enabled) VALUES(%s,%s,%s,%s,%s)''', (
                    (tag_ids[0], 'REFUND_' + suffix, '退款核查', '#ef4444', 1),
                    (tag_ids[1], 'URGENT_' + suffix, '优先处理', '#f59e0b', 1),
                    (tag_ids[2], 'DISABLED_' + suffix, '停用标签', '#64748b', 0),
                ))
                cursor.executemany('''INSERT INTO customer_service_ticket_tag(
                    id,ticket_id,tag_id,created_by_admin_id)
                    VALUES(%s,%s,%s,%s)''', (
                    (base + 20_001, ticket_ids[21], tag_ids[0], primary_id),
                    (base + 20_002, ticket_ids[22], tag_ids[0], primary_id),
                ))
                cursor.executemany('''INSERT INTO customer_service_quick_reply(
                    id,title,content,scope,owner_admin_id,enabled,sort_order)
                    VALUES(%s,%s,%s,%s,%s,%s,%s)''', (
                    (quick_reply_ids[0], '团队验收', '团队内容', 'TEAM', None, 1, 10),
                    (quick_reply_ids[1], '主客服个人', '主客服内容', 'PERSONAL', primary_id, 1, 20),
                    (quick_reply_ids[2], '次客服个人', '次客服内容', 'PERSONAL', secondary_id, 1, 30),
                    (quick_reply_ids[3], '停用团队', '不可见', 'TEAM', None, 0, 5),
                ))

            unauth = request_status('POST',
                f'/v1/admin/customer-service/tickets/{ticket_ids[0]}/claim')
            denied = request_status('POST',
                f'/v1/admin/customer-service/tickets/{ticket_ids[0]}/claim',
                tokens['forbidden'])
            missing = request_status('POST',
                '/v1/admin/customer-service/tickets/9223372036854775807/claim',
                tokens['primary'])
            if unauth[0] != 401 or unauth[1].get('code') != 'UNAUTHORIZED' \
                    or denied[0] != 403 or denied[1].get('code') != 'ADMIN_FORBIDDEN' \
                    or missing[0] != 404 or missing[1].get('code') != 'TICKET_NOT_FOUND':
                raise AssertionError('Administrator claim authentication errors differ')
            checks.append('claim authentication permission and missing ticket errors verified')

            path = f'/v1/admin/customer-service/tickets/{ticket_ids[0]}/claim'
            with ThreadPoolExecutor(max_workers=2) as executor:
                results = list(executor.map(
                    lambda token: request_status('POST', path, token),
                    (tokens['primary'], tokens['secondary'])))
            if sorted(result[0] for result in results) != [200, 409] \
                    or [result[1].get('code') for result in results
                        if result[0] == 409] != ['TICKET_ALREADY_CLAIMED']:
                raise AssertionError('Concurrent claim did not produce one winner')
            with support.cursor() as cursor:
                cursor.execute('''SELECT assignee_admin_id,status,version,
                    has_internal_note FROM customer_service_ticket WHERE id=%s''',
                    (ticket_ids[0],))
                claimed = cursor.fetchone()
                cursor.execute('''SELECT sender_type,sender_id,visibility,message_type,
                    content FROM customer_service_message WHERE ticket_id=%s''',
                    (ticket_ids[0],))
                claim_messages = cursor.fetchall()
            if claimed[0] not in (primary_id, secondary_id) \
                    or claimed[1:] != ('CLAIMED', 4, 1) \
                    or claim_messages != (('SYSTEM', claimed[0], 'INTERNAL', 'SYSTEM',
                                            '工单已被客服认领'),):
                raise AssertionError('Claim facts differ from monolith')
            checks.append('concurrent claim has one winner one version and one system message')

            def json_command(ticket_id, suffix_path, token, body, expected=200,
                             method='POST'):
                status, result = request_body_status(method,
                    f'/v1/admin/customer-service/tickets/{ticket_id}/{suffix_path}',
                    body, token)
                if status != expected:
                    raise AssertionError(
                        f'{suffix_path}: expected {expected}, got {status} '
                        f'({result.get("code") if isinstance(result, dict) else None})')
                return result

            admin_attachment_path = (
                f'/v1/admin/customer-service/tickets/{ticket_ids[1]}/attachments')
            uploaded = _upload(admin_attachment_path, tokens['primary'],
                               'reply.png', 'image/png', _png())['data']
            reply_attachment = int(uploaded['id'])
            attachment_ids.append(reply_attachment)
            public = json_command(ticket_ids[1], 'messages', tokens['primary'], {
                'content': ' 已处理消费者问题 ', 'messageType': 'ATTACHMENT',
                'attachmentIds': [str(reply_attachment)]})['data']
            if public['status'] != 'WAITING_CUSTOMER' \
                    or public['firstResponseTime'] is None \
                    or public['lastResponseTime'] is None:
                raise AssertionError('Consumer public reply state facts differ')
            raw, headers = _call('GET',
                admin_attachment_path + f'/{reply_attachment}/content',
                tokens['secondary'], 200)
            if raw != _png() or 'no-store' not in headers.get('Cache-Control', ''):
                raise AssertionError('Bound administrator attachment is not privately readable')
            checks.append('consumer public reply binds real admin attachment and response times')

            merchant = json_command(ticket_ids[2], 'messages', tokens['primary'], {
                'content': '商户回复', 'messageType': 'TEXT', 'attachmentIds': []})['data']
            if merchant['status'] != 'WAITING_MERCHANT':
                raise AssertionError('Merchant public reply target differs')
            checks.append('merchant public reply advances to WAITING_MERCHANT')

            note_path = f'/v1/admin/customer-service/tickets/{ticket_ids[3]}/attachments'
            note_upload = _upload(note_path, tokens['primary'], 'note.png',
                                  'image/png', _png())['data']
            note_attachment = int(note_upload['id'])
            attachment_ids.append(note_attachment)
            note = json_command(ticket_ids[3], 'internal-notes', tokens['primary'], {
                'content': '内部核查', 'messageType': 'ATTACHMENT',
                'attachmentIds': [str(note_attachment)]})['data']
            if note['status'] != 'WAITING_CUSTOMER' or not note['hasInternalNote'] \
                    or note['messages'][-1]['visibility'] != 'INTERNAL':
                raise AssertionError('Internal note changed state or visibility')
            _call('GET', note_path + f'/{note_attachment}/content',
                  tokens['secondary'], 200)
            checks.append('internal note preserves status and admin-only attachment visibility')

            closed = json_command(ticket_ids[4], 'messages', tokens['primary'], {
                'content': '关闭后回复', 'attachmentIds': []}, 409)
            wrong = json_command(ticket_ids[5], 'messages', tokens['primary'], {
                'content': '非受理人回复', 'attachmentIds': []}, 403)
            unclaimed = json_command(ticket_ids[6], 'messages', tokens['primary'], {
                'content': '未认领回复', 'attachmentIds': []}, 409)
            if closed.get('code') != 'TICKET_CLOSED' \
                    or wrong.get('code') != 'TICKET_ASSIGNEE_REQUIRED' \
                    or unclaimed.get('code') != 'TICKET_NOT_CLAIMED':
                raise AssertionError('Reply state or assignee errors differ')
            override = json_command(ticket_ids[5], 'messages', tokens['platform'], {
                'content': '平台管理员代理回复', 'attachmentIds': []})['data']
            if override['status'] != 'WAITING_CUSTOMER':
                raise AssertionError('Platform administrator override differs')
            checks.append('closed unclaimed assignee and platform-admin override rules verified')

            invalid_status = json_command(ticket_ids[9], 'status', tokens['primary'],
                {'status': 'UNKNOWN'}, 400, method='PUT')
            denied_status = json_command(ticket_ids[9], 'status', tokens['forbidden'],
                {'status': 'CLAIMED'}, 403, method='PUT')
            if invalid_status.get('code') != 'VALIDATION_FAILED' \
                    or denied_status.get('code') != 'ADMIN_FORBIDDEN':
                raise AssertionError('Status body or permission errors differ')

            open_claimed = json_command(ticket_ids[9], 'status', tokens['primary'],
                {'status': 'CLAIMED'}, method='PUT')['data']
            waiting_internal = json_command(ticket_ids[10], 'status', tokens['primary'],
                {'status': 'WAITING_INTERNAL'}, method='PUT')['data']
            waiting_reclaimed = json_command(ticket_ids[11], 'status', tokens['primary'],
                {'status': 'CLAIMED'}, method='PUT')['data']
            resolved = json_command(ticket_ids[12], 'status', tokens['primary'],
                {'status': 'RESOLVED'}, method='PUT')['data']
            closed_status = json_command(ticket_ids[13], 'status', tokens['primary'],
                {'status': 'CLOSED'}, method='PUT')['data']
            illegal = json_command(ticket_ids[14], 'status', tokens['primary'],
                {'status': 'CLAIMED'}, 409, method='PUT')
            wrong_status = json_command(ticket_ids[15], 'status', tokens['primary'],
                {'status': 'RESOLVED'}, 403, method='PUT')
            if open_claimed['status'] != 'CLAIMED' \
                    or open_claimed['assigneeAdminId'] != str(primary_id) \
                    or waiting_internal['status'] != 'WAITING_INTERNAL' \
                    or waiting_reclaimed['status'] != 'CLAIMED' \
                    or resolved['status'] != 'RESOLVED' \
                    or closed_status['status'] != 'CLOSED' \
                    or illegal.get('code') != 'INVALID_TICKET_TRANSITION' \
                    or wrong_status.get('code') != 'TICKET_ASSIGNEE_REQUIRED':
                raise AssertionError('Administrator status transition results differ')

            with support.cursor() as cursor:
                cursor.execute('''SELECT id,status,assignee_admin_id,version,
                    waiting_customer_since,waiting_merchant_since,resolved_time,
                    closed_time,reopen_deadline,has_internal_note
                    FROM customer_service_ticket WHERE id IN (%s,%s,%s,%s,%s,%s,%s)
                    ORDER BY id''', tuple(ticket_ids[9:16]))
                status_rows = cursor.fetchall()
                cursor.execute('''SELECT ticket_id,sender_type,sender_id,visibility,
                    message_type,content FROM customer_service_message
                    WHERE ticket_id IN (%s,%s,%s,%s,%s,%s,%s)
                    ORDER BY ticket_id,id''', tuple(ticket_ids[9:16]))
                status_messages = cursor.fetchall()
                cursor.execute('''SELECT aggregate_id,COUNT(*) FROM event_outbox
                    WHERE producer_service='roamly-support'
                      AND aggregate_id IN (%s,%s,%s,%s,%s,%s,%s)
                    GROUP BY aggregate_id ORDER BY aggregate_id''',
                    tuple(str(value) for value in ticket_ids[9:16]))
                status_outbox = dict(cursor.fetchall())
            if len(status_rows) != 7:
                raise AssertionError('Status fixtures disappeared')
            by_id = {row[0]: row for row in status_rows}
            claimed_row = by_id[ticket_ids[9]]
            internal_row = by_id[ticket_ids[10]]
            reclaimed_row = by_id[ticket_ids[11]]
            resolved_row = by_id[ticket_ids[12]]
            closed_row = by_id[ticket_ids[13]]
            illegal_row = by_id[ticket_ids[14]]
            wrong_row = by_id[ticket_ids[15]]
            if claimed_row[1:4] != ('CLAIMED', primary_id, 4) \
                    or claimed_row[4:9] != (None, None, None, None, None) \
                    or claimed_row[9] != 1 \
                    or internal_row[1:4] != ('WAITING_INTERNAL', primary_id, 4) \
                    or internal_row[4] is not None or internal_row[5] is not None \
                    or reclaimed_row[1:4] != ('CLAIMED', primary_id, 4) \
                    or reclaimed_row[4] is not None \
                    or resolved_row[1:4] != ('RESOLVED', primary_id, 4) \
                    or resolved_row[6] is None or resolved_row[7] is not None \
                    or closed_row[1:4] != ('CLOSED', primary_id, 4) \
                    or closed_row[6] is None or closed_row[7] is None \
                    or closed_row[8] is None or closed_row[8] <= closed_row[7] \
                    or illegal_row[1:4] != ('CLOSED', primary_id, 3) \
                    or wrong_row[1:4] != ('CLAIMED', secondary_id, 3):
                raise AssertionError('Status database facts differ from monolith')
            expected_status_messages = {
                ticket_ids[9]: '工单状态由 OPEN 变更为 CLAIMED',
                ticket_ids[10]: '工单状态由 CLAIMED 变更为 WAITING_INTERNAL',
                ticket_ids[11]: '工单状态由 WAITING_CUSTOMER 变更为 CLAIMED',
                ticket_ids[12]: '工单状态由 CLAIMED 变更为 RESOLVED',
                ticket_ids[13]: '工单状态由 RESOLVED 变更为 CLOSED',
            }
            if len(status_messages) != 5 or any(
                    sender != 'SYSTEM' or sender_id != primary_id
                    or visibility != 'INTERNAL' or message_type != 'SYSTEM'
                    or content != expected_status_messages.get(ticket_id)
                    for ticket_id, sender, sender_id, visibility, message_type, content
                    in status_messages):
                raise AssertionError('Status system messages differ from monolith')
            if any(status_outbox.get(str(ticket_id)) != 1
                   for ticket_id in ticket_ids[9:14]) \
                    or str(ticket_ids[14]) in status_outbox \
                    or str(ticket_ids[15]) in status_outbox:
                raise AssertionError('Rejected status command wrote audit Outbox')
            checks.append('status transition matrix assignee time facts and rollback verified')
            checks.append('OPEN to CLAIMED binds current administrator atomically')

            denied_transfer = json_command(ticket_ids[16], 'transfer',
                tokens['forbidden'], {'assigneeAdminId': str(secondary_id),
                                      'reason': '无权限'}, 403)
            wrong_role = json_command(ticket_ids[16], 'transfer', tokens['primary'],
                {'assigneeAdminId': str(forbidden_id), 'reason': '错误角色'}, 400)
            disabled = json_command(ticket_ids[16], 'transfer', tokens['primary'],
                {'assigneeAdminId': str(disabled_id), 'reason': '停用账号'}, 400)
            invalid_target = json_command(ticket_ids[16], 'transfer', tokens['primary'],
                {'assigneeAdminId': '0', 'reason': '非法ID'}, 400)
            if denied_transfer.get('code') != 'ADMIN_FORBIDDEN' \
                    or wrong_role.get('code') != 'INVALID_TRANSFER_TARGET' \
                    or disabled.get('code') != 'INVALID_TRANSFER_TARGET' \
                    or invalid_target.get('code') != 'VALIDATION_FAILED':
                raise AssertionError('Transfer target or permission errors differ')
            checks.append('transfer permission active target role and identifier errors verified')

            transferred = json_command(ticket_ids[16], 'transfer', tokens['primary'], {
                'assigneeAdminId': str(secondary_id),
                'reason': ' 轮班交接 '})['data']
            overridden = json_command(ticket_ids[17], 'transfer', tokens['platform'], {
                'assigneeAdminId': str(secondary_id),
                'reason': '平台治理转交'})['data']
            same = json_command(ticket_ids[18], 'transfer', tokens['primary'], {
                'assigneeAdminId': str(primary_id), 'reason': '相同客服'}, 409)
            resolved_transfer = json_command(ticket_ids[19], 'transfer',
                tokens['primary'], {'assigneeAdminId': str(secondary_id),
                                    'reason': '已解决'}, 409)
            wrong_assignee = json_command(ticket_ids[20], 'transfer',
                tokens['primary'], {'assigneeAdminId': str(platform_id),
                                    'reason': '非受理人'}, 403)
            unclaimed_transfer = json_command(ticket_ids[21], 'transfer',
                tokens['primary'], {'assigneeAdminId': str(secondary_id),
                                    'reason': '未认领'}, 409)
            history = request('GET',
                f'/v1/admin/customer-service/tickets/{ticket_ids[16]}/transfers',
                tokens['primary'])['data']
            if transferred['status'] != 'CLAIMED' \
                    or transferred['assigneeAdminId'] != str(secondary_id) \
                    or overridden['status'] != 'CLAIMED' \
                    or overridden['assigneeAdminId'] != str(secondary_id) \
                    or same.get('code') != 'SAME_ASSIGNEE' \
                    or resolved_transfer.get('code') != 'TICKET_NOT_TRANSFERABLE' \
                    or wrong_assignee.get('code') != 'TICKET_ASSIGNEE_REQUIRED' \
                    or unclaimed_transfer.get('code') != 'TICKET_NOT_CLAIMED' \
                    or len(history) != 1 \
                    or history[0]['fromAdminId'] != str(primary_id) \
                    or history[0]['toAdminId'] != str(secondary_id) \
                    or history[0]['operatorAdminId'] != str(primary_id) \
                    or history[0]['reason'] != '轮班交接':
                raise AssertionError('Transfer result or history differs from monolith')
            with support.cursor() as cursor:
                cursor.execute('''SELECT id,status,assignee_admin_id,version,
                    waiting_customer_since,waiting_merchant_since,has_internal_note
                    FROM customer_service_ticket WHERE id IN (%s,%s,%s,%s,%s,%s)
                    ORDER BY id''', tuple(ticket_ids[16:22]))
                transfer_rows = cursor.fetchall()
                cursor.execute('''SELECT ticket_id,from_admin_id,to_admin_id,
                    operator_admin_id,reason FROM customer_service_transfer
                    WHERE ticket_id IN (%s,%s,%s,%s,%s,%s)
                    ORDER BY ticket_id,id''', tuple(ticket_ids[16:22]))
                transfer_facts = cursor.fetchall()
                cursor.execute('''SELECT ticket_id,sender_type,sender_id,visibility,
                    message_type,content FROM customer_service_message
                    WHERE ticket_id IN (%s,%s,%s,%s,%s,%s)
                    ORDER BY ticket_id,id''', tuple(ticket_ids[16:22]))
                transfer_messages = cursor.fetchall()
            expected_rows = {
                ticket_ids[16]: ('CLAIMED', secondary_id, 4, None, None, 1),
                ticket_ids[17]: ('CLAIMED', secondary_id, 4, None, None, 1),
                ticket_ids[18]: ('CLAIMED', primary_id, 3, None, None, 0),
                ticket_ids[19]: ('RESOLVED', primary_id, 3, None, None, 0),
                ticket_ids[20]: ('CLAIMED', secondary_id, 3, None, None, 0),
                ticket_ids[21]: ('OPEN', None, 3, None, None, 0),
            }
            if any(row[1:] != expected_rows[row[0]] for row in transfer_rows) \
                    or transfer_facts != (
                        (ticket_ids[16], primary_id, secondary_id, primary_id,
                         '轮班交接'),
                        (ticket_ids[17], primary_id, secondary_id, platform_id,
                         '平台治理转交')) \
                    or transfer_messages != (
                        (ticket_ids[16], 'SYSTEM', primary_id, 'INTERNAL', 'SYSTEM',
                         '工单已转交给其他客服'),
                        (ticket_ids[17], 'SYSTEM', platform_id, 'INTERNAL', 'SYSTEM',
                         '工单已转交给其他客服')):
                raise AssertionError('Transfer database facts or rollback differ')
            checks.append('transfer state history assignee override and rollback verified')

            capture = __import__('verify_support_consumer_read').capture
            capture(ssh, 'docker stop -t 20 roamly-cloud-identity-1')
            identity_stopped = True
            identity_failure = json_command(ticket_ids[22], 'transfer',
                tokens['primary'], {'assigneeAdminId': str(secondary_id),
                                    'reason': 'identity中断'}, 503)
            capture(ssh, 'docker start roamly-cloud-identity-1')
            wait_healthy(ssh, 'roamly-cloud-identity-1')
            identity_stopped = False
            if identity_failure.get('code') != 'ADMIN_AUTH_SERVICE_UNAVAILABLE':
                raise AssertionError('Transfer did not fail closed during identity outage')
            with support.cursor() as cursor:
                cursor.execute('''SELECT status,assignee_admin_id,version,has_internal_note
                    FROM customer_service_ticket WHERE id=%s''', (ticket_ids[22],))
                outage_ticket = cursor.fetchone()
                cursor.execute('SELECT COUNT(*) FROM customer_service_transfer WHERE ticket_id=%s',
                               (ticket_ids[22],))
                outage_transfers = cursor.fetchone()[0]
                cursor.execute('SELECT COUNT(*) FROM customer_service_message WHERE ticket_id=%s',
                               (ticket_ids[22],))
                outage_messages = cursor.fetchone()[0]
                cursor.execute("SELECT COUNT(*) FROM event_outbox WHERE aggregate_id=%s",
                               (str(ticket_ids[22]),))
                outage_outbox = cursor.fetchone()[0]
            if outage_ticket != ('CLAIMED', primary_id, 3, 0) \
                    or (outage_transfers, outage_messages, outage_outbox) != (0, 0, 0):
                raise AssertionError('Identity outage changed transfer facts')
            checks.append('identity outage fails transfer before local transaction and recovers')

            unauth_tags = request_status(
                'GET', '/v1/admin/customer-service/tags')
            denied_tags = request_status(
                'GET', '/v1/admin/customer-service/tags', tokens['forbidden'])
            dictionary = request(
                'GET', '/v1/admin/customer-service/tags', tokens['primary'])['data']
            fixture_dictionary = [item for item in dictionary
                                  if int(item['id']) in tag_ids]
            denied_replace = json_command(ticket_ids[22], 'tags',
                tokens['forbidden'], {'tagIds': [str(tag_ids[0])]}, 403,
                method='PUT')
            duplicate = json_command(ticket_ids[22], 'tags', tokens['primary'],
                {'tagIds': [str(tag_ids[0]), str(tag_ids[0])]}, 400,
                method='PUT')
            invalid_identifier = json_command(ticket_ids[22], 'tags',
                tokens['primary'], {'tagIds': ['0']}, 400, method='PUT')
            missing_tag = json_command(ticket_ids[22], 'tags', tokens['primary'],
                {'tagIds': [str(base + 99_999)]}, 400, method='PUT')
            disabled_tag = json_command(ticket_ids[22], 'tags', tokens['primary'],
                {'tagIds': [str(tag_ids[2])]}, 400, method='PUT')
            oversized = json_command(ticket_ids[22], 'tags', tokens['primary'],
                {'tagIds': [str(tag_ids[0])] * 11}, 400, method='PUT')
            missing_ticket_tags = json_command(9_223_372_036_854_775_807, 'tags',
                tokens['primary'], {'tagIds': []}, 404, method='PUT')
            with support.cursor() as cursor:
                cursor.execute('''SELECT tag_id,created_by_admin_id
                    FROM customer_service_ticket_tag WHERE ticket_id=%s
                    ORDER BY id''', (ticket_ids[22],))
                rejected_relations = cursor.fetchall()
                cursor.execute("SELECT COUNT(*) FROM event_outbox WHERE aggregate_id=%s",
                               (str(ticket_ids[22]),))
                rejected_outbox = cursor.fetchone()[0]
            if unauth_tags[0] != 401 or unauth_tags[1].get('code') != 'UNAUTHORIZED' \
                    or denied_tags[0] != 403 \
                    or denied_tags[1].get('code') != 'ADMIN_FORBIDDEN' \
                    or [int(item['id']) for item in fixture_dictionary] != tag_ids[:2] \
                    or denied_replace.get('code') != 'ADMIN_FORBIDDEN' \
                    or duplicate.get('code') != 'DUPLICATE_TAG' \
                    or invalid_identifier.get('code') != 'INVALID_ID' \
                    or missing_tag.get('code') != 'INVALID_TAG' \
                    or disabled_tag.get('code') != 'INVALID_TAG' \
                    or oversized.get('code') != 'VALIDATION_FAILED' \
                    or missing_ticket_tags.get('code') != 'TICKET_NOT_FOUND' \
                    or rejected_relations != ((tag_ids[0], primary_id),) \
                    or rejected_outbox != 0:
                raise AssertionError('Tag dictionary validation or rollback differs')
            checks.append('tag dictionary permission validation and pre-delete rollback verified')

            replaced = json_command(ticket_ids[22], 'tags', tokens['primary'], {
                'tagIds': [str(tag_ids[1]), str(tag_ids[0])]}, method='PUT')['data']
            cleared = json_command(ticket_ids[21], 'tags', tokens['primary'], {
                'tagIds': []}, method='PUT')['data']
            concurrent_path = (
                f'/v1/admin/customer-service/tickets/{ticket_ids[18]}/tags')
            with ThreadPoolExecutor(max_workers=2) as executor:
                concurrent = list(executor.map(
                    lambda values: request_body_status(
                        'PUT', concurrent_path, {'tagIds': values}, tokens['primary']),
                    ([str(tag_ids[0])], [str(tag_ids[1])])))
            with support.cursor() as cursor:
                cursor.execute('''SELECT ticket_id,tag_id,created_by_admin_id
                    FROM customer_service_ticket_tag
                    WHERE ticket_id IN (%s,%s,%s) ORDER BY ticket_id,id''',
                    (ticket_ids[18], ticket_ids[21], ticket_ids[22]))
                tag_relations = cursor.fetchall()
                cursor.execute('''SELECT id,status,version FROM customer_service_ticket
                    WHERE id IN (%s,%s,%s) ORDER BY id''',
                    (ticket_ids[18], ticket_ids[21], ticket_ids[22]))
                tagged_tickets = cursor.fetchall()
                cursor.execute('''SELECT aggregate_id,COUNT(*) FROM event_outbox
                    WHERE aggregate_id IN (%s,%s,%s)
                    GROUP BY aggregate_id ORDER BY aggregate_id''',
                    tuple(str(value) for value in
                          (ticket_ids[18], ticket_ids[21], ticket_ids[22])))
                tag_outbox = dict(cursor.fetchall())
            concurrent_relation = [row for row in tag_relations
                                   if row[0] == ticket_ids[18]]
            replaced_relations = [row for row in tag_relations
                                  if row[0] == ticket_ids[22]]
            if [int(item['id']) for item in replaced['tags']] != [tag_ids[1], tag_ids[0]] \
                    or cleared['tags'] != [] \
                    or sorted(status for status, _ in concurrent) != [200, 200] \
                    or len(concurrent_relation) != 1 \
                    or concurrent_relation[0][1] not in tag_ids[:2] \
                    or concurrent_relation[0][2] != primary_id \
                    or replaced_relations != [
                        (ticket_ids[22], tag_ids[1], primary_id),
                        (ticket_ids[22], tag_ids[0], primary_id)] \
                    or tagged_tickets != (
                        (ticket_ids[18], 'CLAIMED', 3),
                        (ticket_ids[21], 'OPEN', 3),
                        (ticket_ids[22], 'CLAIMED', 3)) \
                    or tag_outbox != {
                        str(ticket_ids[18]): 2,
                        str(ticket_ids[21]): 1,
                        str(ticket_ids[22]): 1}:
                raise AssertionError('Atomic tag replacement facts differ from monolith')
            checks.append('tag replacement order clear concurrency and unchanged ticket version verified')

            quick_path = '/v1/admin/customer-service/quick-replies'
            unauth_quick = request_status('GET', quick_path)
            denied_quick = request_status('GET', quick_path, tokens['forbidden'])
            primary_visible = request('GET', quick_path, tokens['primary'])['data']
            secondary_visible = request('GET', quick_path, tokens['secondary'])['data']
            platform_visible = request('GET', quick_path, tokens['platform'])['data']
            relevant = lambda items: [int(item['id']) for item in items
                                      if int(item['id']) in quick_reply_ids]
            unknown_scope = request_body_status('POST', quick_path, {
                'title': '未知', 'content': '未知', 'scope': 'UNKNOWN'},
                tokens['primary'])
            forbidden_team = request_body_status('POST', quick_path, {
                'title': '团队', 'content': '内容', 'scope': 'TEAM'},
                tokens['primary'])
            if unauth_quick[0] != 401 or unauth_quick[1].get('code') != 'UNAUTHORIZED' \
                    or denied_quick[0] != 403 \
                    or denied_quick[1].get('code') != 'ADMIN_FORBIDDEN' \
                    or relevant(primary_visible) != quick_reply_ids[:2] \
                    or relevant(secondary_visible) != [quick_reply_ids[0], quick_reply_ids[2]] \
                    or relevant(platform_visible) != [quick_reply_ids[0]] \
                    or unknown_scope[0] != 400 \
                    or unknown_scope[1].get('code') != 'INVALID_QUICK_REPLY_SCOPE' \
                    or forbidden_team[0] != 403 \
                    or forbidden_team[1].get('code') != 'TEAM_QUICK_REPLY_FORBIDDEN':
                raise AssertionError('Quick reply visibility or scope authorization differs')
            checks.append('quick reply authentication scope and personal visibility verified')

            created_personal = request_body_status('POST', quick_path, {
                'title': ' 个人创建 ', 'content': ' 个人内容 ', 'scope': ' personal '
            }, tokens['primary'])
            created_team = request_body_status('POST', quick_path, {
                'title': ' 团队创建 ', 'content': ' 团队内容 ', 'scope': 'TEAM',
                'sortOrder': 7
            }, tokens['platform'])
            if created_personal[0] != 200 or created_team[0] != 200:
                raise AssertionError('Quick reply creation failed')
            personal = created_personal[1]['data']
            team = created_team[1]['data']
            created_quick_ids = [int(personal['id']), int(team['id'])]
            foreign_delete = request_status(
                'DELETE', quick_path + '/' + personal['id'], tokens['secondary'])
            team_delete_denied = request_status(
                'DELETE', quick_path + '/' + team['id'], tokens['primary'])
            personal_deleted = request_status(
                'DELETE', quick_path + '/' + personal['id'], tokens['primary'])
            team_deleted = request_status(
                'DELETE', quick_path + '/' + team['id'], tokens['platform'])
            repeated_delete = request_status(
                'DELETE', quick_path + '/' + team['id'], tokens['platform'])
            with support.cursor() as cursor:
                cursor.execute('''SELECT id,title,content,scope,owner_admin_id,enabled,sort_order
                    FROM customer_service_quick_reply WHERE id IN (%s,%s) ORDER BY id''',
                    tuple(created_quick_ids))
                created_facts = cursor.fetchall()
                cursor.execute('''SELECT aggregate_id,COUNT(*) FROM event_outbox
                    WHERE aggregate_type='CustomerServiceQuickReply'
                      AND aggregate_id IN (%s,%s)
                    GROUP BY aggregate_id ORDER BY aggregate_id''',
                    tuple(str(value) for value in created_quick_ids))
                quick_outbox = dict(cursor.fetchall())
            facts = {row[0]: row[1:] for row in created_facts}
            if personal['title'] != '个人创建' or personal['content'] != '个人内容' \
                    or personal['scope'] != 'PERSONAL' \
                    or personal['ownerAdminId'] != str(primary_id) \
                    or personal['sortOrder'] != 100 \
                    or team['title'] != '团队创建' or team['content'] != '团队内容' \
                    or team['scope'] != 'TEAM' or team['ownerAdminId'] is not None \
                    or team['sortOrder'] != 7 \
                    or foreign_delete[0] != 403 \
                    or foreign_delete[1].get('code') != 'QUICK_REPLY_FORBIDDEN' \
                    or team_delete_denied[0] != 403 \
                    or team_delete_denied[1].get('code') != 'QUICK_REPLY_FORBIDDEN' \
                    or personal_deleted[0] != 204 or team_deleted[0] != 204 \
                    or repeated_delete[0] != 404 \
                    or repeated_delete[1].get('code') != 'QUICK_REPLY_NOT_FOUND' \
                    or facts.get(created_quick_ids[0]) != (
                        '个人创建', '个人内容', 'PERSONAL', primary_id, 0, 100) \
                    or facts.get(created_quick_ids[1]) != (
                        '团队创建', '团队内容', 'TEAM', None, 0, 7) \
                    or quick_outbox != {str(value): 2 for value in created_quick_ids}:
                raise AssertionError('Quick reply create ownership soft delete or Outbox differs')
            checks.append('quick reply trim defaults ownership soft delete and atomic Outbox verified')

            rollback_path = f'/v1/admin/customer-service/tickets/{ticket_ids[7]}/attachments'
            rollback_upload = _upload(rollback_path, tokens['primary'], 'rollback.png',
                                      'image/png', _png())['data']
            rollback_attachment = int(rollback_upload['id'])
            attachment_ids.append(rollback_attachment)
            with support.cursor() as cursor:
                cursor.execute('SELECT version FROM customer_service_ticket WHERE id=%s',
                               (ticket_ids[7],))
                version_before = cursor.fetchone()[0]
                cursor.execute('SELECT COUNT(*) FROM customer_service_message WHERE ticket_id=%s',
                               (ticket_ids[7],))
                messages_before = cursor.fetchone()[0]
                cursor.execute("SELECT COUNT(*) FROM event_outbox WHERE aggregate_id=%s",
                               (str(ticket_ids[7]),))
                outbox_before = cursor.fetchone()[0]
            conflict = json_command(ticket_ids[7], 'messages', tokens['primary'], {
                'content': '附件整单回滚', 'messageType': 'ATTACHMENT',
                'attachmentIds': [str(rollback_attachment), str(base + 999)]}, 409)
            with support.cursor() as cursor:
                cursor.execute('SELECT version FROM customer_service_ticket WHERE id=%s',
                               (ticket_ids[7],))
                version_after = cursor.fetchone()[0]
                cursor.execute('SELECT COUNT(*) FROM customer_service_message WHERE ticket_id=%s',
                               (ticket_ids[7],))
                messages_after = cursor.fetchone()[0]
                cursor.execute('SELECT status,message_id FROM customer_service_attachment '
                               'WHERE id=%s', (rollback_attachment,))
                attachment_after = cursor.fetchone()
                cursor.execute("SELECT COUNT(*) FROM event_outbox WHERE aggregate_id=%s",
                               (str(ticket_ids[7]),))
                outbox_after = cursor.fetchone()[0]
            if conflict.get('code') != 'ATTACHMENT_BIND_CONFLICT' \
                    or (version_before, messages_before, outbox_before) != (
                        version_after, messages_after, outbox_after) \
                    or attachment_after != ('TEMPORARY', None):
                raise AssertionError('Attachment conflict did not roll back whole command')
            checks.append('attachment conflict rolls back message binding version and audit Outbox')

            def wait_audit(aggregate_id, action, timeout=70, expected_count=1,
                           object_type='CUSTOMER_SERVICE_TICKET'):
                deadline = time.time() + timeout
                while time.time() < deadline:
                    with support.cursor() as cursor:
                        cursor.execute('''SELECT event_id,delivery_state,attempts
                            FROM event_outbox WHERE producer_service='roamly-support'
                              AND aggregate_id=%s AND event_type='OperationAuditRecorded'
                            ORDER BY created_at DESC LIMIT 1''', (str(aggregate_id),))
                        event = cursor.fetchone()
                    with platform.cursor() as cursor:
                        cursor.execute('''SELECT COUNT(*) FROM operation_audit_log
                            WHERE object_type=%s
                              AND object_id=%s AND action=%s''',
                            (object_type, str(aggregate_id), action))
                        count = cursor.fetchone()[0]
                    if event and event[1] == 'CONFIRMED' and count == expected_count:
                        if event[0] not in event_ids:
                            event_ids.append(event[0])
                        return event
                    time.sleep(1)
                raise AssertionError('Support audit did not confirm exactly once: '
                                     + action + f'; event={event}; auditCount={count}')

            for ticket_id, action in (
                    (ticket_ids[0], 'CUSTOMER_SERVICE_TICKET_CLAIMED'),
                    (ticket_ids[1], 'CUSTOMER_SERVICE_REPLY_CREATED'),
                    (ticket_ids[2], 'CUSTOMER_SERVICE_REPLY_CREATED'),
                    (ticket_ids[3], 'CUSTOMER_SERVICE_INTERNAL_NOTE_CREATED'),
                    (ticket_ids[5], 'CUSTOMER_SERVICE_REPLY_CREATED'),
                    (ticket_ids[9], 'CUSTOMER_SERVICE_STATUS_CHANGED'),
                    (ticket_ids[10], 'CUSTOMER_SERVICE_STATUS_CHANGED'),
                    (ticket_ids[11], 'CUSTOMER_SERVICE_STATUS_CHANGED'),
                    (ticket_ids[12], 'CUSTOMER_SERVICE_STATUS_CHANGED'),
                    (ticket_ids[13], 'CUSTOMER_SERVICE_STATUS_CHANGED'),
                    (ticket_ids[16], 'CUSTOMER_SERVICE_TICKET_TRANSFERRED'),
                    (ticket_ids[17], 'CUSTOMER_SERVICE_TICKET_TRANSFERRED'),
                    (ticket_ids[21], 'CUSTOMER_SERVICE_TAGS_REPLACED'),
                    (ticket_ids[22], 'CUSTOMER_SERVICE_TAGS_REPLACED')):
                wait_audit(ticket_id, action)
            wait_audit(ticket_ids[18], 'CUSTOMER_SERVICE_TAGS_REPLACED',
                       expected_count=2)
            for quick_id in created_quick_ids:
                wait_audit(quick_id, 'CUSTOMER_SERVICE_QUICK_REPLY_CREATED',
                           object_type='CUSTOMER_SERVICE_QUICK_REPLY')
                wait_audit(quick_id, 'CUSTOMER_SERVICE_QUICK_REPLY_DELETED',
                           object_type='CUSTOMER_SERVICE_QUICK_REPLY')
            with platform.cursor() as cursor:
                cursor.execute('''SELECT object_id,action,reason,COUNT(*)
                    FROM operation_audit_log
                    WHERE object_type='CUSTOMER_SERVICE_QUICK_REPLY'
                      AND object_id IN (%s,%s)
                    GROUP BY object_id,action,reason ORDER BY object_id,action''',
                    tuple(str(value) for value in created_quick_ids))
                quick_audits = cursor.fetchall()
            expected_quick_audits = {
                (str(created_quick_ids[0]), 'CUSTOMER_SERVICE_QUICK_REPLY_CREATED',
                 'PERSONAL', 1),
                (str(created_quick_ids[0]), 'CUSTOMER_SERVICE_QUICK_REPLY_DELETED',
                 'PERSONAL', 1),
                (str(created_quick_ids[1]), 'CUSTOMER_SERVICE_QUICK_REPLY_CREATED',
                 'TEAM', 1),
                (str(created_quick_ids[1]), 'CUSTOMER_SERVICE_QUICK_REPLY_DELETED',
                 'TEAM', 1),
            }
            if set(quick_audits) != expected_quick_audits:
                raise AssertionError('Quick reply audit facts differ')
            checks.append('support Outbox reaches platform idempotent audit facts including status transfer and tags')
            checks.append('quick reply create delete audit actions and scope reasons verified')

            capture = __import__('verify_support_consumer_read').capture
            capture(ssh, 'docker stop -t 20 roamly-cloud-platform-1')
            platform_stopped = True
            outage = json_command(ticket_ids[8], 'internal-notes', tokens['primary'], {
                'content': '平台中断期间的内部备注', 'attachmentIds': []})['data']
            if outage['status'] != 'WAITING_MERCHANT':
                raise AssertionError('Platform outage changed support command result')
            pending = None
            for _ in range(25):
                with support.cursor() as cursor:
                    cursor.execute('''SELECT event_id,delivery_state,attempts
                        FROM event_outbox WHERE aggregate_id=%s
                        ORDER BY created_at DESC LIMIT 1''', (str(ticket_ids[8]),))
                    pending = cursor.fetchone()
                if pending and pending[2] >= 1 and pending[1] != 'CONFIRMED':
                    break
                time.sleep(1)
            if not pending or pending[2] < 1 or pending[1] == 'CONFIRMED':
                raise AssertionError('Platform outage did not retain audit event')
            capture(ssh, 'docker start roamly-cloud-platform-1')
            wait_healthy(ssh, 'roamly-cloud-platform-1')
            platform_stopped = False
            recovered = wait_audit(ticket_ids[8],
                                   'CUSTOMER_SERVICE_INTERNAL_NOTE_CREATED')
            if recovered[0] != pending[0]:
                raise AssertionError('Audit recovery changed event ID')
            checks.append('platform outage preserves command and recovers original audit event')

            paths = support_document.get('paths', {})
            expected = {
                ('/v1/admin/customer-service/tickets/{id}/claim', 'post'):
                    ('claimCustomerServiceTicket', {'200','400','401','403','404','409','503'}),
                ('/v1/admin/customer-service/tickets/{id}/messages', 'post'):
                    ('replyCustomerServiceTicket', {'200','400','401','403','404','409','503'}),
                ('/v1/admin/customer-service/tickets/{id}/internal-notes', 'post'):
                    ('addCustomerServiceInternalNote', {'200','400','401','403','404','409','503'}),
                ('/v1/admin/customer-service/tickets/{id}/status', 'put'):
                    ('updateCustomerServiceTicketStatus', {'200','400','401','403','404','409','503'}),
                ('/v1/admin/customer-service/tickets/{id}/transfer', 'post'):
                    ('transferCustomerServiceTicket', {'200','400','401','403','404','409','503'}),
                ('/v1/admin/customer-service/tickets/{id}/transfers', 'get'):
                    ('listCustomerServiceTransfers', {'200','400','401','403','404','503'}),
                ('/v1/admin/customer-service/tags', 'get'):
                    ('listCustomerServiceTags', {'200','401','403','503'}),
                ('/v1/admin/customer-service/tickets/{id}/tags', 'put'):
                    ('replaceCustomerServiceTicketTags', {'200','400','401','403','404','503'}),
                ('/v1/admin/customer-service/quick-replies', 'get'):
                    ('listCustomerServiceQuickReplies', {'200','401','403','503'}),
                ('/v1/admin/customer-service/quick-replies', 'post'):
                    ('createCustomerServiceQuickReply', {'200','400','401','403','503'}),
                ('/v1/admin/customer-service/quick-replies/{id}', 'delete'):
                    ('deleteCustomerServiceQuickReply', {'204','400','401','403','404','503'}),
                ('/v1/admin/customer-service/tickets/{ticketId}/attachments', 'post'):
                    ('uploadAdminCustomerServiceAttachment', {'200','400','401','403','404','413','503'}),
                ('/v1/admin/customer-service/tickets/{ticketId}/attachments/{attachmentId}/content', 'get'):
                    ('getAdminCustomerServiceAttachmentContent', {'200','400','401','403','404','503'}),
                ('/v1/admin/customer-service/tickets/{ticketId}/attachments/{attachmentId}', 'delete'):
                    ('deleteAdminCustomerServiceAttachment', {'204','400','401','403','404','409','503'}),
            }
            for (path, method), (operation_id, responses) in expected.items():
                operation = paths.get(path, {}).get(method, {})
                if operation.get('operationId') != operation_id \
                        or operation.get('security') != [{'BearerAuth': []}] \
                        or not responses <= set(operation.get('responses', {})):
                    raise AssertionError('Administrator command OpenAPI differs: ' + path)
            verify_refs(support_document)
            checks.append('fourteen administrator command quick reply tag transfer and attachment OpenAPI contracts verified')

            with support.cursor() as cursor:
                cursor.execute('SELECT version,success FROM flyway_schema_history '
                               'ORDER BY installed_rank')
                if [str(row[0]) for row in cursor.fetchall() if row[1]] != ['1', '2']:
                    raise AssertionError('Support Flyway history changed')
                try:
                    cursor.execute('SELECT COUNT(*) FROM roamly_identity.admin_user')
                except pymysql.MySQLError as error:
                    if error.args[0] != 1142:
                        raise
                else:
                    raise AssertionError('Support account crossed into identity database')
                try:
                    cursor.execute('SELECT COUNT(*) FROM roamly_platform.operation_audit_log')
                except pymysql.MySQLError as error:
                    if error.args[0] != 1142:
                        raise
                else:
                    raise AssertionError('Support account crossed into platform database')
            with platform.cursor() as cursor:
                cursor.execute('SELECT version,success FROM flyway_schema_history '
                               'ORDER BY installed_rank')
                versions = [str(row[0]) for row in cursor.fetchall() if row[1]]
                if versions != ['1', '2', '3', '4', '5', '6']:
                    raise AssertionError('Platform Flyway history changed')
                try:
                    cursor.execute('SELECT COUNT(*) FROM roamly_support.customer_service_ticket')
                except pymysql.MySQLError as error:
                    if error.args[0] != 1142:
                        raise
                else:
                    raise AssertionError('Platform account crossed into support database')
            checks.append('support V2 platform V6 and bidirectional database denial verified')
        finally:
            if identity_stopped:
                try:
                    capture = __import__('verify_support_consumer_read').capture
                    capture(ssh, 'docker start roamly-cloud-identity-1')
                    wait_healthy(ssh, 'roamly-cloud-identity-1')
                except Exception:
                    pass
            if platform_stopped:
                try:
                    capture = __import__('verify_support_consumer_read').capture
                    capture(ssh, 'docker start roamly-cloud-platform-1')
                    wait_healthy(ssh, 'roamly-cloud-platform-1')
                except Exception:
                    pass
            for attachment_id in list(attachment_ids):
                try:
                    with support.cursor() as cursor:
                        cursor.execute('''UPDATE customer_service_attachment SET
                            status='TEMPORARY',message_id=NULL,bound_at=NULL,expires_at=DATE_ADD(NOW(),INTERVAL 1 HOUR),
                            uploader_type='ADMIN',uploader_id=%s WHERE id=%s''',
                            (admin_ids[0] if admin_ids else 0, attachment_id))
                    ticket_id = next(ticket for ticket in ticket_ids
                        if _attachment_ticket(support, attachment_id) == ticket)
                    _call('DELETE',
                        f'/v1/admin/customer-service/tickets/{ticket_id}/attachments/{attachment_id}',
                        tokens.get('primary'), 204)
                except Exception:
                    pass
            try:
                with support.cursor() as cursor:
                    all_aggregate_ids = [*ticket_ids, *created_quick_ids]
                    cursor.execute("SELECT event_id FROM event_outbox WHERE producer_service='roamly-support' "
                                   "AND aggregate_id IN (" + ','.join(['%s'] * len(all_aggregate_ids)) + ')',
                                   tuple(str(value) for value in all_aggregate_ids))
                    event_ids.extend(row[0] for row in cursor.fetchall()
                                     if row[0] not in event_ids)
                    placeholders = ','.join(['%s'] * len(ticket_ids))
                    cursor.execute('DELETE FROM customer_service_attachment WHERE ticket_id IN ('
                                   + placeholders + ')', tuple(ticket_ids))
                    cursor.execute('DELETE FROM customer_service_message WHERE ticket_id IN ('
                                   + placeholders + ')', tuple(ticket_ids))
                    cursor.execute('DELETE FROM customer_service_transfer WHERE ticket_id IN ('
                                   + placeholders + ')', tuple(ticket_ids))
                    cursor.execute('DELETE FROM customer_service_ticket_tag WHERE ticket_id IN ('
                                   + placeholders + ')', tuple(ticket_ids))
                    cursor.execute('DELETE FROM event_outbox WHERE producer_service=%s '
                                   'AND aggregate_id IN (' + placeholders + ')',
                                   ('roamly-support', *[str(value) for value in ticket_ids]))
                    cursor.execute('DELETE FROM customer_service_ticket WHERE id IN ('
                                   + placeholders + ')', tuple(ticket_ids))
                    cursor.execute('DELETE FROM customer_service_tag WHERE id IN (%s,%s,%s)',
                                   tuple(tag_ids))
                    all_quick_ids = [*quick_reply_ids, *created_quick_ids]
                    cursor.execute('DELETE FROM customer_service_quick_reply WHERE id IN ('
                                   + ','.join(['%s'] * len(all_quick_ids)) + ')',
                                   tuple(all_quick_ids))
                    if created_quick_ids:
                        quick_placeholders = ','.join(
                            ['%s'] * len(created_quick_ids))
                        cursor.execute("DELETE FROM event_outbox WHERE producer_service='roamly-support' "
                                       "AND aggregate_id IN (" + quick_placeholders + ')',
                                       tuple(str(value) for value in created_quick_ids))
                if event_ids:
                    placeholders = ','.join(['%s'] * len(event_ids))
                    with platform.cursor() as cursor:
                        cursor.execute("DELETE FROM operation_audit_log WHERE trace_id IN ("
                                       + placeholders + ')', tuple(event_ids))
                        cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-support' "
                                       "AND command_type='AUDIT_APPEND' AND idempotency_key IN ("
                                       + placeholders + ')', tuple(event_ids))
            finally:
                for token in tokens.values():
                    try:
                        request('POST', '/v1/admin/auth/logout', token, expected=204)
                    except Exception:
                        pass
                with identity.cursor() as cursor:
                    if admin_ids:
                        placeholders = ','.join(['%s'] * len(admin_ids))
                        cursor.execute('DELETE FROM admin_user WHERE id IN ('
                                       + placeholders + ')', tuple(admin_ids))
                identity.close()
                support.close()
                platform.close()

    return {'checks': checks, 'fixtureRows': {
        'identityAdmins': 0, 'tickets': 0, 'messages': 0,
        'attachments': 0, 'transfers': 0, 'tags': 0, 'ticketTags': 0,
        'quickReplies': 0,
        'supportAuditEvents': 0, 'platformAuditFacts': 0},
        'supportFlyway': ['1', '2'], 'platformFlyway': ['1', '2', '3', '4', '5', '6']}


def _attachment_ticket(connection, attachment_id):
    with connection.cursor() as cursor:
        cursor.execute('SELECT ticket_id FROM customer_service_attachment WHERE id=%s',
                       (attachment_id,))
        row = cursor.fetchone()
    if row is None:
        raise LookupError('Attachment no longer exists')
    return row[0]
