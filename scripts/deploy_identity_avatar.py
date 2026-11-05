"""Deploy only committed identity/platform avatar images and verify the real VM.

Import/py_compile has no network effects. New secrets are immutable additions.
Fixture crash windows are explicit database injections, not process-kill claims.
Failures retain their primary diagnostic; predecessor images require inactive
avatar operations, and failed platform teardown preserves identity recovery facts.
"""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import base64
import copy
import hashlib
import json
from pathlib import Path
import re
import secrets
import shlex
import shutil
import subprocess
import time
import uuid

from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat, load_der_private_key
import pymysql
import yaml

from artifact_integrity import require_embedded_dependencies
from business_media_scenarios import _multipart, _png
from deploy_identity_profile_city import request, read_core, query_one, migrations
from deploy_trade_redemption_confirmation import actual_openapi, append_env, capture, target, wait_for_discovery
from remote import HOST, REMOTE_ROOT, connect, execute
from service_identity_keys import generate
from verify_finance_refund_query import PASSWORD_HASH, verify_refs
from verify_platform_review_media import _request, _signed_headers, _assert_object
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
SERVICES = ('platform', 'identity')
CONTAINERS = {name: 'roamly-cloud-' + name + '-1' for name in SERVICES}
PUBLIC = '/v1/users/me/avatar'
PREFIX = '/internal/v1/user-avatar-media/binding-'
PATHS = {phase: PREFIX + suffix for phase, suffix in (
    ('prepare', 'preparations'), ('commit', 'commits'), ('rollback', 'rollbacks'), ('snapshot', 'snapshots'))}
KEY_ID, SCOPE = 'identity-user-avatar-v1', 'platform.media.user-avatar'
JOB_HANDLER, SCHEDULE = 'identityAvatarRecovery', '0/5 * * * * ? *'
SOURCES = ['roamly-api', 'roamly-clients', 'roamly-infrastructure', 'roamly-identity', 'roamly-platform',
           'pom.xml', 'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
           'scripts/deploy_identity_avatar.py', 'scripts/deploy_identity_profile_city.py',
           'scripts/deploy_trade_redemption_confirmation.py', 'scripts/artifact_integrity.py',
           'scripts/service_identity_keys.py', 'scripts/service_request_trace.py',
           'scripts/verify_finance_refund_query.py', 'scripts/verify_platform_review_media.py',
           'scripts/business_media_scenarios.py', 'scripts/verify_nacos.py', 'scripts/remote.py', 'scripts/vm_tunnel.py']


def ensure_identity(ssh):
    """Create one dedicated key pair; existing credentials/env are never replaced."""
    directory = REMOTE_ROOT + '/identity-avatar'
    with ssh.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)
        if sftp.stat(directory).st_mode & 0o077:
            raise RuntimeError('Avatar identity directory requires mode 700')

        def immutable(path, content):
            try:
                with sftp.open(path) as source:
                    if source.read().decode() != content:
                        raise RuntimeError('Existing avatar identity differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Avatar identity file requires mode 600')

        credential_path = directory + '/credentials-v1.json'
        try:
            with sftp.open(credential_path) as stream:
                credential = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate('roamly-identity', KEY_ID, [SCOPE])
            credential = {'privateKey': private, 'trustedKeys': json.loads(trust)}
            immutable(credential_path, json.dumps(credential, separators=(',', ':')))
        if sftp.stat(credential_path).st_mode & 0o077:
            raise RuntimeError('Avatar credential source requires mode 600')
        trust = credential.get('trustedKeys', {})
        entry = trust.get(KEY_ID, {})
        private = load_der_private_key(base64.b64decode(credential['privateKey']), None)
        if set(trust) != {KEY_ID} or entry.get('caller') != 'roamly-identity' or entry.get('scopes') != [SCOPE] \
                or not isinstance(private, Ed25519PrivateKey) or entry.get('publicKey') != base64.b64encode(
                    private.public_key().public_bytes(Encoding.DER, PublicFormat.SubjectPublicKeyInfo)).decode():
            raise RuntimeError('Avatar independent identity contract differs')
        contents = [('identity', 'RAY_INTERNAL_USER_AVATAR_KEY_ID=' + KEY_ID + '\n'
                     'RAY_INTERNAL_USER_AVATAR_PRIVATE_KEY=' + credential['privateKey'] + '\n'),
                    ('platform', 'RAY_INTERNAL_USER_AVATAR_TRUSTED_KEYS='
                     + json.dumps(trust, sort_keys=True, separators=(',', ':')) + '\n')]
        paths = []
        for name, content in contents:
            path = directory + '/' + name + '-' + hashlib.sha256(content.encode()).hexdigest()[:16] + '.env'
            immutable(path, content)
            paths.append(path)
    return paths, credential_path, private


def env(ssh, path):
    with ssh.open_sftp() as sftp, sftp.open(path) as stream:
        return dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                    if '=' in line and not line.startswith('#'))


def eventually(read, predicate, label, timeout=120):
    deadline = time.monotonic() + timeout
    last = None
    while time.monotonic() < deadline:
        try:
            last = read()
            if predicate(last):
                return last
        except (AssertionError, OSError):
            pass
        time.sleep(.5)
    raise AssertionError(label)


def note_secondary(primary, label, secondary):
    """Keep the original exception primary and retain each concrete secondary error."""
    primary.add_note(f'Additional failure [{label}]: {type(secondary).__name__}: {secondary}')
    retained = getattr(primary, 'avatar_secondary_failures', [])
    primary.avatar_secondary_failures = [*retained, (label, secondary)]


def internal(ssh, private, phase, command, expected=200, code=None, headers=None, path=None):
    actual_path = path or PATHS[phase]
    body = json.dumps(command, separators=(',', ':')).encode()
    key = None if phase == 'snapshot' else command['operationId'] + '.' + phase
    headers = headers or _signed_headers(private, KEY_ID, 'roamly-identity', 'POST', actual_path, body, key)
    with forward(ssh, container_ip(ssh, CONTAINERS['platform']), 8080) as port:
        value = request('POST', actual_path, expected=expected, code=code, raw=body,
                        headers=headers, base=f'http://127.0.0.1:{port}')
    return value


def command(user, media, previous=None, operation=None):
    return {'operationId': operation or str(uuid.uuid4()), 'ownerUserId': str(user),
            'mediaId': str(media), 'previousMediaId': None if previous is None else str(previous)}


def last_log(database, job):
    return query_one(database, 'SELECT COALESCE(MAX(id),0) FROM xxl_job_log WHERE job_id=%s', (job,))[0]


def set_job(database, job, enabled):
    with database.cursor() as cursor:
        cursor.execute('UPDATE xxl_job_info SET trigger_status=%s,trigger_next_time=%s,update_time=NOW() WHERE id=%s AND executor_handler=%s',
                       (1 if enabled else 0, int(time.time() * 1000) + 1000 if enabled else 0, job, JOB_HANDLER))


def pause_job(database, job):
    """Pause only the new handler and drain the scheduler's five-second lookahead."""
    set_job(database, job, False)
    time.sleep(6)
    eventually(lambda: query_one(database, 'SELECT COUNT(*) FROM xxl_job_log WHERE job_id=%s AND trigger_code=200 '
                                'AND handle_code=0 AND trigger_time>NOW()-INTERVAL 5 MINUTE', (job,)),
               lambda row: row == (0,), 'Avatar recovery invocation did not drain before fixture transition', 90)


def wait_log(database, job, after, code):
    def read():
        with database.cursor() as cursor:
            cursor.execute('SELECT id,trigger_code,handle_code,executor_address,handle_msg FROM xxl_job_log '
                           'WHERE job_id=%s AND id>%s AND handle_code=%s ORDER BY id DESC LIMIT 1', (job, after, code))
            return cursor.fetchone()
    row = eventually(read, lambda value: bool(value), 'Avatar XXL-JOB result did not arrive', timeout=180)
    if row[1] != 200 or row[3] != 'http://identity:9998':
        raise AssertionError('Avatar recovery ran on an unexpected executor')
    return row[0]


def ensure_job(database):
    group = query_one(database, "SELECT id FROM xxl_job_group WHERE app_name='roamly-identity'")
    if group is None:
        raise RuntimeError('Verified identity executor group is required')
    with database.cursor() as cursor:
        cursor.execute('SELECT id FROM xxl_job_info WHERE executor_handler=%s', (JOB_HANDLER,))
        rows = cursor.fetchall()
        if len(rows) > 1:
            raise RuntimeError('Avatar recovery handler has duplicate job definitions')
        if not rows:
            cursor.execute("""INSERT INTO xxl_job_info(job_group,job_desc,add_time,update_time,author,alarm_email,
                schedule_type,schedule_conf,misfire_strategy,executor_route_strategy,executor_handler,executor_param,
                executor_block_strategy,executor_timeout,executor_fail_retry_count,glue_type,glue_source,glue_remark,
                glue_updatetime,child_jobid,trigger_status,trigger_last_time,trigger_next_time)
                VALUES(%s,'消费者头像持久恢复',NOW(),NOW(),'roamly','','CRON',%s,'DO_NOTHING','FIRST',%s,'',
                'SERIAL_EXECUTION',60,0,'BEAN','','独立头像恢复',NOW(),'',0,0,0)""", (group[0], SCHEDULE, JOB_HANDLER))
            job = cursor.lastrowid
        else:
            job = rows[0][0]
        cursor.execute('SELECT job_group,schedule_type,schedule_conf,executor_route_strategy,executor_block_strategy,'
                       'executor_timeout,executor_fail_retry_count FROM xxl_job_info WHERE id=%s', (job,))
        if cursor.fetchone() != (group[0], 'CRON', SCHEDULE, 'FIRST', 'SERIAL_EXECUTION', 60, 0):
            raise RuntimeError('Avatar recovery job differs from reviewed schedule')
    set_job(database, job, False)
    return job


def change_state(database, operation):
    return query_one(database, 'SELECT stage,lease_token FROM user_avatar_change WHERE operation_id=%s', (operation,))


def user_avatar(database, user):
    return query_one(database, 'SELECT avatar_media_id,icon FROM user WHERE id=%s', (user,))


def media_state(database, media):
    return query_one(database, 'SELECT status,bound_type,bound_id,expire_time FROM media_asset WHERE id=%s', (media,))


def inject(database, user, media, path, previous, previous_path, stage, operation):
    """Model a persisted crash window using only this invocation's account."""
    database.begin()
    try:
        with database.cursor() as cursor:
            cursor.execute('SELECT id FROM user WHERE id=%s FOR UPDATE', (user,))
            if cursor.fetchone() is None:
                raise AssertionError('Avatar crash fixture user is absent')
            cursor.execute("INSERT INTO user_avatar_change(operation_id,user_id,media_id,previous_media_id,previous_icon,"
                           "storage_path,stage,lease_token,lease_until) VALUES(%s,%s,%s,%s,%s,%s,%s,%s,NOW(6)-INTERVAL 1 MINUTE)",
                           (operation, user, media, previous, previous_path, path if stage == 'LOCAL_COMMITTED' else None,
                            stage, str(uuid.uuid4())))
            if stage == 'LOCAL_COMMITTED':
                cursor.execute('UPDATE user SET avatar_media_id=%s,icon=%s WHERE id=%s', (media, path, user))
        database.commit()
    except Exception:
        database.rollback()
        raise


def documents(ssh):
    result = {name: actual_openapi(ssh, name) for name in SERVICES}
    for name, document in result.items():
        verify_refs(document)
        ids = [operation['operationId'] for item in document['paths'].values() for method, operation in item.items()
               if method in {'get', 'post', 'put', 'patch', 'delete'}]
        if len(ids) != len(set(ids)):
            raise AssertionError(name + ' OpenAPI IDs are not unique')
        with forward(ssh, container_ip(ssh, CONTAINERS[name]), 8080) as port:
            for path, status in (('/doc.html', 200), ('/swagger-ui.html', 404), ('/swagger-ui/index.html', 404)):
                request('GET', path, expected=status, base=f'http://127.0.0.1:{port}')
    operation = result['identity']['paths'][PUBLIC]['put']
    if operation['operationId'] != 'UserController_updateAvatar' or operation.get('security') != [{'BearerAuth': []}] \
            or not {'200', '400', '401', '403', '404', '409', '503'} <= set(operation['responses']):
        raise AssertionError('Deployed avatar public operation differs')
    schemas = result['identity']['components']['schemas']
    if set(schemas['CurrentUserProfileVO']['properties']) != {'id', 'nickName', 'icon', 'phone', 'gender', 'birthday', 'nicknameEditable', 'nicknameEditableAt'} \
            or schemas['AvatarUpdateDTO']['properties']['mediaId'].get('pattern') != '^[1-9]\\d*$':
        raise AssertionError('Deployed avatar DTO/private profile schema differs')
    for path in PATHS.values():
        operation = result['platform']['paths'][path]['post']
        if operation.get('security') != [{'ServiceIdentity': []}] or 'verified' in json.dumps(operation.get('parameters', [])):
            raise AssertionError('Deployed avatar internal operation security differs')
    return result


def snapshot(ssh):
    return {row[0]: {'containerId': row[1], 'image': row[2]}
            for line in capture(ssh, "docker ps -a --filter name=roamly-cloud- --format '{{.Names}}|{{.ID}}|{{.Image}}'").splitlines()
            if len(row := line.split('|')) == 3 and row[0] not in CONTAINERS.values()}


def isolate(ssh, images, untouched):
    names = capture(ssh, "docker ps --filter name=roamly-cloud- --format '{{.Names}}'").splitlines()
    if len(names) != 23 or snapshot(ssh) != untouched:
        raise AssertionError('Cloud component count or unrelated container IDs changed')
    for container in names:
        if not re.fullmatch(r'roamly-cloud-[a-z0-9-]+', container):
            raise AssertionError('Unexpected cloud component name')
        state = json.loads(capture(ssh, 'docker inspect ' + container + " --format '{{json .State}}'"))
        if not state.get('Running') or state.get('Health', {}).get('Status', 'healthy') != 'healthy':
            raise AssertionError('A cloud component is not running and healthy')
    for name in SERVICES:
        state = json.loads(capture(ssh, 'docker inspect ' + CONTAINERS[name]))[0]
        if state['Image'] != images[name] or state['State'].get('Health', {}).get('Status') != 'healthy' \
                or not state['HostConfig']['ReadonlyRootfs'] or state['HostConfig']['PortBindings']:
            raise AssertionError(name + ' immutable image, health or isolation differs')
        logs = capture(ssh, f'docker logs --since 45m --tail 1800 {CONTAINERS[name]} 2>&1')
        if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
            raise AssertionError(name + ' bounded log credential check failed')
    published = [line for line in capture(ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                 if any(address in line for address in ('0.0.0.0:', '[::]:', '127.0.0.1:'))]
    if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') or ':18080->' not in published[0]:
        raise AssertionError('Only Gateway18080 may be published')


def delete_fixture_object(ssh, storage, path):
    """Delete only a captured fixture upload key, outside every SQL transaction."""
    if not re.fullmatch(r'/media/user/(avatar|post|review)/[1-9][0-9]*/[A-Za-z0-9_./-]+', path) or '..' in path:
        raise RuntimeError('Fixture object key is outside consumer upload ownership')
    key = path[len('/media/'):]
    probe = ("code=$(curl -sS -X DELETE -o /dev/null -w '%{http_code}' --aws-sigv4 "
             "'aws:amz:${S3_REGION}:s3' --user \"${S3_ACCESS_KEY}:${S3_SECRET_KEY}\" "
             "\"${S3_ENDPOINT}/${S3_BUCKET}/" + key + "\"); "
             'test "$code" = 204 || test "$code" = 200 || test "$code" = 404')
    capture(ssh, 'docker run --rm --network roamly-cloud_default --read-only '
            '--tmpfs /tmp:rw,noexec,nosuid,size=8m --cap-drop ALL --security-opt no-new-privileges:true '
            '--env-file ' + shlex.quote(storage['platformEnv']) + ' --entrypoint sh '
            + shlex.quote(storage['image']) + ' -c ' + shlex.quote(probe))
    _assert_object(ssh, storage, key, False)


def nonce_ids(database, caller):
    with database.cursor() as cursor:
        cursor.execute("SELECT idempotency_key FROM command_deduplication WHERE caller_service=%s "
                       "AND command_type='INTERNAL_REQUEST_NONCE'", (caller,))
        return {row[0] for row in cursor.fetchall()}


def assert_snapshot(value, cmd, state):
    if any(value.get(key) != cmd[key] for key in ('operationId', 'ownerUserId', 'mediaId', 'previousMediaId')) \
            or value.get('state') != state:
        raise AssertionError('Avatar operation receipt references or state differ')


def verify(ssh, release, private):
    """Run owned fixtures and real scheduled recovery; clean rows/blobs unconditionally."""
    core = read_core(ssh)
    xxl_secret = env(ssh, REMOTE_ROOT + '/xxl-job/secrets.env')
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/seaweedfs-verified.json') as stream:
        storage = json.loads(stream.read())
    users, tokens, uploads, stopped = [], [], {}, set()
    databases, before_nonces, history = {}, {}, {}
    checks, job_logs, job, succeeded = [], {}, None, False
    fixture_zero, primary_failure = False, None
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        try:
            for owner in SERVICES:
                databases[owner] = pymysql.connect(host='127.0.0.1', port=port, user='roamly_' + owner,
                    password=core[owner.upper() + '_DB_PASSWORD'], database='roamly_' + owner,
                    charset='utf8mb4', autocommit=True)
                history[owner] = migrations(databases[owner])
                expected = '3' if owner == 'identity' else '7'
                if (expected, True) not in history[owner] or not all(ok for _, ok in history[owner]):
                    raise AssertionError(owner + ' real avatar Flyway migration failed')
                other = 'roamly_platform.media_asset' if owner == 'identity' else 'roamly_identity.user'
                try:
                    query_one(databases[owner], 'SELECT * FROM ' + other + ' LIMIT 1')
                    raise AssertionError('Avatar service account unexpectedly reads another database')
                except pymysql.MySQLError as error:
                    if error.args[0] != 1142:
                        raise AssertionError('Avatar cross-database access must return MySQL1142') from None
                before_nonces[owner] = nonce_ids(databases[owner], 'roamly-platform' if owner == 'identity' else 'roamly-identity')
            databases['xxl'] = pymysql.connect(host='127.0.0.1', port=port, user='roamly_xxl_job',
                password=xxl_secret['XXL_JOB_DB_PASSWORD'], database='roamly_xxl_job', charset='utf8mb4', autocommit=True)
            identity, platform, xxl = (databases[owner] for owner in ('identity', 'platform', 'xxl'))
            job = ensure_job(xxl)
            eventually(lambda: query_one(xxl, "SELECT registry_value FROM xxl_job_registry WHERE registry_group='EXECUTOR' "
                       "AND registry_key='roamly-identity'"), lambda row: row == ('http://identity:9998',), 'Identity executor registration absent')
            suffix = f'{secrets.randbelow(10**8):08d}'
            with identity.cursor() as cursor:
                for index in range(3):
                    phone = str(135 + index) + suffix
                    cursor.execute("INSERT INTO user(phone,password_hash,nick_name,icon,nickname_updated_at) VALUES(%s,%s,%s,'',NOW())",
                                   (phone, PASSWORD_HASH, '头像验收' + str(index)))
                    users.append(cursor.lastrowid)
                    cursor.execute("INSERT INTO user_profile(user_id,gender,birthday,current_city_code) VALUES(%s,'FEMALE','1990-01-02','330100')", (users[-1],))
                    session = request('POST', '/v1/auth/password-sessions', {'phone': phone, 'password': 'Roamly123'})
                    tokens.append(session['data']['accessToken'])
            owner, other, gone = users

            def upload(which=0, purpose='USER_AVATAR'):
                body, media_type = _multipart({'purpose': purpose}, 'avatar.png', 'image/png', _png(2, 1))
                result = _request('POST', f'http://{HOST}:18080/api/v1/media/images', 201, body,
                                  {'Content-Type': media_type, 'Authorization': 'Bearer ' + tokens[which]})[0]['data']
                media_id = int(result['id'])
                if not isinstance(result['id'], str) or result['size'] != len(_png(2, 1)):
                    raise AssertionError('Gateway upload ID or byte size differs')
                uploads[media_id] = result['path']
                return media_id

            def put(media, which=0, status=200, code=None):
                return request('PUT', PUBLIC, {'mediaId': str(media)}, token=tokens[which], expected=status, code=code)

            def row_update(sql, values):
                with platform.cursor() as cursor:
                    cursor.execute(sql, values)

            first, second = upload(), upload()
            response = put(first)['data']
            if set(response) != {'id', 'nickName', 'icon', 'phone', 'gender', 'birthday', 'nicknameEditable', 'nicknameEditableAt'} \
                    or response['id'] != str(owner) or response['icon'] != uploads[first] or response['gender'] != 'FEMALE' \
                    or response['nicknameEditable'] is not False or response['birthday'] != '1990-01-02':
                raise AssertionError('Avatar response does not preserve private eight-field profile')
            if user_avatar(identity, owner) != (first, uploads[first]) or media_state(platform, first)[:3] != (1, 3, owner):
                raise AssertionError('Successful avatar did not commit both service facts')
            with forward(ssh, container_ip(ssh, CONTAINERS['platform']), 8080) as media_port:
                content = _request('GET', f'http://127.0.0.1:{media_port}' + uploads[first], 200)[0]
                if content != _png(2, 1):
                    raise AssertionError('Avatar object bytes differ after binding')
            put(first, status=409, code='MEDIA_ALREADY_BOUND')
            put(second)
            if media_state(platform, first)[0] != 2 or media_state(platform, second)[:3] != (1, 3, owner):
                raise AssertionError('Old avatar deletion/audit scope differs')
            checks.append('real Gateway upload+PUT, private eight-field response, stored object bytes, type3 binding, old deletion and public duplicate409')

            valid, other_media, wrong_purpose, expired, residual, deleted = upload(), upload(1), upload(purpose='POST'), upload(), upload(), upload()
            row_update('UPDATE media_asset SET status=1,bound_type=1,bound_id=%s WHERE id=%s', (owner, wrong_purpose))
            row_update('UPDATE media_asset SET expire_time=NOW()-INTERVAL 1 MINUTE,bound_type=3,bound_id=%s WHERE id=%s', (owner, expired))
            row_update('UPDATE media_asset SET bound_type=3 WHERE id=%s', (residual,))
            row_update('UPDATE media_asset SET status=2 WHERE id=%s', (deleted,))
            missing = 9_007_199_254_740_993 + secrets.randbelow(10**8)
            for media_id, status, code in ((missing, 404, 'MEDIA_NOT_FOUND'), (other_media, 403, 'MEDIA_NOT_OWNED'),
                    (wrong_purpose, 409, 'MEDIA_PURPOSE_MISMATCH'), (expired, 409, 'MEDIA_EXPIRED'),
                    (residual, 409, 'MEDIA_ALREADY_BOUND'), (deleted, 409, 'MEDIA_EXPIRED')):
                put(media_id, status=status, code=code)
                if user_avatar(identity, owner) != (second, uploads[second]):
                    raise AssertionError('Rejected target changed the current avatar')
            for token in (None, 'invalid-avatar-token'):
                request('PUT', PUBLIC, token=token, raw=b'{', expected=401, code='UNAUTHORIZED')
            request('PUT', PUBLIC, token=tokens[0], raw=b'{', expected=400, code='INVALID_REQUEST_BODY')
            for body in ({}, {'mediaId': '0'}, {'mediaId': '01'}, {'mediaId': '-1'}):
                request('PUT', PUBLIC, body, token=tokens[0], expected=400, code='VALIDATION_FAILED')
            put('9223372036854775808', status=400, code='INVALID_ID')
            with identity.cursor() as cursor:
                cursor.execute('DELETE FROM user WHERE id=%s', (gone,))
            put('9223372036854775808', which=2, status=404, code='USER_NOT_FOUND')
            checks.append('user/Long/exists/ownership/purpose/bound/expired/residual checks and auth-before-body order preserve original error codes and zero user writes')

            with identity.cursor() as cursor:
                cursor.execute('UPDATE user SET avatar_media_id=%s WHERE id=%s', (missing, owner))
            try:
                put(valid, status=404, code='MEDIA_NOT_FOUND')
                if media_state(platform, valid)[0] != 0:
                    raise AssertionError('Missing old avatar leaked a new binding')
            finally:
                with identity.cursor() as cursor:
                    cursor.execute('UPDATE user SET avatar_media_id=%s WHERE id=%s', (second, owner))
            row_update('UPDATE media_asset SET bound_type=1 WHERE id=%s', (second,))
            try:
                put(valid, status=409, code='MEDIA_ALREADY_BOUND')
                if media_state(platform, valid)[0] != 0:
                    raise AssertionError('Corrupt old binding leaked a new binding')
            finally:
                row_update('UPDATE media_asset SET bound_type=3 WHERE id=%s', (second,))
            row_update('UPDATE media_asset SET owner_user_id=%s WHERE id=%s', (other, second))
            put(valid)
            row_update('UPDATE media_asset SET owner_user_id=%s WHERE id=%s', (owner, second))
            self_target = upload()
            with identity.cursor() as cursor:
                cursor.execute('UPDATE user SET avatar_media_id=%s,icon=%s WHERE id=%s', (self_target, uploads[self_target], owner))
            put(self_target)
            if media_state(platform, self_target)[:3] != (1, 3, owner):
                raise AssertionError('Historical TEMP self-reference was deleted or rejected')
            put(self_target, status=409, code='MEDIA_ALREADY_BOUND')
            checks.append('old missing404/corrupt409 leave target TEMP; historical owner mismatch and TEMP self-reference retain monolith behavior')

            protocol_media = upload(1)
            original_expiry = media_state(platform, protocol_media)[3]
            cmd = command(other, protocol_media)
            assert_snapshot(internal(ssh, private, 'prepare', cmd), cmd, 'PREPARED')
            assert_snapshot(internal(ssh, private, 'prepare', cmd), cmd, 'PREPARED')
            assert_snapshot(internal(ssh, private, 'snapshot', cmd), cmd, 'PREPARED')
            try:
                with platform.cursor() as cursor:
                    cursor.execute("INSERT INTO media_user_avatar_binding(operation_id,owner_user_id,media_id,state) VALUES(%s,%s,%s,'PREPARED')",
                                   (str(uuid.uuid4()), other, protocol_media))
                raise AssertionError('Platform active owner uniqueness did not fence a second prepare')
            except pymysql.MySQLError as error:
                if error.args[0] != 1062:
                    raise
            assert_snapshot(internal(ssh, private, 'rollback', cmd), cmd, 'ROLLED_BACK')
            if media_state(platform, protocol_media) != (0, None, None, original_expiry):
                raise AssertionError('Internal rollback extended or lost original expiry')
            tombstone = command(other, protocol_media)
            assert_snapshot(internal(ssh, private, 'rollback', tombstone), tombstone, 'ROLLED_BACK')
            assert_snapshot(internal(ssh, private, 'prepare', tombstone), tombstone, 'ROLLED_BACK')
            assert_snapshot(internal(ssh, private, 'snapshot', tombstone), tombstone, 'ROLLED_BACK')
            committed = command(other, protocol_media)
            internal(ssh, private, 'prepare', committed)
            assert_snapshot(internal(ssh, private, 'commit', committed), committed, 'COMMITTED')
            assert_snapshot(internal(ssh, private, 'commit', committed), committed, 'COMMITTED')
            internal(ssh, private, 'rollback', committed, 409, 'MEDIA_BINDING_CHANGED')
            changed = dict(committed, ownerUserId=str(owner))
            internal(ssh, private, 'snapshot', changed, 409, 'MEDIA_BINDING_CHANGED')
            unknown = command(other, protocol_media)
            internal(ssh, private, 'snapshot', unknown, 404, 'MEDIA_OPERATION_NOT_FOUND')
            body = json.dumps(committed, separators=(',', ':')).encode()
            headers = _signed_headers(private, KEY_ID, 'roamly-identity', 'POST', PATHS['snapshot'], body)
            internal(ssh, private, 'snapshot', committed, headers=headers)
            internal(ssh, private, 'snapshot', committed, 401, 'SERVICE_REQUEST_REPLAYED', headers=headers)
            internal(ssh, private, 'snapshot', dict(committed, mediaId=str(valid)), 401, 'INVALID_SERVICE_IDENTITY', headers=headers)
            bad = _signed_headers(private, KEY_ID + '-wrong-scope', 'roamly-identity', 'POST', PATHS['snapshot'], body)
            internal(ssh, private, 'snapshot', committed, 401, 'INVALID_SERVICE_IDENTITY', headers=bad)
            forbidden = _signed_headers(private, KEY_ID, 'roamly-identity', 'POST', PATHS['snapshot'], body, authorization='Bearer forbidden')
            internal(ssh, private, 'snapshot', committed, 403, 'SERVICE_SCOPE_DENIED', headers=forbidden)
            with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/identity-profile-city/content-credentials-v1.json') as stream:
                wrong_scope = json.loads(stream.read())
            wrong_private = load_der_private_key(base64.b64decode(wrong_scope['privateKey']), None)
            wrong_key_id = next(iter(wrong_scope['trustedKeys']))
            internal(ssh, private, 'snapshot', committed, 401, 'INVALID_SERVICE_IDENTITY', headers=
                     _signed_headers(wrong_private, wrong_key_id, 'roamly-identity', 'POST', PATHS['snapshot'], body))
            with forward(ssh, container_ip(ssh, CONTAINERS['platform']), 8080) as platform_port:
                base = f'http://127.0.0.1:{platform_port}'
                request('POST', PATHS['prepare'], raw=b'{', expected=401, base=base)
                request('POST', '/internal/v1/%75ser-avatar-media/binding-preparations', raw=b'{', expected=401, base=base)
            alias = PREFIX + '%70reparations'
            internal(ssh, private, 'prepare', committed, 403, 'SERVICE_SCOPE_DENIED', path=alias)
            for path in PATHS.values():
                request('POST', path, {}, expected=404)
                request('POST', path, {}, expected=404, base=f'http://{HOST}:18080')
            checks.append('four signed phases, active-owner uniqueness, exact expiry, cancellation tombstone, terminal/reference conflict, signed-body integrity, replay/cross-scope/alias/Bearer/Gateway denial')

            # Leave an uncommitted prepared intent across an identity restart.
            crash_media = upload(); previous, previous_path = user_avatar(identity, owner)
            crash = command(owner, crash_media, previous)
            internal(ssh, private, 'prepare', crash)
            crash_expiry = query_one(platform, 'SELECT original_expire_time FROM media_user_avatar_binding WHERE operation_id=%s', (crash['operationId'],))[0]
            if execute(ssh, 'docker stop --time 20 ' + CONTAINERS['identity']):
                raise RuntimeError('Could not stop identity for prepared-intent window')
            stopped.add('identity')
            inject(identity, owner, crash_media, uploads[crash_media], previous, previous_path, 'INTENT', crash['operationId'])
            if user_avatar(identity, owner) != (previous, previous_path):
                raise AssertionError('Uncommitted crash window changed user')
            target(ssh, release, 'identity'); stopped.remove('identity'); wait_for_discovery(ssh, ('identity',))
            before = last_log(xxl, job); set_job(xxl, job, True)
            eventually(lambda: change_state(identity, crash['operationId']), lambda row: row and row[0] == 'ABORTED', 'XXL did not cancel pre-commit avatar intent', 180)
            job_logs['preparedRecovery'] = wait_log(xxl, job, before, 200)
            if media_state(platform, crash_media) != (0, None, None, crash_expiry):
                raise AssertionError('Restart recovery did not restore original media expiry')
            pause_job(xxl, job)
            checks.append('controlled identity stop/restart restores durable pre-commit intent via actual XXL callback and exact temporary expiry')

            # Leave a committed identity reference with platform confirmation pending.
            forward_media = upload(); previous, previous_path = user_avatar(identity, owner)
            forward_cmd = command(owner, forward_media, previous)
            internal(ssh, private, 'prepare', forward_cmd)
            if execute(ssh, 'docker stop --time 20 ' + CONTAINERS['identity']):
                raise RuntimeError('Could not stop identity after local commit')
            stopped.add('identity')
            inject(identity, owner, forward_media, uploads[forward_media], previous, previous_path, 'LOCAL_COMMITTED', forward_cmd['operationId'])
            if media_state(platform, previous)[0] != 1:
                raise AssertionError('Old media was deleted before forward confirmation')
            target(ssh, release, 'identity'); stopped.remove('identity'); wait_for_discovery(ssh, ('identity',))
            before = last_log(xxl, job); set_job(xxl, job, True)
            eventually(lambda: change_state(identity, forward_cmd['operationId']), lambda row: row and row[0] == 'DONE', 'XXL did not confirm committed avatar intent', 180)
            job_logs['committedRecovery'] = wait_log(xxl, job, before, 200)
            assert_snapshot(internal(ssh, private, 'snapshot', forward_cmd), forward_cmd, 'COMMITTED')
            if user_avatar(identity, owner) != (forward_media, uploads[forward_media]) or media_state(platform, previous)[0] != 2:
                raise AssertionError('Committed recovery rolled user back or lost old deletion')
            checks.append('persisted LOCAL_COMMITTED crash window only advances: actual XXL confirms same op and retains new user reference')

            outage_media = upload(); before_avatar = user_avatar(identity, owner)
            if execute(ssh, 'docker stop --time 20 ' + CONTAINERS['platform']):
                raise RuntimeError('Could not stop platform for bounded outage')
            stopped.add('platform')
            put(outage_media, status=503, code='PLATFORM_AVATAR_UNAVAILABLE')
            if user_avatar(identity, owner) != before_avatar:
                raise AssertionError('Platform outage wrote the user avatar')
            before = last_log(xxl, job)
            job_logs['platformFailure'] = wait_log(xxl, job, before, 500)
            target(ssh, release, 'platform'); stopped.remove('platform'); wait_for_discovery(ssh, ('platform',))
            eventually(lambda: query_one(identity, 'SELECT COUNT(*) FROM user_avatar_change WHERE user_id=%s AND active_user_id IS NOT NULL', (owner,)),
                       lambda row: row == (0,), 'Platform restoration did not clear pending cancel', 180)
            job_logs['platformRecovery'] = wait_log(xxl, job, job_logs['platformFailure'], 200)
            put(outage_media)
            checks.append('platform stop returns503/zero user writes, real XXL reports failure, same persisted operation recovers after restart and public retry succeeds')

            pause_job(xxl, job)
            lease_media = upload(1)
            lease = command(other, lease_media)
            inject(identity, other, lease_media, uploads[lease_media], None, '', 'INTENT', lease['operationId'])
            old_token = change_state(identity, lease['operationId'])[1]
            try:
                with identity.cursor() as cursor:
                    cursor.execute("INSERT INTO user_avatar_change(operation_id,user_id,media_id,previous_icon,stage,lease_token,lease_until) "
                                   "VALUES(%s,%s,%s,'','INTENT',%s,NOW(6)+INTERVAL 60 SECOND)",
                                   (str(uuid.uuid4()), other, lease_media, str(uuid.uuid4())))
                raise AssertionError('Identity active-user uniqueness did not fence a second intent')
            except pymysql.MySQLError as error:
                if error.args[0] != 1062:
                    raise

            def claim_once(_):
                with pymysql.connect(host='127.0.0.1', port=port, user='roamly_identity', password=core['IDENTITY_DB_PASSWORD'],
                                     database='roamly_identity', autocommit=False) as connection:
                    with connection.cursor() as cursor:
                        cursor.execute('SELECT id FROM user WHERE id=%s FOR UPDATE', (other,))
                        cursor.execute("UPDATE user_avatar_change SET lease_token=%s,lease_until=NOW(6)+INTERVAL 60 SECOND,"
                                       "stage=IF(stage='INTENT','ABORTING',stage) WHERE operation_id=%s AND lease_until<=NOW(6) "
                                       "AND stage IN ('INTENT','LOCAL_COMMITTED','ABORTING')", (str(uuid.uuid4()), lease['operationId']))
                        changed = cursor.rowcount
                    connection.commit()
                    return changed
            with ThreadPoolExecutor(max_workers=2) as pool:
                results = list(pool.map(claim_once, range(2)))
            if sorted(results) != [0, 1]:
                raise AssertionError('Real MySQL lease race did not produce exactly one winner')
            baseline_avatar = user_avatar(identity, other)
            identity.begin()
            try:
                with identity.cursor() as cursor:
                    cursor.execute('SELECT id FROM user WHERE id=%s FOR UPDATE', (other,))
                    cursor.execute('UPDATE user SET icon=%s,avatar_media_id=%s WHERE id=%s', (uploads[lease_media], lease_media, other))
                    cursor.execute("UPDATE user_avatar_change SET stage='LOCAL_COMMITTED' WHERE operation_id=%s "
                                   "AND lease_token=%s AND stage='INTENT' AND lease_until>NOW(6)", (lease['operationId'], old_token))
                    if cursor.rowcount != 0:
                        raise AssertionError('Stale foreground lease crossed the SQL fencing predicate')
            finally:
                identity.rollback()
            if user_avatar(identity, other) != baseline_avatar:
                raise AssertionError('Failed stale-lease transaction did not roll back user mutation')
            with identity.cursor() as cursor:
                cursor.execute('UPDATE user_avatar_change SET lease_until=NOW(6)-INTERVAL 1 SECOND WHERE operation_id=%s', (lease['operationId'],))
            before = last_log(xxl, job); set_job(xxl, job, True)
            eventually(lambda: change_state(identity, lease['operationId']), lambda row: row and row[0] == 'ABORTED', 'XXL did not finish fenced cancellation', 180)
            job_logs['leaseRecovery'] = wait_log(xxl, job, before, 200)
            assert_snapshot(internal(ssh, private, 'snapshot', lease), lease, 'ROLLED_BACK')
            checks.append('two real MySQL connections race the production lease CAS (one winner), stale token transaction rolls back user write, actual XXL completes cancellation tombstone')
            result_documents = documents(ssh)
            for name in SERVICES:
                if migrations(databases[name]) != history[name]:
                    raise AssertionError('Avatar verification unexpectedly changed migration history')
            checks.append('identity V3/platform V7 real migrations and stable history, MySQL1142 isolation, actual OpenAPI/Knife4j/private schema and service security verified')
            succeeded = True
        except BaseException as failure:
            primary_failure = failure
            raise
        finally:
            errors = []
            for name in tuple(stopped):
                try:
                    target(ssh, release, name)
                except Exception as failure:
                    errors.append(('restore-' + name, failure))
            cleanup_allowed = True
            if job is not None and 'xxl' in databases:
                try:
                    pause_job(databases['xxl'], job)
                except Exception as failure:
                    errors.append(('avatar-job-drain', failure))
                    cleanup_allowed = False
            for token in tokens:
                try:
                    request('DELETE', '/v1/auth/session', token=token, expected=(204, 401))
                except Exception as failure:
                    errors.append(('session', failure))
            platform_cleanup_succeeded = not users
            if cleanup_allowed and users and 'platform' in databases:
                try:
                    with databases['platform'].cursor() as cursor:
                        cursor.execute('SELECT id,storage_path FROM media_asset WHERE owner_user_id IN %s OR id IN %s', (tuple(users), tuple(uploads) or (-1,)))
                        owned = dict(cursor.fetchall())
                    uploads.update(owned)
                    for media_id, path in uploads.items():
                        delete_fixture_object(ssh, storage, path)
                    with databases['platform'].cursor() as cursor:
                        cursor.execute('DELETE FROM media_user_avatar_binding WHERE owner_user_id IN %s', (tuple(users),))
                        if uploads:
                            cursor.execute('DELETE FROM media_asset WHERE id IN %s', (tuple(uploads),))
                            cursor.execute('SELECT COUNT(*) FROM media_asset WHERE id IN %s', (tuple(uploads),))
                            if cursor.fetchone() != (0,):
                                raise AssertionError('Avatar media fixtures remain')
                    platform_cleanup_succeeded = True
                except Exception as failure:
                    errors.append(('platform-rows-or-objects', failure))
            # The platform rows and objects must be gone before their coordinator facts.
            # A failed S3 delete may leave PREPARED, so retain its matching identity intent.
            if cleanup_allowed and platform_cleanup_succeeded and users and 'identity' in databases:
                try:
                    with databases['identity'].cursor() as cursor:
                        cursor.execute('DELETE FROM user_avatar_change WHERE user_id IN %s', (tuple(users),))
                        cursor.execute('DELETE FROM user_profile WHERE user_id IN %s', (tuple(users),))
                        cursor.execute('DELETE FROM user WHERE id IN %s', (tuple(users),))
                        cursor.execute('SELECT COUNT(*) FROM user WHERE id IN %s', (tuple(users),))
                        if cursor.fetchone() != (0,):
                            raise AssertionError('Avatar user fixtures remain')
                except Exception as failure:
                    errors.append(('identity-rows', failure))
            for owner, initial in before_nonces.items():
                try:
                    caller = 'roamly-platform' if owner == 'identity' else 'roamly-identity'
                    added = nonce_ids(databases[owner], caller) - initial
                    if added:
                        with databases[owner].cursor() as cursor:
                            cursor.execute("DELETE FROM command_deduplication WHERE caller_service=%s AND command_type='INTERNAL_REQUEST_NONCE' "
                                           'AND idempotency_key IN %s', (caller, tuple(added)))
                    if nonce_ids(databases[owner], caller) - initial:
                        raise AssertionError('Avatar verification nonces remain')
                except Exception as failure:
                    errors.append((owner + '-nonce', failure))
            if succeeded and not errors and job is not None:
                try:
                    set_job(databases['xxl'], job, True)
                except Exception as failure:
                    errors.append(('avatar-job-resume', failure))
            for database in databases.values():
                try:
                    database.close()
                except Exception as failure:
                    errors.append(('database-close', failure))
            fixture_zero = not errors
            if errors:
                if primary_failure is not None:
                    for label, failure in errors:
                        note_secondary(primary_failure, label, failure)
                else:
                    label, failure = errors[0]
                    failure.add_note('Avatar fixture cleanup failed during: ' + label)
                    for other_label, other_failure in errors[1:]:
                        note_secondary(failure, other_label, other_failure)
                    raise failure
    checks.append('all invocation-owned accounts, profiles, operation rows, upload objects and generated nonces cleaned; only the new recovery schedule remains active')
    return {'checks': checks, 'openApi': result_documents, 'flywayHistory': history, 'jobId': job,
            'jobLogs': job_logs, 'fixturesRemaining': 0 if fixture_zero else None,
            'fixtureRowsCreated': {'user': len(users), 'media': len(uploads)}, 'schedule': SCHEDULE}


def rollback_ready(ssh):
    """Never run an old coordinator while an avatar operation remains active."""
    core, xxl_secret = read_core(ssh), env(ssh, REMOTE_ROOT + '/xxl-job/secrets.env')
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        with pymysql.connect(host='127.0.0.1', port=port, user='roamly_xxl_job',
                password=xxl_secret['XXL_JOB_DB_PASSWORD'], database='roamly_xxl_job', autocommit=True) as xxl:
            job = query_one(xxl, 'SELECT id FROM xxl_job_info WHERE executor_handler=%s', (JOB_HANDLER,))
            if job:
                pause_job(xxl, job[0])
        for owner, table, predicate in (('identity', 'user_avatar_change', 'active_user_id IS NOT NULL'),
                                         ('platform', 'media_user_avatar_binding', "state='PREPARED'")):
            with pymysql.connect(host='127.0.0.1', port=port, user='roamly_' + owner,
                    password=core[owner.upper() + '_DB_PASSWORD'], database='roamly_' + owner, autocommit=True) as database:
                exists = query_one(database, 'SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=%s', (table,))[0]
                if exists and query_one(database, 'SELECT COUNT(*) FROM ' + table + ' WHERE ' + predicate)[0]:
                    raise RuntimeError('Avatar operations remain active; retaining current images for recovery instead of unsafe rollback')


def contracts(ssh):
    result = {}
    for name in SERVICES:
        document = actual_openapi(ssh, name)
        paths = (PUBLIC,) if name == 'identity' else tuple(PATHS.values())
        result[name] = {path: document['paths'].get(path) for path in paths}
    return result


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if not re.fullmatch(r'[a-f0-9]{40}', sha):
        raise SystemExit('Invalid Git revision')
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES], cwd=ROOT, text=True).strip():
        raise SystemExit('Commit avatar sources and this deployment script before deployment')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven is unavailable')
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-identity,roamly-platform', '-am', 'package', '-DskipTests'], cwd=ROOT, check=True)
    shared = [ROOT / f'{module}/target/{module}-1.0.0-SNAPSHOT.jar' for module in ('roamly-api', 'roamly-infrastructure', 'roamly-clients')]
    for name in SERVICES:
        require_embedded_dependencies(ROOT / f'roamly-{name}/target/roamly-{name}-1.0.0-SNAPSHOT.jar', shared)
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'), str(ROOT / 'deploy/Healthcheck.java')], check=True)
    with connect() as ssh:
        evidence, previous_composes = {}, {}
        with ssh.open_sftp() as sftp:
            for name in (*SERVICES, 'gateway'):
                with sftp.open(f'{REMOTE_ROOT}/{name}-verified.json') as stream:
                    evidence[name] = json.loads(stream.read())
                if name in SERVICES:
                    with sftp.open(evidence[name]['release'] + '/compose.yaml') as stream:
                        previous_composes[name] = yaml.safe_load(stream.read())
        previous = {name: evidence[name]['release'] for name in SERVICES}
        if any(not re.fullmatch(re.escape(REMOTE_ROOT) + r'/releases/[a-f0-9]{40}/[a-z0-9-]+', path) for path in previous.values()):
            raise RuntimeError('Avatar predecessor release is outside the reviewed deployment directory')
        previous_images = {name: json.loads(capture(ssh, 'docker inspect ' + CONTAINERS[name]))[0]['Image'] for name in SERVICES}
        if any(previous_images[name] != evidence[name]['imageId']
               or previous_composes[name]['services'][name]['image'] != previous_images[name] for name in SERVICES):
            raise RuntimeError('Running avatar predecessor differs from verified image/Compose')
        baseline = contracts(ssh)
        untouched = snapshot(ssh)
        paths, credential_path, private = ensure_identity(ssh)
        compose = copy.deepcopy(previous_composes['identity'])
        if compose.get('name') != 'roamly-cloud':
            raise RuntimeError('Avatar deployment must reuse roamly-cloud Compose project')
        for name in SERVICES:
            compose['services'][name] = copy.deepcopy(previous_composes[name]['services'][name])
            for section in ('networks', 'volumes', 'secrets', 'configs'):
                for key, value in previous_composes[name].get(section, {}).items():
                    if key in compose.get(section, {}) and compose[section][key] != value:
                        raise RuntimeError('Shared Compose ' + section + ' differs')
                    compose.setdefault(section, {})[key] = copy.deepcopy(value)
        for name, path in zip(('identity', 'platform'), paths):
            append_env(compose['services'][name], path)
        environment = compose['services']['identity'].setdefault('environment', {})
        if not isinstance(environment, dict):
            raise RuntimeError('Identity environment must use mapping form')
        environment['RAY_PLATFORM_USER_AVATAR_URL'] = 'http://platform:8080'
        release = f'{REMOTE_ROOT}/releases/{sha}/identity-avatar'
        with ssh.open_sftp() as sftp:
            for directory in (f'{REMOTE_ROOT}/releases/{sha}', release, *(release + '/' + name for name in SERVICES)):
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            for name in SERVICES:
                directory = release + '/' + name
                sftp.put(str(ROOT / f'roamly-{name}/target/roamly-{name}-1.0.0-SNAPSHOT.jar'), directory + '/application.jar')
                sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), directory + '/Dockerfile')
                sftp.put(str(ROOT / '.runtime/Healthcheck.class'), directory + '/Healthcheck.class')
        runtime = evidence['gateway']['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', runtime):
            raise RuntimeError('Invalid immutable runtime image')
        images = {}
        for name in SERVICES:
            if execute(ssh, f'cd {release}/{name} && docker build --build-arg JAVA_RUNTIME_IMAGE={runtime} '
                       f'--label org.opencontainers.image.revision={sha} -t roamly-{name}:{sha} .'):
                raise RuntimeError(name + ' avatar image build failed')
            images[name] = capture(ssh, f"docker image inspect roamly-{name}:{sha} --format '{{{{.Id}}}}'")
            if not re.fullmatch(r'sha256:[a-f0-9]{64}', images[name]):
                raise RuntimeError('Invalid avatar image ID')
            compose['services'][name]['image'] = images[name]
            compose['services'][name]['pull_policy'] = 'never'
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))
        command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
        try:
            if execute(ssh, command + ' config --quiet && ' + command + ' up -d --no-deps --wait --wait-timeout 240 platform identity'):
                raise RuntimeError('Avatar images failed readiness')
            wait_for_discovery(ssh, SERVICES)
            documents(ssh)
            rollback_ready(ssh)
            for name in reversed(SERVICES):
                target(ssh, previous[name], name)
            wait_for_discovery(ssh, SERVICES)
            restored_images = {name: json.loads(capture(ssh, 'docker inspect ' + CONTAINERS[name]))[0]['Image'] for name in SERVICES}
            if restored_images != previous_images or contracts(ssh) != baseline:
                raise AssertionError('Previous avatar image IDs/endpoint baseline did not restore')
            for name in SERVICES:
                target(ssh, release, name)
            wait_for_discovery(ssh, SERVICES)
            result = verify(ssh, release, private)
            isolate(ssh, images, untouched)
        except Exception as original:
            # Do not put an old coordinator in charge of unresolved new intents.
            safe_to_restore = True
            try:
                rollback_ready(ssh)
            except Exception as failure:
                note_secondary(original, 'predecessor-rollback-precondition', failure)
                safe_to_restore = False
            if safe_to_restore:
                for name in SERVICES:
                    try:
                        target(ssh, previous[name], name)
                    except Exception as failure:
                        note_secondary(original, 'restore-predecessor-' + name, failure)
            raise
        now = datetime.now(timezone.utc).isoformat()
        checks = [*result['checks'], 'previous image IDs and actual endpoint baselines restored with zero active intents/PREPARED operations; V3/V7 retained',
                  '23 components, read-only target roots, unique Gateway18080 and unrelated container IDs verified']
        delivery = {'gitSha': sha, 'verifiedAt': now, 'allPassed': True, 'checks': checks,
            'release': release, 'imageIds': images, 'previousReleases': previous, 'previousImageIds': previous_images,
            'previousEndpointPresence': {name: {path: value is not None for path, value in rows.items()} for name, rows in baseline.items()},
            'independentIdentityKeyId': KEY_ID, 'identityScope': SCOPE, 'credentialPath': credential_path,
            'credentialsExposed': False, 'rollbackVerified': True, 'publishedPorts': [18080], 'cloudComponents': 23,
            'untouchedContainers': untouched, 'flywayHistory': result['flywayHistory'], 'openApi': result['openApi'],
            'fixturesRemaining': result['fixturesRemaining'], 'fixtureRowsCreated': result['fixtureRowsCreated'],
            'jobHandler': JOB_HANDLER, 'jobId': result['jobId'], 'jobSchedule': result['schedule'],
            'jobLogIds': result['jobLogs'], 'publicAvatarVerified': True, 'recoveryJobVerified': True,
            'persistedCrashWindowsVerified': True, 'mysqlConcurrentLeaseCasVerified': True,
            'notVerified': ['fresh empty schemas', 'process kill', 'power loss', 'multiple JVM replicas', 'TLS', 'full stage-21 parity']}
        with ssh.open_sftp() as sftp:
            for name in SERVICES:
                value = {**evidence[name], 'gitSha': sha, 'imageId': images[name], 'release': release, 'verifiedAt': now,
                    'latestVerificationEvidence': 'docs/verification/identity-avatar.json', 'avatarImplemented': True,
                    'avatarVerified': True, 'deployedOpenApiVerified': True, 'rollbackVerified': True}
                if name == 'identity':
                    value.update(identityAvatarRecoveryImplemented=True, identityAvatarRecoveryVerified=True, identityAvatarRecoveryJobId=result['jobId'])
                with sftp.open(f'{REMOTE_ROOT}/{name}-verified.json', 'w') as stream:
                    stream.write(json.dumps(value, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/identity-avatar.json').write_text(json.dumps(delivery, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        for name, document in result['openApi'].items():
            (ROOT / f'docs/openapi/{name}-deployed.json').write_text(json.dumps(document, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        print(json.dumps({'gitSha': sha, 'checks': len(checks), 'imageIds': images, 'fixturesRemaining': 0, 'allPassed': True}, indent=2))


if __name__ == '__main__':
    main()
