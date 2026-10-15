"""Inject both merchant-avatar crash windows and verify forward recovery on the VM."""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import time
import urllib.error
import urllib.request

from cryptography.hazmat.primitives import serialization
import base64
import pymysql

from merchant_avatar_scenarios import _multipart, _png
from merchant_platform_media_env import ensure_merchant_platform_media_env
from remote import connect, HOST, REMOTE_ROOT
from verify_platform_media_commands import _send, AVATAR_BIND
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
GATEWAY = f'http://{HOST}:18080/api'


def request(method, path, expected, token=None, body=None, upload=None):
    headers = {}
    data = None
    if body is not None:
        data = json.dumps(body).encode()
        headers['Content-Type'] = 'application/json'
    if upload is not None:
        data, headers['Content-Type'] = _multipart(*upload)
    if token:
        headers['Authorization'] = 'Bearer ' + token
    try:
        response = urllib.request.urlopen(
            urllib.request.Request(GATEWAY + path, data=data, headers=headers, method=method), timeout=30)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        status = response.status
        content_type = response.headers.get('Content-Type', '')
    if status != expected:
        raise AssertionError(f'{method} {path}: expected {expected}, got {status}')
    return json.loads(raw) if content_type.startswith('application/json') else raw


def event_id(account_id, media_id):
    return hashlib.sha256(f'MerchantAvatarChanged\n{account_id}\n{media_id}'.encode()).hexdigest()


def prepare(base, private_key, account_id, media_id, previous_id):
    event = event_id(account_id, media_id)
    command = {
        'merchantAccountId': str(account_id),
        'mediaId': str(media_id),
        'previousMediaId': None if previous_id is None else str(previous_id)
    }
    result = _send(base, private_key, AVATAR_BIND, command, 200,
                   'avatar-prepare-' + event[:48])
    if result['avatar']['id'] != str(media_id) or result.get('previousMediaId') != command['previousMediaId']:
        raise AssertionError('Injected avatar preparation returned a different snapshot')
    return event


def upload(token, name, color):
    result = request('POST', '/v1/merchant/business-media/images', 201, token=token,
                     upload=('MERCHANT_AVATAR', name, _png(color=color)))
    return int(result['data']['id'])


suffix = str(time.time_ns())[-8:]
phone = '135' + suffix
request('POST', '/v1/merchant/auth/sms-codes', 204,
        body={'phone': phone, 'scene': 'REGISTRATION'})
session = request('POST', '/v1/merchant/auth/registrations', 200,
                  body={'phone': phone, 'code': '123456', 'password': 'Roamly123',
                        'confirmPassword': 'Roamly123'})
token = session['data']['accessToken']
profile = request('GET', '/v1/merchant/account/profile', 200, token=token)
account_id = int(profile['data']['id'])

initial_id = upload(token, 'recovery-initial.png', b'\x16\x7a\x4f')
request('PUT', '/v1/merchant/account/avatar', 200, token=token, body={'mediaId': str(initial_id)})

with connect() as ssh:
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/merchant-verified.json') as stream:
        deployed = json.loads(stream.read())
    _, _, credentials_path = ensure_merchant_platform_media_env(ssh)
    with ssh.open_sftp() as sftp, sftp.open(credentials_path) as stream:
        credentials = json.loads(stream.read())
    private_key = serialization.load_der_private_key(
        base64.b64decode(credentials['privateKey']), password=None)
    environment = dict(line.split('=', 1) for line in
                       (ROOT / '.runtime/cloud.env').read_text().splitlines() if '=' in line)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080) as platform_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_merchant',
                password=environment['MERCHANT_DB_PASSWORD'], database='roamly_merchant',
                charset='utf8mb4', autocommit=True) as merchant_db, \
            pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_platform',
                password=environment['PLATFORM_DB_PASSWORD'], database='roamly_platform',
                charset='utf8mb4', autocommit=True) as platform_db:
        platform_base = f'http://127.0.0.1:{platform_port}'

        prepared_id = upload(token, 'recovery-prepared.png', b'\x32\x80\xc0')
        prepared_event = prepare(platform_base, private_key, account_id, prepared_id, initial_id)
        with merchant_db.cursor() as cursor:
            cursor.execute('SELECT avatar_media_id FROM merchant_account WHERE id=%s', (account_id,))
            if cursor.fetchone()[0] != initial_id:
                raise AssertionError('Prepare-only injection changed the merchant account')
        recovered = request('PUT', '/v1/merchant/account/avatar', 200, token=token,
                            body={'mediaId': str(prepared_id)})
        if not recovered['data']['avatarContentPath'].endswith(f'/{prepared_id}/content'):
            raise AssertionError('Prepare-only crash recovery returned a different avatar')

        committed_id = upload(token, 'recovery-committed.png', b'\xa0\x50\x28')
        committed_event = prepare(platform_base, private_key, account_id, committed_id, prepared_id)
        merchant_db.begin()
        try:
            with merchant_db.cursor() as cursor:
                cursor.execute('SELECT avatar_media_id,version FROM merchant_account WHERE id=%s FOR UPDATE',
                               (account_id,))
                previous_id, version = cursor.fetchone()
                if previous_id != prepared_id:
                    raise AssertionError('Committed-window fixture started from a different avatar')
                cursor.execute('''UPDATE merchant_account SET avatar_media_id=%s,version=%s
                                  WHERE id=%s AND avatar_media_id=%s AND version=%s''',
                               (committed_id, version + 1, account_id, prepared_id, version))
                if cursor.rowcount != 1:
                    raise AssertionError('Could not inject committed merchant avatar state')
                payload = json.dumps({'mediaId': str(committed_id),
                                      'previousMediaId': str(prepared_id)}, separators=(',', ':'))
                cursor.execute('''INSERT INTO event_outbox(
                    event_id,event_type,aggregate_type,aggregate_id,aggregate_version,occurred_at,
                    trace_id,producer_service,topic,payload,global_xid,global_outcome)
                    VALUES(%s,'MerchantAvatarChanged','MerchantAccount',%s,%s,NOW(6),
                           'avatar-recovery-verification','roamly-merchant','roamly.domain-event',
                           %s,NULL,'COMMITTED')''',
                               (committed_event, str(account_id), version + 1, payload))
            merchant_db.commit()
        except Exception:
            merchant_db.rollback()
            raise
        with merchant_db.cursor() as cursor:
            cursor.execute('''SELECT COUNT(*) FROM command_deduplication
                              WHERE caller_service='roamly-merchant'
                                AND command_type='MerchantAvatarRelease' AND idempotency_key=%s''',
                           (committed_event,))
            if cursor.fetchone()[0] != 0:
                raise AssertionError('Committed-window fixture unexpectedly has a release receipt')

        recovered = request('PUT', '/v1/merchant/account/avatar', 200, token=token,
                            body={'mediaId': str(committed_id)})
        if not recovered['data']['avatarContentPath'].endswith(f'/{committed_id}/content'):
            raise AssertionError('Committed-window recovery returned a different avatar')
        replay = request('PUT', '/v1/merchant/account/avatar', 409, token=token,
                         body={'mediaId': str(committed_id)})
        if replay.get('code') != 'BUSINESS_MEDIA_EXPIRED':
            raise AssertionError('Completed recovery changed monolith replay semantics')

        concurrent_ids = [
            upload(token, 'recovery-concurrent-a.png', b'\x20\x90\x60'),
            upload(token, 'recovery-concurrent-b.png', b'\x90\x30\x70')
        ]
        with ThreadPoolExecutor(max_workers=2) as executor:
            futures = [executor.submit(request, 'PUT', '/v1/merchant/account/avatar', 200,
                                       token, {'mediaId': str(media_id)})
                       for media_id in concurrent_ids]
            results = [future.result() for future in futures]
        final_profile = request('GET', '/v1/merchant/account/profile', 200, token=token)
        final_id = int(final_profile['data']['avatarContentPath'].split('/')[-2])
        if final_id not in concurrent_ids:
            raise AssertionError('Concurrent avatar replacement produced an unknown final avatar')
        if any(result['data']['avatarContentPath'].split('/')[-2] not in
               {str(value) for value in concurrent_ids} for result in results):
            raise AssertionError('Concurrent avatar response returned an unknown avatar')

        with merchant_db.cursor() as cursor:
            cursor.execute('''SELECT COUNT(*) FROM event_outbox
                              WHERE event_id IN (%s,%s,%s,%s)
                                AND event_type='MerchantAvatarChanged' AND global_outcome='COMMITTED' ''',
                           (prepared_event, committed_event,
                            event_id(account_id, concurrent_ids[0]), event_id(account_id, concurrent_ids[1])))
            if cursor.fetchone()[0] != 4:
                raise AssertionError('Avatar recovery or concurrency facts are incomplete')
            cursor.execute('''SELECT COUNT(*) FROM command_deduplication
                              WHERE caller_service='roamly-merchant'
                                AND command_type='MerchantAvatarRelease'
                                AND idempotency_key IN (%s,%s,%s,%s)
                                AND response_json IS NOT NULL''',
                           (prepared_event, committed_event,
                            event_id(account_id, concurrent_ids[0]), event_id(account_id, concurrent_ids[1])))
            if cursor.fetchone()[0] != 4:
                raise AssertionError('Avatar release receipts are incomplete')
        with platform_db.cursor() as cursor:
            all_ids = [initial_id, prepared_id, committed_id, *concurrent_ids]
            cursor.execute('''SELECT id,status FROM business_media_asset
                              WHERE id IN (%s,%s,%s,%s,%s)''', all_ids)
            states = dict(cursor.fetchall())
        if states.get(final_id) != 'BOUND' or any(
                states.get(media_id) != 'DELETED' for media_id in all_ids if media_id != final_id):
            raise AssertionError('Avatar media states did not converge after recovery and concurrency')

        unavailable_id = upload(token, 'recovery-platform-unavailable.png', b'\x50\x70\xa0')
        try:
            _, stopped, stopped_error = ssh.exec_command(
                'docker stop --time 20 roamly-cloud-platform-1', timeout=30)
            if stopped.channel.recv_exit_status():
                raise RuntimeError(stopped_error.read().decode().strip() or 'Could not stop platform')
            unavailable = request('PUT', '/v1/merchant/account/avatar', 503, token=token,
                                  body={'mediaId': str(unavailable_id)})
            if unavailable.get('code') != 'PLATFORM_MEDIA_SERVICE_UNAVAILABLE':
                raise AssertionError('Platform outage did not fail closed with the reviewed error')
        finally:
            _, started, started_error = ssh.exec_command('docker start roamly-cloud-platform-1', timeout=30)
            if started.channel.recv_exit_status():
                raise RuntimeError(started_error.read().decode().strip() or 'Could not restart platform')
            deadline = time.monotonic() + 120
            while time.monotonic() < deadline:
                _, health, _ = ssh.exec_command(
                    "docker inspect -f '{{.State.Health.Status}}' roamly-cloud-platform-1")
                if health.read().decode().strip() == 'healthy':
                    break
                time.sleep(1)
            else:
                raise RuntimeError('Platform did not become healthy after outage verification')
        request('PUT', '/v1/merchant/account/avatar', 200, token=token,
                body={'mediaId': str(unavailable_id)})

    _, output, _ = ssh.exec_command("docker ps --format '{{.Names}}|{{.Ports}}'")
    published = [line for line in output.read().decode().splitlines()
                 if '0.0.0.0:' in line or '[::]:' in line]
    if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') or '18080' not in published[0]:
        raise AssertionError('Published port isolation changed')
    verified_at = datetime.now(timezone.utc).isoformat()
    deployed['merchantAvatarImplemented'] = True
    deployed['merchantAvatarCrashRecoveryVerified'] = True
    deployed['merchantAvatarConcurrentReplacementVerified'] = True
    deployed['merchantAvatarPlatformOutageVerified'] = True
    deployed['merchantAvatarRecoveryVerifiedAt'] = verified_at
    deployed['merchantAvatarRecoveryEvidence'] = 'docs/verification/merchant-avatar-recovery.json'
    deployed['notImplemented'] = [item for item in deployed.get('notImplemented', [])
                                  if item != 'merchant avatar crash-window recovery']
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/merchant-verified.json', 'w') as stream:
        stream.write(json.dumps(deployed, ensure_ascii=False, indent=2))

(ROOT / 'docs/verification/merchant-reference.json').write_text(
    json.dumps(deployed, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')

request('POST', '/v1/merchant/auth/logout', 204, token=token)
evidence = {
    'gitSha': deployed['gitSha'],
    'verifiedAt': verified_at,
    'transport': 'VM_GATEWAY_NACOS_OPENFEIGN',
    'checks': [
        'prepare committed before merchant reference and same-request recovery',
        'merchant reference and Outbox committed before release and same-request recovery',
        'release receipt persisted after idempotent platform acknowledgement',
        'completed request preserves BUSINESS_MEDIA_EXPIRED replay result',
        'two concurrent replacements serialize and converge',
        'platform outage fails closed with 503 and the same media succeeds after recovery',
        'old media metadata converges to DELETED and final media remains BOUND',
        'only Gateway publishes host port 18080'
    ],
    'sameRequestForwardRecoveryVerified': True,
    'backgroundRecoveryImplemented': False,
    'concurrentReplacementVerified': True,
    'secretsStored': False
}
(ROOT / 'docs/verification/merchant-avatar-recovery.json').write_text(
    json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
print('PASS: merchant avatar prepare/commit crash windows and concurrent replacement converged.')
