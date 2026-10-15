"""Reusable merchant-avatar parity scenarios; evidence excludes sessions and phone numbers."""
import json
import secrets
import struct
import time
import urllib.error
import urllib.request
import zlib


MEDIA_PATH = '/v1/merchant/business-media/images'
AVATAR_PATH = '/v1/merchant/account/avatar'


def _png(width=320, height=320, color=b'\x16\x7a\x4f'):
    def chunk(kind, value):
        return (struct.pack('>I', len(value)) + kind + value
                + struct.pack('>I', zlib.crc32(kind + value) & 0xffffffff))
    row = b'\x00' + color * width
    return (b'\x89PNG\r\n\x1a\n'
            + chunk(b'IHDR', struct.pack('>IIBBBBB', width, height, 8, 2, 0, 0, 0))
            + chunk(b'IDAT', zlib.compress(row * height, 9))
            + chunk(b'IEND', b''))


def _multipart(purpose, filename, content):
    boundary = '----roamly-' + secrets.token_hex(12)
    body = (f'--{boundary}\r\nContent-Disposition: form-data; name="purpose"\r\n\r\n{purpose}\r\n'
            f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{filename}"\r\n'
            'Content-Type: image/png\r\n\r\n').encode() + content + f'\r\n--{boundary}--\r\n'.encode()
    return body, 'multipart/form-data; boundary=' + boundary


def exercise(base):
    cases = []

    def send(name, method, path, expected, token=None, body=None, upload=None):
        headers = {}
        data = None
        if body is not None:
            data = json.dumps(body).encode()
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
            content_type = response.headers.get('Content-Type', '')
        if status != expected:
            raise AssertionError(f'{name}: expected {expected}, got {status}')
        value = json.loads(raw) if content_type.startswith('application/json') else raw
        entry = {'name': name, 'status': status}
        if isinstance(value, dict):
            entry['code'] = value.get('code')
        cases.append(entry)
        return value

    suffix = str(time.time_ns())[-8:]

    def register(prefix):
        phone = prefix + suffix
        send('registration-code-' + prefix, 'POST', '/v1/merchant/auth/sms-codes', 204,
             body={'phone': phone, 'scene': 'REGISTRATION'})
        value = send('registration-' + prefix, 'POST', '/v1/merchant/auth/registrations', 200,
                     body={'phone': phone, 'code': '123456', 'password': 'Roamly123',
                           'confirmPassword': 'Roamly123'})
        return value['data']['accessToken']

    owner = register('136')
    other = register('137')
    missing = send('avatar-requires-merchant', 'PUT', AVATAR_PATH, 401, body={'mediaId': '1'})
    assert missing['code'] == 'UNAUTHORIZED'
    invalid = send('avatar-invalid-id', 'PUT', AVATAR_PATH, 400, token=owner,
                   body={'mediaId': 'invalid'})
    assert invalid['code'] == 'VALIDATION_FAILED'
    absent = send('avatar-media-missing', 'PUT', AVATAR_PATH, 404, token=owner,
                  body={'mediaId': '9223372036854775807'})
    assert absent['code'] == 'BUSINESS_MEDIA_NOT_FOUND'

    image_one = _png(color=b'\x16\x7a\x4f')
    image_two = _png(color=b'\x70\x32\xa0')
    wrong = send('upload-wrong-purpose', 'POST', MEDIA_PATH, 201, token=owner,
                 upload=('LICENSE', 'license.png', image_one))['data']['id']
    wrong_type = send('avatar-wrong-purpose', 'PUT', AVATAR_PATH, 400, token=owner,
                      body={'mediaId': wrong})
    assert wrong_type['code'] == 'BUSINESS_MEDIA_INVALID_TYPE'
    foreign = send('upload-foreign-avatar', 'POST', MEDIA_PATH, 201, token=other,
                   upload=('MERCHANT_AVATAR', 'foreign.png', image_one))['data']['id']
    not_owned = send('avatar-not-owned', 'PUT', AVATAR_PATH, 403, token=owner,
                     body={'mediaId': foreign})
    assert not_owned['code'] == 'BUSINESS_MEDIA_NOT_OWNED'

    first = send('upload-first-avatar', 'POST', MEDIA_PATH, 201, token=owner,
                 upload=('MERCHANT_AVATAR', 'first.png', image_one))['data']['id']
    updated = send('bind-first-avatar', 'PUT', AVATAR_PATH, 200, token=owner, body={'mediaId': first})
    assert updated['data']['avatarContentPath'] == f'{MEDIA_PATH}/{first}/content'
    cases[-1]['profilePathMatches'] = True
    assert send('read-first-avatar', 'GET', f'{MEDIA_PATH}/{first}/content', 200, token=owner) == image_one
    cases[-1]['bytesMatch'] = True
    replay = send('repeat-bound-avatar', 'PUT', AVATAR_PATH, 409, token=owner, body={'mediaId': first})
    assert replay['code'] == 'BUSINESS_MEDIA_EXPIRED'

    second = send('upload-second-avatar', 'POST', MEDIA_PATH, 201, token=owner,
                  upload=('MERCHANT_AVATAR', 'second.png', image_two))['data']['id']
    replaced = send('replace-avatar', 'PUT', AVATAR_PATH, 200, token=owner, body={'mediaId': second})
    assert replaced['data']['avatarContentPath'] == f'{MEDIA_PATH}/{second}/content'
    old_hidden = send('old-avatar-hidden', 'GET', f'{MEDIA_PATH}/{first}/content', 404, token=owner)
    assert old_hidden['code'] == 'BUSINESS_MEDIA_NOT_FOUND'
    assert send('read-second-avatar', 'GET', f'{MEDIA_PATH}/{second}/content', 200, token=owner) == image_two
    cases[-1]['bytesMatch'] = True
    profile = send('profile-has-second-avatar', 'GET', '/v1/merchant/account/profile', 200, token=owner)
    assert profile['data']['avatarContentPath'] == f'{MEDIA_PATH}/{second}/content'
    cases[-1]['profilePathMatches'] = True
    send('owner-logout', 'POST', '/v1/merchant/auth/logout', 204, token=owner)
    send('other-logout', 'POST', '/v1/merchant/auth/logout', 204, token=other)
    return cases
