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
    suffix = secrets.randbelow(10**8)
    bound_id = 660000000000000000 + suffix
    ids = []
    with forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080) as platform_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_platform',
                password=environment['PLATFORM_DB_PASSWORD'], database='roamly_platform',
                charset='utf8mb4', autocommit=True) as database:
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
            missing = max(ids) + 900000000
            result = _send(base, content_key, 'content-post-media-v1', 'roamly-content',
                           [str(ids[1]), str(missing), str(ids[0])], 200)
            if [item['id'] for item in result] != [str(ids[1]), str(ids[0])]:
                raise AssertionError('Post-media summary order or missing-reference handling differs')
            if result[0] != {'id': str(ids[1]), 'path': f'/media/user/post/{bound_id}/b.png',
                             'mimeType': 'image/png', 'width': 321, 'height': 241}:
                raise AssertionError('Post-media minimum summary differs')
            duplicate = _send(base, content_key, 'content-post-media-v1', 'roamly-content',
                              [str(ids[0]), str(ids[0])], 400)
            if duplicate.get('code') != 'INVALID_ARGUMENT':
                raise AssertionError('Duplicate post-media ID error differs')
            invalid = _send(base, content_key, 'content-post-media-v1', 'roamly-content', ['0'], 400)
            if invalid.get('code') != 'VALIDATION_FAILED':
                raise AssertionError('Invalid post-media ID error differs')
            denied = _send(base, merchant_key, 'merchant-media-v2', 'roamly-merchant',
                           [str(ids[0])], 403)
            if denied.get('code') != 'SERVICE_SCOPE_DENIED':
                raise AssertionError('Cross-scope post-media request was not denied')
            unsigned = _send_unsigned(base, [str(ids[0])], 401)
            if unsigned.get('code') != 'INVALID_SERVICE_IDENTITY':
                raise AssertionError('Unsigned post-media request was not denied')
        finally:
            if ids:
                with database.cursor() as cursor:
                    placeholders = ','.join(['%s'] * len(ids))
                    cursor.execute(f'DELETE FROM media_asset WHERE id IN ({placeholders})', ids)
        if ids:
            with database.cursor() as cursor:
                placeholders = ','.join(['%s'] * len(ids))
                cursor.execute(f'SELECT COUNT(*) FROM media_asset WHERE id IN ({placeholders})', ids)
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
            'Gateway internal route isolation',
            'platform fixture cleanup',
        ],
        'temporaryCredentialsStored': False,
    }
