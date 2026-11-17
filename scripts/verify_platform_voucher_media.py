"""Verify the voucher media write protocol against platform's real MySQL runtime."""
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

PREPARE = '/internal/v1/voucher-media/binding-preparations'
COMMIT = '/internal/v1/voucher-media/binding-commits'
ROLLBACK = '/internal/v1/voucher-media/binding-rollbacks'
SNAPSHOT = '/internal/v1/voucher-media/binding-snapshots'
TRACE = '00-32345678901234567890123456789012-3234567890123456-01'


def _encoded(value):
    return base64.urlsafe_b64encode(('' if value is None else str(value)).encode()).decode().rstrip('=')


def _credentials(sftp, path):
    with sftp.open(path) as stream:
        value = json.loads(stream.read())
    return serialization.load_der_private_key(base64.b64decode(value['privateKey']), password=None)


def _token(private_key, key_id, caller, request_id, path, body, idempotency_key):
    prefix = f'v1.{key_id}.{int(time.time())}.{uuid.uuid4()}'
    fields = ['roamly-service-request-v1', prefix, 'roamly-platform', caller, 'POST', path,
              None, request_id, signed_trace_context(TRACE), None, None, idempotency_key,
              hashlib.sha256(body).hexdigest()]
    signature = private_key.sign('.'.join(_encoded(value) for value in fields).encode())
    return prefix + '.' + base64.urlsafe_b64encode(signature).decode().rstrip('=')


def _call(base, private_key, key_id, path, value, expected, key=None):
    body = json.dumps(value, separators=(',', ':')).encode()
    request_id = str(uuid.uuid4())
    headers = {'Content-Type': 'application/json', 'X-Roamly-Caller': 'roamly-product',
               'X-Roamly-Request-Id': request_id, 'traceparent': TRACE}
    if key is not None:
        headers['Idempotency-Key'] = key
    headers['X-Roamly-Service-Token'] = _token(
        private_key, key_id, 'roamly-product', request_id, path, body, key)
    try:
        response = urllib.request.urlopen(urllib.request.Request(
            base + path, data=body, headers=headers, method='POST'), timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        if response.status != expected:
            code = None
            try: code = json.loads(raw).get('code')
            except (json.JSONDecodeError, AttributeError): pass
            raise AssertionError(f'Voucher media {path} expected {expected}, got {response.status} ({code})')
        return json.loads(raw) if raw else None


def verify_voucher_media(ssh, credentials_path, legacy_credentials_path):
    with ssh.open_sftp() as sftp:
        write_key = _credentials(sftp, credentials_path)
        read_key = _credentials(sftp, legacy_credentials_path)
        with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
            environment = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    suffix = secrets.randbelow(10**12)
    account = 710000000000000000 + suffix
    product = 720000000000000000 + suffix
    media_ids = []
    with forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080) as platform_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_platform',
                password=environment['PLATFORM_DB_PASSWORD'], database='roamly_platform',
                charset='utf8mb4', autocommit=True,
                init_command="SET time_zone = '+08:00'") as database:
        base = f'http://127.0.0.1:{platform_port}'
        try:
            with database.cursor() as cursor:
                for purpose in ('VOUCHER_COVER', 'VOUCHER_DETAIL', 'VOUCHER_COVER', 'VOUCHER_DETAIL'):
                    cursor.execute("""
                        INSERT INTO business_media_asset(
                          uploader_merchant_account_id,purpose,status,bucket_name,object_key,
                          original_filename,mime_type,byte_size,width,height,expires_at)
                        VALUES(%s,%s,'TEMPORARY','roamly-business',%s,%s,'image/png',2,320,320,
                               DATE_ADD(NOW(6),INTERVAL 7 DAY))
                        """, (account, purpose, f'verification/voucher-{uuid.uuid4()}.png',
                              purpose.lower() + '.png'))
                    media_ids.append(cursor.lastrowid)
            def binding(operation, cover, detail):
                return {'productId': str(product), 'merchantAccountId': str(account),
                        'coverMediaId': str(cover), 'detailMediaIds': [str(detail)],
                        'operationId': operation}

            rollback_operation = 'voucher-rollback-' + str(uuid.uuid4())
            prepared = _call(base, write_key, 'product-media-v2', PREPARE,
                             binding(rollback_operation, media_ids[0], media_ids[1]), 200,
                             'prepare-' + str(uuid.uuid4()))
            if prepared['state'] != 'PREPARED':
                raise AssertionError('Voucher media preparation state differs')
            rolled_back = _call(base, write_key, 'product-media-v2', ROLLBACK,
                                {'productId': str(product), 'operationId': rollback_operation}, 200,
                                'rollback-' + str(uuid.uuid4()))
            if rolled_back['state'] != 'ROLLED_BACK':
                raise AssertionError('Voucher media rollback state differs')

            initial_operation = 'voucher-initial-' + str(uuid.uuid4())
            initial_body = binding(initial_operation, media_ids[0], media_ids[1])
            prepare_key = 'prepare-' + str(uuid.uuid4())
            initial = _call(base, write_key, 'product-media-v2', PREPARE, initial_body, 200, prepare_key)
            if _call(base, write_key, 'product-media-v2', PREPARE, initial_body, 200, prepare_key) != initial:
                raise AssertionError('Voucher media prepare is not idempotent')
            conflict = dict(initial_body, coverMediaId=str(media_ids[2]))
            if _call(base, write_key, 'product-media-v2', PREPARE, conflict, 409, prepare_key).get('code') \
                    != 'BUSINESS_MEDIA_IDEMPOTENCY_CONFLICT':
                raise AssertionError('Voucher media fingerprint conflict differs')
            _call(base, write_key, 'product-media-v2', COMMIT,
                  {'productId': str(product), 'operationId': initial_operation}, 200,
                  'commit-' + str(uuid.uuid4()))

            replacement_operation = 'voucher-replace-' + str(uuid.uuid4())
            _call(base, write_key, 'product-media-v2', PREPARE,
                  binding(replacement_operation, media_ids[2], media_ids[3]), 200,
                  'prepare-' + str(uuid.uuid4()))
            committed = _call(base, write_key, 'product-media-v2', COMMIT,
                              {'productId': str(product), 'operationId': replacement_operation}, 200,
                              'commit-' + str(uuid.uuid4()))
            snapshot = _call(base, write_key, 'product-media-v2', SNAPSHOT,
                             {'productId': str(product), 'operationId': replacement_operation}, 200)
            if committed != snapshot or committed['state'] != 'COMMITTED':
                raise AssertionError('Voucher media commit or recovery snapshot differs')
            if committed['cover']['id'] != str(media_ids[2]) \
                    or [item['id'] for item in committed['details']] != [str(media_ids[3])]:
                raise AssertionError('Voucher media ordered snapshot differs')
            denied = _call(base, read_key, 'product-media-v1', SNAPSHOT,
                           {'productId': str(product), 'operationId': replacement_operation}, 403)
            if denied.get('code') != 'SERVICE_SCOPE_DENIED':
                raise AssertionError('Read-only product identity executed media command')
            with database.cursor() as cursor:
                cursor.execute('SELECT id,status,owner_type,owner_id FROM business_media_asset '
                               'WHERE id IN (%s,%s,%s,%s) ORDER BY id', tuple(media_ids))
                rows = cursor.fetchall()
                if [row[1] for row in rows] != ['DELETED', 'DELETED', 'BOUND', 'BOUND']:
                    raise AssertionError('Voucher media replacement states differ')
                if any(row[2:] != ('VOUCHER_PRODUCT', product) for row in rows[2:]):
                    raise AssertionError('Voucher media target ownership differs')
                cursor.execute('SELECT state FROM business_media_voucher_binding_state WHERE product_id=%s',
                               (product,))
                if cursor.fetchone()[0] != 'COMMITTED':
                    raise AssertionError('Voucher media recovery state differs')
        finally:
            with database.cursor() as cursor:
                cursor.execute('DELETE FROM business_media_voucher_binding_state WHERE product_id=%s', (product,))
                cursor.execute("""
                    DELETE FROM command_deduplication
                    WHERE caller_service='roamly-product' AND command_type LIKE 'MEDIA_VOUCHER_%%'
                      AND JSON_UNQUOTE(JSON_EXTRACT(response_json,'$.productId'))=%s
                    """, (str(product),))
                if media_ids:
                    placeholders = ','.join(['%s'] * len(media_ids))
                    cursor.execute(f'DELETE FROM business_media_asset WHERE id IN ({placeholders})', media_ids)
            with database.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM business_media_asset WHERE uploader_merchant_account_id=%s',
                               (account,))
                if cursor.fetchone()[0] != 0:
                    raise AssertionError('Voucher media fixtures were not cleaned')
    for url in (f'http://{HOST}:18080{PREPARE}', f'http://{HOST}:18080/api{PREPARE}'):
        try:
            response = urllib.request.urlopen(urllib.request.Request(
                url, data=b'{}', headers={'Content-Type': 'application/json'}, method='POST'), timeout=20)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            response.read()
            if response.status != 404:
                raise AssertionError('Gateway exposed internal voucher media commands')
    return {'checks': [
        'versioned product read/write service identity',
        'prepare and rollback restore temporary media',
        'idempotent replay and fingerprint conflict',
        'committed ordered cover and details snapshot',
        'replacement marks old metadata for cleanup',
        'read-only product identity denied write command',
        'durable recovery state and authoritative snapshot',
        'Gateway internal route isolation',
        'platform fixture cleanup'], 'temporaryCredentialsStored': False}
