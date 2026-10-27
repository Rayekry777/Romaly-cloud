"""Verify stage-18 administrator commission and ledger APIs on the authorized VM."""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import json
import secrets
import urllib.error
import urllib.parse
import urllib.request

import pymysql

from remote import HOST, REMOTE_ROOT
from verify_finance_refund_query import (PASSWORD_HASH, capture, openapi, post, request,
                                         verify_refs, wait_healthy)
from vm_tunnel import container_ip, forward


def api(method, path, token=None, body=None, idempotency_key=None, expected=200,
        timeout=30):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    if idempotency_key:
        headers['Idempotency-Key'] = idempotency_key
    data = None if body is None else json.dumps(body, separators=(',', ':')).encode()
    value = urllib.request.Request(f'http://{HOST}:18080/api{path}', data=data,
                                   headers=headers, method=method)
    try:
        response = urllib.request.urlopen(value, timeout=timeout)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        result = json.loads(raw) if raw else None
        if response.status != expected:
            code = result.get('code') if isinstance(result, dict) else None
            raise AssertionError(f'{method} {path}: expected {expected}, got '
                                 f'{response.status} ({code})')
        return result


def raw_put(path, token, body, key):
    headers = {'Content-Type': 'application/json', 'Authorization': 'Bearer ' + token,
               'Idempotency-Key': key}
    value = urllib.request.Request(f'http://{HOST}:18080/api{path}',
        data=json.dumps(body, separators=(',', ':')).encode(), headers=headers, method='PUT')
    try:
        response = urllib.request.urlopen(value, timeout=35)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        return response.status, json.loads(raw) if raw else None


def verify(ssh):
    suffix = secrets.token_hex(5)
    base = 9_380_000_000 + secrets.randbelow(10_000_000) * 100
    shop_id = base + 1
    admin_ids = []
    tokens = {}
    ledger_ids = [base + 100 + index for index in range(5)]
    keys = [f'fee-first-{suffix}', f'fee-race-a-{suffix}',
            f'fee-race-b-{suffix}', f'fee-stale-{suffix}']
    names = {'finance': 'ledger-fin-' + suffix, 'reviewer': 'ledger-rev-' + suffix}
    checks = []
    finance_api = None
    identity_stopped = False
    before_nonces = set()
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
        try:
            with identity.cursor() as cursor:
                cursor.execute("SELECT idempotency_key FROM command_deduplication "
                               "WHERE command_type='INTERNAL_REQUEST_NONCE'")
                before_nonces = {row[0] for row in cursor.fetchall()}
                for name, role in (('finance', 'FINANCE'),
                                   ('reviewer', 'MERCHANT_REVIEWER')):
                    cursor.execute('''INSERT INTO admin_user(
                        username,password_hash,display_name,role,status,
                        force_password_change,version)
                        VALUES(%s,%s,%s,%s,'ACTIVE',0,0)''',
                        (names[name], PASSWORD_HASH, '资金账本验收' + name, role))
                    admin_ids.append(cursor.lastrowid)
            tokens = {name: post('/v1/admin/auth/login',
                {'username': username, 'password': 'Roamly123'})['data']['token']
                for name, username in names.items()}

            unauthenticated = request('GET', '/v1/admin/ledger-entries', expected=401)
            forbidden = request('GET', '/v1/admin/finance/summary', tokens['reviewer'], 403)
            if unauthenticated.get('code') != 'UNAUTHORIZED' \
                    or forbidden.get('code') != 'ADMIN_FORBIDDEN':
                raise AssertionError('Commission permission errors differ')
            checks.append('admin authentication and COMMISSION_MANAGE permission enforced')

            baseline_summary = request('GET', '/v1/admin/finance/summary',
                                       tokens['finance'])['data']
            baseline_ledger = request('GET', '/v1/admin/ledger-entries?page=1&size=1',
                                      tokens['finance'])['data']['total']
            default_rule = request('GET', f'/v1/admin/commission-rules?shopId={shop_id}',
                                   tokens['finance'])['data']
            invalid = request('GET', '/v1/admin/commission-rules?shopId=not-a-number',
                              tokens['finance'], 400)
            if default_rule != {'id': None, 'shopId': str(shop_id), 'rateBps': 500,
                                'effectiveFrom': default_rule['effectiveFrom'],
                                'effectiveTo': None, 'version': 0} \
                    or invalid.get('code') != 'INVALID_ID':
                raise AssertionError('Default commission rule or invalid ID differs')
            checks.append('default shop rule and string shop ID validation verified')

            path = f'/v1/admin/commission-rules?shopId={shop_id}'
            first = api('PUT', path, tokens['finance'], {'rateBps': 650, 'version': 0},
                        keys[0])['data']
            replay = api('PUT', path, tokens['finance'], {'rateBps': 650, 'version': 0},
                         keys[0])['data']
            conflict = api('PUT', path, tokens['finance'], {'rateBps': 700, 'version': 0},
                           keys[0], 409)
            stale = api('PUT', path, tokens['finance'], {'rateBps': 700, 'version': 0},
                        keys[3], 409)
            if first != replay or first['version'] != 1 or first['rateBps'] != 650 \
                    or conflict.get('code') != 'COMMISSION_RULE_IDEMPOTENCY_CONFLICT' \
                    or stale.get('code') != 'COMMISSION_RULE_VERSION_CONFLICT':
                raise AssertionError('Commission idempotency or version semantics differ')
            checks.append('same-key replay, fingerprint conflict and stale version verified')

            requests = [({'rateBps': 700, 'version': 1}, keys[1]),
                        ({'rateBps': 750, 'version': 1}, keys[2])]
            with ThreadPoolExecutor(max_workers=2) as executor:
                outcomes = list(executor.map(
                    lambda item: raw_put(path, tokens['finance'], item[0], item[1]), requests))
            if sorted(status for status, _ in outcomes) != [200, 409]:
                raise AssertionError('Concurrent rule updates did not produce one winner')
            failure = next(result for status, result in outcomes if status == 409)
            if failure.get('code') != 'COMMISSION_RULE_VERSION_CONFLICT':
                raise AssertionError('Concurrent loser error differs')
            current = request('GET', path, tokens['finance'])['data']
            if current['version'] != 2 or current['rateBps'] not in (700, 750):
                raise AssertionError('Concurrent commission winner differs')
            with finance.cursor() as cursor:
                cursor.execute('''SELECT id,rate_bps,effective_to,version
                    FROM commission_rule WHERE shop_id=%s ORDER BY version''', (shop_id,))
                rules = cursor.fetchall()
            if len(rules) != 2 or [row[3] for row in rules] != [1, 2] \
                    or rules[0][2] is None or rules[1][2] is not None:
                raise AssertionError('Commission history or active interval differs')
            checks.append('concurrent version update keeps one active rule and full history')

            ledger_rows = [
                (ledger_ids[0], 'PAYMENT-FROZEN-' + suffix, 'PAYMENT_FROZEN',
                 'CREDIT', 10_000, '2037-10-27 10:00:01'),
                (ledger_ids[1], 'REFUND-' + suffix, 'REFUND_REVERSED',
                 'DEBIT', -1_000, '2037-10-27 10:00:02'),
                (ledger_ids[2], 'REDEMPTION-' + suffix, 'REDEMPTION_RECOGNIZED',
                 'CREDIT', 8_000, '2037-10-27 10:00:03'),
                (ledger_ids[3], 'FEE-' + suffix, 'SERVICE_FEE_RECOGNIZED',
                 'DEBIT', 500, '2037-10-27 10:00:04'),
                (ledger_ids[4], 'FEE-REFUND-' + suffix, 'SERVICE_FEE_REFUNDED',
                 'CREDIT', 100, '2037-10-27 10:00:05'),
            ]
            with finance.cursor() as cursor:
                for row_id, event, entry_type, side, amount, occurred in ledger_rows:
                    cursor.execute('''INSERT INTO fund_ledger_entry(
                        id,shop_id,order_id,voucher_id,business_event_id,entry_type,
                        account_side,amount,commission_rate_bps,service_fee_base_amount,
                        occurred_time,create_time)
                        VALUES(%s,%s,%s,%s,%s,%s,%s,%s,500,9000,%s,%s)''',
                        (row_id, shop_id, base + 500, base + 600, event, entry_type,
                         side, amount, occurred, occurred))
            page = request('GET', '/v1/admin/ledger-entries?page=1&size=20',
                           tokens['finance'])['data']
            expected_ids = [str(value) for value in reversed(ledger_ids)]
            if page['total'] != baseline_ledger + 5 \
                    or [item['id'] for item in page['items'][:5]] != expected_ids \
                    or not all(isinstance(item['id'], str) for item in page['items'][:5]):
                raise AssertionError('Ledger stable ordering or string IDs differ')
            summary = request('GET', '/v1/admin/finance/summary', tokens['finance'])['data']
            deltas = {name: summary[name] - baseline_summary[name] for name in summary}
            expected = {'frozenAmount': 9_000, 'recognizedAmount': 8_000,
                        'commissionAmount': 400, 'netAmount': 7_600,
                        'refundedAmount': 1_000, 'pendingSettlementAmount': 7_600,
                        'settledAmount': 0}
            if deltas != expected:
                raise AssertionError('Finance summary amount semantics differ: ' + str(deltas))
            checks.append('ledger ordering, string IDs and all summary amount deltas verified')

            capture(ssh, 'docker stop -t 20 roamly-cloud-identity-1')
            identity_stopped = True
            unavailable = request('GET', '/v1/admin/ledger-entries',
                                  tokens['finance'], 503, 35)
            if unavailable.get('code') != 'ADMIN_AUTH_SERVICE_UNAVAILABLE':
                raise AssertionError('Identity outage error differs')
            capture(ssh, 'docker start roamly-cloud-identity-1')
            identity_stopped = False
            wait_healthy(ssh, 'roamly-cloud-identity-1')
            request('GET', '/v1/admin/ledger-entries?page=1&size=1', tokens['finance'])
            checks.append('identity outage fails closed and finance query recovers')

            finance_api = openapi(finance_port)
            verify_refs(finance_api)
            paths = finance_api.get('paths', {})
            operations = {
                ('/v1/admin/commission-rules', 'get'): 'getCommissionRule',
                ('/v1/admin/commission-rules', 'put'): 'updateCommissionRule',
                ('/v1/admin/ledger-entries', 'get'): 'listLedgerEntries',
                ('/v1/admin/finance/summary', 'get'): 'getAdminFinanceSummary',
            }
            for (operation_path, method), operation_id in operations.items():
                operation = paths.get(operation_path, {}).get(method, {})
                if operation.get('operationId') != operation_id \
                        or operation.get('security') != [{'BearerAuth': []}]:
                    raise AssertionError('Finance administrator OpenAPI differs')
            if any(code not in paths['/v1/admin/commission-rules']['put']['responses']
                   for code in ('200', '400', '401', '403', '409', '503')):
                raise AssertionError('Commission update response contract differs')
            request('GET', '/internal/v1/payments/orders/1/resolutions/abc', expected=404)
            checks.append('actual OpenAPI references, security and internal isolation verified')

            with root.cursor() as cursor:
                cursor.execute("SELECT version FROM roamly_finance.flyway_schema_history "
                               "WHERE success=1 ORDER BY installed_rank DESC LIMIT 1")
                if cursor.fetchone()[0] != '5':
                    raise AssertionError('Finance migration version changed')
            try:
                with finance.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM roamly_identity.admin_user')
                raise AssertionError('Finance account crossed into identity database')
            except pymysql.err.OperationalError as error:
                if error.args[0] != 1142:
                    raise
            checks.append('finance remains V5 and cross-database reads are denied')
        finally:
            if identity_stopped:
                try:
                    capture(ssh, 'docker start roamly-cloud-identity-1')
                    wait_healthy(ssh, 'roamly-cloud-identity-1')
                except Exception:
                    pass
            for token in tokens.values():
                try:
                    request('POST', '/v1/admin/auth/logout', token, 204)
                except Exception:
                    pass
            with finance.cursor() as cursor:
                cursor.execute('DELETE FROM fund_ledger_entry WHERE id IN ('
                               + ','.join(['%s'] * len(ledger_ids)) + ')', tuple(ledger_ids))
                cursor.execute('DELETE FROM commission_rule WHERE shop_id=%s', (shop_id,))
                cursor.execute('''DELETE FROM command_deduplication
                    WHERE caller_service='admin'
                      AND command_type='ADMIN_COMMISSION_RULE_UPDATE'
                      AND idempotency_key IN ('''
                    + ','.join(['%s'] * len(keys)) + ')', tuple(keys))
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
            identity.close(); finance.close(); root.close()

    fixture_rows = {}
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True)
        identity = pymysql.connect(**args, user='roamly_identity',
            password=core['IDENTITY_DB_PASSWORD'], database='roamly_identity')
        finance = pymysql.connect(**args, user='roamly_finance',
            password=core['FINANCE_DB_PASSWORD'], database='roamly_finance')
        with identity.cursor() as cursor:
            cursor.execute('SELECT COUNT(*) FROM admin_user WHERE id IN ('
                           + ','.join(['%s'] * len(admin_ids)) + ')', tuple(admin_ids))
            fixture_rows['identityAdmins'] = cursor.fetchone()[0]
        with finance.cursor() as cursor:
            cursor.execute('SELECT COUNT(*) FROM fund_ledger_entry WHERE id IN ('
                           + ','.join(['%s'] * len(ledger_ids)) + ')', tuple(ledger_ids))
            fixture_rows['ledger'] = cursor.fetchone()[0]
            cursor.execute('SELECT COUNT(*) FROM commission_rule WHERE shop_id=%s', (shop_id,))
            fixture_rows['commissionRules'] = cursor.fetchone()[0]
        identity.close(); finance.close()
    if any(fixture_rows.values()):
        raise AssertionError('Finance administrator verification fixtures remain')
    checks.append('commission, ledger, command and administrator fixtures cleaned')
    return {'checks': checks, 'fixtureRows': fixture_rows,
            'financeOpenapi': finance_api,
            'verifiedAt': datetime.now(timezone.utc).isoformat()}
