"""Shared administrator-read scenarios for the real monolith and Gateway.

Only freshly created fixtures are changed to test live role/status checks. Evidence
normalizes their identifiers; credentials, names and session values are not stored.
"""
import secrets
from urllib.parse import urlencode

USERS = '/v1/admin/users'


def exercise(request, db):
    prefix = 'query-' + secrets.token_hex(5)
    fixtures = {}
    cases = []
    roles = [('root', 'PLATFORM_ADMIN', 'ACTIVE', 0),
             ('reviewer', 'MERCHANT_REVIEWER', 'ACTIVE', 0),
             ('finance', 'FINANCE', 'ACTIVE', 0),
             ('support', 'CUSTOMER_SERVICE', 'ACTIVE', 0),
             ('disabled', 'FINANCE', 'DISABLED', 0),
             ('forced', 'PLATFORM_ADMIN', 'ACTIVE', 1)]
    with db.cursor() as cur:
        for label, role, status, forced in roles:
            username = prefix + '-' + label
            cur.execute('INSERT INTO admin_user(username,password_hash,display_name,role,status,force_password_change,version) '
                'VALUES(%s,%s,%s,%s,%s,%s,0)', (username,
                '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO',
                '查询验收-' + label + '-' + prefix, role, status, forced))
            fixtures[label] = dict(id=str(cur.lastrowid), username=username)

    def login(label):
        value = request('POST', '/v1/admin/auth/login',
                        dict(username=fixtures[label]['username'], password='Roamly123'))
        return value['data']['token']

    def case(name, path, token=None, status=200, code=None):
        value = request('GET', path, token=token, expected=status)
        if code is not None:
            assert value['code'] == code, name
        # Query values and fixture IDs are omitted from evidence.
        route = USERS if path.split('?')[0] == USERS else USERS + '/{adminUserId}'
        cases.append(dict(name=name, method='GET', path=route, status=status, errorCode=code))
        return value

    def query(name, token, labels, total=None, **filters):
        params = {'keyword': prefix, **filters}
        data = case(name, USERS + '?' + urlencode(params), token)['data']
        assert data['total'] == (len(labels) if total is None else total), name
        assert data['page'] == int(params.get('page', 1)) and data['size'] == int(params.get('size', 20))
        assert [x['id'] for x in data['items']] == [fixtures[x]['id'] for x in labels], name
        assert all(isinstance(x['id'], str) for x in data['items'])
        assert all('passwordHash' not in x and 'createdBy' not in x for x in data['items'])
        cases[-1]['page'] = data['page']; cases[-1]['size'] = data['size']
        cases[-1]['total'] = data['total']; cases[-1]['fixtureOrder'] = labels
        return data

    case('anonymous-list', USERS, status=401, code='UNAUTHORIZED')
    case('anonymous-detail', USERS + '/' + fixtures['root']['id'], status=401, code='UNAUTHORIZED')
    tokens = {label: login(label) for label in ['root', 'reviewer', 'finance', 'support', 'forced']}
    root = tokens['root']
    for label in ['reviewer', 'finance', 'support']:
        case(label + '-list-forbidden', USERS, tokens[label], 403, 'ADMIN_FORBIDDEN')
        case(label + '-invalid-target-still-forbidden', USERS + '/bad', tokens[label], 403, 'ADMIN_FORBIDDEN')
    case('forced-change-list-forbidden', USERS, tokens['forced'], 403, 'PASSWORD_CHANGE_REQUIRED')
    case('forced-change-detail-forbidden', USERS + '/bad', tokens['forced'], 403, 'PASSWORD_CHANGE_REQUIRED')
    assert request('GET', '/v1/admin/auth/me', token=tokens['forced'])['data']['forcePasswordChange'] is True
    all_labels = [r[0] for r in roles]
    all_data = query('all-fixtures-stable-order', root, all_labels)
    query('first-page', root, all_labels[:2], total=6, size=2)
    query('second-page', root, all_labels[2:4], total=6, size=2, page=2)
    query('out-of-range-page', root, [], total=6, page=2147483647, size=100)
    query('role-filter-before-paging', root, ['finance'], total=2, role='FINANCE', size=1)
    query('combined-filter', root, ['disabled'], role='FINANCE', status='DISABLED')
    query('combined-filter-empty-page', root, [], total=1, role='FINANCE', status='DISABLED', size=1, page=2)
    query('trimmed-keyword', root, ['reviewer'], keyword='  ' + fixtures['reviewer']['username'] + '  ')
    query('display-name-keyword', root, ['reviewer'], keyword='查询验收-reviewer-' + prefix)
    query('like-wildcard-preserved', root, all_labels, keyword=prefix + '-%')
    query('sql-injection-is-literal', root, [], keyword="' OR 1=1 --")
    target = fixtures['disabled']['id']
    detail = case('disabled-target-readable', USERS + '/' + target, root)['data']
    assert detail == all_data['items'][4]
    assert set(detail) == {'id','username','displayName','role','roleLabel','status','statusLabel',
                           'forcePasswordChange','version','createTime','updateTime'}
    cases[-1]['fields'] = sorted(detail)
    assert detail['role'] == 'FINANCE' and detail['status'] == 'DISABLED' and detail['version'] == 0
    for value in ['0', '-1', 'bad', '9223372036854775808']:
        case('invalid-id-' + value, USERS + '/' + value, root, 400, 'INVALID_ID')
    case('missing-target', USERS + '/9223372036854770000', root, 404, 'ADMIN_USER_NOT_FOUND')
    for key, value in [('page',0),('size',0),('size',101)]:
        case(f'invalid-{key}-{value}', USERS + '?' + urlencode({key:value}), root, 400, 'VALIDATION_FAILED')
    for key in ['role', 'status']:
        case('invalid-' + key, USERS + '?' + urlencode({key:'INVALID'}), root, 400, 'INVALID_PARAMETER')

    phone = '135' + f'{secrets.randbelow(100_000_000):08d}'
    request('POST','/v1/auth/sms-codes',dict(phone=phone,scene='REGISTRATION'),expected=204)
    consumer = request('POST','/v1/auth/registrations',dict(phone=phone,code='123456',
        password='QueryTest123',confirmPassword='QueryTest123'))['data']['accessToken']
    case('consumer-token-forbidden', USERS, consumer, 401, 'UNAUTHORIZED')
    request('DELETE','/v1/auth/session',token=consumer,expected=204)

    with db.cursor() as cur:
        cur.execute("UPDATE admin_user SET role='FINANCE' WHERE id=%s", (fixtures['root']['id'],))
    case('existing-token-observes-role-change', USERS, root, 403, 'ADMIN_FORBIDDEN')
    with db.cursor() as cur:
        cur.execute("UPDATE admin_user SET status='DISABLED' WHERE id=%s", (fixtures['root']['id'],))
    case('existing-token-observes-disablement', USERS, root, 401, 'UNAUTHORIZED')
    for label, token in tokens.items():
        if label != 'root':
            request('POST','/v1/admin/auth/logout',token=token,expected=204)
    return cases
