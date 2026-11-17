"""Reusable merchant account-security parity scenarios without retained credentials or phone numbers."""
import time


def exercise(request):
    suffix = str(time.time_ns())[-8:]
    old_phone = '136' + suffix
    new_phone = '139' + suffix
    old_password = 'Roamly123'
    new_password = 'Roamly456'
    cases = []

    def call(name, method, path, body=None, token=None, expected=200):
        value = request(method, path, body=body, token=token, expected=expected)
        case = {'name': name, 'status': expected}
        if isinstance(value, dict):
            case['code'] = value.get('code')
        cases.append(case)
        return value

    call('registration-code', 'POST', '/v1/merchant/auth/sms-codes',
         {'phone': old_phone, 'scene': 'REGISTRATION'}, expected=204)
    registered = call('registration', 'POST', '/v1/merchant/auth/registrations',
                      {'phone': old_phone, 'code': '123456', 'password': old_password,
                       'confirmPassword': old_password})
    token = registered['data']['accessToken']

    profile = call('profile', 'GET', '/v1/merchant/account/profile', token=token)
    assert profile['data']['phone'] == old_phone
    assert profile['data']['role'] == 'VISITOR' and profile['data']['status'] == 'NOT_APPLIED'
    assert isinstance(profile['data']['id'], str)
    assert 'avatarContentPath' not in profile['data'] and 'shop' not in profile['data']
    cases[-1]['profile'] = {
        'idIsString': True,
        'phoneIsComplete': True,
        'role': profile['data']['role'],
        'roleLabel': profile['data']['roleLabel'],
        'status': profile['data']['status'],
        'statusLabel': profile['data']['statusLabel'],
        'avatarAbsent': True,
        'shopAbsent': True
    }

    renamed = call('nickname-trimmed', 'PUT', '/v1/merchant/account/nickname',
                   {'nickname': '  对齐商户  '}, token=token)
    assert renamed['data']['nickname'] == '对齐商户'
    unchanged = call('nickname-unchanged', 'PUT', '/v1/merchant/account/nickname',
                     {'nickname': '对齐商户'}, token=token, expected=400)
    assert unchanged['code'] == 'NICKNAME_UNCHANGED'
    invalid = call('nickname-invalid', 'PUT', '/v1/merchant/account/nickname',
                   {'nickname': '  a  '}, token=token, expected=400)
    assert invalid['code'] == 'NICKNAME_INVALID'
    unauthorized = call('profile-requires-merchant', 'GET', '/v1/merchant/account/profile', expected=401)
    assert unauthorized['code'] == 'UNAUTHORIZED'

    same_phone = call('phone-code-rejects-current', 'POST', '/v1/merchant/account/phone-change/sms-codes',
                      {'newPhone': old_phone}, token=token, expected=400)
    assert same_phone['code'] == 'PHONE_UNCHANGED'
    call('phone-code', 'POST', '/v1/merchant/account/phone-change/sms-codes',
         {'newPhone': new_phone}, token=token, expected=204)
    limited = call('phone-code-rate-limit', 'POST', '/v1/merchant/account/phone-change/sms-codes',
                   {'newPhone': new_phone}, token=token, expected=429)
    assert limited['code'] == 'SMS_SEND_TOO_FREQUENT'
    wrong_password = call('phone-change-wrong-password', 'PUT', '/v1/merchant/account/phone',
                          {'currentPassword': 'WrongPass9', 'newPhone': new_phone, 'code': '123456'},
                          token=token, expected=400)
    assert wrong_password['code'] == 'CURRENT_PASSWORD_INVALID'
    wrong_code = call('phone-change-wrong-code', 'PUT', '/v1/merchant/account/phone',
                      {'currentPassword': old_password, 'newPhone': new_phone, 'code': '654321'},
                      token=token, expected=400)
    assert wrong_code['code'] == 'INVALID_SMS_CODE'
    call('phone-change', 'PUT', '/v1/merchant/account/phone',
         {'currentPassword': old_password, 'newPhone': new_phone, 'code': '123456'},
         token=token, expected=204)
    revoked = call('phone-change-revokes-session', 'GET', '/v1/merchant/account/profile',
                   token=token, expected=401)
    assert revoked['code'] == 'UNAUTHORIZED'
    old_phone_login = call('old-phone-rejected', 'POST', '/v1/merchant/auth/password-sessions',
                           {'phone': old_phone, 'password': old_password}, expected=401)
    assert old_phone_login['code'] == 'AUTHENTICATION_FAILED'
    logged_in = call('new-phone-login', 'POST', '/v1/merchant/auth/password-sessions',
                     {'phone': new_phone, 'password': old_password})
    token = logged_in['data']['accessToken']

    call('password-code', 'POST', '/v1/merchant/account/password-change/sms-codes',
         token=token, expected=204)
    password_limited = call('password-code-rate-limit', 'POST',
                            '/v1/merchant/account/password-change/sms-codes',
                            token=token, expected=429)
    assert password_limited['code'] == 'SMS_SEND_TOO_FREQUENT'
    mismatch = call('password-confirmation-mismatch', 'PUT', '/v1/merchant/account/password',
                    {'currentPassword': old_password, 'newPassword': new_password,
                     'confirmPassword': 'Roamly789', 'code': '123456'}, token=token, expected=400)
    assert mismatch['code'] == 'PASSWORD_CONFIRMATION_MISMATCH'
    wrong_password = call('password-change-wrong-current', 'PUT', '/v1/merchant/account/password',
                          {'currentPassword': 'WrongPass9', 'newPassword': new_password,
                           'confirmPassword': new_password, 'code': '123456'}, token=token, expected=400)
    assert wrong_password['code'] == 'CURRENT_PASSWORD_INVALID'
    unchanged_password = call('password-change-rejects-same', 'PUT', '/v1/merchant/account/password',
                              {'currentPassword': old_password, 'newPassword': old_password,
                               'confirmPassword': old_password, 'code': '123456'}, token=token, expected=400)
    assert unchanged_password['code'] == 'PASSWORD_UNCHANGED'
    wrong_code = call('password-change-wrong-code', 'PUT', '/v1/merchant/account/password',
                      {'currentPassword': old_password, 'newPassword': new_password,
                       'confirmPassword': new_password, 'code': '654321'}, token=token, expected=400)
    assert wrong_code['code'] == 'INVALID_SMS_CODE'
    call('password-change', 'PUT', '/v1/merchant/account/password',
         {'currentPassword': old_password, 'newPassword': new_password,
          'confirmPassword': new_password, 'code': '123456'}, token=token, expected=204)
    revoked = call('password-change-revokes-session', 'GET', '/v1/merchant/account/profile',
                   token=token, expected=401)
    assert revoked['code'] == 'UNAUTHORIZED'
    old_password_login = call('old-password-rejected', 'POST', '/v1/merchant/auth/password-sessions',
                              {'phone': new_phone, 'password': old_password}, expected=401)
    assert old_password_login['code'] == 'AUTHENTICATION_FAILED'
    new_session = call('new-password-login', 'POST', '/v1/merchant/auth/password-sessions',
                       {'phone': new_phone, 'password': new_password})
    final_token = new_session['data']['accessToken']
    final_profile = call('changed-profile', 'GET', '/v1/merchant/account/profile', token=final_token)
    assert final_profile['data']['phone'] == new_phone and final_profile['data']['nickname'] == '对齐商户'
    cases[-1]['profile'] = {'phoneChanged': True, 'nicknamePreserved': True}
    call('logout', 'POST', '/v1/merchant/auth/logout', token=final_token, expected=204)
    return cases
