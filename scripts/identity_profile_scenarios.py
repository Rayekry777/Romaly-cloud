"""Exercise the same private-profile boundaries against both actual backends.

Only normalized behavior is returned; generated accounts and their sessions never
enter the evidence. Concurrent requests use a new account and retain its result.
"""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
import secrets

PROFILE = '/v1/users/me/profile'
NICKNAME = '/v1/users/me/nickname'
SHANGHAI = timezone(timedelta(hours=8))


def exercise(request):
    cases = []

    def record(name, method, path, body=None, token=None, expected=200, code=None):
        value = request(method, path, body, token, expected)
        if code is not None:
            assert value['code'] == code, name
        cases.append(dict(name=name, method=method, path=path, status=expected, errorCode=code))
        return value

    def register():
        phone = '136' + f'{secrets.randbelow(100_000_000):08d}'
        request('POST', '/v1/auth/sms-codes', dict(phone=phone, scene='REGISTRATION'), expected=204)
        value = request('POST', '/v1/auth/registrations', dict(phone=phone, code='123456',
                        password='Profile123', confirmPassword='Profile123'))
        return value['data']['accessToken'], phone

    token, phone = register()
    record('anonymous-profile-read', 'GET', PROFILE, expected=401, code='UNAUTHORIZED')
    record('anonymous-profile-update', 'PUT', PROFILE, dict(gender='MALE'), expected=401, code='UNAUTHORIZED')
    record('anonymous-nickname-update', 'PUT', NICKNAME, dict(nickName='测试昵称'), expected=401, code='UNAUTHORIZED')
    original = record('private-profile-shape', 'GET', PROFILE, token=token)['data']
    assert set(original) == {'id', 'nickName', 'icon', 'phone', 'gender', 'nicknameEditable'}, sorted(original)
    assert isinstance(original['id'], str) and original['id'].isdigit()
    assert original['phone'] == phone and original['gender'] == 'UNDISCLOSED'
    assert original['nicknameEditable'] is True
    record('required-gender', 'PUT', PROFILE, {}, token, 400, 'VALIDATION_FAILED')
    updated = record('gender-and-birthday-update', 'PUT', PROFILE,
                     dict(gender='FEMALE', birthday='1990-01-01'), token)['data']
    assert updated['gender'] == 'FEMALE' and updated['birthday'] == '1990-01-01'
    assert updated['id'] == original['id'] and updated['phone'] == phone
    persisted = record('profile-update-persisted', 'GET', PROFILE, token=token)['data']
    assert persisted == updated
    record('future-birthday-validation', 'PUT', PROFILE,
           dict(gender='MALE', birthday='2999-01-01'), token, 400, 'VALIDATION_FAILED')
    unchanged = record('invalid-profile-does-not-write', 'GET', PROFILE, token=token)['data']
    assert unchanged == updated
    # The original ORM omits null birthday columns during updates. Preserve this
    # existing HTTP behavior; changing it to clear the date would change business results.
    retained = record('null-birthday-retains-existing-date', 'PUT', PROFILE,
                      dict(gender='UNDISCLOSED', birthday=None), token)['data']
    assert retained['gender'] == 'UNDISCLOSED' and retained['birthday'] == '1990-01-01'
    record('blank-nickname', 'PUT', NICKNAME, dict(nickName='  '), token, 400, 'VALIDATION_FAILED')
    record('oversize-nickname', 'PUT', NICKNAME, dict(nickName='名' * 17), token, 400, 'VALIDATION_FAILED')
    record('trimmed-nickname-too-short', 'PUT', NICKNAME, dict(nickName=' a '), token, 400, 'NICKNAME_INVALID')
    record('unchanged-nickname', 'PUT', NICKNAME, dict(nickName=original['nickName']),
           token, 400, 'NICKNAME_UNCHANGED')
    renamed = record('nickname-trims-and-updates-once', 'PUT', NICKNAME,
                     dict(nickName='  资料验收昵称  '), token)['data']
    assert renamed['nickName'] == '资料验收昵称' and renamed['nicknameEditable'] is False
    editable_at = datetime.fromisoformat(renamed['nicknameEditableAt'])
    assert editable_at.time() == datetime.min.time()
    assert editable_at.date() == datetime.now(SHANGHAI).date() + timedelta(days=1)
    record('same-nickname-error-precedes-rate-limit', 'PUT', NICKNAME,
           dict(nickName='资料验收昵称'), token, 400, 'NICKNAME_UNCHANGED')
    record('second-daily-change-rejected', 'PUT', NICKNAME,
           dict(nickName='第二次昵称'), token, 429, 'NICKNAME_CHANGE_LIMITED')
    after = record('limited-change-does-not-write', 'GET', PROFILE, token=token)['data']
    assert after == renamed
    other, _ = register()
    other_profile = record('another-account-profile-isolation', 'GET', PROFILE, token=other)['data']
    assert other_profile['id'] != original['id'] and 'birthday' not in other_profile
    assert other_profile['nicknameEditable'] is True

    def race(nickname):
        # Transport returns the actual response without retrying a failed command.
        return request('PUT', NICKNAME, dict(nickName=nickname), other, None)

    with ThreadPoolExecutor(max_workers=2) as pool:
        outcomes = list(pool.map(race, ['并发昵称甲', '并发昵称乙']))
    assert sorted(status for status, _ in outcomes) == [200, 429]
    winner = next(value['data']['nickName'] for status, value in outcomes if status == 200)
    loser = next(value for status, value in outcomes if status == 429)
    assert loser['code'] == 'NICKNAME_CHANGE_LIMITED'
    cases.append(dict(name='concurrent-nickname-one-winner', method='PUT', path=NICKNAME,
                      statuses=[200, 429], errorCode='NICKNAME_CHANGE_LIMITED'))
    final = record('concurrent-result-persisted', 'GET', PROFILE, token=other)['data']
    assert final['nickName'] == winner and final['nicknameEditable'] is False
    request('DELETE', '/v1/auth/session', token=token, expected=204)
    request('DELETE', '/v1/auth/session', token=other, expected=204)
    return cases
