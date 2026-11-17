"""Reusable merchant-onboarding scenarios; evidence stores no session, phone, media ID or timestamps."""
import json
import secrets
import struct
import urllib.error
import urllib.request
import zlib


def _png(width=320, height=320):
    def chunk(kind, value):
        return struct.pack('>I', len(value)) + kind + value + struct.pack(
            '>I', zlib.crc32(kind + value) & 0xffffffff)
    row = b'\x00' + b'\x16\x7a\x4f' * width
    return (b'\x89PNG\r\n\x1a\n'
            + chunk(b'IHDR', struct.pack('>IIBBBBB', width, height, 8, 2, 0, 0, 0))
            + chunk(b'IDAT', zlib.compress(row * height, 9))
            + chunk(b'IEND', b''))


def _multipart(purpose, filename):
    boundary = '----roamly-' + secrets.token_hex(12)
    body = (f'--{boundary}\r\nContent-Disposition: form-data; name="purpose"\r\n\r\n{purpose}\r\n'
            f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{filename}"\r\n'
            'Content-Type: image/png\r\n\r\n').encode() + _png() + f'\r\n--{boundary}--\r\n'.encode()
    return body, 'multipart/form-data; boundary=' + boundary


def exercise(base, media_base=None):
    cases = []
    media_base = media_base or base

    def send(name, method, path, expected=200, token=None, body=None, headers=None, upload=None):
        values = dict(headers or {})
        data = None
        if body is not None:
            data = json.dumps(body).encode()
            values['Content-Type'] = 'application/json'
        if upload is not None:
            data, values['Content-Type'] = _multipart(*upload)
        if token:
            values['Authorization'] = 'Bearer ' + token
        target = media_base if path.startswith('/v1/merchant/business-media/') else base
        request = urllib.request.Request(target + path, data=data, headers=values, method=method)
        try:
            response = urllib.request.urlopen(request, timeout=30)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            raw = response.read()
            status = response.status
        if status != expected:
            code = json.loads(raw).get('code') if raw else None
            raise AssertionError(f'{name}: expected {expected}, got {status}; code={code}')
        value = json.loads(raw) if raw else None
        entry = {'name': name, 'status': status}
        if isinstance(value, dict):
            entry['code'] = value.get('code')
        cases.append(entry)
        return value

    suffix = f'{secrets.randbelow(100_000_000):08d}'
    phone = '138' + suffix
    other_phone = '139' + suffix

    anonymous = send('anonymous-current', 'GET', '/v1/merchant/application', 401)
    assert anonymous['code'] == 'UNAUTHORIZED'

    def register(value):
        send('registration-code', 'POST', '/v1/merchant/auth/sms-codes', 204,
             body={'phone': value, 'scene': 'REGISTRATION'})
        response = send('registration', 'POST', '/v1/merchant/auth/registrations', body={
            'phone': value, 'code': '123456', 'password': 'Roamly123', 'confirmPassword': 'Roamly123'})
        return response['data']['accessToken']

    token = register(phone)
    empty = send('current-empty', 'GET', '/v1/merchant/application', token=token)
    assert empty['data'] is None

    missing_version = send('draft-missing-version', 'PUT', '/v1/merchant/application', 400,
                           token=token, body={})
    assert missing_version['code'] == 'VALIDATION_FAILED'

    license_value = send('upload-license', 'POST', '/v1/merchant/business-media/images', 201, token=token,
                         upload=('LICENSE', 'license.png'))
    gallery_value = send('upload-gallery', 'POST', '/v1/merchant/business-media/images', 201, token=token,
                         upload=('GALLERY', 'gallery.png'))
    license_id = license_value['data']['id']
    gallery_id = gallery_value['data']['id']
    hours = [{'dayOfWeek': day, 'closed': False, 'periods': [{'open': '09:00', 'close': '21:00'}]}
             for day in ('MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY', 'SUNDAY')]
    draft = {
        'version': 0, 'shopName': '  对齐门店  ', 'licenseNumber': '91330100TEST0001',
        'legalRepresentative': '测试法人', 'contactName': '测试联系人', 'contactPhone': phone,
        'shopTypeId': '101', 'cityCode': '330100', 'district': '西湖区', 'address': '北山街1号',
        'longitude': 120.155100, 'latitude': 30.274100, 'businessHours': hours,
        'licenseMediaId': license_id, 'galleryMediaIds': [gallery_id],
        'settlementAccountName': '测试户名', 'settlementBankName': '测试银行',
        'settlementAccountSuffix': '1234'
    }
    saved = send('draft-create', 'PUT', '/v1/merchant/application', token=token, body=draft)
    saved_data = saved['data']
    assert (saved_data['status'], saved_data['version'], saved_data['shopName']) == ('DRAFT', 0, '对齐门店')
    assert saved_data['licenseMedia']['purpose'] == 'LICENSE'
    assert [item['purpose'] for item in saved_data['galleryMedia']] == ['GALLERY']
    cases[-1]['draft'] = {
        'status': saved_data['status'], 'version': saved_data['version'],
        'trimmed': saved_data['shopName'] == '对齐门店',
        'hours': len(saved_data['businessHours']),
        'license': saved_data['licenseMedia']['purpose'],
        'gallery': [item['purpose'] for item in saved_data['galleryMedia']],
        'temporaryExpiryPresent': saved_data['licenseMedia']['expiresAt'] is not None,
        'privateContentPath': saved_data['licenseMedia']['contentPath'].endswith('/content')
    }

    current = send('current-draft', 'GET', '/v1/merchant/application', token=token)
    assert current['data']['version'] == 0 and current['data']['licenseMedia']['id'] == license_id
    cases[-1]['snapshot'] = {'status': current['data']['status'], 'version': current['data']['version']}

    updated = send('draft-update', 'PUT', '/v1/merchant/application', token=token, body=draft)
    assert updated['data']['version'] == 1
    cases[-1]['version'] = updated['data']['version']

    stale = send('draft-stale-version', 'PUT', '/v1/merchant/application', 409, token=token, body=draft)
    assert stale['code'] == 'MERCHANT_APPLICATION_VERSION_CONFLICT'

    missing_key = send('submission-missing-key', 'POST', '/v1/merchant/application/submission', 400, token=token)
    assert missing_key['code'] == 'INVALID_PARAMETER'
    malformed_key = send('submission-malformed-key', 'POST', '/v1/merchant/application/submission', 400,
                         token=token, headers={'Idempotency-Key': 'short'})
    assert malformed_key['code'] == 'VALIDATION_FAILED'

    submitted = send('submission', 'POST', '/v1/merchant/application/submission', token=token,
                     headers={'Idempotency-Key': 'application-submit-0001'})
    submitted_data = submitted['data']
    assert submitted_data['status'] == 'PENDING' and submitted_data['version'] == 2
    assert submitted_data['licenseMedia'].get('expiresAt') is None
    cases[-1]['submission'] = {
        'status': submitted_data['status'], 'version': submitted_data['version'],
        'submittedAtPresent': submitted_data['submittedAt'] is not None,
        'boundExpiryAbsent': submitted_data['licenseMedia'].get('expiresAt') is None
    }

    replay = send('submission-replay', 'POST', '/v1/merchant/application/submission', token=token,
                  headers={'Idempotency-Key': 'application-submit-0001'})
    assert replay['data']['status'] == 'PENDING' and replay['data']['version'] == 2
    cases[-1]['sameResult'] = True

    conflict = send('submission-key-conflict', 'POST', '/v1/merchant/application/submission', 409, token=token,
                    headers={'Idempotency-Key': 'application-submit-0002'})
    assert conflict['code'] == 'MERCHANT_APPLICATION_IDEMPOTENCY_CONFLICT'

    not_editable = send('pending-draft-rejected', 'PUT', '/v1/merchant/application', 409,
                        token=token, body={**draft, 'version': 2})
    assert not_editable['code'] == 'MERCHANT_APPLICATION_NOT_EDITABLE'

    bound_delete = send('bound-media-delete', 'DELETE',
                        '/v1/merchant/business-media/images/' + license_id, 409, token=token)
    assert bound_delete['code'] == 'BUSINESS_MEDIA_ALREADY_BOUND'

    account = send('account-pending', 'GET', '/v1/merchant/auth/me', token=token)
    assert account['data']['status'] == 'PENDING'
    cases[-1]['account'] = {'role': account['data']['role'], 'status': account['data']['status']}

    other_token = register(other_phone)
    isolated = send('other-current-empty', 'GET', '/v1/merchant/application', token=other_token)
    assert isolated['data'] is None
    cross_read = send('cross-account-media-hidden', 'GET',
                      '/v1/merchant/business-media/images/' + license_id + '/content', 403, token=other_token)
    assert cross_read['code'] == 'BUSINESS_MEDIA_NOT_OWNED'

    return cases
