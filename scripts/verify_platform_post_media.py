"""Verify least-privilege post-media summaries against the private platform service."""
import base64
import hashlib
import json
import secrets
import time
import urllib.error
import urllib.request
import uuid

from cryptography.hazmat.primitives import serialization
import pymysql

from remote import HOST, REMOTE_ROOT
from service_request_trace import signed_trace_context
from vm_tunnel import container_ip, forward


PATH = '/internal/v1/post-media/summaries'
PREPARE = '/internal/v1/post-media/binding-preparations'
COMMIT = '/internal/v1/post-media/binding-commits'
ROLLBACK = '/internal/v1/post-media/binding-rollbacks'
SNAPSHOT = '/internal/v1/post-media/binding-snapshots'
TRACE = '00-22345678901234567890123456789012-2234567890123456-01'


def _encoded(value):
    raw = ('' if value is None else str(value)).encode()
    return base64.urlsafe_b64encode(raw).decode().rstrip('=')


def _token(private_key, key_id, caller, request_id, body):
    prefix = f'v1.{key_id}.{int(time.time())}.{uuid.uuid4()}'
    fields = ['roamly-service-request-v1', prefix, 'roamly-platform', caller, 'POST', PATH,
              None, request_id, signed_trace_context(TRACE), None, None, None,
              hashlib.sha256(body).hexdigest()]
    signature = private_key.sign('.'.join(_encoded(value) for value in fields).encode())
    return prefix + '.' + base64.urlsafe_b64encode(signature).decode().rstrip('=')


def _command_token(private_key, key_id, caller, request_id, path, body, idempotency_key):
    prefix = f'v1.{key_id}.{int(time.time())}.{uuid.uuid4()}'
    fields = ['roamly-service-request-v1', prefix, 'roamly-platform', caller, 'POST', path,
              None, request_id, signed_trace_context(TRACE), None, None, idempotency_key,
              hashlib.sha256(body).hexdigest()]
    signature = private_key.sign('.'.join(_encoded(value) for value in fields).encode())
    return prefix + '.' + base64.urlsafe_b64encode(signature).decode().rstrip('=')


def _send(base, private_key, key_id, caller, media_ids, expected):
    body = json.dumps({'mediaIds': media_ids}, separators=(',', ':')).encode()
    request_id = str(uuid.uuid4())
    headers = {
        'Content-Type': 'application/json',
        'X-Roamly-Caller': caller,
        'X-Roamly-Request-Id': request_id,
        'traceparent': TRACE,
        'X-Roamly-Service-Token': _token(private_key, key_id, caller, request_id, body),
    }
    try:
        response = urllib.request.urlopen(
            urllib.request.Request(base + PATH, data=body, headers=headers, method='POST'), timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        if response.status != expected:
            raise AssertionError(f'Post-media query expected {expected}, got {response.status}')
        return json.loads(raw) if raw else None


def _send_unsigned(base, media_ids, expected):
    body = json.dumps({'mediaIds': media_ids}, separators=(',', ':')).encode()
    request = urllib.request.Request(base + PATH, data=body,
        headers={'Content-Type': 'application/json'}, method='POST')
    try:
        response = urllib.request.urlopen(request, timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        if response.status != expected:
            raise AssertionError(f'Unsigned post-media query expected {expected}, got {response.status}')
        return json.loads(raw) if raw else None


def _command(base, private_key, key_id, caller, path, value, expected, key=None):
    body = json.dumps(value, separators=(',', ':')).encode()
    request_id = str(uuid.uuid4())
    headers = {'Content-Type': 'application/json', 'X-Roamly-Caller': caller,
               'X-Roamly-Request-Id': request_id, 'traceparent': TRACE}
    if key is not None:
        headers['Idempotency-Key'] = key
    headers['X-Roamly-Service-Token'] = _command_token(
        private_key, key_id, caller, request_id, path, body, key)
    try:
        response = urllib.request.urlopen(
            urllib.request.Request(base + path, data=body, headers=headers, method='POST'), timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        if response.status != expected:
            try:
                error_code = json.loads(raw).get('code')
            except (json.JSONDecodeError, AttributeError):
                error_code = None
            suffix = f' ({error_code})' if error_code else ''
            raise AssertionError(
                f'Post-media command {path} expected {expected}, got {response.status}{suffix}')
        return json.loads(raw) if raw else None


def _credentials(sftp, path):
    with sftp.open(path) as stream:
        value = json.loads(stream.read())
    return serialization.load_der_private_key(base64.b64decode(value['privateKey']), password=None)


def verify_post_media(ssh, credentials_path, other_credentials_path):
    with ssh.open_sftp() as sftp:
        content_key = _credentials(sftp, credentials_path)
        merchant_key = _credentials(sftp, other_credentials_path)
        with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
            environment = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    suffix = secrets.randbelow(10**12)
    bound_id = 660000000000000000 + suffix
    ids = []
    temporary_ids = []
    with forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080) as platform_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_platform',
                password=environment['PLATFORM_DB_PASSWORD'], database='roamly_platform',
                charset='utf8mb4', autocommit=True,
                init_command="SET time_zone = '+08:00'") as database:
        base = f'http://127.0.0.1:{platform_port}'
        try:
            with database.cursor() as cursor:
                for index, name in enumerate(('a', 'b')):
                    cursor.execute("""
                        INSERT INTO media_asset(owner_user_id,storage_path,mime_type,file_size,
                                                width,height,status,bound_type,bound_id)
                        VALUES(%s,%s,'image/png',12,%s,%s,1,1,%s)
                        """, (bound_id, f'/media/user/post/{bound_id}/{name}.png',
                              320 + index, 240 + index, bound_id))
                    ids.append(cursor.lastrowid)
                for name in ('temporary-a', 'temporary-b'):
                    cursor.execute("""
                        INSERT INTO media_asset(owner_user_id,storage_path,mime_type,file_size,
                                                width,height,status,expire_time)
                        VALUES(%s,%s,'image/png',12,320,240,0,DATE_ADD(NOW(6),INTERVAL 1 HOUR))
                        """, (bound_id, f'/media/user/post/{bound_id}/{name}.png'))
                    temporary_ids.append(cursor.lastrowid)
            missing = max(ids) + 900000000
            result = _send(base, content_key, 'content-post-media-v2', 'roamly-content',
                           [str(ids[1]), str(missing), str(ids[0])], 200)
            if [item['id'] for item in result] != [str(ids[1]), str(ids[0])]:
                raise AssertionError('Post-media summary order or missing-reference handling differs')
            if result[0] != {'id': str(ids[1]), 'path': f'/media/user/post/{bound_id}/b.png',
                             'mimeType': 'image/png', 'width': 321, 'height': 241}:
                raise AssertionError('Post-media minimum summary differs')
            duplicate = _send(base, content_key, 'content-post-media-v2', 'roamly-content',
                              [str(ids[0]), str(ids[0])], 400)
            if duplicate.get('code') != 'INVALID_ARGUMENT':
                raise AssertionError('Duplicate post-media ID error differs')
            invalid = _send(base, content_key, 'content-post-media-v2', 'roamly-content', ['0'], 400)
            if invalid.get('code') != 'VALIDATION_FAILED':
                raise AssertionError('Invalid post-media ID error differs')
            denied = _send(base, merchant_key, 'merchant-media-v2', 'roamly-merchant',
                           [str(ids[0])], 403)
            if denied.get('code') != 'SERVICE_SCOPE_DENIED':
                raise AssertionError('Cross-scope post-media request was not denied')
            unsigned = _send_unsigned(base, [str(ids[0])], 401)
            if unsigned.get('code') != 'INVALID_SERVICE_IDENTITY':
                raise AssertionError('Unsigned post-media request was not denied')

            post_id = bound_id + 1
            first_operation = 'post-rollback-' + str(uuid.uuid4())
            prepared = _command(base, content_key, 'content-post-media-v2', 'roamly-content', PREPARE,
                                {'postId': str(post_id), 'ownerUserId': str(bound_id),
                                 'mediaIds': [str(temporary_ids[0])], 'operationId': first_operation},
                                200, 'prepare-' + str(uuid.uuid4()))
            if prepared['state'] != 'PREPARED':
                raise AssertionError('Post-media preparation state differs')
            rolled_back = _command(base, content_key, 'content-post-media-v2', 'roamly-content', ROLLBACK,
                                   {'postId': str(post_id), 'operationId': first_operation},
                                   200, 'rollback-' + str(uuid.uuid4()))
            if rolled_back['state'] != 'ROLLED_BACK':
                raise AssertionError('Post-media rollback state differs')

            second_operation = 'post-commit-' + str(uuid.uuid4())
            second_prepare_key = 'prepare-' + str(uuid.uuid4())
            second_body = {'postId': str(post_id), 'ownerUserId': str(bound_id),
                           'mediaIds': [str(temporary_ids[0])], 'operationId': second_operation}
            second_prepared = _command(base, content_key, 'content-post-media-v2', 'roamly-content',
                                       PREPARE, second_body, 200, second_prepare_key)
            if _command(base, content_key, 'content-post-media-v2', 'roamly-content', PREPARE,
                        second_body, 200, second_prepare_key) != second_prepared:
                raise AssertionError('Post-media preparation is not idempotent')
            conflicting = dict(second_body, mediaIds=[str(temporary_ids[1])])
            if _command(base, content_key, 'content-post-media-v2', 'roamly-content', PREPARE,
                        conflicting, 409, second_prepare_key).get('code') != 'IDEMPOTENCY_KEY_REUSED':
                raise AssertionError('Post-media command fingerprint conflict differs')
            committed = _command(base, content_key, 'content-post-media-v2', 'roamly-content', COMMIT,
                                 {'postId': str(post_id), 'operationId': second_operation},
                                 200, 'commit-' + str(uuid.uuid4()))
            snapshot = _command(base, content_key, 'content-post-media-v2', 'roamly-content', SNAPSHOT,
                                {'postId': str(post_id), 'operationId': second_operation}, 200)
            if committed['state'] != 'COMMITTED' or snapshot != committed:
                raise AssertionError('Post-media commit or authoritative snapshot differs')
            with database.cursor() as cursor:
                cursor.execute('SELECT status,bound_type,bound_id FROM media_asset WHERE id=%s',
                               (temporary_ids[0],))
                if cursor.fetchone() != (1, 1, post_id):
                    raise AssertionError('Committed post-media ownership differs')
                cursor.execute('SELECT status,bound_type,bound_id FROM media_asset WHERE id=%s',
                               (temporary_ids[1],))
                if cursor.fetchone() != (0, None, None):
                    raise AssertionError('Conflicting post-media request changed another asset')
            denied_command = _command(base, merchant_key, 'merchant-media-v2', 'roamly-merchant', SNAPSHOT,
                                      {'postId': str(post_id), 'operationId': second_operation}, 403)
            if denied_command.get('code') != 'SERVICE_SCOPE_DENIED':
                raise AssertionError('Cross-scope post-media command was not denied')
        finally:
            all_ids = ids + temporary_ids
            if all_ids:
                with database.cursor() as cursor:
                    cursor.execute('DELETE FROM media_post_binding_state WHERE post_id=%s', (bound_id + 1,))
                    cursor.execute("""
                        DELETE FROM command_deduplication
                        WHERE caller_service='roamly-content' AND command_type LIKE %s
                          AND JSON_UNQUOTE(JSON_EXTRACT(response_json,'$.postId'))=%s
                        """, ('MEDIA_POST_%', str(bound_id + 1)))
                    placeholders = ','.join(['%s'] * len(all_ids))
                    cursor.execute(f'DELETE FROM media_asset WHERE id IN ({placeholders})', all_ids)
        if ids or temporary_ids:
            with database.cursor() as cursor:
                all_ids = ids + temporary_ids
                placeholders = ','.join(['%s'] * len(all_ids))
                cursor.execute(f'SELECT COUNT(*) FROM media_asset WHERE id IN ({placeholders})', all_ids)
                if cursor.fetchone()[0] != 0:
                    raise AssertionError('Post-media verification fixtures were not cleaned')

    for url in (f'http://{HOST}:18080{PATH}', f'http://{HOST}:18080/api{PATH}'):
        try:
            response = urllib.request.urlopen(
                urllib.request.Request(url, data=b'{}', headers={'Content-Type': 'application/json'},
                                       method='POST'), timeout=20)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            response.read()
            if response.status != 404:
                raise AssertionError('Gateway exposed internal post-media summaries')
    return {
        'checks': [
            'dedicated content service identity',
            'requested order and missing reference skip',
            'minimum string-ID media summary',
            'invalid and duplicate ID validation',
            'unsigned request denied',
            'cross-scope caller denied',
            'prepare, rollback, commit and authoritative snapshot',
            'command idempotency and fingerprint conflict',
            'post-bound ownership and unaffected conflict target',
            'Gateway internal route isolation',
            'platform fixture cleanup',
        ],
        'temporaryCredentialsStored': False,
    }
