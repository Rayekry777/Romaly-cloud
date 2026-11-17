"""Administrator password/session parity, with newly inserted isolated fixtures."""
import secrets


def seed(db):
    """Only add new test accounts; never update an existing administrator."""
    names = ['parity-' + secrets.token_hex(8), 'disabled-' + secrets.token_hex(8)]
    with db.cursor() as cur:
        for name, status in zip(names, ['ACTIVE', 'DISABLED']):
            cur.execute('INSERT INTO admin_user '
                '(username,password_hash,display_name,role,status,force_password_change,version) '
                'VALUES (%s,%s,%s,%s,%s,1,0)', (name,
                '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO',
                '认证边界验收', 'PLATFORM_ADMIN', status))
    return names


def exercise(request, db):
    name, disabled = seed(db)
    cases = []
    login_path = '/v1/admin/auth/login'
    password_path = '/v1/admin/auth/password'
    me_path = '/v1/admin/auth/me'

    def case(label, method, path, body=None, token=None, expected=200, code=None):
        value = request(method, path, body, token, expected)
        if code is not None:
            assert value['code'] == code, label
        cases.append(dict(name=label, method=method, path=path, status=expected, errorCode=code))
        return value

    body = dict(currentPassword='Roamly123', newPassword='Changed123')
    case('anonymous-password-change', 'PUT', password_path, body, expected=401, code='UNAUTHORIZED')
    case('username-whitespace-validation', 'POST', login_path,
         dict(username=' ' + name + ' ', password='Roamly123'), expected=400, code='VALIDATION_FAILED')
    first = case('normalized-administrator-login', 'POST', login_path,
                 dict(username=name.upper(), password='Roamly123'))['data']
    assert first['forcePasswordChange'] is True
    second = case('independent-administrator-session', 'POST', login_path,
                  dict(username=name, password='Roamly123'))['data']
    token = first['token']
    assert token != second['token']
    before = case('forced-change-current-summary', 'GET', me_path, token=token)['data']
    assert isinstance(before['id'], str) and before['id'].isdigit()
    assert before['forcePasswordChange'] is True and before['role'] == 'PLATFORM_ADMIN'
    case('administrator-token-not-consumer', 'GET', '/v1/users/me', token=token,
         expected=401, code='UNAUTHORIZED')
    case('password-complexity', 'PUT', password_path, dict(body, newPassword='weak'),
         token, 400, 'VALIDATION_FAILED')
    case('wrong-current-password', 'PUT', password_path, dict(body, currentPassword='Wrong123'),
         token, 400, 'CURRENT_PASSWORD_INVALID')
    case('unchanged-password', 'PUT', password_path, dict(body, newPassword='Roamly123'),
         token, 400, 'PASSWORD_UNCHANGED')
    assert case('rejected-password-keeps-session', 'GET', me_path, token=token)['data'] == before
    case('change-password', 'PUT', password_path, body, token, 204)
    for index, old in enumerate([token, second['token']]):
        case(f'password-revokes-session-{index}', 'GET', me_path, token=old,
             expected=401, code='UNAUTHORIZED')
    case('old-password-rejected', 'POST', login_path, dict(username=name, password='Roamly123'),
         expected=401, code='AUTHENTICATION_FAILED')
    login = case('new-password-login', 'POST', login_path, dict(username=name, password='Changed123'))['data']
    assert login['forcePasswordChange'] is False
    after = case('new-password-clears-forced-change', 'GET', me_path, token=login['token'])['data']
    assert after['forcePasswordChange'] is False and after['id'] == before['id']
    with db.cursor() as cur:
        cur.execute('SELECT version,force_password_change FROM admin_user WHERE username=%s', (name,))
        assert tuple(cur.fetchone()) == (1, 0)
    case('administrator-logout', 'POST', '/v1/admin/auth/logout', token=login['token'], expected=204)
    case('revoked-administrator-session', 'GET', me_path, token=login['token'],
         expected=401, code='UNAUTHORIZED')
    case('disabled-administrator-login', 'POST', login_path, dict(username=disabled, password='Roamly123'),
         expected=401, code='AUTHENTICATION_FAILED')
    for i in range(4):
        request('POST', login_path, dict(username=name, password='Wrong123'), expected=401)
    case('fifth-failure-locks-account', 'POST', login_path, dict(username=name, password='Wrong123'),
         expected=429, code='ADMIN_ACCOUNT_LOCKED')
    case('correct-password-cannot-bypass-lock', 'POST', login_path, dict(username=name, password='Changed123'),
         expected=429, code='ADMIN_ACCOUNT_LOCKED')
    return cases
