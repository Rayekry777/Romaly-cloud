"""Reusable private business-media scenarios; evidence excludes sessions and phone numbers."""
import json
import secrets
import struct
import urllib.error
import urllib.request
import zlib


PATH = '/v1/merchant/business-media/images'


def _png(width, height):
    def chunk(kind, value):
        return struct.pack('>I', len(value)) + kind + value + struct.pack(
            '>I', zlib.crc32(kind + value) & 0xffffffff)

    row = b'\x00' + b'\x16\x7a\x4f' * width
    return (b'\x89PNG\r\n\x1a\n'
            + chunk(b'IHDR', struct.pack('>IIBBBBB', width, height, 8, 2, 0, 0, 0))
            + chunk(b'IDAT', zlib.compress(row * height, 9))
            + chunk(b'IEND', b''))


def _multipart(fields, filename, content_type, content):
    boundary = '----roamly-' + secrets.token_hex(12)
    parts = []
    for name, value in fields.items():
        parts.extend([
            f'--{boundary}\r\n'.encode(),
            f'Content-Disposition: form-data; name="{name}"\r\n\r\n'.encode(),
            str(value).encode(), b'\r\n'])
    parts.extend([
        f'--{boundary}\r\n'.encode(),
        f'Content-Disposition: form-data; name="file"; filename="{filename}"\r\n'.encode(),
        f'Content-Type: {content_type}\r\n\r\n'.encode(), content, b'\r\n',
        f'--{boundary}--\r\n'.encode()])
    return b''.join(parts), 'multipart/form-data; boundary=' + boundary


def exercise(base):
    cases = []

    def send(name, method, path, expected, token=None, json_body=None, upload=None):
        headers = {}
        data = None
        if json_body is not None:
            data = json.dumps(json_body).encode()
            headers['Content-Type'] = 'application/json'
        if upload is not None:
            data, headers['Content-Type'] = _multipart(*upload)
        if token:
            headers['Authorization'] = 'Bearer ' + token
        request = urllib.request.Request(base + path, data=data, headers=headers, method=method)
        try:
            response = urllib.request.urlopen(request, timeout=30)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            raw = response.read()
            status = response.status
            response_headers = {key.lower(): value for key, value in response.headers.items()}
        if status != expected:
            raise AssertionError(f'{name}: expected {expected}, got {status}')
        if response_headers.get('content-type', '').startswith('application/json'):
            value = json.loads(raw)
        else:
            value = raw
        entry = {'name': name, 'status': status}
        if isinstance(value, dict):
            entry['code'] = value.get('code')
        cases.append(entry)
        return value, response_headers

    suffix = f'{secrets.randbelow(100_000_000):08d}'
    merchant_phone = '138' + suffix
    other_phone = '139' + suffix
    consumer_phone = '137' + suffix
    valid = _png(320, 320)
    small = _png(64, 64)
    upload = ({'purpose': 'LICENSE'}, 'license.png', 'image/png', valid)

    value, _ = send('anonymous', 'POST', PATH, 401, upload=upload)
    assert value['code'] == 'UNAUTHORIZED'

    def merchant(phone):
        send('registration-code-' + phone[:3], 'POST', '/v1/merchant/auth/sms-codes', 204,
             json_body={'phone': phone, 'scene': 'REGISTRATION'})
        value, _ = send('registration-' + phone[:3], 'POST', '/v1/merchant/auth/registrations', 200,
            json_body={'phone': phone, 'code': '123456', 'password': 'Roamly123',
                       'confirmPassword': 'Roamly123'})
        return value['data']['accessToken']

    owner = merchant(merchant_phone)
    other = merchant(other_phone)
    send('consumer-registration-code', 'POST', '/v1/auth/sms-codes', 204,
         json_body={'phone': consumer_phone, 'scene': 'REGISTRATION'})
    consumer, _ = send('consumer-registration', 'POST', '/v1/auth/registrations', 200,
        json_body={'phone': consumer_phone, 'code': '123456', 'password': 'Roamly123',
                   'confirmPassword': 'Roamly123'})
    consumer = consumer['data']['accessToken']

    value, _ = send('consumer-domain-denied', 'POST', PATH, 401, token=consumer, upload=upload)
    assert value['code'] == 'UNAUTHORIZED'
    value, _ = send('invalid-purpose', 'POST', PATH, 400, token=owner,
                    upload=({'purpose': 'UNKNOWN'}, 'license.png', 'image/png', valid))
    assert value['code'] == 'BUSINESS_MEDIA_INVALID_TYPE'
    value, _ = send('mime-extension-mismatch', 'POST', PATH, 400, token=owner,
                    upload=({'purpose': 'LICENSE'}, 'license.png', 'image/jpeg', valid))
    assert value['code'] == 'BUSINESS_MEDIA_INVALID_TYPE'
    value, _ = send('dimensions-too-small', 'POST', PATH, 400, token=owner,
                    upload=({'purpose': 'LICENSE'}, 'license.png', 'image/png', small))
    assert value['code'] == 'BUSINESS_MEDIA_INVALID_DIMENSIONS'
    value, _ = send('visitor-voucher-denied', 'POST', PATH, 403, token=owner,
                    upload=({'purpose': 'VOUCHER_COVER'}, 'cover.png', 'image/png', valid))
    assert value['code'] == 'MERCHANT_ACTIVATION_REQUIRED'

    value, _ = send('upload-license', 'POST', PATH, 201, token=owner, upload=upload)
    media = value['data']
    media_id = media['id']
    assert isinstance(media_id, str) and media_id.isdigit()
    assert media['purpose'] == 'LICENSE' and media['purposeLabel'] == '营业执照'
    assert media['originalFilename'] == 'license.png' and media['mimeType'] == 'image/png'
    assert media['byteSize'] == len(valid) and media['width'] == 320 and media['height'] == 320
    assert media['contentPath'] == f'{PATH}/{media_id}/content' and media['expiresAt']
    cases[-1].update(responseShapeMatches=True, identifierIsString=True)

    content, headers = send('read-private-content', 'GET', f'{PATH}/{media_id}/content', 200, token=owner)
    assert content == valid
    assert headers['content-type'].startswith('image/png')
    assert 'private' in headers.get('cache-control', '') and 'inline' in headers.get('content-disposition', '')
    cases[-1].update(bytesMatch=True, privateCache=True, inlineDisposition=True)
    value, _ = send('cross-account-read', 'GET', f'{PATH}/{media_id}/content', 403, token=other)
    assert value['code'] == 'BUSINESS_MEDIA_NOT_OWNED'
    value, _ = send('cross-account-delete', 'DELETE', f'{PATH}/{media_id}', 403, token=other)
    assert value['code'] == 'BUSINESS_MEDIA_NOT_OWNED'
    value, _ = send('invalid-id', 'GET', f'{PATH}/invalid/content', 400, token=owner)
    assert value['code'] == 'INVALID_ID'
    value, _ = send('missing-media', 'GET', f'{PATH}/9223372036854775807/content', 404, token=owner)
    assert value['code'] == 'BUSINESS_MEDIA_NOT_FOUND'
    send('delete-temporary', 'DELETE', f'{PATH}/{media_id}', 204, token=owner)
    send('delete-idempotent', 'DELETE', f'{PATH}/{media_id}', 204, token=owner)
    value, _ = send('deleted-content-hidden', 'GET', f'{PATH}/{media_id}/content', 404, token=owner)
    assert value['code'] == 'BUSINESS_MEDIA_NOT_FOUND'

    send('owner-logout', 'POST', '/v1/merchant/auth/logout', 204, token=owner)
    value, _ = send('logout-immediate', 'POST', PATH, 401, token=owner, upload=upload)
    assert value['code'] == 'UNAUTHORIZED'
    send('other-logout', 'POST', '/v1/merchant/auth/logout', 204, token=other)
    send('consumer-logout', 'DELETE', '/v1/auth/session', 204, token=consumer)
    return cases
