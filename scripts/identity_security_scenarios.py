"""Run identical account-security HTTP scenarios against monolith and microservice.

The caller supplies the authenticated transport. Evidence retains only status/error
codes; newly created accounts remain in the isolated test database.
"""
import secrets


def exercise(request):
    cases = []

    def case(name, method, path, body=None, token=None, expected=204, code=None):
        value = request(method, path, body, token, expected)
        if code is not None:
            assert value['code'] == code, name
        cases.append(dict(name=name, method=method, path=path, status=expected,
                          errorCode=code))
        return value

    def phone():
        return '133' + f'{secrets.randbelow(100_000_000):08d}'

    def register(number):
        request('POST', '/v1/auth/sms-codes', {'phone':number,'scene':'REGISTRATION'}, expected=204)
        return request('POST','/v1/auth/registrations',dict(phone=number,code='123456',
                       password='Security123',confirmPassword='Security123'))['data']['accessToken']

    def login(number, password):
        return request('POST','/v1/auth/password-sessions',dict(phone=number,password=password))['data']['accessToken']

    original, replacement, occupied = phone(), phone(), phone()
    first = register(original)
    second = login(original, 'Security123')
    assert first != second
    register(occupied)
    sms = '/v1/users/me/phone-change/sms-codes'
    password_sms = '/v1/users/me/password-change/sms-codes'
    password_path = '/v1/users/me/password'
    phone_path = '/v1/users/me/phone'
    change = dict(currentPassword='Security123',newPassword='Changed123',confirmPassword='Changed123',code='123456')
    case('anonymous-security', 'POST', password_sms, expected=401, code='UNAUTHORIZED')
    case('invalid-new-phone', 'POST', sms, dict(newPhone='bad'), first,400,'VALIDATION_FAILED')
    case('unchanged-phone', 'POST',sms,dict(newPhone=original),first,400,'PHONE_UNCHANGED')
    case('occupied-phone', 'POST',sms,dict(newPhone=occupied),first,409,'PHONE_ALREADY_REGISTERED')
    case('phone-code-issued', 'POST',sms,dict(newPhone=replacement),first)
    case('phone-code-cooldown','POST',sms,dict(newPhone=replacement),first,429,'SMS_SEND_TOO_FREQUENT')
    case('scene-isolation', 'PUT',password_path,change,first,400,'INVALID_SMS_CODE')
    case('password-confirmation', 'PUT',password_path,dict(change,confirmPassword='Different123'),first,400,'PASSWORD_CONFIRMATION_MISMATCH')
    case('wrong-current-password','PUT',password_path,dict(change,currentPassword='Incorrect123'),first,400,'CURRENT_PASSWORD_INVALID')
    case('unchanged-password','PUT',password_path,dict(change,newPassword='Security123',confirmPassword='Security123'),first,400,'PASSWORD_UNCHANGED')
    case('password-code-issued','POST',password_sms,token=first)
    case('password-code-cooldown','POST',password_sms,token=first,expected=429,code='SMS_SEND_TOO_FREQUENT')
    case('wrong-password-code','PUT',password_path,dict(change,code='654321'),first,400,'INVALID_SMS_CODE')
    case('password-changed','PUT',password_path,change,first)
    for index, token in enumerate([first,second]):
        case(f'password-revokes-session-{index}','DELETE','/v1/auth/session',token=token,expected=401,code='UNAUTHORIZED')
    case('old-password-rejected','POST','/v1/auth/password-sessions',dict(phone=original,password='Security123'),expected=401,code='AUTHENTICATION_FAILED')
    third=login(original,'Changed123')
    fourth=login(original,'Changed123')
    case('phone-changed','PUT',phone_path,dict(currentPassword='Changed123',newPhone=replacement,code='123456'),third)
    for index,token in enumerate([third,fourth]):
        case(f'phone-revokes-session-{index}','DELETE','/v1/auth/session',token=token,expected=401,code='UNAUTHORIZED')
    case('old-phone-rejected','POST','/v1/auth/sms-codes',dict(phone=original,scene='LOGIN'),expected=404,code='USER_NOT_REGISTERED')
    final=login(replacement,'Changed123')
    case('changed-phone-login-and-logout','DELETE','/v1/auth/session',token=final)
    return cases
