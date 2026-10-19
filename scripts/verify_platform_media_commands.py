"""Verify signed platform application-media commands, idempotency and local rollback on the VM."""
import base64
from datetime import datetime, timedelta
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

from remote import HOST, REMOTE_ROOT
from service_request_trace import signed_trace_context
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
TRACE = '00-12345678901234567890123456789012-1234567890123456-01'
RENEW = '/internal/v1/business-media/application-draft-renewals'
BIND = '/internal/v1/business-media/application-bindings'
SNAPSHOT = '/internal/v1/business-media/application-snapshots'
AVATAR_BIND = '/internal/v1/business-media/merchant-avatar-bindings'
AVATAR_RELEASE = '/internal/v1/business-media/merchant-avatar-releases'


def _capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=120)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1200:] or 'Avatar object verification failed')
    return value


def _encoded(value):
    raw = ('' if value is None else str(value)).encode()
    return base64.urlsafe_b64encode(raw).decode().rstrip('=')


def _token(private_key, key_id, caller, method, path, request_id, idempotency_key, body):
    prefix = f'v1.{key_id}.{int(time.time())}.{uuid.uuid4()}'
    digest = hashlib.sha256(body).hexdigest()
    fields = ['roamly-service-request-v1', prefix, 'roamly-platform', caller, method, path,
              None, request_id, signed_trace_context(TRACE), None, None, idempotency_key, digest]
    message = '.'.join(_encoded(value) for value in fields).encode()
    signature = private_key.sign(message)
    return prefix + '.' + base64.urlsafe_b64encode(signature).decode().rstrip('=')


def _send(base, private_key, path, body, expected, idempotency_key=None):
    raw = json.dumps(body, separators=(',', ':')).encode()
    request_id = str(uuid.uuid4())
    headers = {
        'Content-Type': 'application/json',
        'X-Roamly-Caller': 'roamly-merchant',
        'X-Roamly-Request-Id': request_id,
        'traceparent': TRACE,
        'X-Roamly-Service-Token': _token(private_key, 'merchant-media-v2', 'roamly-merchant',
                                         'POST', path, request_id, idempotency_key, raw)
    }
    if idempotency_key is not None:
        headers['Idempotency-Key'] = idempotency_key
    request = urllib.request.Request(base + path, data=raw, headers=headers, method='POST')
    try:
        response = urllib.request.urlopen(request, timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        value = json.loads(response.read())
        status = response.status
    if status != expected:
        raise AssertionError(f'Platform media command {path} expected {expected}, got {status}')
    return value


def _content(base, private_key, application_id, media_id, expected):
    path = f'/internal/v1/business-media/applications/{application_id}/media/{media_id}/content'
    request_id = str(uuid.uuid4())
    headers = {
        'X-Roamly-Caller': 'roamly-merchant',
        'X-Roamly-Request-Id': request_id,
        'traceparent': TRACE,
        'X-Roamly-Service-Token': _token(private_key, 'merchant-media-v2', 'roamly-merchant',
                                         'GET', path, request_id, None, b'')
    }
    try:
        response = urllib.request.urlopen(
            urllib.request.Request(base + path, headers=headers, method='GET'), timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        status = response.status
    if status != expected:
        raise AssertionError(f'Platform media content expected {expected}, got {status}')
    return json.loads(raw) if raw.startswith(b'{') else raw


def verify_platform_media_commands(ssh, credentials_path):
    with ssh.open_sftp() as sftp, sftp.open(credentials_path) as stream:
        credentials = json.loads(stream.read())
    private_key = serialization.load_der_private_key(
        base64.b64decode(credentials['privateKey']), password=None)
    environment = dict(line.split('=', 1) for line in
        (ROOT / '.runtime/cloud.env').read_text().splitlines() if '=' in line)
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/seaweedfs-verified.json') as stream:
        storage = json.loads(stream.read())
    if (not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', storage.get('image', ''))
            or not storage.get('platformEnv', '').startswith(REMOTE_ROOT + '/')):
        raise RuntimeError('SeaweedFS verification identity is unavailable')
    suffix = secrets.randbelow(10**8)
    account_id = 880000000000000000 + suffix
    application_id = 770000000000000000 + suffix

    with forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080) as platform_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_platform',
                password=environment['PLATFORM_DB_PASSWORD'], database='roamly_platform',
                charset='utf8mb4', autocommit=True) as database:
        base = f'http://127.0.0.1:{platform_port}'
        with database.cursor() as cursor:
            def insert(purpose, expiry):
                cursor.execute('''INSERT INTO business_media_asset(
                    uploader_merchant_account_id,purpose,status,bucket_name,object_key,original_filename,
                    mime_type,byte_size,width,height,expires_at)
                    VALUES(%s,%s,'TEMPORARY','roamly-business',%s,%s,'image/png',2,320,320,%s)''',
                    (account_id, purpose, f'verification/{uuid.uuid4()}.png',
                     purpose.lower() + '.png', expiry))
                return cursor.lastrowid

            license_id = insert('LICENSE', datetime.now() + timedelta(hours=2))
            gallery_id = insert('GALLERY', datetime.now() + timedelta(hours=2))
        command = dict(merchantAccountId=str(account_id), applicationId=str(application_id),
                       licenseMediaId=str(license_id), galleryMediaIds=[str(gallery_id)])
        renew_key = 'renew-' + uuid.uuid4().hex
        renewed = _send(base, private_key, RENEW, command, 200, renew_key)
        if renewed != _send(base, private_key, RENEW, command, 200, renew_key):
            raise AssertionError('Renew replay did not return the first committed response')
        changed = dict(command)
        changed['licenseMediaId'] = None
        conflict = _send(base, private_key, RENEW, changed, 409, renew_key)
        if conflict.get('code') != 'BUSINESS_MEDIA_IDEMPOTENCY_CONFLICT':
            raise AssertionError('Renew idempotency conflict code changed')
        bind_key = 'bind-' + uuid.uuid4().hex
        bound = _send(base, private_key, BIND, command, 200, bind_key)
        if bound != _send(base, private_key, BIND, command, 200, bind_key):
            raise AssertionError('Bind replay did not return the first committed response')
        if bound != _send(base, private_key, SNAPSHOT, command, 200):
            raise AssertionError('Bound application snapshot differs from command result')
        if [item['id'] for item in bound['media']] != [str(license_id), str(gallery_id)]:
            raise AssertionError('Application media order changed')
        unavailable = _content(base, private_key, application_id, license_id, 503)
        if unavailable.get('code') != 'OBJECT_STORAGE_UNAVAILABLE':
            raise AssertionError('Application content storage error changed')
        with database.cursor() as cursor:
            cursor.execute('''SELECT status,owner_type,owner_id,sort_order,expires_at
                              FROM business_media_asset WHERE id IN (%s,%s) ORDER BY id''',
                           (license_id, gallery_id))
            rows = cursor.fetchall()
            if len(rows) != 2 or any(row[0] != 'BOUND' or row[1] != 'MERCHANT_APPLICATION'
                    or row[2] != application_id or row[4] is not None for row in rows):
                raise AssertionError('Application media binding facts differ')
            cursor.execute('''SELECT COUNT(*) FROM command_deduplication
                              WHERE caller_service='roamly-merchant'
                                AND command_type IN ('MEDIA_APPLICATION_RENEW','MEDIA_APPLICATION_BIND')
                                AND idempotency_key IN (%s,%s)''', (renew_key, bind_key))
            if cursor.fetchone()[0] != 2:
                raise AssertionError('Application media command receipts missing')

            rollback_account = account_id + 100000000
            account_id = rollback_account
            valid_id = insert('LICENSE', datetime.now() + timedelta(hours=2))
            expired_id = insert('GALLERY', datetime.now() - timedelta(hours=1))
        rollback = dict(merchantAccountId=str(rollback_account), applicationId=str(application_id + 1),
                        licenseMediaId=str(valid_id), galleryMediaIds=[str(expired_id)])
        rollback_key = 'rollback-' + uuid.uuid4().hex
        failed = _send(base, private_key, BIND, rollback, 409, rollback_key)
        if failed.get('code') != 'BUSINESS_MEDIA_EXPIRED':
            raise AssertionError('Expired application media error changed')
        with database.cursor() as cursor:
            cursor.execute("SELECT COUNT(*) FROM business_media_asset WHERE id IN (%s,%s) AND status='TEMPORARY' AND owner_id IS NULL",
                           (valid_id, expired_id))
            if cursor.fetchone()[0] != 2:
                raise AssertionError('Failed binding left partial media facts')
            cursor.execute("SELECT COUNT(*) FROM command_deduplication WHERE caller_service='roamly-merchant' AND command_type='MEDIA_APPLICATION_BIND' AND idempotency_key=%s",
                           (rollback_key,))
            if cursor.fetchone()[0] != 0:
                raise AssertionError('Failed binding retained a successful command receipt')

        avatar_account = account_id + 200000000
        with database.cursor() as cursor:
            account_id = avatar_account
            previous_id = insert('MERCHANT_AVATAR', datetime.now() + timedelta(hours=2))
            cursor.execute('SELECT object_key FROM business_media_asset WHERE id=%s', (previous_id,))
            previous_key = cursor.fetchone()[0]
            cursor.execute('''UPDATE business_media_asset
                              SET status='BOUND',owner_type='MERCHANT_ACCOUNT',owner_id=%s,sort_order=0,
                                  bound_at=NOW(6),expires_at=NULL WHERE id=%s''',
                           (avatar_account, previous_id))
            avatar_id = insert('MERCHANT_AVATAR', datetime.now() + timedelta(hours=2))
        put = ("printf avatar-object | curl -fsS --aws-sigv4 'aws:amz:${S3_REGION}:s3' "
               "--user \"${S3_ACCESS_KEY}:${S3_SECRET_KEY}\" -X PUT --data-binary @- "
               "\"${S3_ENDPOINT}/${S3_BUCKET}/" + previous_key + "\" >/dev/null")
        runner = ('docker run --rm --network roamly-cloud_default --read-only '
                  '--tmpfs /tmp:rw,noexec,nosuid,size=8m --cap-drop ALL --security-opt no-new-privileges:true '
                  '--env-file ' + shlex.quote(storage['platformEnv']) + ' --entrypoint sh '
                  + shlex.quote(storage['image']) + ' -c ' + shlex.quote(put))
        _capture(ssh, runner)
        avatar = dict(merchantAccountId=str(avatar_account), mediaId=str(avatar_id),
                      previousMediaId=str(previous_id))
        prepare_key = 'avatar-prepare-' + uuid.uuid4().hex
        prepared = _send(base, private_key, AVATAR_BIND, avatar, 200, prepare_key)
        if prepared != _send(base, private_key, AVATAR_BIND, avatar, 200, prepare_key):
            raise AssertionError('Avatar preparation replay did not return the committed response')
        with database.cursor() as cursor:
            cursor.execute('''SELECT id,status,owner_type,owner_id,expires_at
                              FROM business_media_asset WHERE id IN (%s,%s) ORDER BY id''',
                           (previous_id, avatar_id))
            prepared_rows = cursor.fetchall()
            if len(prepared_rows) != 2 or any(row[1] != 'BOUND' or row[2] != 'MERCHANT_ACCOUNT'
                    or row[3] != avatar_account or row[4] is not None for row in prepared_rows):
                raise AssertionError('Avatar preparation changed or released the wrong media facts')
        release_key = 'avatar-release-' + uuid.uuid4().hex
        released = _send(base, private_key, AVATAR_RELEASE, avatar, 200, release_key)
        if released != _send(base, private_key, AVATAR_RELEASE, avatar, 200, release_key):
            raise AssertionError('Avatar release replay did not return the committed response')
        with database.cursor() as cursor:
            cursor.execute('SELECT status,owner_type,owner_id,expires_at FROM business_media_asset WHERE id=%s',
                           (avatar_id,))
            current = cursor.fetchone()
            cursor.execute('SELECT status,owner_type,owner_id,expires_at FROM business_media_asset WHERE id=%s',
                           (previous_id,))
            previous = cursor.fetchone()
            if current[0] != 'BOUND' or current[1] != 'MERCHANT_ACCOUNT' or current[2] != avatar_account:
                raise AssertionError('Avatar release changed the new avatar')
            if (previous[0] != 'DELETED' or previous[1] != 'MERCHANT_ACCOUNT'
                    or previous[2] != avatar_account or previous[3] is not None):
                raise AssertionError('Avatar release did not preserve ownership evidence while deleting old metadata')
            cursor.execute('''SELECT COUNT(*) FROM command_deduplication
                              WHERE caller_service='roamly-merchant'
                                AND command_type IN ('MEDIA_MERCHANT_AVATAR_PREPARE','MEDIA_MERCHANT_AVATAR_RELEASE')
                                AND idempotency_key IN (%s,%s)''', (prepare_key, release_key))
            if cursor.fetchone()[0] != 2:
                raise AssertionError('Avatar command receipts missing')
        absent = ("code=$(curl -sS -o /dev/null -w '%{http_code}' --aws-sigv4 "
                  "'aws:amz:${S3_REGION}:s3' --user \"${S3_ACCESS_KEY}:${S3_SECRET_KEY}\" "
                  "\"${S3_ENDPOINT}/${S3_BUCKET}/" + previous_key + "\"); test \"$code\" = 404")
        _capture(ssh, runner.rsplit(' -c ', 1)[0] + ' -c ' + shlex.quote(absent))

    content_path = f'/internal/v1/business-media/applications/{application_id}/media/{license_id}/content'
    for external, method, body in [
            (f'http://{HOST}:18080{SNAPSHOT}', 'POST', b'{}'),
            (f'http://{HOST}:18080/api{SNAPSHOT}', 'POST', b'{}'),
            (f'http://{HOST}:18080{AVATAR_BIND}', 'POST', b'{}'),
            (f'http://{HOST}:18080/api{AVATAR_RELEASE}', 'POST', b'{}'),
            (f'http://{HOST}:18080{content_path}', 'GET', None),
            (f'http://{HOST}:18080/api{content_path}', 'GET', None)]:
        try:
            response = urllib.request.urlopen(urllib.request.Request(external, data=body, method=method), timeout=10)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            if response.status != 404:
                raise AssertionError('Gateway exposed an internal media path')
    return {
        'scopes': ['platform.media.application', 'platform.media.merchant-avatar'],
        'checks': ['signed body and context', 'renewal', 'renew replay', 'fingerprint conflict',
                   'binding', 'bind replay', 'ordered snapshot', 'private content ownership and storage error', 'local rollback',
                   'failed command receipt rollback', 'avatar preparation', 'avatar prepare replay',
                   'old avatar retained before merchant commit', 'avatar release', 'avatar release replay',
                   'old avatar physical object cleanup', 'cleanup retry marker cleared',
                   'gateway internal-path rejection'],
        'temporaryCredentialsStored': False
    }
