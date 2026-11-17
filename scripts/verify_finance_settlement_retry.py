"""Verify public settlement retry parity on the authorized VM."""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import json
import secrets
import time
import urllib.error
import urllib.request

import pymysql

from remote import HOST, REMOTE_ROOT
from verify_finance_refund_query import (PASSWORD_HASH, openapi, post, verify_refs,
                                         wait_healthy)
from vm_tunnel import container_ip, forward


def call_response(method, path, token=None, key=None, timeout=30):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    if key is not None:
        headers['Idempotency-Key'] = key
    request = urllib.request.Request(
        f'http://{HOST}:18080/api{path}', headers=headers, method=method)
    try:
        response = urllib.request.urlopen(request, timeout=timeout)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        body = json.loads(raw) if raw else None
        return response.status, body


def call(method, path, token=None, key=None, expected=200, timeout=30):
    status, body = call_response(method, path, token, key, timeout)
    if status != expected:
        code = body.get('code') if isinstance(body, dict) else None
        raise AssertionError(f'{method} {path}: expected {expected}, got '
                             f'{status} ({code})')
    return body


def capture(ssh, command):
    _, stdout, stderr = ssh.exec_command(command, timeout=180)
    value = stdout.read().decode().strip()
    if stdout.channel.recv_exit_status():
        raise RuntimeError(stderr.read().decode().strip()[-1600:]
                           or 'Remote command failed')
    return value


def wait_for(label, query, accepted, timeout=120):
    deadline = time.monotonic() + timeout
    last = None
    while time.monotonic() < deadline:
        last = query()
        if accepted(last):
            return last
        time.sleep(1)
    raise AssertionError(label + ' timed out; last=' + repr(last))


def batch_state(database, batch_id):
    with database.cursor() as cursor:
        cursor.execute("""SELECT status,total_amount,failure_reason,version,
            (SELECT COUNT(*) FROM settlement_attempt a WHERE a.batch_id=b.id),
            (SELECT COUNT(*) FROM settlement_item i WHERE i.batch_id=b.id)
            FROM settlement_batch b WHERE id=%s""", (batch_id,))
        return cursor.fetchone()


def outbox_rows(database, batch_ids):
    marks = ','.join(['%s'] * len(batch_ids))
    with database.cursor() as cursor:
        cursor.execute("""SELECT aggregate_id,event_type,event_id,delivery_state
            FROM event_outbox WHERE aggregate_type='SettlementBatch'
            AND aggregate_id IN (""" + marks + ") ORDER BY aggregate_id,event_type",
            tuple(map(str, batch_ids)))
        return cursor.fetchall()


def platform_count(database, event_ids):
    if not event_ids:
        return 0
    marks = ','.join(['%s'] * len(event_ids))
    with database.cursor() as cursor:
        cursor.execute('SELECT COUNT(*) FROM event_consumption WHERE event_id IN ('
                       + marks + ')', tuple(event_ids))
        return cursor.fetchone()[0]


def verify(ssh):
    suffix = secrets.token_hex(5)
    base = 9_920_000_000 + secrets.randbelow(500_000) * 20
    shop_id = base + 1
    batches = [base + 101 + index for index in range(6)]
    initial_attempts = [base + 201 + index for index in range(6)]
    admin_names = {'finance': 'settle-retry-fin-' + suffix,
                   'reviewer': 'settle-retry-rev-' + suffix}
    admin_ids = []
    tokens = {}
    before_nonces = set()
    event_ids = ()
    checks = []
    fixture_rows = {}
    finance_api = None
    identity_stopped = False
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                    if '=' in line)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-finance-1'), 8080) as finance_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True)
        root = pymysql.connect(**args, user='root', password=core['MYSQL_ROOT_PASSWORD'])
        identity = pymysql.connect(**args, user='roamly_identity',
            password=core['IDENTITY_DB_PASSWORD'], database='roamly_identity')
        finance = pymysql.connect(**args, user='roamly_finance',
            password=core['FINANCE_DB_PASSWORD'], database='roamly_finance')
        platform = pymysql.connect(**args, user='roamly_platform',
            password=core['PLATFORM_DB_PASSWORD'], database='roamly_platform')
        try:
            with identity.cursor() as cursor:
                cursor.execute("SELECT idempotency_key FROM command_deduplication "
                               "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                before_nonces = {row[0] for row in cursor.fetchall()}
                for name, role in (('finance', 'FINANCE'),
                                   ('reviewer', 'MERCHANT_REVIEWER')):
                    cursor.execute("""INSERT INTO admin_user(
                        username,password_hash,display_name,role,status,
                        force_password_change,version)
                        VALUES(%s,%s,%s,%s,'ACTIVE',0,0)""",
                        (admin_names[name], PASSWORD_HASH,
                         '结算重试验收' + name, role))
                    admin_ids.append(cursor.lastrowid)
            statuses = ('FAILED', 'FAILED', 'SUCCEEDED', 'PROCESSING',
                        'FAILED', 'FAILED')
            with finance.cursor() as cursor:
                for index, (batch_id, status) in enumerate(zip(batches, statuses)):
                    failure = 'MOCK_CHANNEL_FAILED' if status == 'FAILED' else None
                    processed = '2037-12-20 02:00:00' if status != 'PROCESSING' else None
                    cursor.execute("""INSERT INTO settlement_batch(
                        id,shop_id,settlement_date,status,total_amount,failure_reason,
                        version,processed_time) VALUES(%s,%s,%s,%s,%s,%s,1,%s)""",
                        (batch_id, shop_id + index, f'2037-12-{20 + index:02d}',
                         status, 1000 + index * 10, failure, processed))
                    cursor.execute("""INSERT INTO settlement_attempt(
                        id,batch_id,idempotency_key,status,request_amount,mock_scenario,
                        retry_count,failure_reason,finished_time)
                        VALUES(%s,%s,%s,%s,%s,%s,1,%s,NOW())""",
                        (initial_attempts[index], batch_id,
                         f'initial-{suffix}-{index}',
                         'SUCCESS' if status == 'SUCCEEDED' else 'FAILED',
                         1000 + index * 10,
                         'SUCCESS' if status == 'SUCCEEDED' else 'ALWAYS_FAIL',
                         failure))

            tokens = {name: post('/v1/admin/auth/login',
                {'username': username, 'password': 'Roamly123'})['data']['token']
                for name, username in admin_names.items()}
            missing_key = call('POST', f'/v1/admin/settlements/{batches[0]}/retry',
                               tokens['finance'], expected=400)
            invalid_key = call('POST', f'/v1/admin/settlements/{batches[0]}/retry',
                               tokens['finance'], 'short', 400)
            unauthorized = call('POST', f'/v1/admin/settlements/{batches[0]}/retry',
                                key='valid-key-unauth', expected=401)
            forbidden = call('POST', f'/v1/admin/settlements/{batches[0]}/retry',
                             tokens['reviewer'], 'valid-key-forbidden', 403)
            missing = call('POST', f'/v1/admin/settlements/{base + 999}/retry',
                           tokens['finance'], 'valid-key-missing', 404)
            if missing_key.get('code') != 'VALIDATION_FAILED' \
                    or invalid_key.get('code') != 'VALIDATION_FAILED' \
                    or unauthorized.get('code') != 'UNAUTHORIZED' \
                    or forbidden.get('code') != 'ADMIN_FORBIDDEN' \
                    or missing.get('code') != 'SETTLEMENT_NOT_FOUND':
                raise AssertionError('Settlement retry auth or validation errors differ')
            checks.append('authentication, SETTLEMENT_MANAGE, key validation and missing batch')

            retry_key = 'retry-' + suffix + '-primary'
            first = call('POST', f'/v1/admin/settlements/{batches[0]}/retry',
                         tokens['finance'], retry_key)['data']
            state = batch_state(finance, batches[0])
            if first['status'] != 'SUCCEEDED' or state[:4] != ('SUCCEEDED', 1000, None, 3) \
                    or state[4:] != (2, 0):
                raise AssertionError('Failed settlement retry result differs: ' + repr(state))
            replay = call('POST', f'/v1/admin/settlements/{batches[0]}/retry',
                          tokens['finance'], retry_key)['data']
            if replay != first or batch_state(finance, batches[0]) != state:
                raise AssertionError('Same-key settlement replay changed facts')
            checks.append('failed batch retries once and same key replays final result')

            cross = call('POST', f'/v1/admin/settlements/{batches[1]}/retry',
                         tokens['finance'], retry_key, 409)
            succeeded = call('POST', f'/v1/admin/settlements/{batches[2]}/retry',
                             tokens['finance'], 'retry-' + suffix + '-succeeded', 409)
            processing = call('POST', f'/v1/admin/settlements/{batches[3]}/retry',
                              tokens['finance'], 'retry-' + suffix + '-processing', 409)
            if cross.get('code') != 'IDEMPOTENCY_KEY_CONFLICT' \
                    or succeeded.get('code') != 'SETTLEMENT_ALREADY_SUCCEEDED' \
                    or processing.get('code') != 'SETTLEMENT_RETRY_IN_PROGRESS' \
                    or batch_state(finance, batches[1])[0] != 'FAILED' \
                    or batch_state(finance, batches[3])[0] != 'PROCESSING':
                raise AssertionError('Settlement retry state gates differ')
            checks.append('cross-batch key, succeeded batch and processing batch gates')

            race_key = 'retry-' + suffix + '-race'
            def race(batch_id):
                return call_response('POST', f'/v1/admin/settlements/{batch_id}/retry',
                                     tokens['finance'], race_key)
            with ThreadPoolExecutor(max_workers=2) as pool:
                raced = list(pool.map(race, batches[4:6]))
            if sorted(code for code, _ in raced) != [200, 409]:
                raise AssertionError('Concurrent same-key requests did not have one winner: '
                                     + repr(raced))
            conflict = next(body for code, body in raced if code == 409)
            if conflict.get('code') != 'IDEMPOTENCY_KEY_CONFLICT':
                raise AssertionError('Concurrent same-key loser error differs')
            race_states = [batch_state(finance, batch_id) for batch_id in batches[4:6]]
            if sorted(row[0] for row in race_states) != ['FAILED', 'SUCCEEDED']:
                raise AssertionError('Concurrent loser left a partial batch state')
            loser = next(row for row in race_states if row[0] == 'FAILED')
            winner = next(row for row in race_states if row[0] == 'SUCCEEDED')
            if loser[4:] != (1, 0) or winner[4:] != (2, 0):
                raise AssertionError('Concurrent retry changed attempts or items unexpectedly')
            checks.append('real MySQL same-key race has one winner and no loser half-state')

            successful_batches = [batches[0], batches[4] if race_states[0][0] == 'SUCCEEDED'
                                  else batches[5]]
            rows = wait_for('settlement retry Outbox confirmation',
                lambda: outbox_rows(finance, successful_batches),
                lambda values: len(values) == 4
                    and all(value[3] == 'CONFIRMED' for value in values), 150)
            event_ids = tuple(row[2] for row in rows)
            realtime_ids = tuple(row[2] for row in rows if row[1] == 'SETTLEMENT_UPDATED')
            wait_for('platform settlement retry Inbox',
                lambda: platform_count(platform, realtime_ids),
                lambda count: count == len(realtime_ids), 90)
            checks.append('two successful retries publish confirmed events and platform Inbox')

            capture(ssh, 'docker stop -t 20 roamly-cloud-identity-1')
            identity_stopped = True
            unavailable = call('POST', f'/v1/admin/settlements/{batches[1]}/retry',
                               tokens['finance'], 'retry-' + suffix + '-outage', 503, 35)
            if unavailable.get('code') != 'ADMIN_AUTH_SERVICE_UNAVAILABLE' \
                    or batch_state(finance, batches[1])[0] != 'FAILED':
                raise AssertionError('Identity outage did not fail closed')
            capture(ssh, 'docker start roamly-cloud-identity-1')
            identity_stopped = False
            wait_healthy(ssh, 'roamly-cloud-identity-1')
            call('POST', f'/v1/admin/settlements/{batches[1]}/retry',
                 tokens['finance'], 'retry-' + suffix + '-recovered')
            checks.append('identity outage fails closed and retry recovers')

            finance_api = openapi(finance_port)
            verify_refs(finance_api)
            operation = finance_api.get('paths', {}).get(
                '/v1/admin/settlements/{id}/retry', {}).get('post', {})
            header = next((item for item in operation.get('parameters', [])
                           if item.get('name') == 'Idempotency-Key'), None)
            if operation.get('operationId') != 'retryAdminSettlement' \
                    or operation.get('security') != [{'BearerAuth': []}] \
                    or header is None or not header.get('required') \
                    or header.get('schema', {}).get('pattern') != '[A-Za-z0-9._:-]{8,128}' \
                    or any(code not in operation.get('responses', {})
                           for code in ('200', '400', '401', '403', '404', '409', '503')):
                raise AssertionError('Settlement retry OpenAPI contract differs')
            call('POST', '/internal/v1/settlements/1/retry',
                 tokens['finance'], 'valid-internal-key', 404)
            checks.append('actual OpenAPI header, errors, security and internal isolation')

            with root.cursor() as cursor:
                cursor.execute("SELECT version FROM roamly_finance.flyway_schema_history "
                               "WHERE success=1 ORDER BY installed_rank DESC LIMIT 1")
                if cursor.fetchone()[0] != '8':
                    raise AssertionError('Settlement retry unexpectedly changed Flyway')
            try:
                with finance.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM roamly_identity.admin_user')
                raise AssertionError('Finance account crossed into identity database')
            except pymysql.err.OperationalError as error:
                if error.args[0] != 1142:
                    raise
            checks.append('finance remains V8 and cross-database reads are denied')
        finally:
            if identity_stopped:
                try:
                    capture(ssh, 'docker start roamly-cloud-identity-1')
                    wait_healthy(ssh, 'roamly-cloud-identity-1')
                except Exception:
                    pass
            for token in tokens.values():
                try:
                    call('POST', '/v1/admin/auth/logout', token, expected=204)
                except Exception:
                    pass
            if event_ids:
                marks = ','.join(['%s'] * len(event_ids))
                with platform.cursor() as cursor:
                    cursor.execute('DELETE FROM event_consumption WHERE event_id IN ('
                                   + marks + ')', event_ids)
            marks = ','.join(['%s'] * len(batches))
            with finance.cursor() as cursor:
                cursor.execute("SELECT event_id FROM event_outbox WHERE aggregate_type="
                               "'SettlementBatch' AND aggregate_id IN (" + marks + ')',
                               tuple(map(str, batches)))
                owned_events = tuple(row[0] for row in cursor.fetchall())
                if owned_events:
                    event_marks = ','.join(['%s'] * len(owned_events))
                    with platform.cursor() as remote:
                        remote.execute('DELETE FROM event_consumption WHERE event_id IN ('
                                       + event_marks + ')', owned_events)
                    cursor.execute('DELETE FROM event_consumption WHERE event_id IN ('
                                   + event_marks + ')', owned_events)
                cursor.execute("DELETE FROM event_outbox WHERE aggregate_type="
                               "'SettlementBatch' AND aggregate_id IN (" + marks + ')',
                               tuple(map(str, batches)))
                cursor.execute('DELETE FROM settlement_attempt WHERE batch_id IN ('
                               + marks + ')', tuple(batches))
                cursor.execute('DELETE FROM settlement_item WHERE batch_id IN ('
                               + marks + ')', tuple(batches))
                cursor.execute('DELETE FROM settlement_batch WHERE id IN ('
                               + marks + ')', tuple(batches))
            with identity.cursor() as cursor:
                cursor.execute("SELECT idempotency_key FROM command_deduplication "
                               "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                added = {row[0] for row in cursor.fetchall()} - before_nonces
                if added:
                    cursor.execute("DELETE FROM command_deduplication WHERE "
                        "command_type='INTERNAL_REQUEST_NONCE' AND idempotency_key IN ("
                        + ','.join(['%s'] * len(added)) + ')', tuple(added))
                if admin_ids:
                    cursor.execute('DELETE FROM admin_user WHERE id IN ('
                        + ','.join(['%s'] * len(admin_ids)) + ')', tuple(admin_ids))
                cursor.execute('SELECT COUNT(*) FROM admin_user WHERE id IN ('
                    + ','.join(['%s'] * len(admin_ids)) + ')', tuple(admin_ids))
                fixture_rows['identityAdmins'] = cursor.fetchone()[0]
            with finance.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM settlement_batch WHERE id IN ('
                               + marks + ')', tuple(batches))
                fixture_rows['settlementBatches'] = cursor.fetchone()[0]
                cursor.execute('SELECT COUNT(*) FROM settlement_attempt WHERE batch_id IN ('
                               + marks + ')', tuple(batches))
                fixture_rows['settlementAttempts'] = cursor.fetchone()[0]
            platform.close(); finance.close(); identity.close(); root.close()

    if any(fixture_rows.values()):
        raise AssertionError('Settlement retry verification fixtures remain')
    checks.append('administrator, batch, attempt, event and nonce fixtures cleaned')
    return {'checks': checks, 'fixtureRows': fixture_rows,
            'financeOpenApi': finance_api,
            'verifiedAt': datetime.now(timezone.utc).isoformat()}
