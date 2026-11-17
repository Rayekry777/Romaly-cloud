"""Reusable merchant-auth behavior scenarios; returned evidence never contains credentials or phones."""
import time


def exercise(request):
    suffix = str(time.time_ns())[-8:]
    merchant_phone = '138' + suffix
    consumer_phone = '137' + suffix
    unknown_phone = '135' + suffix
    cases = []

    def call(name, method, path, body=None, token=None, expected=200):
        value = request(method, path, body=body, token=token, expected=expected)
        case = {'name': name, 'status': expected}
        if isinstance(value, dict):
            case['code'] = value.get('code')
        cases.append(case)
        return value

    invalid = call('invalid-sms-body', 'POST', '/v1/merchant/auth/sms-codes',
                   {'phone': 'invalid', 'scene': 'REGISTRATION'}, expected=400)
    assert invalid['code'] == 'VALIDATION_FAILED'
    missing = call('login-code-requires-account', 'POST', '/v1/merchant/auth/sms-codes',
                   {'phone': unknown_phone, 'scene': 'LOGIN'}, expected=404)
    assert missing['code'] == 'MERCHANT_ACCOUNT_NOT_REGISTERED'

    call('registration-code', 'POST', '/v1/merchant/auth/sms-codes',
         {'phone': merchant_phone, 'scene': 'REGISTRATION'}, expected=204)
    limited = call('registration-code-rate-limit', 'POST', '/v1/merchant/auth/sms-codes',
                   {'phone': merchant_phone, 'scene': 'REGISTRATION'}, expected=429)
    assert limited['code'] == 'SMS_SEND_TOO_FREQUENT'
    wrong = call('registration-wrong-code', 'POST', '/v1/merchant/auth/registrations',
                 {'phone': merchant_phone, 'code': '654321', 'password': 'Roamly123',
                  'confirmPassword': 'Roamly123'}, expected=400)
    assert wrong['code'] == 'INVALID_SMS_CODE'
    mismatch = call('registration-password-mismatch', 'POST', '/v1/merchant/auth/registrations',
                    {'phone': merchant_phone, 'code': '123456', 'password': 'Roamly123',
                     'confirmPassword': 'Roamly124'}, expected=400)
    assert mismatch['code'] == 'PASSWORD_CONFIRMATION_MISMATCH'
    registered = call('registration-success', 'POST', '/v1/merchant/auth/registrations',
                      {'phone': merchant_phone, 'code': '123456', 'password': 'Roamly123',
                       'confirmPassword': 'Roamly123'})
    merchant_token = registered['data']['accessToken']
    assert registered['data']['tokenType'] == 'Bearer' and registered['data']['expiresIn'] > 0

    me = call('new-merchant-self', 'GET', '/v1/merchant/auth/me', token=merchant_token)
    assert me['data']['role'] == 'VISITOR' and me['data']['status'] == 'NOT_APPLIED'
    assert me['data']['roleLabel'] == '游客' and me['data']['statusLabel'] == '未入驻'
    assert me['data']['canAcceptStaffInvitation'] is True
    assert me['data']['permissions'] == ['merchant:profile:read', 'merchant:onboarding:write']
    cases[-1]['merchant'] = {
        'idIsString': isinstance(me['data']['id'], str),
        'maskedPhone': '<masked-phone>',
        'role': me['data']['role'],
        'status': me['data']['status'],
        'permissions': me['data']['permissions'],
        'shopAbsent': 'shop' not in me['data']
    }

    unauthenticated = call('reference-requires-merchant', 'GET', '/v1/merchant/reference/cities', expected=401)
    assert unauthenticated['code'] == 'UNAUTHORIZED'
    cities = call('reference-cities', 'GET', '/v1/merchant/reference/cities', token=merchant_token)
    assert cities['data'] == [{'code': '330100', 'name': '杭州'}, {'code': '630100', 'name': '西宁'}]
    cases[-1]['count'] = len(cities['data'])
    types = call('reference-shop-types', 'GET', '/v1/merchant/reference/shop-types', token=merchant_token)
    assert len(types['data']) == 16 and all(isinstance(item['id'], str) for item in types['data'])
    cases[-1]['count'] = len(types['data'])

    call('consumer-registration-code', 'POST', '/v1/auth/sms-codes',
         {'phone': consumer_phone, 'scene': 'REGISTRATION'}, expected=204)
    consumer = call('consumer-registration', 'POST', '/v1/auth/registrations',
                    {'phone': consumer_phone, 'code': '123456', 'password': 'Roamly123',
                     'confirmPassword': 'Roamly123'})
    consumer_token = consumer['data']['accessToken']
    isolated = call('consumer-token-rejected', 'GET', '/v1/merchant/auth/me',
                    token=consumer_token, expected=401)
    assert isolated['code'] == 'UNAUTHORIZED'

    failed = call('password-wrong', 'POST', '/v1/merchant/auth/password-sessions',
                  {'phone': merchant_phone, 'password': 'WrongPass9'}, expected=401)
    assert failed['code'] == 'AUTHENTICATION_FAILED'
    password_session = call('password-success', 'POST', '/v1/merchant/auth/password-sessions',
                            {'phone': merchant_phone, 'password': 'Roamly123'})
    password_token = password_session['data']['accessToken']
    for attempt in range(1, 6):
        expected = 429 if attempt == 5 else 401
        value = call(f'password-limit-{attempt}', 'POST', '/v1/merchant/auth/password-sessions',
                     {'phone': unknown_phone, 'password': 'WrongPass9'}, expected=expected)
        assert value['code'] == ('PASSWORD_LOGIN_LIMITED' if expected == 429 else 'AUTHENTICATION_FAILED')

    call('logout-password-session', 'POST', '/v1/merchant/auth/logout', token=password_token, expected=204)
    revoked = call('logout-revokes-current-token', 'GET', '/v1/merchant/auth/me',
                   token=password_token, expected=401)
    assert revoked['code'] == 'UNAUTHORIZED'

    call('login-code-send', 'POST', '/v1/merchant/auth/sms-codes',
         {'phone': merchant_phone, 'scene': 'LOGIN'}, expected=204)
    sms_session = call('login-code-success', 'POST', '/v1/merchant/auth/login',
                       {'phone': merchant_phone, 'code': '123456'})
    sms_token = sms_session['data']['accessToken']
    reused = call('login-code-single-use', 'POST', '/v1/merchant/auth/login',
                  {'phone': merchant_phone, 'code': '123456'}, expected=400)
    assert reused['code'] == 'INVALID_SMS_CODE'
    call('logout-sms-session', 'POST', '/v1/merchant/auth/logout', token=sms_token, expected=204)
    call('logout-consumer-session', 'DELETE', '/v1/auth/session', token=consumer_token, expected=204)
    return cases
