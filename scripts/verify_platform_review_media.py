"""Verify consumer review-media upload and recoverable internal binding on the test VM."""
import base64
import hashlib
import json
from pathlib import Path
import re
import secrets
import shlex
import time
import urllib.error
import urllib.request
import uuid

from cryptography.hazmat.primitives import serialization
import pymysql

from business_media_scenarios import _multipart, _png
from remote import HOST, REMOTE_ROOT
from service_request_trace import signed_trace_context
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
TRACE = '00-12345678901234567890123456789012-1234567890123456-01'
PREPARE = '/internal/v1/review-media/binding-preparations'
COMMIT = '/internal/v1/review-media/binding-commits'
ROLLBACK = '/internal/v1/review-media/binding-rollbacks'
SNAPSHOT = '/internal/v1/review-media/binding-snapshots'


def _request(method, url, expected, body=None, headers=None):
    request = urllib.request.Request(url, data=body, headers=headers or {}, method=method)
    try:
        response = urllib.request.urlopen(request, timeout=30)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        status = response.status
        response_headers = {key.lower(): value for key, value in response.headers.items()}
    if status != expected:
        raise AssertionError(f'{method} {url}: expected {expected}, got {status}')
    value = json.loads(raw) if raw and response_headers.get('content-type', '').startswith('application/json') else raw
    return value, response_headers


def _register(base):
    phone = '136' + f'{secrets.randbelow(100_000_000):08d}'
    raw = json.dumps({'phone': phone, 'scene': 'REGISTRATION'}).encode()
    _request('POST', base + '/v1/auth/sms-codes', 204, raw, {'Content-Type': 'application/json'})
    raw = json.dumps({'phone': phone, 'code': '123456', 'password': 'Review123',
                      'confirmPassword': 'Review123'}).encode()
    session, _ = _request('POST', base + '/v1/auth/registrations', 200, raw,
                          {'Content-Type': 'application/json'})
    token = session['data']['accessToken']
    me, _ = _request('GET', base + '/v1/users/me', 200, headers={'Authorization': 'Bearer ' + token})
    return token, me['data']['id']


def _upload(base, token, expected=201, purpose='SHOP_REVIEW', content=None, content_type='image/png'):
    body, media_type = _multipart({'purpose': purpose}, 'review.png', content_type,
                                  content if content is not None else _png(2, 1))
    return _request('POST', base + '/v1/media/images', expected, body,
                    {'Authorization': 'Bearer ' + token, 'Content-Type': media_type})[0]


def _encoded(value):
    return base64.urlsafe_b64encode(('' if value is None else str(value)).encode()).decode().rstrip('=')


def _signed_headers(private_key, key_id, caller, method, path, body, idempotency_key=None,
                    authorization=None, xid=None):
    request_id = str(uuid.uuid4())
    prefix = f'v1.{key_id}.{int(time.time())}.{uuid.uuid4()}'
    fields = ['roamly-service-request-v1', prefix, 'roamly-platform', caller, method, path,
              None, request_id, signed_trace_context(TRACE), authorization, xid, idempotency_key,
              hashlib.sha256(body).hexdigest()]
    signature = private_key.sign('.'.join(_encoded(value) for value in fields).encode())
    headers = {'Content-Type': 'application/json', 'X-Roamly-Caller': caller,
               'X-Roamly-Request-Id': request_id, 'traceparent': TRACE,
               'X-Roamly-Service-Token': prefix + '.' + base64.urlsafe_b64encode(signature).decode().rstrip('=')}
    if idempotency_key is not None:
        headers['Idempotency-Key'] = idempotency_key
    if authorization is not None:
        headers['Authorization'] = authorization
    if xid is not None:
        headers['TX_XID'] = xid
    return headers


def _internal(base, private_key, path, value, expected, key=None, key_id='merchant-review-media-v1',
              caller='roamly-merchant', authorization=None, xid=None, headers=None):
    body = json.dumps(value, separators=(',', ':')).encode()
    actual = headers or _signed_headers(private_key, key_id, caller, 'POST', path, body, key,
                                        authorization, xid)
    return _request('POST', base + path, expected, body, actual)[0]


def _capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=120)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1200:] or 'Review media object check failed')
    return value


def _assert_object(ssh, storage, object_key, expected):
    code = '200' if expected else '404'
    probe = ("actual=$(curl -sS -o /dev/null -w '%{http_code}' --aws-sigv4 "
             "'aws:amz:${S3_REGION}:s3' --user \"${S3_ACCESS_KEY}:${S3_SECRET_KEY}\" "
             "\"${S3_ENDPOINT}/${S3_BUCKET}/" + object_key + "\"); test \"$actual\" = " + code)
    runner = ('docker run --rm --network roamly-cloud_default --read-only '
              '--tmpfs /tmp:rw,noexec,nosuid,size=8m --cap-drop ALL --security-opt no-new-privileges:true '
              '--env-file ' + shlex.quote(storage['platformEnv']) + ' --entrypoint sh '
              + shlex.quote(storage['image']) + ' -c ' + shlex.quote(probe))
    _capture(ssh, runner)


def verify_review_media(ssh, review_credentials_path, unscoped_credentials_path):
    with ssh.open_sftp() as sftp:
        with sftp.open(review_credentials_path) as stream:
            review_credentials = json.loads(stream.read())
        with sftp.open(unscoped_credentials_path) as stream:
            unscoped_credentials = json.loads(stream.read())
        with sftp.open(REMOTE_ROOT + '/seaweedfs-verified.json') as stream:
            storage = json.loads(stream.read())
    review_key = serialization.load_der_private_key(
        base64.b64decode(review_credentials['privateKey']), password=None)
    unscoped_key = serialization.load_der_private_key(
        base64.b64decode(unscoped_credentials['privateKey']), password=None)
    environment = dict(line.split('=', 1) for line in
        (ROOT / '.runtime/cloud.env').read_text().splitlines() if '=' in line)
    gateway = f'http://{HOST}:18080/api'
    checks = []

    _upload(gateway, '', 401); checks.append('anonymous upload denied')
    owner_token, owner_id = _register(gateway)
    other_token, _ = _register(gateway)
    invalid = _upload(gateway, owner_token, 400, purpose='UNKNOWN')
    if invalid.get('code') != 'INVALID_IMAGE_PURPOSE':
        raise AssertionError('Invalid consumer media purpose code changed')
    checks.append('purpose validation')
    invalid = _upload(gateway, owner_token, 400, content_type='image/jpeg')
    if invalid.get('code') != 'INVALID_IMAGE_TYPE':
        raise AssertionError('Consumer media MIME validation changed')
    checks.append('content type validation')

    with forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080) as platform_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_platform',
                password=environment['PLATFORM_DB_PASSWORD'], database='roamly_platform',
                charset='utf8mb4', autocommit=True) as database:
        internal = f'http://127.0.0.1:{platform_port}'

        deleted = _upload(gateway, owner_token)['data']
        if (not isinstance(deleted['id'], str) or not deleted['id'].isdigit()
                or not deleted['path'].startswith(f'/media/user/review/{owner_id}/')
                or deleted['mimeType'] != 'image/png' or deleted['size'] != len(_png(2, 1))
                or deleted['width'] != 2 or deleted['height'] != 1
                or not deleted['expiresAt']):
            raise AssertionError('Consumer media response shape changed')
        object_key = deleted['path'][len('/media/'):]
        _assert_object(ssh, storage, object_key, True)
        content, headers = _request('GET', internal + deleted['path'], 200)
        if content != _png(2, 1) or headers.get('content-type') != 'image/png':
            raise AssertionError('Public consumer media bytes or MIME type changed')
        if ('public' not in headers.get('cache-control', '')
                or 'max-age=604800' not in headers.get('cache-control', '')
                or headers.get('x-content-type-options') != 'nosniff'):
            raise AssertionError('Public consumer media cache or sniffing headers changed')
        denied, _ = _request('DELETE', gateway + '/v1/media/images/' + deleted['id'], 403,
                             headers={'Authorization': 'Bearer ' + other_token})
        if denied.get('code') != 'MEDIA_NOT_OWNED':
            raise AssertionError('Cross-consumer delete code changed')
        _request('DELETE', gateway + '/v1/media/images/' + deleted['id'], 204,
                 headers={'Authorization': 'Bearer ' + owner_token})
        _request('DELETE', gateway + '/v1/media/images/' + deleted['id'], 204,
                 headers={'Authorization': 'Bearer ' + owner_token})
        _assert_object(ssh, storage, object_key, False)
        _request('GET', internal + deleted['path'], 404)
        unknown_path = f'/media/user/review/{owner_id}/2099/12/{uuid.uuid4()}.png'
        _request('GET', internal + unknown_path, 404)
        checks.extend(['real S3 upload', 'response compatibility', 'public consumer media content',
                       'public cache compatibility', 'owner isolation', 'idempotent delete',
                       'deleted media hidden', 'unknown media hidden'])

        values = [_upload(gateway, owner_token)['data'] for _ in range(4)]
        media_ids = [value['id'] for value in values]
        paths = {value['id']: value['path'][len('/media/'):] for value in values}
        review_id = str(660000000000000000 + secrets.randbelow(10**8))
        rollback_review_id = str(int(review_id) + 100000000)
        rollback_op = 'review-rollback-' + uuid.uuid4().hex
        rollback_command = {'reviewId': rollback_review_id, 'ownerUserId': owner_id,
                            'mediaIds': [media_ids[0]], 'operationId': rollback_op}
        rollback_key = 'prepare-' + uuid.uuid4().hex
        first = _internal(internal, review_key, PREPARE, rollback_command, 200, rollback_key)
        same = _internal(internal, review_key, PREPARE, rollback_command, 200, rollback_key)
        if first != same or first['state'] != 'PREPARED':
            raise AssertionError('Review prepare idempotency changed')
        changed = dict(rollback_command, mediaIds=[])
        conflict = _internal(internal, review_key, PREPARE, changed, 409, rollback_key)
        if conflict.get('code') != 'IDEMPOTENCY_KEY_REUSED':
            raise AssertionError('Review prepare fingerprint conflict changed')

        raw = json.dumps(rollback_command, separators=(',', ':')).encode()
        replay_headers = _signed_headers(review_key, 'merchant-review-media-v1', 'roamly-merchant',
                                         'POST', PREPARE, raw, 'proof-' + uuid.uuid4().hex)
        _request('POST', internal + PREPARE, 200, raw, replay_headers)
        _request('POST', internal + PREPARE, 401, raw, replay_headers)
        bad_headers = _signed_headers(review_key, 'merchant-review-media-v1', 'roamly-merchant',
                                      'POST', PREPARE, raw, 'bad-' + uuid.uuid4().hex)
        token = bad_headers['X-Roamly-Service-Token']
        token_prefix, encoded_signature = token.rsplit('.', 1)
        signature = bytearray(base64.urlsafe_b64decode(
            encoded_signature + '=' * (-len(encoded_signature) % 4)))
        signature[0] ^= 1
        bad_headers['X-Roamly-Service-Token'] = (token_prefix + '.'
            + base64.urlsafe_b64encode(signature).decode().rstrip('='))
        _request('POST', internal + PREPARE, 401, raw, bad_headers)
        _internal(internal, unscoped_key, PREPARE, rollback_command, 403,
                  'scope-' + uuid.uuid4().hex, key_id='merchant-media-v2')
        _internal(internal, review_key, PREPARE, rollback_command, 403,
                  'auth-' + uuid.uuid4().hex, authorization='Bearer forbidden')
        _internal(internal, review_key, PREPARE, rollback_command, 403,
                  'xid-' + uuid.uuid4().hex, xid='forbidden')
        operation = {'reviewId': rollback_review_id, 'operationId': rollback_op}
        rolled_back = _internal(internal, review_key, ROLLBACK, operation, 200,
                                'rollback-' + uuid.uuid4().hex)
        if rolled_back['state'] != 'ROLLED_BACK' or rolled_back['media']:
            raise AssertionError('Review rollback snapshot changed')
        checks.extend(['signed review scope', 'proof replay denied', 'invalid proof denied',
                       'unscoped caller denied', 'external authorization denied',
                       'global transaction context denied', 'prepare idempotency',
                       'idempotency fingerprint conflict', 'rollback restores temporary media'])

        first_op = 'review-first-' + uuid.uuid4().hex
        first_command = {'reviewId': review_id, 'ownerUserId': owner_id,
                         'mediaIds': media_ids[1:3], 'operationId': first_op}
        prepared = _internal(internal, review_key, PREPARE, first_command, 200,
                             'prepare-' + uuid.uuid4().hex)
        if [item['id'] for item in prepared['media']] != media_ids[1:3]:
            raise AssertionError('Prepared review media order changed')
        committed = _internal(internal, review_key, COMMIT,
                              {'reviewId': review_id, 'operationId': first_op}, 200,
                              'commit-' + uuid.uuid4().hex)
        if committed['state'] != 'COMMITTED':
            raise AssertionError('Review commit state changed')

        second_op = 'review-second-' + uuid.uuid4().hex
        second_command = {'reviewId': review_id, 'ownerUserId': owner_id,
                          'mediaIds': media_ids[2:4], 'operationId': second_op}
        _internal(internal, review_key, PREPARE, second_command, 200,
                  'prepare-' + uuid.uuid4().hex)
        committed = _internal(internal, review_key, COMMIT,
                              {'reviewId': review_id, 'operationId': second_op}, 200,
                              'commit-' + uuid.uuid4().hex)
        snapshot = _internal(internal, review_key, SNAPSHOT,
                             {'reviewId': review_id, 'operationId': second_op}, 200)
        if committed != snapshot or [item['id'] for item in snapshot['media']] != media_ids[2:4]:
            raise AssertionError('Committed review snapshot differs')
        if any(key in json.dumps(snapshot).lower() for key in ['bucket', 'objectkey', 'secret']):
            raise AssertionError('Review snapshot exposed storage internals')
        with database.cursor() as cursor:
            cursor.execute('''SELECT id,status,bound_type,bound_id,expire_time FROM media_asset
                              WHERE id IN (%s,%s,%s,%s) ORDER BY id''', tuple(map(int, media_ids)))
            rows = {str(row[0]): row[1:] for row in cursor.fetchall()}
            if rows[media_ids[0]][0] != 0 or rows[media_ids[1]][0] != 2:
                raise AssertionError('Rollback or replaced media state differs')
            for media_id in media_ids[2:4]:
                if rows[media_id][0:3] != (1, 2, int(review_id)) or rows[media_id][3] is not None:
                    raise AssertionError('Final review media binding differs')
            if rows[media_ids[1]][3] is not None:
                raise AssertionError('Deleted review object retry marker was not cleared')
            cursor.execute('SELECT version,success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1')
            if cursor.fetchone() != ('4', 1):
                raise AssertionError('Platform Flyway V4 not applied successfully')
            cursor.execute('''SELECT COUNT(*) FROM command_deduplication
                              WHERE caller_service='roamly-merchant'
                                AND command_type LIKE 'MEDIA_REVIEW_%'
                                AND response_json IS NOT NULL''')
            if cursor.fetchone()[0] < 6:
                raise AssertionError('Review media command receipts missing')
        _assert_object(ssh, storage, paths[media_ids[1]], False)
        for media_id in media_ids[2:4]:
            _assert_object(ssh, storage, paths[media_id], True)
        checks.extend(['ordered prepare snapshot', 'commit', 'replacement prepare',
                       'old object cleanup', 'database recovery state', 'Flyway V4',
                       'command receipts', 'storage internals hidden'])

    for path in (PREPARE, COMMIT, ROLLBACK, SNAPSHOT):
        _request('POST', f'http://{HOST}:18080' + path, 404, b'{}', {'Content-Type': 'application/json'})
        _request('POST', f'http://{HOST}:18080/api' + path, 404, b'{}', {'Content-Type': 'application/json'})
    checks.append('gateway internal paths rejected')
    return {'checks': checks, 'ownerIdentifierIsString': isinstance(owner_id, str),
            'mediaIdentifierIsString': True, 'temporaryCredentialsStored': False}
