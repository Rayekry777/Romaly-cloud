"""Verify support consumer ticket list/detail against the deployed service."""
from concurrent.futures import ThreadPoolExecutor
import json
import secrets
import time
import urllib.error
import urllib.request

import pymysql

from remote import HOST, REMOTE_ROOT
from vm_tunnel import container_ip, forward


PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'


def request_status(method, path, token=None, timeout=25):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = token if token.startswith('Bearer ') else 'Bearer ' + token
    value = urllib.request.Request(
        f'http://{HOST}:18080/api{path}', headers=headers, method=method)
    try:
        response = urllib.request.urlopen(value, timeout=timeout)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        result = json.loads(raw) if raw else None
        return response.status, result


def request(method, path, token=None, expected=200, timeout=25):
    status, result = request_status(method, path, token, timeout)
    if status != expected:
        code = result.get('code') if isinstance(result, dict) else None
        raise AssertionError(
            f'{method} {path}: expected {expected}, got {status} ({code})')
    return result


def request_body_status(method, path, body, token, timeout=25):
    headers = {'Content-Type': 'application/json', 'Authorization': 'Bearer ' + token}
    value = urllib.request.Request(
        f'http://{HOST}:18080/api{path}',
        data=json.dumps(body, separators=(',', ':')).encode(),
        headers=headers, method=method)
    try:
        response = urllib.request.urlopen(value, timeout=timeout)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        return response.status, json.loads(raw) if raw else None


def request_body(method, path, body, token, expected=200):
    status, result = request_body_status(method, path, body, token)
    if status != expected:
        code = result.get('code') if isinstance(result, dict) else None
        raise AssertionError(
            f'{method} {path}: expected {expected}, got {status} ({code})')
    return result


def post(path, body, expected=200):
    value = urllib.request.Request(
        f'http://{HOST}:18080/api{path}',
        data=json.dumps(body, separators=(',', ':')).encode(),
        headers={'Content-Type': 'application/json'}, method='POST')
    try:
        response = urllib.request.urlopen(value, timeout=25)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        result = json.loads(response.read())
        if response.status != expected:
            raise AssertionError(
                f'POST {path}: expected {expected}, got {response.status}')
        return result


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=180)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1600:] or 'Remote command failed')
    return value


def wait_healthy(ssh, container):
    for _ in range(70):
        state = capture(ssh, 'docker inspect ' + container
                        + " --format '{{if .State.Health}}{{.State.Health.Status}}"
                          "{{else}}{{.State.Status}}{{end}}'")
        if state == 'healthy':
            time.sleep(5)
            return
        time.sleep(2)
    raise RuntimeError(container + ' did not become healthy')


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
        raise AssertionError('Support OpenAPI contains unresolved schema references')


def verify(ssh):
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    base = 9_420_000_000 + int(suffix) * 20
    phone = '136' + suffix
    other_phone = '135' + suffix
    ticket_ids = [base + 1, base + 2]
    lifecycle_ids = [base + 3, base + 4, base + 5]
    message_ids = [base + 101 + index for index in range(5)]
    attachment_ids = [base + 201, base + 202]
    reply_attachment_ids = [base + 203, base + 204, base + 205]
    tag_id = base + 301
    relation_id = base + 302
    cursor_id = base + 303
    user_ids = []
    token = None
    checks = []
    document = None
    identity_stopped = False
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
                cursor.execute("INSERT INTO user(phone,password_hash,nick_name,icon) "
                               "VALUES(%s,%s,%s,'')",
                               (phone, PASSWORD_HASH, '客服查询验收'))
                user_ids.append(cursor.lastrowid)
                cursor.execute("INSERT INTO user(phone,password_hash,nick_name,icon) "
                               "VALUES(%s,%s,%s,'')",
                               (other_phone, PASSWORD_HASH, '客服归属隔离验收'))
                user_ids.append(cursor.lastrowid)

            with support.cursor() as cursor:
                cursor.execute('''INSERT INTO customer_service_ticket(
                    id,ticket_no,type,status,priority,applicant_type,applicant_id,
                    related_user_id,user_id,subject,description,created_by_type,
                    created_by_id,assignee_admin_id,last_message_time,
                    sla_deadline,sla_breached,
                    has_internal_note,version,create_time,update_time)
                    VALUES(%s,%s,'GENERAL','CLAIMED','HIGH','CONSUMER',%s,%s,%s,
                    '消费者工单','只读详情验收','CONSUMER',%s,%s,
                    '2026-10-25 10:04:00','2026-10-25 09:00:00',0,1,3,
                    '2026-10-25 10:00:00',
                    '2026-10-25 10:04:00')''',
                    (ticket_ids[0], 'SUP-' + suffix + '-A', user_ids[0], user_ids[0],
                     user_ids[0], user_ids[0], base + 900))
                cursor.execute('''INSERT INTO customer_service_ticket(
                    id,ticket_no,type,status,priority,applicant_type,applicant_id,
                    related_user_id,user_id,subject,description,created_by_type,
                    created_by_id,last_message_time,sla_deadline,version)
                    VALUES(%s,%s,'GENERAL','OPEN','NORMAL','CONSUMER',%s,%s,%s,
                    '他人工单','不可见','CONSUMER',%s,'2026-10-25 11:00:00',
                    '2037-10-25 12:00:00',0)''',
                    (ticket_ids[1], 'SUP-' + suffix + '-B', user_ids[1], user_ids[1],
                     user_ids[1], user_ids[1]))
                rows = [
                    (message_ids[0], ticket_ids[0], 'CONSUMER', user_ids[0],
                     'PUBLIC', 'TEXT', '消费者首条消息', '2026-10-25 10:01:00'),
                    (message_ids[1], ticket_ids[0], 'ADMIN', base + 900,
                     'PUBLIC', 'TEXT', '客服首次回复', '2026-10-25 10:02:00'),
                    (message_ids[2], ticket_ids[0], 'ADMIN', base + 900,
                     'INTERNAL', 'TEXT', '内部备注不可见', '2026-10-25 10:03:00'),
                    (message_ids[3], ticket_ids[0], 'ADMIN', base + 900,
                     'PUBLIC', 'ATTACHMENT', '公开附件回复', '2026-10-25 10:04:00'),
                    (message_ids[4], ticket_ids[1], 'CONSUMER', user_ids[1],
                     'PUBLIC', 'TEXT', '他人消息', '2026-10-25 11:00:00')]
                cursor.executemany('''INSERT INTO customer_service_message(
                    id,ticket_id,sender_type,sender_id,visibility,message_type,
                    content,create_time) VALUES(%s,%s,%s,%s,%s,%s,%s,%s)''', rows)
                cursor.executemany('''INSERT INTO customer_service_attachment(
                    id,ticket_id,message_id,status,uploader_type,uploader_id,
                    object_key,bucket_name,original_filename,mime_type,byte_size,
                    bound_at) VALUES(%s,%s,%s,%s,'ADMIN',%s,%s,'private',%s,%s,%s,
                    '2026-10-25 10:04:00')''', [
                    (attachment_ids[0], ticket_ids[0], message_ids[3], 'BOUND',
                     base + 900, 'support/' + suffix + '/bound', 'proof.png',
                     'image/png', 321),
                    (attachment_ids[1], ticket_ids[0], message_ids[3], 'TEMPORARY',
                     base + 900, 'support/' + suffix + '/temporary', 'hidden.txt',
                     'text/plain', 12)])
                cursor.execute('''INSERT INTO customer_service_tag(
                    id,code,name,color,enabled) VALUES(%s,%s,'重点跟进','#ff0000',1)''',
                    (tag_id, 'VERIFY_' + suffix))
                cursor.execute('''INSERT INTO customer_service_ticket_tag(
                    id,ticket_id,tag_id,created_by_admin_id)
                    VALUES(%s,%s,%s,%s)''',
                    (relation_id, ticket_ids[0], tag_id, base + 900))
                cursor.execute('''INSERT INTO customer_service_read_cursor(
                    id,ticket_id,reader_type,reader_id,last_read_message_id)
                    VALUES(%s,%s,'CONSUMER',%s,%s)''',
                    (cursor_id, ticket_ids[0], user_ids[0], message_ids[1]))

            token = post('/v1/auth/password-sessions', {
                'phone': phone, 'password': 'Roamly123'})['data']['accessToken']

            def snapshot():
                with support.cursor() as cursor:
                    values = []
                    for table, column, ids in (
                        ('customer_service_ticket', 'id', ticket_ids),
                        ('customer_service_message', 'id', message_ids),
                        ('customer_service_attachment', 'id', attachment_ids),
                        ('customer_service_tag', 'id', [tag_id]),
                        ('customer_service_ticket_tag', 'id', [relation_id])):
                        placeholders = ','.join(['%s'] * len(ids))
                        cursor.execute(f'SELECT * FROM `{table}` WHERE `{column}` IN '
                                       f'({placeholders}) ORDER BY `{column}`', tuple(ids))
                        values.append(cursor.fetchall())
                    return tuple(values)

            before = snapshot()
            listing = request('GET',
                '/v1/users/me/customer-service/tickets?page=1&size=20', token)['data']
            if listing['total'] != 1 or len(listing['items']) != 1:
                raise AssertionError('Support consumer ownership filter differs')
            item = listing['items'][0]
            if item['id'] != str(ticket_ids[0]) or item['messages'] != [] \
                    or item['unreadCount'] != 1 or not item['slaBreached'] \
                    or [tag['id'] for tag in item['tags']] != [str(tag_id)]:
                raise AssertionError('Support ticket list projection differs')
            checks.append('owned stable list with unread tag SLA and no embedded messages')

            detail = request('GET',
                f'/v1/users/me/customer-service/tickets/{ticket_ids[0]}', token)['data']
            if [message['id'] for message in detail['messages']] != [
                    str(message_ids[0]), str(message_ids[1]), str(message_ids[3])]:
                raise AssertionError('Support public message ordering differs')
            if any(message['visibility'] != 'PUBLIC' for message in detail['messages']) \
                    or '内部备注不可见' in json.dumps(detail, ensure_ascii=False):
                raise AssertionError('Support internal message was exposed')
            attachments = detail['messages'][-1]['attachments']
            expected_path = (f'/v1/users/me/customer-service/tickets/{ticket_ids[0]}'
                             f'/attachments/{attachment_ids[0]}/content')
            if len(attachments) != 1 or attachments[0].get('contentPath') != expected_path \
                    or 'contentUrl' in attachments[0]:
                raise AssertionError('Support bound attachment contract differs')
            checks.append('detail exposes latest public messages and bound contentPath only')

            latest = request('GET',
                f'/v1/users/me/customer-service/tickets/{ticket_ids[0]}/messages?limit=20',
                token)['data']
            if [message['id'] for message in latest['items']] != [
                    str(message_ids[0]), str(message_ids[1]), str(message_ids[3])] \
                    or latest['oldestMessageId'] != str(message_ids[0]) \
                    or latest['newestMessageId'] != str(message_ids[3]) \
                    or latest['hasMore']:
                raise AssertionError('Support latest message cursor page differs')
            before_page = request('GET',
                f'/v1/users/me/customer-service/tickets/{ticket_ids[0]}/messages'
                f'?before_message_id={message_ids[3]}&limit=2', token)['data']
            if [message['id'] for message in before_page['items']] != [
                    str(message_ids[0]), str(message_ids[1])] \
                    or before_page['hasMore']:
                raise AssertionError('Support before cursor ordering differs')
            after_page = request('GET',
                f'/v1/users/me/customer-service/tickets/{ticket_ids[0]}/messages'
                f'?after_message_id={message_ids[0]}&limit=1', token)['data']
            if [message['id'] for message in after_page['items']] != [
                    str(message_ids[1])] or not after_page['hasMore']:
                raise AssertionError('Support after cursor pagination differs')
            empty_page = request('GET',
                f'/v1/users/me/customer-service/tickets/{ticket_ids[0]}/messages'
                f'?after_message_id={message_ids[3]}&limit=20', token)['data']
            if empty_page != {'items': [], 'oldestMessageId': None,
                              'newestMessageId': None, 'hasMore': False}:
                raise AssertionError('Support empty cursor page differs')
            with support.cursor() as cursor:
                cursor.execute('''SELECT COUNT(*),MAX(last_read_message_id)
                    FROM customer_service_read_cursor
                    WHERE ticket_id=%s AND reader_type='CONSUMER' AND reader_id=%s''',
                    (ticket_ids[0], user_ids[0]))
                count, newest = cursor.fetchone()
            if count != 1 or newest != message_ids[3]:
                raise AssertionError('Support read cursor did not advance monotonically')
            after_read = request('GET',
                '/v1/users/me/customer-service/tickets?page=1&size=20', token)['data']
            if after_read['items'][0]['unreadCount'] != 0:
                raise AssertionError('Support unread projection did not observe cursor advance')
            checks.append('latest before after empty cursor pages and monotonic read advance')

            conflict = request('GET',
                f'/v1/users/me/customer-service/tickets/{ticket_ids[0]}/messages'
                f'?before_message_id={message_ids[2]}&after_message_id={message_ids[0]}',
                token, 400)
            foreign_messages = request('GET',
                f'/v1/users/me/customer-service/tickets/{ticket_ids[1]}/messages',
                token, 404)
            invalid_cursor = request('GET',
                f'/v1/users/me/customer-service/tickets/{ticket_ids[0]}/messages'
                '?before_message_id=invalid', token, 400)
            invalid_limit = request('GET',
                f'/v1/users/me/customer-service/tickets/{ticket_ids[0]}/messages?limit=101',
                token, 400)
            request('GET',
                f'/v1/users/me/customer-service/tickets/{ticket_ids[0]}/messages',
                expected=401)
            if conflict.get('code') != 'MESSAGE_CURSOR_CONFLICT' \
                    or foreign_messages.get('code') != 'TICKET_NOT_FOUND' \
                    or invalid_cursor.get('code') != 'INVALID_ID' \
                    or invalid_limit.get('code') != 'VALIDATION_FAILED':
                raise AssertionError('Support message cursor errors differ')
            checks.append('message cursor conflict ownership validation and auth errors')

            for hidden_id in (ticket_ids[1], base + 999):
                hidden = request('GET',
                    f'/v1/users/me/customer-service/tickets/{hidden_id}', token, 404)
                if hidden.get('code') != 'TICKET_NOT_FOUND':
                    raise AssertionError('Support foreign or missing ticket was not hidden')
            invalid = request('GET',
                '/v1/users/me/customer-service/tickets/not-a-number', token, 400)
            page = request('GET',
                '/v1/users/me/customer-service/tickets?page=0&size=20', token, 400)
            size = request('GET',
                '/v1/users/me/customer-service/tickets?page=1&size=101', token, 400)
            request('GET', '/v1/users/me/customer-service/tickets', expected=401)
            if invalid.get('code') != 'INVALID_ID' \
                    or page.get('code') != 'VALIDATION_FAILED' \
                    or size.get('code') != 'VALIDATION_FAILED':
                raise AssertionError('Support validation or authentication errors differ')
            checks.append('ownership hiding string ID paging and authentication errors')

            capture(ssh, 'docker stop -t 20 roamly-cloud-identity-1')
            identity_stopped = True
            unavailable = request('GET',
                '/v1/users/me/customer-service/tickets', token, 503)
            if unavailable.get('code') != 'CONSUMER_AUTH_SERVICE_UNAVAILABLE':
                raise AssertionError('Support identity outage error differs')
            capture(ssh, 'docker start roamly-cloud-identity-1')
            identity_stopped = False
            wait_healthy(ssh, 'roamly-cloud-identity-1')
            recovered = request('GET',
                '/v1/users/me/customer-service/tickets?page=1&size=20', token)
            if recovered['data']['total'] != 1:
                raise AssertionError('Support query did not recover with identity')
            checks.append('identity outage fails closed and consumer query recovers')

            if snapshot() != before:
                raise AssertionError('Support read APIs changed business facts')
            checks.append(
                'consumer APIs leave ticket message attachment tag facts unchanged')

            with support.cursor() as cursor:
                cursor.executemany('''INSERT INTO customer_service_ticket(
                    id,ticket_no,type,status,priority,applicant_type,applicant_id,
                    related_user_id,user_id,subject,description,created_by_type,
                    created_by_id,assignee_admin_id,resolved_time,closed_time,
                    reopen_deadline,waiting_customer_since,last_message_time,
                    sla_deadline,sla_breached,version,create_time,update_time)
                    VALUES(%s,%s,'GENERAL',%s,'NORMAL','CONSUMER',%s,%s,%s,
                    %s,%s,'CONSUMER',%s,%s,%s,%s,%s,%s,
                    '2026-10-25 12:00:00','2037-01-01 00:00:00',0,%s,
                    '2026-10-25 12:00:00','2026-10-25 12:00:00')''', [
                    (lifecycle_ids[0], 'SUP-' + suffix + '-C', 'RESOLVED',
                     user_ids[0], user_ids[0], user_ids[0], '已解决无受理人',
                     '重开后应为OPEN', user_ids[0], None,
                     '2026-10-25 12:00:00', None, None, None, 2),
                    (lifecycle_ids[1], 'SUP-' + suffix + '-D', 'CLOSED',
                     user_ids[0], user_ids[0], user_ids[0], '已过期关闭工单',
                     '重开应被拒绝', user_ids[0], None,
                     '2026-10-20 12:00:00', '2026-10-20 12:00:00',
                     '2026-10-27 12:00:00', None, 4),
                    (lifecycle_ids[2], 'SUP-' + suffix + '-E', 'WAITING_CUSTOMER',
                     user_ids[0], user_ids[0], user_ids[0], '并发关闭工单',
                     '只能有一个成功者', user_ids[0], base + 901,
                     None, None, None, '2026-10-25 12:00:00', 0)])

            claimed = request('POST',
                f'/v1/users/me/customer-service/tickets/{ticket_ids[0]}/closure',
                token, 409)
            if claimed.get('code') != 'INVALID_TICKET_TRANSITION':
                raise AssertionError('Claimed ticket close transition error differs')
            for action in ('closure', 'reopening'):
                foreign = request('POST',
                    f'/v1/users/me/customer-service/tickets/{ticket_ids[1]}/{action}',
                    token, 404)
                if foreign.get('code') != 'TICKET_NOT_FOUND':
                    raise AssertionError('Lifecycle ownership hiding differs')

            with support.cursor() as cursor:
                cursor.execute('''UPDATE customer_service_ticket
                    SET status='WAITING_CUSTOMER',waiting_customer_since=
                        '2026-10-25 11:00:00',waiting_merchant_since=NULL,
                        resolved_time=NULL,closed_time=NULL,reopen_deadline=NULL,
                        version=3 WHERE id=%s''', (ticket_ids[0],))
            closed = request('POST',
                f'/v1/users/me/customer-service/tickets/{ticket_ids[0]}/closure',
                token)['data']
            if closed['status'] != 'CLOSED' or closed['closedTime'] is None \
                    or closed['waitingCustomerSince'] is not None:
                raise AssertionError('Consumer close projection differs')
            with support.cursor() as cursor:
                cursor.execute('''SELECT status,waiting_customer_since,
                    waiting_merchant_since,resolved_time,closed_time,reopen_deadline,
                    DATEDIFF(reopen_deadline,closed_time),version
                    FROM customer_service_ticket WHERE id=%s''', (ticket_ids[0],))
                closed_fact = cursor.fetchone()
            if closed_fact[:4] != ('CLOSED', None, None, None) \
                    or closed_fact[4] is None or closed_fact[5] is None \
                    or closed_fact[6] != 7 or closed_fact[7] != 4:
                raise AssertionError('Consumer close facts or seven-day window differ')
            repeated_close = request('POST',
                f'/v1/users/me/customer-service/tickets/{ticket_ids[0]}/closure',
                token, 409)
            if repeated_close.get('code') != 'INVALID_TICKET_TRANSITION':
                raise AssertionError('Repeated close state error differs')

            reopened = request('POST',
                f'/v1/users/me/customer-service/tickets/{ticket_ids[0]}/reopening',
                token)['data']
            if reopened['status'] != 'CLAIMED' or reopened['closedTime'] is not None \
                    or reopened['slaBreached']:
                raise AssertionError('Assigned ticket reopen projection differs')
            with support.cursor() as cursor:
                cursor.execute('''SELECT status,resolved_time,closed_time,reopen_deadline,
                    waiting_customer_since,waiting_merchant_since,
                    TIMESTAMPDIFF(SECOND,update_time,sla_deadline),sla_breached,version
                    FROM customer_service_ticket WHERE id=%s''', (ticket_ids[0],))
                reopened_fact = cursor.fetchone()
            if reopened_fact[:6] != ('CLAIMED', None, None, None, None, None) \
                    or reopened_fact[6:] != (14400, 0, 5):
                raise AssertionError('Assigned ticket reopen facts or SLA differ')
            repeated_reopen = request('POST',
                f'/v1/users/me/customer-service/tickets/{ticket_ids[0]}/reopening',
                token, 409)
            if repeated_reopen.get('code') != 'TICKET_NOT_REOPENABLE':
                raise AssertionError('Repeated reopen state error differs')
            checks.append('close and assigned reopen preserve state windows versions and SLA')

            open_ticket = request('POST',
                f'/v1/users/me/customer-service/tickets/{lifecycle_ids[0]}/reopening',
                token)['data']
            expired = request('POST',
                f'/v1/users/me/customer-service/tickets/{lifecycle_ids[1]}/reopening',
                token, 409)
            if open_ticket['status'] != 'OPEN' \
                    or expired.get('code') != 'TICKET_REOPEN_EXPIRED':
                raise AssertionError('Resolved or expired reopen behavior differs')
            with support.cursor() as cursor:
                cursor.execute('''SELECT status,resolved_time,version
                    FROM customer_service_ticket WHERE id=%s''', (lifecycle_ids[0],))
                open_fact = cursor.fetchone()
                cursor.execute('''SELECT status,reopen_deadline,version
                    FROM customer_service_ticket WHERE id=%s''', (lifecycle_ids[1],))
                expired_fact = cursor.fetchone()
            if open_fact != ('OPEN', None, 3) \
                    or expired_fact[0] != 'CLOSED' or expired_fact[1] is None \
                    or expired_fact[2] != 4:
                raise AssertionError('Resolved reopen or expired fact mutation differs')
            checks.append('resolved ticket reopens OPEN and expired CLOSED stays unchanged')

            concurrent_path = (f'/v1/users/me/customer-service/tickets/'
                               f'{lifecycle_ids[2]}/closure')
            with ThreadPoolExecutor(max_workers=2) as pool:
                outcomes = list(pool.map(
                    lambda unused: request_status('POST', concurrent_path, token),
                    range(2)))
            statuses = sorted(status for status, unused in outcomes)
            error_codes = [body.get('code') for status, body in outcomes
                           if status == 409 and isinstance(body, dict)]
            with support.cursor() as cursor:
                cursor.execute('''SELECT status,version,
                    DATEDIFF(reopen_deadline,closed_time)
                    FROM customer_service_ticket WHERE id=%s''', (lifecycle_ids[2],))
                concurrent_fact = cursor.fetchone()
            if statuses != [200, 409] or error_codes != ['INVALID_TICKET_TRANSITION'] \
                    or concurrent_fact != ('CLOSED', 1, 7):
                raise AssertionError('Concurrent close did not produce one committed winner')
            checks.append('concurrent close has one winner and one version increment')

            with support.cursor() as cursor:
                cursor.executemany('''INSERT INTO customer_service_attachment(
                    id,ticket_id,status,uploader_type,uploader_id,object_key,
                    bucket_name,original_filename,mime_type,byte_size,expires_at)
                    VALUES(%s,%s,'TEMPORARY','CONSUMER',%s,%s,'private',
                    %s,'image/png',%s,%s)''', [
                    (reply_attachment_ids[0], ticket_ids[0], user_ids[0],
                     'support/' + suffix + '/reply-ok', 'reply-ok.png', 111,
                     '2037-01-01 00:00:00'),
                    (reply_attachment_ids[1], lifecycle_ids[0], user_ids[0],
                     'support/' + suffix + '/reply-rollback', 'rollback.png', 222,
                     '2037-01-01 00:00:00'),
                    (reply_attachment_ids[2], lifecycle_ids[0], user_ids[0],
                     'support/' + suffix + '/reply-expired', 'expired.png', 333,
                     '2026-10-27 00:00:00')])
                cursor.execute('''UPDATE customer_service_ticket
                    SET status='WAITING_CUSTOMER',waiting_customer_since=
                        '2026-10-25 12:00:00' WHERE id=%s''', (ticket_ids[0],))

            reply_path = f'/v1/users/me/customer-service/tickets/{ticket_ids[0]}/messages'
            replied = request_body('POST', reply_path, {
                'content': '  消费者补充材料  ', 'messageType': 'ATTACHMENT',
                'attachmentIds': [str(reply_attachment_ids[0])]}, token)['data']
            if replied['status'] != 'CLAIMED' \
                    or replied['messages'][-1]['content'] != '消费者补充材料' \
                    or replied['messages'][-1]['messageType'] != 'ATTACHMENT' \
                    or [item['id'] for item in replied['messages'][-1]['attachments']] \
                    != [str(reply_attachment_ids[0])]:
                raise AssertionError('Consumer reply response or attachment differs')
            with support.cursor() as cursor:
                cursor.execute('''SELECT id,message_type,content FROM customer_service_message
                    WHERE ticket_id=%s AND sender_type='CONSUMER'
                      AND content='消费者补充材料' LIMIT 1''', (ticket_ids[0],))
                reply_message = cursor.fetchone()
                cursor.execute('''SELECT status,message_id,expires_at FROM
                    customer_service_attachment WHERE id=%s''',
                    (reply_attachment_ids[0],))
                reply_attachment = cursor.fetchone()
                cursor.execute('''SELECT status,waiting_customer_since,
                    waiting_merchant_since,version FROM customer_service_ticket
                    WHERE id=%s''', (ticket_ids[0],))
                reply_ticket = cursor.fetchone()
            if reply_message is None or reply_message[1:] != (
                    'ATTACHMENT', '消费者补充材料') \
                    or reply_attachment != ('BOUND', reply_message[0], None) \
                    or reply_ticket != ('CLAIMED', None, None, 6):
                raise AssertionError('Consumer reply committed facts differ')
            checks.append('reply atomically wakes claimed ticket and binds own attachment')

            rollback_path = (f'/v1/users/me/customer-service/tickets/'
                             f'{lifecycle_ids[0]}/messages')
            rollback = request_body('POST', rollback_path, {
                'content': '应整体回滚', 'messageType': 'ATTACHMENT',
                'attachmentIds': [str(reply_attachment_ids[1]),
                                  str(reply_attachment_ids[2])]}, token, 409)
            if rollback.get('code') != 'ATTACHMENT_BIND_CONFLICT':
                raise AssertionError('Attachment rollback conflict error differs')
            with support.cursor() as cursor:
                cursor.execute('''SELECT COUNT(*) FROM customer_service_message
                    WHERE ticket_id=%s AND content='应整体回滚' ''', (lifecycle_ids[0],))
                rollback_messages = cursor.fetchone()[0]
                cursor.execute('''SELECT status,message_id FROM customer_service_attachment
                    WHERE id=%s''', (reply_attachment_ids[1],))
                rollback_attachment = cursor.fetchone()
                cursor.execute('SELECT status,version FROM customer_service_ticket WHERE id=%s',
                               (lifecycle_ids[0],))
                rollback_ticket = cursor.fetchone()
            if rollback_messages != 0 or rollback_attachment != ('TEMPORARY', None) \
                    or rollback_ticket != ('OPEN', 3):
                raise AssertionError('Attachment conflict left partial reply facts')
            checks.append('attachment conflict rolls back message binding and ticket version')

            duplicate = request_body('POST', rollback_path, {
                'content': '重复附件', 'messageType': 'ATTACHMENT',
                'attachmentIds': [str(reply_attachment_ids[1]),
                                  str(reply_attachment_ids[1])]}, token, 400)
            invalid_type = request_body('POST', rollback_path, {
                'content': '非法类型', 'messageType': 'UNKNOWN'}, token, 400)
            blank = request_body('POST', rollback_path, {
                'content': ' ', 'messageType': 'TEXT'}, token, 400)
            closed_reply = request_body('POST',
                f'/v1/users/me/customer-service/tickets/{lifecycle_ids[1]}/messages',
                {'content': '关闭后回复'}, token, 409)
            foreign_reply = request_body('POST',
                f'/v1/users/me/customer-service/tickets/{ticket_ids[1]}/messages',
                {'content': '越权回复'}, token, 404)
            if duplicate.get('code') != 'DUPLICATE_ATTACHMENT' \
                    or invalid_type.get('code') != 'INVALID_MESSAGE_TYPE' \
                    or blank.get('code') != 'VALIDATION_FAILED' \
                    or closed_reply.get('code') != 'TICKET_CLOSED' \
                    or foreign_reply.get('code') != 'TICKET_NOT_FOUND':
                raise AssertionError('Consumer reply validation or state errors differ')

            with support.cursor() as cursor:
                cursor.execute('''UPDATE customer_service_ticket
                    SET status='WAITING_CUSTOMER',assignee_admin_id=NULL,
                        waiting_customer_since='2026-10-25 12:00:00'
                    WHERE id=%s''', (lifecycle_ids[0],))
            unclaimed = request_body('POST', rollback_path,
                {'content': '未认领回复'}, token, 409)
            if unclaimed.get('code') != 'TICKET_NOT_CLAIMED':
                raise AssertionError('Unclaimed waiting reply error differs')
            with support.cursor() as cursor:
                cursor.execute('''UPDATE customer_service_ticket SET status='OPEN',
                    waiting_customer_since=NULL WHERE id=%s''', (lifecycle_ids[0],))
            with ThreadPoolExecutor(max_workers=2) as pool:
                reply_outcomes = list(pool.map(
                    lambda index: request_body_status('POST', rollback_path,
                        {'content': f'并发回复{index}', 'messageType': 'TEXT'}, token),
                    range(2)))
            with support.cursor() as cursor:
                cursor.execute('''SELECT COUNT(*) FROM customer_service_message
                    WHERE ticket_id=%s AND content IN ('并发回复0','并发回复1')''',
                    (lifecycle_ids[0],))
                concurrent_replies = cursor.fetchone()[0]
                cursor.execute('SELECT status,version FROM customer_service_ticket WHERE id=%s',
                               (lifecycle_ids[0],))
                concurrent_reply_ticket = cursor.fetchone()
            if sorted(status for status, unused in reply_outcomes) != [200, 200] \
                    or concurrent_replies != 2 \
                    or concurrent_reply_ticket != ('OPEN', 5):
                raise AssertionError('Concurrent replies lost a message or version increment')
            checks.append('reply validation state gates and concurrent messages stay lossless')

            with urllib.request.urlopen(
                    f'http://127.0.0.1:{app_port}/v3/api-docs', timeout=20) as response:
                document = json.loads(response.read())
            paths = document.get('paths', {})
            expected_operations = {
                ('/v1/users/me/customer-service/tickets', 'post'):
                    'createCustomerServiceTicket',
                ('/v1/users/me/customer-service/tickets', 'get'):
                    'listMyCustomerServiceTickets',
                ('/v1/users/me/customer-service/tickets/{id}', 'get'):
                    'getMyCustomerServiceTicket',
                ('/v1/users/me/customer-service/tickets/{id}/messages', 'get'):
                    'listMyCustomerServiceMessages',
                ('/v1/users/me/customer-service/tickets/{id}/messages', 'post'):
                    'replyMyCustomerServiceTicket',
                ('/v1/users/me/customer-service/tickets/{id}/closure', 'post'):
                    'closeMyCustomerServiceTicket',
                ('/v1/users/me/customer-service/tickets/{id}/reopening', 'post'):
                    'reopenMyCustomerServiceTicket',
                ('/v1/merchant/customer-service/tickets', 'post'):
                    'createMerchantCustomerServiceTicket',
                ('/v1/merchant/customer-service/tickets', 'get'):
                    'listMerchantCustomerServiceTickets',
                ('/v1/merchant/customer-service/tickets/{id}', 'get'):
                    'getMerchantCustomerServiceTicket',
                ('/v1/merchant/customer-service/tickets/{id}/messages', 'get'):
                    'listMerchantCustomerServiceMessages',
                ('/v1/merchant/customer-service/tickets/{id}/messages', 'post'):
                    'replyMerchantCustomerServiceTicket'}
            actual = {(path, method): operation.get('operationId')
                      for path, value in paths.items()
                      for method, operation in value.items()
                      if method.lower() in {'get', 'post', 'put', 'delete', 'patch'}}
            if actual != expected_operations:
                raise AssertionError('Support deployed business OpenAPI surface differs')
            operation_ids = list(actual.values())
            if len(operation_ids) != len(set(operation_ids)):
                raise AssertionError('Support OpenAPI operation IDs are not unique')
            for path, method in expected_operations:
                operation = paths[path][method]
                if operation.get('security') != [{'BearerAuth': []}]:
                    raise AssertionError('Support applicant operation security differs')
                responses = set(operation.get('responses', {}))
                required = {'200', '400', '401', '503'}
                if '/{id}' in path:
                    required.add('404')
                if method == 'post':
                    required.add('409')
                if path.startswith('/v1/merchant/'):
                    required.add('403')
                    required.add('409')
                if not required <= responses:
                    raise AssertionError('Support documented response statuses differ')
            verify_refs(document)
            with urllib.request.urlopen(
                    f'http://127.0.0.1:{app_port}/doc.html', timeout=20) as response:
                if response.status != 200:
                    raise AssertionError('Support Knife4j is unavailable')
            try:
                urllib.request.urlopen(
                    f'http://127.0.0.1:{app_port}/swagger-ui.html', timeout=20)
            except urllib.error.HTTPError as error:
                if error.code != 404:
                    raise
            else:
                raise AssertionError('Support Swagger UI should remain disabled')
            checks.append('actual OpenAPI exact routes refs security errors and Knife4j only')

            with support.cursor() as cursor:
                cursor.execute('SELECT version,success FROM flyway_schema_history '
                               'ORDER BY installed_rank')
                versions = [str(row[0]) for row in cursor.fetchall() if row[1]]
                if versions != ['1', '2']:
                    raise AssertionError('Support Flyway history changed unexpectedly')
                try:
                    cursor.execute('SELECT COUNT(*) FROM roamly_identity.user')
                except pymysql.MySQLError as error:
                    if error.args[0] != 1142:
                        raise
                else:
                    raise AssertionError('Support account can read identity database')
            checks.append('support stays on V2 and cross-database identity read is denied')
        finally:
            if identity_stopped:
                capture(ssh, 'docker start roamly-cloud-identity-1')
                wait_healthy(ssh, 'roamly-cloud-identity-1')
            if token:
                try:
                    request('DELETE', '/v1/auth/session', token, expected=204)
                except Exception:
                    pass
            with support.cursor() as cursor:
                cursor.execute('DELETE FROM customer_service_read_cursor WHERE id=%s',
                               (cursor_id,))
                cursor.execute('DELETE FROM customer_service_ticket_tag WHERE id=%s',
                               (relation_id,))
                cursor.execute('DELETE FROM customer_service_tag WHERE id=%s', (tag_id,))
                all_tickets = [*ticket_ids, *lifecycle_ids]
                placeholders = ','.join(['%s'] * len(all_tickets))
                all_attachments = [*attachment_ids, *reply_attachment_ids]
                attachment_placeholders = ','.join(['%s'] * len(all_attachments))
                cursor.execute(
                    f'DELETE FROM customer_service_attachment WHERE id IN '
                    f'({attachment_placeholders})', tuple(all_attachments))
                cursor.execute(
                    f'DELETE FROM customer_service_message WHERE ticket_id IN '
                    f'({placeholders})', tuple(all_tickets))
                cursor.execute(
                    f'DELETE FROM customer_service_ticket WHERE id IN ({placeholders})',
                    tuple(all_tickets))
            with identity.cursor() as cursor:
                if user_ids:
                    placeholders = ','.join(['%s'] * len(user_ids))
                    cursor.execute(
                        f'DELETE FROM user WHERE id IN ({placeholders})', tuple(user_ids))
            support.close()
            identity.close()

    return {
        'checks': checks,
        'openApi': document,
        'fixtureRows': {
            'tickets': 5, 'messages': 8, 'attachments': 5,
            'tags': 1, 'ticketTags': 1, 'readCursors': 1,
            'identityUsers': 2},
        'flywayVersions': ['1', '2']
    }
