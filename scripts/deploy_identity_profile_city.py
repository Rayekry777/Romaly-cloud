"""Deploy three committed images and verify public profile/city parity on the VM.

Only this file is a deployment entry point. Importing or compiling it performs no
network action. Secret env files are immutable additions; existing env files and
data volumes are preserved. A failed gate restores the previous three images.
"""
from datetime import datetime, timezone
import base64
import copy
import hashlib
import json
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import time
import urllib.error
import urllib.request
import uuid

from cryptography.hazmat.primitives.serialization import (
    Encoding, PublicFormat, load_der_private_key)
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
import pymysql
import yaml

from artifact_integrity import require_embedded_dependencies
from deploy_trade_redemption_confirmation import (
    actual_openapi, append_env, capture, target, wait_for_discovery)
from remote import HOST, REMOTE_ROOT, connect, execute
from service_identity_keys import generate
from service_request_trace import signed_trace_context
from verify_finance_refund_query import PASSWORD_HASH, verify_refs
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
SERVICES = ('content', 'merchant', 'identity')
CONTAINERS = {name: 'roamly-cloud-' + name + '-1' for name in SERVICES}
JARS = {name: ROOT / f'roamly-{name}/target/roamly-{name}-1.0.0-SNAPSHOT.jar'
        for name in SERVICES}
PUBLIC_PROFILE = '/v1/users/{userId}/profile'
PUBLIC_CITY = '/v1/users/me/city-preference'
INTERNAL = {
    'content': '/internal/v1/users/{userId}/profile-counts',
    'merchant': '/internal/v1/cities/{cityCode}/profile-availability'}
IDENTITIES = {
    'content': ('identity-profile-counts-v1', 'content.user-profile.read', 'PROFILE_COUNTS'),
    'merchant': ('identity-profile-city-v1', 'merchant.city.profile-read', 'PROFILE_CITY')}
TRACE = '00-12345678901234567890123456789012-1234567890123456-01'
SOURCES = ['roamly-api', 'roamly-clients', 'roamly-infrastructure',
           'roamly-identity', 'roamly-content', 'roamly-merchant', 'pom.xml',
           'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
           'scripts/deploy_identity_profile_city.py',
           'scripts/deploy_trade_redemption_confirmation.py',
           'scripts/service_identity_keys.py', 'scripts/service_request_trace.py',
           'scripts/verify_finance_refund_query.py', 'scripts/verify_nacos.py',
           'scripts/artifact_integrity.py', 'scripts/remote.py', 'scripts/vm_tunnel.py']


def ensure_identities(ssh):
    """Create independent versioned key pairs and immutable 600 env additions."""
    directory = REMOTE_ROOT + '/identity-profile-city'
    paths, credentials = {}, {}
    with ssh.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)
        if sftp.stat(directory).st_mode & 0o077:
            raise RuntimeError('Identity profile key directory requires mode 700')

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing identity profile credentials differ; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Identity profile credentials require mode 600')

        for owner, (key_id, scope, prefix) in IDENTITIES.items():
            credential_path = directory + '/' + owner + '-credentials-v1.json'
            try:
                with sftp.open(credential_path) as stream:
                    credential = json.loads(stream.read())
            except FileNotFoundError:
                private, trust = generate('roamly-identity', key_id, [scope])
                credential = {'privateKey': private, 'trustedKeys': json.loads(trust)}
                immutable(credential_path, json.dumps(credential, separators=(',', ':')))
            if sftp.stat(credential_path).st_mode & 0o077:
                raise RuntimeError('Identity profile credentials require mode 600')
            trust = credential.get('trustedKeys', {})
            entry = trust.get(key_id, {})
            if set(trust) != {key_id} or entry.get('caller') != 'roamly-identity' \
                    or entry.get('scopes') != [scope]:
                raise RuntimeError('Identity profile caller or scope differs')
            private = load_der_private_key(base64.b64decode(credential['privateKey']), None)
            if not isinstance(private, Ed25519PrivateKey):
                raise RuntimeError('Identity profile credentials must use Ed25519')
            public = base64.b64encode(private.public_key().public_bytes(
                Encoding.DER, PublicFormat.SubjectPublicKeyInfo)).decode()
            if public != entry.get('publicKey'):
                raise RuntimeError('Identity profile private/public key pair differs')
            caller = (f'RAY_INTERNAL_{prefix}_KEY_ID={key_id}\n'
                      f'RAY_INTERNAL_{prefix}_PRIVATE_KEY=' + credential['privateKey'] + '\n')
            receiver = (f'RAY_INTERNAL_{prefix}_TRUSTED_KEYS='
                        + json.dumps(trust, sort_keys=True, separators=(',', ':')) + '\n')
            paths[owner] = {}
            for role, content in (('caller', caller), ('receiver', receiver)):
                path = directory + '/' + owner + '-' + role + '-' \
                    + hashlib.sha256(content.encode()).hexdigest()[:16] + '.env'
                immutable(path, content)
                paths[owner][role] = path
            paths[owner]['credentials'] = credential_path
            credentials[owner] = credential
        if credentials['content']['privateKey'] == credentials['merchant']['privateKey']:
            raise RuntimeError('Independent profile scopes must not share private keys')
    return paths, credentials


def request(method, path, body=None, token=None, expected=200, code=None,
            base=None, headers=None, raw=None):
    """Return bounded HTTP facts; no response payload or credential is logged."""
    supplied = {'Accept': 'application/json', 'Content-Type': 'application/json',
                'X-Roamly-Request-Id': 'profile-city-verify-' + uuid.uuid4().hex}
    supplied.update(headers or {})
    if token:
        supplied['Authorization'] = 'Bearer ' + token
    payload = raw if raw is not None else (None if body is None else json.dumps(
        body, separators=(',', ':')).encode())
    call = urllib.request.Request((base or f'http://{HOST}:18080/api') + path,
                                  data=payload, headers=supplied, method=method)
    try:
        response = urllib.request.urlopen(call, timeout=25)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        status, value = response.status, response.read()
    try:
        result = json.loads(value) if value else None
    except (ValueError, UnicodeDecodeError):
        result = None
    accepted = expected if isinstance(expected, tuple) else (expected,)
    if status not in accepted:
        actual_code = result.get('code') if isinstance(result, dict) else None
        raise AssertionError(f'{method} profile/city request expected {expected}, got {status} ({actual_code})')
    if code is not None and (not isinstance(result, dict) or result.get('code') != code):
        raise AssertionError('Profile/city error code differs: expected ' + code)
    if status == 204 and value:
        raise AssertionError('City preference 204 must have no response body')
    return result


def wait_for_request(method, path, body=None, token=None, expected=200, timeout=75):
    """Wait until the recovered authority is usable, not merely registered."""
    deadline = time.monotonic() + timeout
    last_error = None
    while time.monotonic() < deadline:
        try:
            return request(method, path, body, token=token, expected=expected)
        except AssertionError as error:
            last_error = error
            time.sleep(2)
    raise AssertionError('Recovered profile/city authority did not become usable') from last_error


def signed_headers(credential, owner, path, request_id=None):
    """Match ServiceRequestProof, binding the audience and canonical trace context."""
    key_id = next(iter(credential['trustedKeys']))
    private = load_der_private_key(base64.b64decode(credential['privateKey']), None)
    request_id = request_id or 'profile-internal-verify-' + uuid.uuid4().hex
    prefix = f'v1.{key_id}.{int(time.time())}.{uuid.uuid4()}'
    values = ['roamly-service-request-v1', prefix, 'roamly-' + owner,
              'roamly-identity', 'GET', path, None, request_id,
              signed_trace_context(TRACE), None, None, None, hashlib.sha256(b'').hexdigest()]
    message = '.'.join(base64.urlsafe_b64encode((value or '').encode()).decode().rstrip('=')
                       for value in values).encode()
    proof = prefix + '.' + base64.urlsafe_b64encode(private.sign(message)).decode().rstrip('=')
    return {'X-Roamly-Caller': 'roamly-identity', 'X-Roamly-Request-Id': request_id,
            'traceparent': TRACE, 'X-Roamly-Service-Token': proof}


def read_core(ssh):
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        return dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                    if '=' in line and not line.startswith('#'))


def query_one(database, sql, values=()):
    with database.cursor() as cursor:
        cursor.execute(sql, values)
        return cursor.fetchone()


def migrations(database):
    with database.cursor() as cursor:
        cursor.execute('SELECT version,success FROM flyway_schema_history ORDER BY installed_rank')
        return [(str(version), bool(ok)) for version, ok in cursor.fetchall()]


def nonces(database):
    with database.cursor() as cursor:
        cursor.execute("SELECT idempotency_key FROM command_deduplication "
                       "WHERE caller_service='roamly-identity' AND command_type='PROFILE_READ_NONCE'")
        return {row[0] for row in cursor.fetchall()}


def verify_documents(ssh):
    documents = {}
    for name in SERVICES:
        documents[name] = actual_openapi(ssh, name)
        verify_refs(documents[name])
        seen = set()
        for item in documents[name]['paths'].values():
            for method, operation in item.items():
                if method not in {'get', 'put', 'post', 'patch', 'delete'}:
                    continue
                operation_id = operation['operationId']
                if operation_id in seen:
                    raise AssertionError(name + ' OpenAPI operation ID is not unique')
                seen.add(operation_id)
        with forward(ssh, container_ip(ssh, CONTAINERS[name]), 8080) as port:
            base = f'http://127.0.0.1:{port}'
            for path, status in (('/doc.html', 200), ('/swagger-ui.html', 404),
                                 ('/swagger-ui/index.html', 404)):
                request('GET', path, expected=status, base=base)
    identity = documents['identity']
    profile = identity['paths'][PUBLIC_PROFILE]['get']
    city = identity['paths'][PUBLIC_CITY]['put']
    if profile['operationId'] != 'UserController_profile' or profile.get('security') not in (None, []) \
            or not {'200', '400', '404', '503'} <= set(profile['responses']):
        raise AssertionError('Public profile OpenAPI operation differs')
    properties = identity['components']['schemas']['PublicUserProfileVO']['properties']
    if set(properties) != {'id', 'nickName', 'icon', 'gender', 'followee', 'fans', 'postCount'} \
            or properties['id'].get('type') != 'string':
        raise AssertionError('Public profile OpenAPI seven-field schema differs')
    response = profile['responses']['200']['content']['application/json']['schema']
    if response.get('properties', {}).get('data', {}).get('$ref') != '#/components/schemas/PublicUserProfileVO':
        raise AssertionError('Public profile OpenAPI resolves to a private/shared result schema')
    city_schema = identity['components']['schemas']['CityPreferenceUpdateDTO']['properties']['cityCode']
    if city['operationId'] != 'UserController_updateCityPreference' \
            or city.get('security') != [{'BearerAuth': []}] or '204' not in city['responses'] \
            or '200' in city['responses'] or city_schema.get('pattern') != '^[A-Za-z0-9_-]{1,16}$':
        raise AssertionError('City preference OpenAPI operation/status/pattern differs')
    for owner, operation_id in (('content', 'getUserProfileCounts'),
                                 ('merchant', 'InternalProfileCityController_read')):
        operation = documents[owner]['paths'][INTERNAL[owner]]['get']
        if operation['operationId'] != operation_id or operation.get('security') != [{'ServiceIdentity': []}]:
            raise AssertionError(owner + ' profile authority OpenAPI differs')
        if any(parameter.get('name', '').endswith('verified-path') or parameter.get('name') == 'verifiedPath'
               for parameter in operation.get('parameters', [])):
            raise AssertionError('Server verification attribute leaked into OpenAPI input')
    return documents


def verify_internal(ssh, credentials, user_id, city_code):
    for owner, value in (('content', str(user_id)), ('merchant', city_code)):
        path = INTERNAL[owner].format(userId=value, cityCode=value)
        wrong_owner = 'merchant' if owner == 'content' else 'content'
        with forward(ssh, container_ip(ssh, CONTAINERS[owner]), 8080) as port:
            base = f'http://127.0.0.1:{port}'
            request('GET', path, expected=401, base=base, code='INVALID_SERVICE_IDENTITY')
            headers = signed_headers(credentials[owner], owner, path)
            result = request('GET', path, headers=headers, base=base)
            if owner == 'content' and (result.get('userId') != str(user_id)
                                      or [result.get(key) for key in ('followee', 'fans', 'postCount')] != [2, 2, 2]):
                raise AssertionError('Signed content authority count differs')
            if owner == 'merchant' and result != {'code': city_code}:
                raise AssertionError('Signed merchant authority receipt differs')
            request('GET', path, headers=headers, base=base, expected=401, code='SERVICE_REQUEST_REPLAYED')
            request('GET', path, headers=signed_headers(credentials[wrong_owner], owner, path),
                    base=base, expected=401, code='INVALID_SERVICE_IDENTITY')
            request('GET', path, headers=signed_headers(credentials[owner], wrong_owner, path),
                    base=base, expected=401, code='INVALID_SERVICE_IDENTITY')
            bad_proof = signed_headers(credentials[owner], owner, path)
            bad_proof['X-Roamly-Service-Token'] += 'x'
            request('GET', path, headers=bad_proof, base=base, expected=401, code='INVALID_SERVICE_IDENTITY')
            for forbidden in ('Authorization', 'TX_XID', 'Idempotency-Key'):
                blocked = signed_headers(credentials[owner], owner, path)
                blocked[forbidden] = 'forbidden-fixture-context'
                request('GET', path, headers=blocked, base=base, expected=403, code='SERVICE_SCOPE_DENIED')
            aliases = ('0' + value, '+' + value, '%31', value + ';alias=x') if owner == 'content' \
                else ('bad.code', '%33%31%30%31%30%30', value + ';alias=x')
            for alias in aliases:
                alternative = INTERNAL[owner].format(userId=alias, cityCode=alias)
                request('GET', alternative, expected=401, base=base)
                request('GET', alternative, headers=signed_headers(credentials[owner], owner, alternative),
                        expected=403, base=base, code='SERVICE_SCOPE_DENIED')
        request('GET', path, expected=404)


def verify(ssh, release, credentials):
    """Own all fixture rows and clean scoped nonces even after a failed check."""
    core = read_core(ssh)
    suffix = f'{secrets.randbelow(10**8):08d}'
    city, disabled, missing_city = 'P' + suffix + '_-Ab123', 'D' + suffix, 'N' + suffix
    orphan = 9_007_199_254_740_993 + secrets.randbelow(10**7)
    phones = ('135' + suffix, '136' + suffix)
    databases, before_nonces, histories = {}, {}, {}
    created = {'user': [], 'user_profile': [], 'follow': [], 'post': [], 'content_section': [], 'city': []}
    tokens, stopped, checks = [], set(), []
    documents, fixture_zero = {}, False
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        try:
            for name in SERVICES:
                databases[name] = pymysql.connect(host='127.0.0.1', port=port,
                    user='roamly_' + name, password=core[name.upper() + '_DB_PASSWORD'],
                    database='roamly_' + name, charset='utf8mb4', autocommit=True)
                histories[name] = migrations(databases[name])
                versions = {'content': {'1', '2', '3'}, 'merchant': {'1', '2', '3', '4'}, 'identity': {'1', '2'}}[name]
                if not versions <= {version for version, ok in histories[name] if ok} \
                        or not all(ok for _, ok in histories[name]):
                    raise AssertionError(name + ' expected V2/V3/V4 Flyway history is not successful')
                other = {'identity': 'roamly_merchant.city', 'content': 'roamly_identity.user',
                         'merchant': 'roamly_content.post'}[name]
                try:
                    query_one(databases[name], 'SELECT * FROM ' + other + ' LIMIT 1')
                    raise AssertionError(name + ' account unexpectedly reads another database')
                except pymysql.MySQLError as error:
                    if error.args[0] != 1142:
                        raise AssertionError(name + ' cross-database SELECT must fail with MySQL 1142') from None
                if name in ('content', 'merchant'):
                    before_nonces[name] = nonces(databases[name])
            identity, content, merchant = (databases[name] for name in ('identity', 'content', 'merchant'))
            with identity.cursor() as cursor:
                for phone, label in zip(phones, ('公开资料验收', '缺资料验收')):
                    cursor.execute('INSERT INTO user(phone,password_hash,nick_name,icon) VALUES(%s,%s,%s,%s)',
                                   (phone, PASSWORD_HASH, label, 'profile-fixture/icon.png'))
                    created['user'].append(cursor.lastrowid)
                user_id, missing_profile = created['user']
                cursor.execute("INSERT INTO user_profile(user_id,gender,birthday,current_city_code) "
                               "VALUES(%s,'FEMALE','1990-01-02','330100')", (user_id,))
                created['user_profile'].append(user_id)
            with merchant.cursor() as cursor:
                for code, status in ((city, 1), (disabled, 0)):
                    cursor.execute('INSERT INTO city(code,name,status,sort) VALUES(%s,%s,%s,0)',
                                   (code, '资料城市' + suffix, status))
                    created['city'].append(code)
            with content.cursor() as cursor:
                cursor.execute("INSERT INTO content_section(code,name,status,sort) VALUES(%s,%s,0,0)",
                               ('profile-' + suffix, '停用统计分区' + suffix))
                section = cursor.lastrowid
                created['content_section'].append(section)
                for source, destination in ((user_id, missing_profile), (user_id, orphan),
                                            (missing_profile, user_id), (orphan, user_id)):
                    cursor.execute('INSERT INTO follow(user_id,follow_user_id) VALUES(%s,%s)', (source, destination))
                    created['follow'].append(cursor.lastrowid)
                for index, status in enumerate((0, 0, 1, 2)):
                    cursor.execute('INSERT INTO post(user_id,section_id,city_code,content,status) VALUES(%s,%s,%s,%s,%s)',
                                   (user_id, section, city if index == 0 else disabled, '统计验收动态', status))
                    created['post'].append(cursor.lastrowid)
            for phone in phones:
                result = request('POST', '/v1/auth/password-sessions', {'phone': phone, 'password': 'Roamly123'})
                tokens.append(result['data']['accessToken'])
            profile_path = PUBLIC_PROFILE.format(userId=user_id)
            expected = {'id': str(user_id), 'nickName': '公开资料验收', 'icon': 'profile-fixture/icon.png',
                        'gender': 'FEMALE', 'followee': 2, 'fans': 2, 'postCount': 2}
            if request('GET', profile_path)['data'] != expected \
                    or request('GET', profile_path, token='invalid-profile-fixture-token')['data'] != expected:
                raise AssertionError('Anonymous/invalid Bearer public seven-field profile differs')
            empty = request('GET', PUBLIC_PROFILE.format(userId=missing_profile))['data']
            if set(empty) != set(expected) or empty['gender'] != 'UNDISCLOSED' \
                    or [empty[key] for key in ('followee', 'fans', 'postCount')] != [1, 1, 0]:
                raise AssertionError('Missing profile must remain public with raw relation counts and undisclosed gender')
            request('GET', PUBLIC_PROFILE.format(userId=orphan), expected=404, code='USER_NOT_FOUND')
            request('GET', PUBLIC_PROFILE.format(userId='invalid'), expected=400, code='INVALID_ID')
            checks.append('Gateway anonymous/invalid-Bearer exact seven-field profile and string IDs; raw counts include orphan relations and disabled section/city; only normal posts count')

            profile_sql = 'SELECT user_id,gender,birthday,current_city_code,create_time FROM user_profile WHERE user_id=%s'
            original = query_one(identity, profile_sql, (user_id,))
            request('PUT', PUBLIC_CITY, {'cityCode': city}, token=tokens[0], expected=204)
            updated = query_one(identity, profile_sql, (user_id,))
            if updated[:3] != original[:3] or updated[4:] != original[4:] or updated[3] != city:
                raise AssertionError('City update changed another profile column or ignored 16-character code')
            for invalid_city in (disabled, missing_city):
                request('PUT', PUBLIC_CITY, {'cityCode': invalid_city}, token=tokens[0],
                        expected=404, code='CITY_NOT_FOUND')
            request('PUT', PUBLIC_CITY, {'cityCode': city}, token=tokens[1],
                    expected=404, code='USER_PROFILE_NOT_FOUND')
            if query_one(identity, profile_sql, (missing_profile,)) is not None:
                raise AssertionError('Missing user_profile was automatically created')
            if query_one(identity, profile_sql, (user_id,)) != updated:
                raise AssertionError('Rejected city selection changed the profile')
            for token in (None, 'invalid-profile-fixture-token'):
                request('PUT', PUBLIC_CITY, token=token, raw=b'{', expected=401, code='UNAUTHORIZED')
                request('PUT', PUBLIC_CITY, {'cityCode': city}, token=token, expected=401, code='UNAUTHORIZED')
            request('PUT', PUBLIC_CITY, token=tokens[0], raw=b'{', expected=400, code='INVALID_REQUEST_BODY')
            for body in ({}, {'cityCode': ''}, {'cityCode': 'a' * 17}, {'cityCode': 'bad.code'}):
                request('PUT', PUBLIC_CITY, body, token=tokens[0], expected=400, code='VALIDATION_FAILED')
            checks.append('Gateway 16-character city 204/only city column, disabled/missing city 404, missing profile 404/no-create; consumer gate precedes malformed JSON and DTO validation')

            verify_internal(ssh, credentials, user_id, city)
            checks.append('independent internal signatures/scopes/audiences, replay, forbidden external contexts, aliases/encoded/matrix paths and Gateway internal rejection verified')
            documents = verify_documents(ssh)
            checks.append('all three actual OpenAPI references and unique IDs, public seven-field result, city 204, internal service identity, Knife4j and alternate-UI denial verified')

            if execute(ssh, 'docker stop --time 20 ' + CONTAINERS['content']):
                raise RuntimeError('Could not stop content for bounded dependency test')
            stopped.add('content')
            request('GET', profile_path, expected=503, code='CONTENT_PROFILE_SERVICE_UNAVAILABLE')
            request('GET', PUBLIC_PROFILE.format(userId=orphan), expected=404, code='USER_NOT_FOUND')
            request('PUT', PUBLIC_CITY, {'cityCode': city}, token=tokens[0], expected=204)
            target(ssh, release, 'content')
            stopped.remove('content')
            wait_for_discovery(ssh, ('content',))
            if wait_for_request('GET', profile_path)['data'] != expected:
                raise AssertionError('Content authority did not recover after restart')
            checks.append('stopped content yields 503, absent user remains 404 before authority, city command remains available and profile recovers')

            if execute(ssh, 'docker stop --time 20 ' + CONTAINERS['merchant']):
                raise RuntimeError('Could not stop merchant for bounded dependency test')
            stopped.add('merchant')
            before_failure = query_one(identity, profile_sql, (user_id,))
            request('PUT', PUBLIC_CITY, {'cityCode': '330100'}, token=tokens[0],
                    expected=503, code='MERCHANT_CITY_SERVICE_UNAVAILABLE')
            if query_one(identity, profile_sql, (user_id,)) != before_failure:
                raise AssertionError('Merchant outage caused a city write')
            if request('GET', profile_path)['data'] != expected:
                raise AssertionError('Merchant outage unexpectedly affected public counts')
            target(ssh, release, 'merchant')
            stopped.remove('merchant')
            wait_for_discovery(ssh, ('merchant',))
            wait_for_request('PUT', PUBLIC_CITY, {'cityCode': city}, token=tokens[0], expected=204)
            checks.append('stopped merchant yields 503 with zero city writes; profile stays available and city command recovers')
            for name, database in databases.items():
                if migrations(database) != histories[name]:
                    raise AssertionError(name + ' Flyway history changed during profile/city verification')
        finally:
            cleanup_errors = []
            for name in tuple(stopped):
                try:
                    target(ssh, release, name)
                except Exception:
                    cleanup_errors.append('restore-' + name)
            for token in tokens:
                try:
                    request('DELETE', '/v1/auth/session', token=token, expected=(204, 401))
                except Exception:
                    cleanup_errors.append('consumer-session')
            cleanup = (
                ('content', 'post', 'id'), ('content', 'follow', 'id'),
                ('content', 'content_section', 'id'), ('merchant', 'city', 'code'),
                ('identity', 'user_profile', 'user_id'), ('identity', 'user', 'id'))
            for owner, table, column in cleanup:
                values = tuple(created[table])
                if owner not in databases or not values:
                    continue
                try:
                    with databases[owner].cursor() as cursor:
                        cursor.execute(f'DELETE FROM {table} WHERE {column} IN %s', (values,))
                        cursor.execute(f'SELECT COUNT(*) FROM {table} WHERE {column} IN %s', (values,))
                        if cursor.fetchone()[0] != 0:
                            raise AssertionError('Fixture cleanup did not reach zero')
                except Exception:
                    cleanup_errors.append(owner + '.' + table)
            for name, initial in before_nonces.items():
                try:
                    added = nonces(databases[name]) - initial
                    if added:
                        with databases[name].cursor() as cursor:
                            cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-identity' "
                                           "AND command_type='PROFILE_READ_NONCE' AND idempotency_key IN %s", (tuple(added),))
                    if nonces(databases[name]) - initial:
                        raise AssertionError('Scoped nonce cleanup did not reach zero')
                except Exception:
                    cleanup_errors.append(name + '.profile-nonce')
            for database in databases.values():
                database.close()
            fixture_zero = not cleanup_errors
            if cleanup_errors:
                raise RuntimeError('Profile/city cleanup failed: ' + ','.join(cleanup_errors))
    checks.append('V2/V3/V4 histories unchanged, three service accounts cross-database denied with MySQL1142; fixture rows/sessions/new scoped nonces cleaned')
    return {'checks': checks, 'openApi': documents, 'flywayHistory': histories,
            'fixtureRowsCreated': {table: len(values) for table, values in created.items()},
            'fixturesRemaining': 0 if fixture_zero else None, 'scopedNoncesRemaining': 0}


def application_snapshot(ssh):
    lines = capture(ssh, "docker ps -a --filter name=roamly-cloud- --format '{{.Names}}|{{.ID}}|{{.Image}}'")
    return {fields[0]: {'containerId': fields[1], 'image': fields[2]}
            for line in lines.splitlines() if len(fields := line.split('|')) == 3
            and fields[0] not in CONTAINERS.values()}


def isolation(ssh, images, untouched):
    cloud_names = capture(ssh, "docker ps --filter name=roamly-cloud- --format '{{.Names}}'").splitlines()
    if len(cloud_names) != 23:
        raise AssertionError('Expected exactly 23 running cloud components')
    for container in cloud_names:
        if not re.fullmatch(r'roamly-cloud-[a-z0-9-]+', container):
            raise AssertionError('Unexpected cloud component name')
        component = json.loads(capture(ssh, 'docker inspect ' + container + " --format '{{json .State}}'"))
        if not component.get('Running') or component.get('Health', {}).get('Status', 'healthy') != 'healthy':
            raise AssertionError(container + ' is not running and healthy')
    for name in SERVICES:
        state = json.loads(capture(ssh, 'docker inspect ' + CONTAINERS[name]))[0]
        if state['Image'] != images[name] or state['State'].get('Health', {}).get('Status') != 'healthy' \
                or not state['HostConfig']['ReadonlyRootfs'] or state['HostConfig']['PortBindings']:
            raise AssertionError(name + ' image, readiness or container isolation differs')
        logs = capture(ssh, f'docker logs --since 30m --tail 1600 {CONTAINERS[name]} 2>&1')
        if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
            raise AssertionError(name + ' bounded log security check failed')
    published = [line for line in capture(ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                 if '0.0.0.0:' in line or '[::]:' in line or '127.0.0.1:' in line]
    if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
            or not re.search(r':18080->', published[0]):
        raise AssertionError('Only Gateway port 18080 may be published')
    if application_snapshot(ssh) != untouched:
        raise AssertionError('An unrelated cloud container changed')


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if not re.fullmatch(r'[a-f0-9]{40}', sha):
        raise SystemExit('Invalid Git revision')
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES], cwd=ROOT, text=True).strip():
        raise SystemExit('Commit profile/city sources and deployment tooling before deployment')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl', ','.join('roamly-' + name for name in SERVICES),
                    '-am', 'package', '-DskipTests'], cwd=ROOT, check=True)
    shared = [ROOT / f'{module}/target/{module}-1.0.0-SNAPSHOT.jar'
              for module in ('roamly-api', 'roamly-infrastructure', 'roamly-clients')]
    for jar in JARS.values():
        require_embedded_dependencies(jar, shared)
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)
    with connect() as ssh:
        evidence, composes = {}, {}
        with ssh.open_sftp() as sftp:
            for name in (*SERVICES, 'gateway'):
                with sftp.open(f'{REMOTE_ROOT}/{name}-verified.json') as stream:
                    evidence[name] = json.loads(stream.read())
                if name in SERVICES:
                    with sftp.open(evidence[name]['release'] + '/compose.yaml') as stream:
                        composes[name] = yaml.safe_load(stream.read())
        previous = {name: evidence[name]['release'] for name in SERVICES}
        previous_images = {name: json.loads(capture(ssh, 'docker inspect ' + CONTAINERS[name]))[0]['Image']
                           for name in SERVICES}
        if any(previous_images[name] != evidence[name]['imageId'] for name in SERVICES):
            raise RuntimeError('Running profile/city service differs from its verified image')
        if any(composes[name]['services'][name].get('image') != previous_images[name]
               for name in SERVICES):
            raise RuntimeError('Verified profile/city release Compose differs from its running image')
        previous_documents = {name: actual_openapi(ssh, name) for name in SERVICES}
        previous_contracts = {
            'identity': {path: previous_documents['identity']['paths'].get(path)
                         for path in (PUBLIC_PROFILE, PUBLIC_CITY)},
            'content': {INTERNAL['content']:
                        previous_documents['content']['paths'].get(INTERNAL['content'])},
            'merchant': {INTERNAL['merchant']:
                         previous_documents['merchant']['paths'].get(INTERNAL['merchant'])}}
        untouched = application_snapshot(ssh)
        paths, credentials = ensure_identities(ssh)
        compose = copy.deepcopy(composes['identity'])
        if compose.get('name') != 'roamly-cloud':
            raise RuntimeError('Profile/city deployment must reuse the roamly-cloud Compose project')
        for name in SERVICES:
            if name not in composes[name].get('services', {}):
                raise RuntimeError('Expected Compose service name is missing: ' + name)
            compose['services'][name] = copy.deepcopy(composes[name]['services'][name])
            for section in ('networks', 'volumes', 'secrets', 'configs'):
                for key, value in composes[name].get(section, {}).items():
                    if key in compose.get(section, {}) and compose[section][key] != value:
                        raise RuntimeError('Compose shared ' + section + ' definition differs')
                    compose.setdefault(section, {})[key] = copy.deepcopy(value)
        for owner in ('content', 'merchant'):
            append_env(compose['services']['identity'], paths[owner]['caller'])
            append_env(compose['services'][owner], paths[owner]['receiver'])
        environment = compose['services']['identity'].setdefault('environment', {})
        if not isinstance(environment, dict):
            raise RuntimeError('Identity Compose environment must use mapping form')
        environment['RAY_CONTENT_PROFILE_COUNTS_URL'] = 'http://content:8080'
        environment['RAY_MERCHANT_PROFILE_CITY_URL'] = 'http://merchant:8080'
        release = f'{REMOTE_ROOT}/releases/{sha}/identity-profile-city'
        with ssh.open_sftp() as sftp:
            for directory in (f'{REMOTE_ROOT}/releases/{sha}', release,
                              *(release + '/' + name for name in SERVICES)):
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            for name in SERVICES:
                directory = release + '/' + name
                sftp.put(str(JARS[name]), directory + '/application.jar')
                sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), directory + '/Dockerfile')
                sftp.put(str(ROOT / '.runtime/Healthcheck.class'), directory + '/Healthcheck.class')
        base_image = evidence['gateway']['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base_image):
            raise RuntimeError('Invalid immutable Java runtime image')
        images = {}
        for name in SERVICES:
            if execute(ssh, f'cd {release}/{name} && docker build --build-arg JAVA_RUNTIME_IMAGE={base_image} '
                       f'--label org.opencontainers.image.revision={sha} -t roamly-{name}:{sha} .'):
                raise RuntimeError(name + ' image build failed')
            images[name] = capture(ssh, f"docker image inspect roamly-{name}:{sha} --format '{{{{.Id}}}}'")
            if not re.fullmatch(r'sha256:[a-f0-9]{64}', images[name]):
                raise RuntimeError('Invalid immutable profile/city image')
            compose['services'][name]['image'] = images[name]
            compose['services'][name]['pull_policy'] = 'never'
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))
        command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
        try:
            if execute(ssh, command + ' config --quiet && ' + command
                       + ' up -d --no-deps --wait --wait-timeout 240 content merchant identity'):
                raise RuntimeError('Profile/city deployment failed readiness')
            wait_for_discovery(ssh, SERVICES)
            verify_documents(ssh)
            for name in reversed(SERVICES):
                target(ssh, previous[name], name)
            wait_for_discovery(ssh, SERVICES)
            old_documents = {name: actual_openapi(ssh, name) for name in SERVICES}
            restored_contracts = {
                'identity': {path: old_documents['identity']['paths'].get(path)
                             for path in (PUBLIC_PROFILE, PUBLIC_CITY)},
                'content': {INTERNAL['content']:
                            old_documents['content']['paths'].get(INTERNAL['content'])},
                'merchant': {INTERNAL['merchant']:
                             old_documents['merchant']['paths'].get(INTERNAL['merchant'])}}
            restored_images = {
                name: json.loads(capture(ssh, 'docker inspect ' + CONTAINERS[name]))[0]['Image']
                for name in SERVICES}
            if restored_images != previous_images or restored_contracts != previous_contracts:
                raise AssertionError('Previous image or endpoint contract baseline was not restored')
            for name in SERVICES:
                target(ssh, release, name)
            wait_for_discovery(ssh, SERVICES)
            result = verify(ssh, release, credentials)
            isolation(ssh, images, untouched)
        except Exception as original:
            failed = []
            for name in SERVICES:
                try:
                    target(ssh, previous[name], name)
                except Exception:
                    failed.append(name)
            if failed:
                raise RuntimeError('Profile/city gate failed; previous-image restore also failed: '
                                   + ','.join(failed)) from original
            raise
        now = datetime.now(timezone.utc).isoformat()
        checks = [*result['checks'], 'three previous-image IDs and endpoint contract baselines restored before current behavior verification',
                  '23 running cloud components, three healthy read-only roots, only Gateway18080 and unrelated container IDs verified']
        delivery = {'gitSha': sha, 'verifiedAt': now, 'allPassed': True, 'checks': checks,
                    'imageIds': images, 'release': release, 'previousReleases': previous,
                    'previousImageIds': previous_images, 'rollbackVerified': True,
                     'previousEndpointPresence': {
                         name: {path: operation is not None
                                for path, operation in contracts.items()}
                         for name, contracts in previous_contracts.items()},
                    'independentIdentityKeyIds': {name: data[0] for name, data in IDENTITIES.items()},
                    'identityScopes': {name: [data[1]] for name, data in IDENTITIES.items()},
                    'credentialPaths': {name: value['credentials'] for name, value in paths.items()},
                    'credentialsExposed': False, 'publishedPorts': [18080], 'cloudComponents': 23,
                    'untouchedContainers': untouched, 'publicProfileVerified': True,
                    'cityPreferenceVerified': True, 'dependencyOutageVerified': True,
                    'deployedOpenApiVerified': True, 'databaseMigrationsChanged': False,
                    'flywayHistory': result['flywayHistory'], 'fixtureRowsCreated': result['fixtureRowsCreated'],
                    'fixturesRemaining': result['fixturesRemaining'], 'scopedNoncesRemaining': 0,
                    'openApi': result['openApi'],
                    'notVerified': ['avatar replacement', 'existing330100/310100default difference',
                                    'full stage-21 parity', 'process kill', 'power loss', 'TLS']}
        with ssh.open_sftp() as sftp:
            for name in SERVICES:
                current = {**evidence[name], 'gitSha': sha, 'imageId': images[name], 'release': release,
                           'verifiedAt': now, 'latestVerificationEvidence': 'docs/verification/identity-profile-city.json',
                           'deployedOpenApiVerified': True, 'rollbackVerified': True}
                if name == 'identity':
                    current.update(publicProfileImplemented=True, publicProfileVerified=True,
                                   cityPreferenceImplemented=True, cityPreferenceVerified=True)
                else:
                    current.update(profileAuthorityImplemented=True, profileAuthorityVerified=True)
                with sftp.open(f'{REMOTE_ROOT}/{name}-verified.json', 'w') as stream:
                    stream.write(json.dumps(current, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/identity-profile-city.json').write_text(
            json.dumps(delivery, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        for name, document in result['openApi'].items():
            (ROOT / f'docs/openapi/{name}-deployed.json').write_text(
                json.dumps(document, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        print(json.dumps({'gitSha': sha, 'checks': len(checks), 'imageIds': images,
                          'fixturesRemaining': 0, 'allPassed': True}, indent=2))


if __name__ == '__main__':
    main()
