"""Verify consumer and merchant support attachments through the real Gateway."""
import base64
import json
import secrets
import time
import urllib.error
import urllib.request

import pymysql

from remote import HOST, REMOTE_ROOT
from verify_support_consumer_read import PASSWORD_HASH, capture, post, verify_refs, wait_healthy
from verify_support_media import _png
from vm_tunnel import container_ip, forward


def _call(method, path, token, expected, body=None, content_type=None):
    headers = {'Authorization': 'Bearer ' + token}
    if content_type:
        headers['Content-Type'] = content_type
    value = urllib.request.Request(
        f'http://{HOST}:18080/api{path}', data=body, headers=headers, method=method)
    try:
        response = urllib.request.urlopen(value, timeout=35)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        if response.status != expected:
            code = None
            try:
                code = json.loads(raw).get('code')
            except (json.JSONDecodeError, AttributeError):
                pass
            raise AssertionError(
                f'{method} {path}: expected {expected}, got {response.status} ({code})')
        return raw, dict(response.headers)


def _multipart(filename, content_type, content):
    boundary = '----RoamlyAttachment' + secrets.token_hex(12)
    body = (f'--{boundary}\r\nContent-Disposition: form-data; name="file"; '
            f'filename="{filename}"\r\nContent-Type: {content_type}\r\n\r\n').encode()
    body += content + f'\r\n--{boundary}--\r\n'.encode()
    return body, 'multipart/form-data; boundary=' + boundary


def _upload(path, token, filename, content_type, content, expected=200):
    body, media_type = _multipart(filename, content_type, content)
    raw, _ = _call('POST', path, token, expected, body, media_type)
    return json.loads(raw) if raw else None


def verify(ssh, document):
    """Exercise object, metadata, visibility, outage and cleanup invariants."""
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    base = 9_880_000_000 + int(suffix) * 20
    ticket_ids = [base + 1, base + 2, base + 3]
    shop_id = base + 10
    account_id = base + 11
    consumer_phones = ['137' + suffix, '138' + suffix]
    merchant_phone = '139' + suffix
    user_ids = []
    tokens = []
    merchant_token = None
    attachment_ids = []
    platform_stopped = False
    checks = []
    image = _png()

    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                    if '=' in line)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True,
                    charset='utf8mb4')
        identity = pymysql.connect(**args, user='roamly_identity',
            password=core['IDENTITY_DB_PASSWORD'], database='roamly_identity')
        merchant = pymysql.connect(**args, user='roamly_merchant',
            password=core['MERCHANT_DB_PASSWORD'], database='roamly_merchant')
        support = pymysql.connect(**args, user='roamly_support',
            password=core['SUPPORT_DB_PASSWORD'], database='roamly_support')
        try:
            with identity.cursor() as cursor:
                for index, phone in enumerate(consumer_phones):
                    cursor.execute("INSERT INTO user(phone,password_hash,nick_name,icon) "
                                   "VALUES(%s,%s,%s,'')",
                                   (phone, PASSWORD_HASH, '附件验收' + str(index)))
                    user_ids.append(cursor.lastrowid)
            for phone in consumer_phones:
                tokens.append(post('/v1/auth/password-sessions', {
                    'phone': phone, 'password': 'Roamly123'})['data']['accessToken'])

            with merchant.cursor() as cursor:
                cursor.execute('''INSERT INTO shop(
                    id,name,type_id,address,x,y,sold,comments,score,status,
                    source_application_id,business_hours_json,activated_at,version)
                    VALUES(%s,%s,1,'附件验收路1号',120.1,30.2,0,0,50,'ACTIVE',
                    %s,'{}',NOW(),0)''',
                    (shop_id, '客服附件验收店' + suffix, shop_id))
                cursor.execute('''INSERT INTO merchant_account(
                    id,phone,password_hash,nickname,role,status,shop_id,version)
                    VALUES(%s,%s,%s,%s,'TENANT','ACTIVE',%s,0)''',
                    (account_id, merchant_phone, PASSWORD_HASH, '附件验收商户', shop_id))
            merchant_token = post('/v1/merchant/auth/password-sessions', {
                'phone': merchant_phone, 'password': 'Roamly123'})['data']['accessToken']

            with support.cursor() as cursor:
                cursor.executemany('''INSERT INTO customer_service_ticket(
                    id,ticket_no,type,status,priority,applicant_type,applicant_id,
                    related_user_id,user_id,related_shop_id,shop_id,subject,description,
                    created_by_type,created_by_id,sla_deadline,version)
                    VALUES(%s,%s,'GENERAL','OPEN','NORMAL',%s,%s,%s,%s,%s,%s,
                    '附件验收','附件公开接口验收',%s,%s,'2037-10-28 12:00:00',0)''', [
                    (ticket_ids[0], 'ASUP-' + suffix + '-A', 'CONSUMER', user_ids[0],
                     user_ids[0], user_ids[0], None, None, 'CONSUMER', user_ids[0]),
                    (ticket_ids[1], 'ASUP-' + suffix + '-B', 'CONSUMER', user_ids[1],
                     user_ids[1], user_ids[1], None, None, 'CONSUMER', user_ids[1]),
                    (ticket_ids[2], 'ASUP-' + suffix + '-M', 'MERCHANT', account_id,
                     None, None, shop_id, shop_id, 'MERCHANT', account_id)])

            consumer_path = (f'/v1/users/me/customer-service/tickets/'
                             f'{ticket_ids[0]}/attachments')
            uploaded = _upload(consumer_path, tokens[0], '../evidence.png',
                               'image/png', image)['data']
            consumer_attachment = int(uploaded['id'])
            attachment_ids.append(consumer_attachment)
            if uploaded['status'] != 'TEMPORARY' or uploaded['byteSize'] != len(image) \
                    or uploaded['originalFilename'] != 'evidence.png':
                raise AssertionError('Consumer upload response differs')
            with support.cursor() as cursor:
                cursor.execute('''SELECT ticket_id,status,uploader_type,uploader_id,
                    object_key,bucket_name,mime_type,byte_size,
                    TIMESTAMPDIFF(HOUR,NOW(),expires_at) FROM customer_service_attachment
                    WHERE id=%s''', (consumer_attachment,))
                fact = cursor.fetchone()
            expected_prefix = f'customer-service/{ticket_ids[0]}/'
            if fact[:4] != (ticket_ids[0], 'TEMPORARY', 'CONSUMER', user_ids[0]) \
                    or fact[5:8] != ('roamly-business', 'image/png', len(image)) \
                    or not fact[4].startswith(expected_prefix) \
                    or fact[8] not in (23, 24):
                safe_fact = {
                    'ticketMatches': fact[0] == ticket_ids[0],
                    'status': fact[1], 'uploaderType': fact[2],
                    'uploaderMatches': fact[3] == user_ids[0],
                    'objectPrefixMatches': fact[4].startswith(expected_prefix),
                    'bucket': fact[5], 'mimeType': fact[6],
                    'byteSize': fact[7], 'expectedByteSize': len(image),
                    'expiryHours': fact[8]}
                raise AssertionError(
                    'Consumer temporary metadata differs: '
                    + json.dumps(safe_fact, ensure_ascii=False, sort_keys=True))
            checks.append('consumer upload writes private object and 24h temporary metadata')

            content_path = consumer_path + f'/{consumer_attachment}/content'
            raw, headers = _call('GET', content_path, tokens[0], 200)
            if raw != image or not headers.get('Content-Type', '').startswith('image/png') \
                    or 'no-store' not in headers.get('Cache-Control', '').lower() \
                    or 'inline' not in headers.get('Content-Disposition', '').lower():
                raise AssertionError('Consumer attachment content response differs')
            foreign = (f'/v1/users/me/customer-service/tickets/{ticket_ids[0]}'
                       f'/attachments/{consumer_attachment}/content')
            raw, _ = _call('GET', foreign, tokens[1], 404)
            if json.loads(raw).get('code') != 'TICKET_NOT_FOUND':
                raise AssertionError('Foreign consumer attachment was not hidden')
            checks.append('private bytes headers and consumer ownership isolation verified')

            with support.cursor() as cursor:
                message_id = base + 101
                cursor.execute('''INSERT INTO customer_service_message(
                    id,ticket_id,sender_type,sender_id,visibility,message_type,content)
                    VALUES(%s,%s,'CONSUMER',%s,'PUBLIC','ATTACHMENT','公开凭证')''',
                    (message_id, ticket_ids[0], user_ids[0]))
                cursor.execute('''UPDATE customer_service_attachment SET status='BOUND',
                    message_id=%s,bound_at=NOW() WHERE id=%s''',
                    (message_id, consumer_attachment))
            _call('GET', content_path, tokens[0], 200)
            raw, _ = _call('DELETE', consumer_path + f'/{consumer_attachment}',
                           tokens[0], 409)
            if json.loads(raw).get('code') != 'ATTACHMENT_NOT_TEMPORARY':
                raise AssertionError('Bound consumer attachment delete gate differs')
            checks.append('public bound attachment remains readable and cannot be deleted')

            disposable = _upload(consumer_path, tokens[0], 'delete.png',
                                 'image/png', image)['data']
            disposable_id = int(disposable['id'])
            attachment_ids.append(disposable_id)
            _call('DELETE', consumer_path + f'/{disposable_id}', tokens[0], 204)
            with support.cursor() as cursor:
                cursor.execute('SELECT status,deleted_at IS NOT NULL FROM '
                               'customer_service_attachment WHERE id=%s', (disposable_id,))
                deleted = cursor.fetchone()
            if deleted != ('DELETED', 1):
                raise AssertionError('Temporary attachment deletion metadata differs')
            _call('GET', consumer_path + f'/{disposable_id}/content', tokens[0], 404)
            checks.append('temporary delete commits DELETED state and hides object content')

            merchant_path = (f'/v1/merchant/customer-service/tickets/'
                             f'{ticket_ids[2]}/attachments')
            merchant_upload = _upload(merchant_path, merchant_token, 'merchant.png',
                                      'image/png', image)['data']
            merchant_attachment = int(merchant_upload['id'])
            attachment_ids.append(merchant_attachment)
            _call('GET', merchant_path + f'/{merchant_attachment}/content',
                  merchant_token, 200)
            with support.cursor() as cursor:
                message_id = base + 102
                cursor.execute('''INSERT INTO customer_service_message(
                    id,ticket_id,sender_type,sender_id,visibility,message_type,content)
                    VALUES(%s,%s,'ADMIN',%s,'INTERNAL','ATTACHMENT','内部凭证')''',
                    (message_id, ticket_ids[2], base + 900))
                cursor.execute('''UPDATE customer_service_attachment SET status='BOUND',
                    message_id=%s,bound_at=NOW() WHERE id=%s''',
                    (message_id, merchant_attachment))
            raw, _ = _call('GET', merchant_path + f'/{merchant_attachment}/content',
                           merchant_token, 404)
            if json.loads(raw).get('code') != 'ATTACHMENT_NOT_FOUND':
                raise AssertionError('Internal message attachment was not hidden')
            checks.append('merchant attachment works and INTERNAL binding stays hidden')

            before = None
            with support.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM customer_service_attachment '
                               'WHERE ticket_id=%s', (ticket_ids[0],))
                before = cursor.fetchone()[0]
            capture(ssh, 'docker stop roamly-cloud-platform-1')
            platform_stopped = True
            failed = _upload(consumer_path, tokens[0], 'outage.png',
                             'image/png', image, 503)
            if failed.get('code') != 'OBJECT_STORAGE_UNAVAILABLE':
                raise AssertionError('Platform outage error differs')
            with support.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM customer_service_attachment '
                               'WHERE ticket_id=%s', (ticket_ids[0],))
                if cursor.fetchone()[0] != before:
                    raise AssertionError('Platform outage left attachment metadata')
            capture(ssh, 'docker start roamly-cloud-platform-1')
            wait_healthy(ssh, 'roamly-cloud-platform-1')
            platform_stopped = False
            _call('GET', content_path, tokens[0], 200)
            checks.append('platform outage returns stable 503 without metadata and recovers')

            invalid_before = None
            with support.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM customer_service_attachment')
                invalid_before = cursor.fetchone()[0]
            invalid = _upload(consumer_path, tokens[0], 'fake.png',
                              'image/png', b'not-an-image', 400)
            if not invalid.get('code', '').startswith('BUSINESS_MEDIA_'):
                raise AssertionError('Invalid image error differs')
            with support.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM customer_service_attachment')
                if cursor.fetchone()[0] != invalid_before:
                    raise AssertionError('Invalid image left attachment metadata')
                cursor.execute('SELECT version,success FROM flyway_schema_history '
                               'ORDER BY installed_rank')
                versions = [str(row[0]) for row in cursor.fetchall() if row[1]]
                if versions != ['1', '2']:
                    raise AssertionError('Support Flyway history changed')
                try:
                    cursor.execute('SELECT COUNT(*) FROM roamly_merchant.merchant_account')
                except pymysql.MySQLError as error:
                    if error.args[0] != 1142:
                        raise
                else:
                    raise AssertionError('Support account crossed into merchant database')
            checks.append('invalid image leaves no metadata; V2 and cross-database denial hold')

            expected = {
                consumer_path.replace(str(ticket_ids[0]), '{ticketId}'):
                    ('post', 'uploadMyCustomerServiceAttachment'),
                (consumer_path + '/{attachmentId}/content').replace(
                    str(ticket_ids[0]), '{ticketId}'):
                    ('get', 'getMyCustomerServiceAttachmentContent'),
                (consumer_path + '/{attachmentId}').replace(
                    str(ticket_ids[0]), '{ticketId}'):
                    ('delete', 'deleteMyCustomerServiceAttachment'),
                merchant_path.replace(str(ticket_ids[2]), '{ticketId}'):
                    ('post', 'uploadMerchantCustomerServiceAttachment'),
                (merchant_path + '/{attachmentId}/content').replace(
                    str(ticket_ids[2]), '{ticketId}'):
                    ('get', 'getMerchantCustomerServiceAttachmentContent'),
                (merchant_path + '/{attachmentId}').replace(
                    str(ticket_ids[2]), '{ticketId}'):
                    ('delete', 'deleteMerchantCustomerServiceAttachment')}
            for path, (method, operation) in expected.items():
                value = document.get('paths', {}).get(path, {}).get(method, {})
                if value.get('operationId') != operation \
                        or value.get('security') != [{'BearerAuth': []}]:
                    raise AssertionError('Support attachment OpenAPI operation differs')
                required = {'200', '400', '401', '404', '503'}
                if method == 'delete':
                    required = {'204', '400', '401', '404', '409', '503'}
                if method == 'post':
                    required.add('413')
                if not required <= set(value.get('responses', {})):
                    raise AssertionError('Support attachment OpenAPI errors differ')
            verify_refs(document)
            checks.append('deployed OpenAPI six routes security errors and refs verified')
        finally:
            if platform_stopped:
                try:
                    capture(ssh, 'docker start roamly-cloud-platform-1')
                    wait_healthy(ssh, 'roamly-cloud-platform-1')
                except Exception:
                    pass
            try:
                with support.cursor() as cursor:
                    for attachment_id, ticket_id, token, path in (
                            (attachment_ids[0] if len(attachment_ids) > 0 else None,
                             ticket_ids[0], tokens[0] if tokens else None,
                             f'/v1/users/me/customer-service/tickets/{ticket_ids[0]}/attachments'),
                            (attachment_ids[2] if len(attachment_ids) > 2 else None,
                             ticket_ids[2], merchant_token,
                             f'/v1/merchant/customer-service/tickets/{ticket_ids[2]}/attachments')):
                        if attachment_id and token:
                            cursor.execute('''UPDATE customer_service_attachment SET
                                status='TEMPORARY',message_id=NULL,bound_at=NULL
                                WHERE id=%s''', (attachment_id,))
                            try:
                                _call('DELETE', path + f'/{attachment_id}', token, 204)
                            except Exception:
                                pass
                    cursor.execute('DELETE FROM customer_service_attachment WHERE ticket_id IN '
                                   '(%s,%s,%s)', tuple(ticket_ids))
                    cursor.execute('DELETE FROM customer_service_message WHERE ticket_id IN '
                                   '(%s,%s,%s)', tuple(ticket_ids))
                    cursor.execute('DELETE FROM customer_service_ticket WHERE id IN '
                                   '(%s,%s,%s)', tuple(ticket_ids))
                with identity.cursor() as cursor:
                    if user_ids:
                        cursor.execute('DELETE FROM user WHERE id IN (%s,%s)', tuple(user_ids))
                with merchant.cursor() as cursor:
                    cursor.execute('DELETE FROM merchant_account WHERE id=%s', (account_id,))
                    cursor.execute('DELETE FROM shop WHERE id=%s', (shop_id,))
            finally:
                identity.close()
                merchant.close()
                support.close()

    return {'checks': checks, 'fixtureRows': {
        'identityUsers': 0, 'merchantAccounts': 0, 'shops': 0,
        'tickets': 0, 'messages': 0, 'attachments': 0},
        'flywayVersions': ['1', '2']}
