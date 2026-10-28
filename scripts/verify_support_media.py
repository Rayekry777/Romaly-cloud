"""Verify support-only private object operations against platform and real SeaweedFS."""
import base64
import hashlib
import json
import secrets
import shlex
import struct
import time
import urllib.error
import urllib.request
import uuid
import zlib

from cryptography.hazmat.primitives import serialization

from remote import HOST, REMOTE_ROOT
from service_request_trace import signed_trace_context
from vm_tunnel import container_ip, forward


UPLOAD = '/internal/v1/support-media/uploads'
CONTENT = '/internal/v1/support-media/contents'
DELETE = '/internal/v1/support-media/deletions'
TRACE = '00-42345678901234567890123456789012-4234567890123456-01'


def _encoded(value):
    return base64.urlsafe_b64encode(('' if value is None else str(value)).encode()).decode().rstrip('=')


def _credentials(sftp, path):
    with sftp.open(path) as stream:
        value = json.loads(stream.read())
    return serialization.load_der_private_key(base64.b64decode(value['privateKey']), password=None)


def _token(private_key, request_id, path, body, idempotency_key):
    prefix = f'v1.support-media-v1.{int(time.time())}.{uuid.uuid4()}'
    fields = ['roamly-service-request-v1', prefix, 'roamly-platform', 'roamly-support',
              'POST', path, None, request_id, signed_trace_context(TRACE), None, None,
              idempotency_key, hashlib.sha256(body).hexdigest()]
    signature = private_key.sign('.'.join(_encoded(value) for value in fields).encode())
    return prefix + '.' + base64.urlsafe_b64encode(signature).decode().rstrip('=')


def _call(base, private_key, path, value, expected, key=None):
    body = json.dumps(value, separators=(',', ':')).encode()
    request_id = str(uuid.uuid4())
    headers = {'Content-Type': 'application/json', 'X-Roamly-Caller': 'roamly-support',
               'X-Roamly-Request-Id': request_id, 'traceparent': TRACE}
    if key is not None:
        headers['Idempotency-Key'] = key
    headers['X-Roamly-Service-Token'] = _token(
        private_key, request_id, path, body, key)
    try:
        response = urllib.request.urlopen(urllib.request.Request(
            base + path, data=body, headers=headers, method='POST'), timeout=30)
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
                f'Support media {path} expected {expected}, got {response.status} ({code})')
        return json.loads(raw) if raw else None


def _chunk(name, content):
    return struct.pack('>I', len(content)) + name + content + struct.pack(
        '>I', zlib.crc32(name + content) & 0xffffffff)


def _png():
    rows = b''.join(b'\x00' + b'\x34\x78\xab' * 320 for _ in range(320))
    return (b'\x89PNG\r\n\x1a\n'
            + _chunk(b'IHDR', struct.pack('>IIBBBBB', 320, 320, 8, 2, 0, 0, 0))
            + _chunk(b'IDAT', zlib.compress(rows, 9)) + _chunk(b'IEND', b''))


def _capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=120)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1200:] or 'Support media remote check failed')
    return value


def _storage_probe(ssh, storage, object_key, expected_hash=None):
    if expected_hash is None:
        probe = ("code=$(curl -sS -o /dev/null -w '%{http_code}' --aws-sigv4 "
            "'aws:amz:${S3_REGION}:s3' --user \"${S3_ACCESS_KEY}:${S3_SECRET_KEY}\" "
            f'\"${{S3_ENDPOINT}}/${{S3_BUCKET}}/{object_key}\"); test \"$code\" = 404')
    else:
        probe = ("curl -fsS --aws-sigv4 'aws:amz:${S3_REGION}:s3' "
            "--user \"${S3_ACCESS_KEY}:${S3_SECRET_KEY}\" "
            f'\"${{S3_ENDPOINT}}/${{S3_BUCKET}}/{object_key}\" | sha256sum | cut -d\' \' -f1')
    runner = ('docker run --rm --network roamly-cloud_default --read-only '
        '--tmpfs /tmp:rw,noexec,nosuid,size=8m --cap-drop ALL '
        '--security-opt no-new-privileges:true --env-file '
        + shlex.quote(storage['platformEnv']) + ' --entrypoint sh '
        + shlex.quote(storage['image']) + ' -c ' + shlex.quote(probe))
    actual = _capture(ssh, runner)
    if expected_hash is not None and actual != expected_hash:
        raise AssertionError('Private object bytes differ from uploaded content')


def _restart_storage(ssh):
    command = ("docker start roamly-cloud-seaweedfs-1 >/dev/null; "
        "i=0; until [ \"$(docker inspect --format '{{.State.Health.Status}}' "
        "roamly-cloud-seaweedfs-1)\" = healthy ]; do i=$((i+1)); "
        "[ $i -lt 60 ] || exit 1; sleep 1; done")
    _capture(ssh, command)


def verify_support_media(ssh, credentials_path, api):
    with ssh.open_sftp() as sftp:
        private_key = _credentials(sftp, credentials_path)
        with sftp.open(REMOTE_ROOT + '/seaweedfs-verified.json') as stream:
            storage = json.loads(stream.read())
    if (storage.get('putGetDeleteVerified') is not True
            or storage.get('bucket') != 'roamly-business'):
        raise RuntimeError('SeaweedFS has not passed the required storage baseline')
    image = _png()
    suffix = str(700000000000000000 + secrets.randbelow(10**12))
    attachment = str(710000000000000000 + secrets.randbelow(10**12))
    upload = {'ticketId': suffix, 'attachmentId': attachment,
              'originalFilename': '../evidence.png', 'contentType': 'image/png',
              'contentBase64': base64.b64encode(image).decode()}
    object_key = f'customer-service/{suffix}/{attachment}.png'
    command = {'objectKey': object_key}
    with forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080) as port:
        base = f'http://127.0.0.1:{port}'
        key = 'support-upload-' + str(uuid.uuid4())
        saved = _call(base, private_key, UPLOAD, upload, 200, key)
        if (saved.get('objectKey') != object_key or saved.get('bucketName') != 'roamly-business'
                or saved.get('originalFilename') != 'evidence.png'
                or saved.get('mimeType') != 'image/png' or saved.get('byteSize') != len(image)):
            raise AssertionError('Support media object snapshot differs')
        if _call(base, private_key, UPLOAD, upload, 200, key) != saved:
            raise AssertionError('Support media deterministic upload replay differs')
        content = _call(base, private_key, CONTENT, command, 200)
        if content.get('contentType') != 'image/png' \
                or base64.b64decode(content.get('contentBase64', '')) != image:
            raise AssertionError('Support media content round trip differs')
        _storage_probe(ssh, storage, object_key, hashlib.sha256(image).hexdigest())
        invalid = dict(upload, contentBase64='not-base64!')
        if _call(base, private_key, UPLOAD, invalid, 400,
                 'support-invalid-' + str(uuid.uuid4())).get('code') != 'BUSINESS_MEDIA_INVALID_TYPE':
            raise AssertionError('Invalid support media body error differs')
        if _call(base, private_key, UPLOAD, upload, 400).get('code') != 'INVALID_IDEMPOTENCY_KEY':
            raise AssertionError('Support media upload accepted missing idempotency key')
        stopped = False
        try:
            _capture(ssh, 'docker stop roamly-cloud-seaweedfs-1 >/dev/null')
            stopped = True
            outage = _call(base, private_key, CONTENT, command, 503)
            if outage.get('code') != 'OBJECT_STORAGE_UNAVAILABLE':
                raise AssertionError('Support media outage error differs')
        finally:
            if stopped:
                _restart_storage(ssh)
        recovered = _call(base, private_key, CONTENT, command, 200)
        if base64.b64decode(recovered.get('contentBase64', '')) != image:
            raise AssertionError('Support media did not recover after storage restart')
        _call(base, private_key, DELETE, command, 200,
              'support-delete-' + str(uuid.uuid4()))
        _call(base, private_key, DELETE, command, 200,
              'support-delete-replay-' + str(uuid.uuid4()))
        _storage_probe(ssh, storage, object_key)
    expected_operations = {
        UPLOAD: 'uploadSupportMediaObject',
        CONTENT: 'readSupportMediaObject',
        DELETE: 'deleteSupportMediaObject'}
    for path, operation in expected_operations.items():
        actual = api.get('paths', {}).get(path, {}).get('post', {})
        if actual.get('operationId') != operation or actual.get('security') != [{'ServiceIdentity': []}]:
            raise AssertionError('Support media deployed OpenAPI differs')
    for url in (f'http://{HOST}:18080{UPLOAD}', f'http://{HOST}:18080/api{UPLOAD}'):
        try:
            response = urllib.request.urlopen(urllib.request.Request(
                url, data=b'{}', headers={'Content-Type': 'application/json'}, method='POST'), timeout=20)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            response.read()
            if response.status != 404:
                raise AssertionError('Gateway exposed internal support media operations')
    return {'checks': [
        'dedicated support media service identity and scope',
        'validated deterministic private object upload and replay',
        'private content byte-for-byte round trip',
        'real authenticated SeaweedFS object bytes',
        'invalid image and missing idempotency rejection',
        'object storage outage returns stable 503 and recovers',
        'idempotent delete and real object absence',
        'deployed OpenAPI service identity contract',
        'Gateway internal path isolation'],
        'temporaryCredentialsStored': False}
