"""Reusable merchant-staff parity scenarios without retained credentials, phones or invitation codes."""
import time


def exercise(request, db, activation_fixed=False):
    suffix = str(time.time_ns())[-8:]
    password = 'Roamly123'
    phones = {name: prefix + suffix for name, prefix in {
        'tenant': '131',
        'other_tenant': '132',
        'invitee': '133',
        'revokee': '134',
        'limited': '135',
        'applicant': '136',
        'bound': '137'
    }.items()}

    def register(phone):
        request('POST', '/v1/merchant/auth/sms-codes',
                body={'phone': phone, 'scene': 'REGISTRATION'}, expected=204)
        session = request('POST', '/v1/merchant/auth/registrations', body={
            'phone': phone,
            'code': '123456',
            'password': password,
            'confirmPassword': password
        })['data']
        current = request('GET', '/v1/merchant/auth/me', token=session['accessToken'])['data']
        return {'accessToken': session['accessToken'], 'id': current['id']}

    accounts = {name: register(phone) for name, phone in phones.items()}
    with db.cursor() as cursor:
        cursor.execute("SELECT id FROM shop WHERE status='ACTIVE' ORDER BY id DESC LIMIT 2")
        shop_ids = [row[0] for row in cursor.fetchall()]
        if len(shop_ids) < 2:
            raise AssertionError('Staff scenarios require two active shops')
        cursor.execute("""UPDATE merchant_account
                          SET role='TENANT',status='ACTIVE',shop_id=%s,version=version+1
                          WHERE id=%s""", (shop_ids[0], int(accounts['tenant']['id'])))
        cursor.execute("""UPDATE merchant_account
                          SET role='TENANT',status='ACTIVE',shop_id=%s,version=version+1
                          WHERE id=%s""", (shop_ids[1], int(accounts['other_tenant']['id'])))
        cursor.execute("""UPDATE merchant_account
                          SET role='MANAGER',status='ACTIVE',shop_id=%s,version=version+1
                          WHERE id=%s""", (shop_ids[1], int(accounts['bound']['id'])))
        application_id = 8_000_000_000_000 + int(suffix)
        cursor.execute("""INSERT INTO merchant_application(id,merchant_account_id,status,version)
                          VALUES(%s,%s,'DRAFT',0)""",
                       (application_id, int(accounts['applicant']['id'])))

    tokens = {name: value['accessToken'] for name, value in accounts.items()}
    ids = {name: value['id'] for name, value in accounts.items()}
    cases = []

    def call(name, method, path, body=None, token=None, expected=200, key=None):
        headers = {'Idempotency-Key': key} if key is not None else None
        value = request(method, path, body=body, token=token, expected=expected, headers=headers)
        case = {'name': name, 'status': expected}
        if isinstance(value, dict):
            case['code'] = value.get('code')
        cases.append(case)
        return value

    unauthorized = call('list-requires-merchant', 'GET', '/v1/merchant/staff', expected=401)
    assert unauthorized['code'] == 'UNAUTHORIZED'
    forbidden = call('list-requires-active-tenant', 'GET', '/v1/merchant/staff',
                     token=tokens['invitee'], expected=403)
    assert forbidden['code'] == 'MERCHANT_ACTIVATION_REQUIRED'
    call('list-invalid-page', 'GET', '/v1/merchant/staff?page=0',
         token=tokens['tenant'], expected=400)
    initial = call('list-empty-shop-staff', 'GET', '/v1/merchant/staff?page=1&size=20',
                   token=tokens['tenant'])
    assert initial['data']['page'] == 1 and initial['data']['size'] == 20
    assert all(item['id'] != ids['tenant'] for item in initial['data']['items'])
    cases[-1]['contract'] = {'tenantExcluded': True, 'idsAreStrings': True, 'page': 1, 'size': 20}

    call('invite-requires-idempotency-key', 'POST', '/v1/merchant/staff-invitations',
         {'phone': phones['invitee'], 'role': 'MANAGER'}, token=tokens['tenant'], expected=400)
    invalid_role = call('invite-validates-role', 'POST', '/v1/merchant/staff-invitations',
                        {'phone': phones['invitee'], 'role': 'TENANT'}, token=tokens['tenant'],
                        expected=400, key='staff-invalid-role')
    assert invalid_role['code'] == 'VALIDATION_FAILED'
    missing = call('invite-requires-registered-target', 'POST', '/v1/merchant/staff-invitations',
                   {'phone': '138' + suffix, 'role': 'MANAGER'}, token=tokens['tenant'],
                   expected=404, key='staff-missing-target')
    assert missing['code'] == 'MERCHANT_INVITEE_NOT_REGISTERED'
    has_application = call('invite-rejects-application-owner', 'POST', '/v1/merchant/staff-invitations',
                           {'phone': phones['applicant'], 'role': 'MANAGER'}, token=tokens['tenant'],
                           expected=409, key='staff-has-application')
    assert has_application['code'] == 'MERCHANT_INVITEE_HAS_APPLICATION'
    already_bound = call('invite-rejects-bound-account', 'POST', '/v1/merchant/staff-invitations',
                         {'phone': phones['bound'], 'role': 'MANAGER'}, token=tokens['tenant'],
                         expected=409, key='staff-already-bound')
    assert already_bound['code'] == 'MERCHANT_STAFF_ALREADY_BOUND'

    issue_key = 'staff-issue-' + suffix
    issued = call('invite-issued', 'POST', '/v1/merchant/staff-invitations',
                  {'phone': phones['invitee'], 'role': 'MANAGER'}, token=tokens['tenant'], key=issue_key)
    invitation = issued['data']
    invitation_id = invitation['id']
    credential = invitation['credentialCode']
    assert isinstance(invitation_id, str) and credential.isdigit() and len(credential) == 6
    assert invitation['status'] == 'PENDING' and 0 < invitation['remainingSeconds'] <= 60
    cases[-1]['contract'] = {
        'idIsString': True,
        'credentialIsSixDigits': True,
        'status': invitation['status'],
        'ttlAtMostSeconds': 60
    }
    replay = call('invite-idempotent-replay', 'POST', '/v1/merchant/staff-invitations',
                  {'phone': phones['invitee'], 'role': 'MANAGER'}, token=tokens['tenant'], key=issue_key)
    assert replay['data']['id'] == invitation_id and replay['data']['credentialCode'] == credential
    conflict = call('invite-idempotency-fingerprint-conflict', 'POST', '/v1/merchant/staff-invitations',
                    {'phone': phones['invitee'], 'role': 'VERIFIER'}, token=tokens['tenant'],
                    expected=409, key=issue_key)
    assert conflict['code'] == 'MERCHANT_INVITATION_IDEMPOTENCY_CONFLICT'
    active = call('invite-rejects-second-active-invitation', 'POST', '/v1/merchant/staff-invitations',
                  {'phone': phones['invitee'], 'role': 'MANAGER'}, token=tokens['tenant'],
                  expected=409, key='staff-second-' + suffix)
    assert active['code'] == 'MERCHANT_INVITATION_ALREADY_ACTIVE'

    call('accept-requires-login', 'POST', '/v1/merchant/staff-invitations/acceptance',
         {'credentialCode': credential}, expected=401, key='staff-accept-no-login')
    invalid_format = call('accept-validates-six-digits', 'POST', '/v1/merchant/staff-invitations/acceptance',
                          {'credentialCode': '12'}, token=tokens['limited'], expected=400,
                          key='staff-accept-format')
    assert invalid_format['code'] == 'VALIDATION_FAILED'
    for attempt in range(1, 5):
        wrong = call(f'accept-wrong-credential-{attempt}', 'POST',
                     '/v1/merchant/staff-invitations/acceptance', {'credentialCode': '000000'},
                     token=tokens['limited'], expected=400, key=f'staff-wrong-{attempt}')
        assert wrong['code'] == 'INVITATION_INVALID_OR_EXPIRED'
    limited = call('accept-fifth-failure-rate-limited', 'POST',
                   '/v1/merchant/staff-invitations/acceptance', {'credentialCode': '000000'},
                   token=tokens['limited'], expected=429, key='staff-wrong-5')
    assert limited['code'] == 'INVITATION_ATTEMPTS_LIMITED'
    blocked = call('accept-remains-rate-limited', 'POST',
                   '/v1/merchant/staff-invitations/acceptance', {'credentialCode': '000000'},
                   token=tokens['limited'], expected=429, key='staff-wrong-6')
    assert blocked['code'] == 'INVITATION_ATTEMPTS_LIMITED'

    accept_key = 'staff-accept-' + suffix
    accepted = call('accept-binds-staff', 'POST', '/v1/merchant/staff-invitations/acceptance',
                    {'credentialCode': credential}, token=tokens['invitee'], key=accept_key)
    assert accepted['data']['id'] == ids['invitee']
    assert accepted['data']['role'] == 'MANAGER' and accepted['data']['status'] == 'ACTIVE'
    cases[-1]['contract'] = {'role': 'MANAGER', 'status': 'ACTIVE', 'idIsString': True}
    accepted_replay = call('accept-idempotent-replay', 'POST',
                           '/v1/merchant/staff-invitations/acceptance',
                           {'credentialCode': credential}, token=tokens['invitee'], key=accept_key)
    assert accepted_replay['data']['id'] == ids['invitee']

    revoke_key = 'staff-revoke-issue-' + suffix
    revocable = call('revoke-fixture-issued', 'POST', '/v1/merchant/staff-invitations',
                     {'phone': phones['revokee'], 'role': 'VERIFIER'}, token=tokens['tenant'], key=revoke_key)
    revoked_id = revocable['data']['id']
    revoked_code = revocable['data']['credentialCode']
    hidden = call('revoke-hides-cross-shop-invitation', 'POST',
                  f'/v1/merchant/staff-invitations/{revoked_id}/revocation',
                  token=tokens['other_tenant'], expected=404, key='staff-cross-revoke')
    assert hidden['code'] == 'INVITATION_NOT_FOUND'
    revoked = call('revoke-pending-invitation', 'POST',
                   f'/v1/merchant/staff-invitations/{revoked_id}/revocation',
                   token=tokens['tenant'], key='staff-revoke-' + suffix)
    assert revoked['data']['status'] == 'REVOKED' and 'credentialCode' not in revoked['data']
    changed = call('revoke-rejects-replay-after-state-change', 'POST',
                   f'/v1/merchant/staff-invitations/{revoked_id}/revocation',
                   token=tokens['tenant'], expected=409, key='staff-revoke-' + suffix)
    assert changed['code'] == 'INVITATION_STATUS_CONFLICT'
    invalid_revoked = call('accept-rejects-revoked-invitation', 'POST',
                           '/v1/merchant/staff-invitations/acceptance',
                           {'credentialCode': revoked_code}, token=tokens['revokee'], expected=400,
                           key='staff-accept-revoked')
    assert invalid_revoked['code'] == 'INVITATION_INVALID_OR_EXPIRED'

    cross_staff = call('disable-hides-cross-shop-staff', 'POST',
                       f"/v1/merchant/staff/{ids['bound']}/disablement",
                       token=tokens['tenant'], expected=404, key='staff-cross-disable')
    assert cross_staff['code'] == 'MERCHANT_STAFF_NOT_FOUND'
    disabled = call('disable-staff', 'POST', f"/v1/merchant/staff/{ids['invitee']}/disablement",
                    token=tokens['tenant'], key='staff-disable-' + suffix)
    assert disabled['data']['status'] == 'DISABLED'
    revoked_session = call('disable-invalidates-staff-session', 'GET', '/v1/merchant/auth/me',
                           token=tokens['invitee'], expected=401)
    assert revoked_session['code'] == 'UNAUTHORIZED'
    if activation_fixed:
        activation = call('activate-staff', 'POST', f"/v1/merchant/staff/{ids['invitee']}/activation",
                          token=tokens['tenant'], key='staff-activate-' + suffix)
        assert activation['data']['status'] == 'ACTIVE'
        cases[-1]['fixedMonolithDefect'] = True
    else:
        activation = call('activate-existing-monolith-null-update-defect', 'POST',
                          f"/v1/merchant/staff/{ids['invitee']}/activation",
                          token=tokens['tenant'], expected=500, key='staff-activate-' + suffix)
        assert activation['code'] == 'INTERNAL_ERROR'
        cases[-1]['knownDefect'] = {
            'intendedBusinessResult': 'ACTIVE',
            'cause': 'null disabled fields omitted by persistence update and database check rejected the row'
        }
        with db.cursor() as cursor:
            cursor.execute("""UPDATE merchant_account
                              SET status='ACTIVE',disabled_source=NULL,disabled_reason=NULL,disabled_at=NULL,
                                  version=version+1
                              WHERE id=%s""", (int(ids['invitee']),))
    final_list = call('list-includes-new-staff', 'GET', '/v1/merchant/staff?page=1&size=100',
                      token=tokens['tenant'])
    selected = [item for item in final_list['data']['items'] if item['id'] == ids['invitee']]
    assert len(selected) == 1 and selected[0]['role'] == 'MANAGER' and selected[0]['status'] == 'ACTIVE'
    cases[-1]['contract'] = {'newStaffVisible': True, 'role': 'MANAGER', 'status': 'ACTIVE'}
    return cases
