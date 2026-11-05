"""Deploy and verify the four merchant after-sales read endpoints on the VM.

Importing or compiling this module performs no network action.  The entry point
builds only finance, merchant, trade and product, adds two independent service
identities without replacing any existing env file, proves rollback against the
previous verified images, and owns/cleans every verification fixture.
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
import urllib.parse
import urllib.request
import uuid

from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat, load_der_private_key
import pymysql
import yaml

from artifact_integrity import require_embedded_dependencies
from deploy_trade_redemption_confirmation import actual_openapi, append_env, capture, target, wait_for_discovery
from remote import HOST, REMOTE_ROOT, connect, execute
from service_identity_keys import generate
from verify_finance_refund_query import PASSWORD_HASH, verify_refs
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
SERVICES = ('finance', 'merchant', 'trade', 'product')
CONTAINERS = {name: f'roamly-cloud-{name}-1' for name in SERVICES}
JARS = {name: ROOT / f'roamly-{name}/target/roamly-{name}-1.0.0-SNAPSHOT.jar'
        for name in SERVICES}
PUBLIC = '/v1/merchant/after-sales'
PATHS = (PUBLIC, PUBLIC + '/candidate', PUBLIC + '/{id}', PUBLIC + '/{id}/timeline')
OPERATION_IDS = (
    'MerchantRefundController_list', 'MerchantRefundController_candidate',
    'MerchantRefundController_get', 'MerchantRefundController_timeline')
CONTRACT_PATHS = {
    'finance': PATHS,
    'merchant': ('/internal/v1/merchants/after-sales-access',
                 '/internal/v1/merchants/after-sales-reader',
                 '/internal/v1/merchants/after-sales-creator'),
    'trade': ('/internal/v1/refunds/merchant-candidates/shops/{shopId}/keys/{orderId}/{codeHash}',
              '/internal/v1/refunds/order-references/{orderIds}',
              '/internal/v1/refunds/voucher-code-resolutions/shops/{shopId}/hashes/{codeHash}'),
    'product': ('/internal/v1/products/order-presentations/{productIds}',)}
IDENTITIES = {
    'merchant': ('finance-merchant-after-sales-v1',
                 ['merchant.after-sales.access', 'merchant.after-sales.read',
                  'merchant.after-sales.create']),
    'trade': ('finance-trade-refund-read-v1', ['trade.refund.read'])}
SOURCES = [
    'roamly-api', 'roamly-clients', 'roamly-infrastructure', 'roamly-finance',
    'roamly-merchant', 'roamly-trade', 'roamly-product', 'pom.xml',
    'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
    'scripts/deploy_merchant_after_sales_queries.py',
    'scripts/deploy_trade_redemption_confirmation.py', 'scripts/artifact_integrity.py',
    'scripts/service_identity_keys.py', 'scripts/verify_finance_refund_query.py',
    'scripts/verify_vm_recovery.py', 'scripts/remote.py', 'scripts/vm_tunnel.py']


def request(method, path, body=None, token=None, expected=200, code=None, base=None):
    """Issue a bounded request and return JSON without logging credentials or bodies."""
    headers = {'Accept': 'application/json', 'Content-Type': 'application/json',
               'X-Roamly-Request-Id': 'after-sales-query-' + uuid.uuid4().hex}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    payload = None if body is None else json.dumps(body, separators=(',', ':')).encode()
    call = urllib.request.Request((base or f'http://{HOST}:18080/api') + path,
                                  data=payload, headers=headers, method=method)
    try:
        response = urllib.request.urlopen(call, timeout=25)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        status = response.status
        raw = response.read(2_000_000)
    try:
        value = json.loads(raw) if raw else None
    except (UnicodeDecodeError, ValueError):
        value = None
    accepted = expected if isinstance(expected, tuple) else (expected,)
    if status not in accepted:
        actual = value.get('code') if isinstance(value, dict) else None
        raise AssertionError(f'{method} {path} expected {expected}, got {status} ({actual})')
    if code is not None and (not isinstance(value, dict) or value.get('code') != code):
        raise AssertionError(f'{method} {path} expected error {code}')
    return value


def target_retry(ssh, release, service, attempts=3):
    """Retry only the idempotent, targeted Compose recovery operation."""
    last = None
    for index in range(attempts):
        try:
            target(ssh, release, service)
            return
        except Exception as error:
            last = error
            if index + 1 < attempts:
                time.sleep(2 * (index + 1))
    raise RuntimeError(service + ' targeted recovery did not stabilize') from last


def actual_openapi_stable(ssh, service, attempts=5):
    """Bound startup races without accepting a malformed deployed document."""
    last = None
    for index in range(attempts):
        try:
            return actual_openapi(ssh, service)
        except Exception as error:
            last = error
            if index + 1 < attempts:
                time.sleep(2)
    raise RuntimeError(service + ' OpenAPI did not become readable') from last


def bounded_diagnostics(ssh):
    """Return state and marker counts only; never return env values or log text."""
    result = {}
    for name, container in CONTAINERS.items():
        try:
            inspected = json.loads(capture(
                ssh, f"docker inspect {container} --format '{{{{json .State}}}}'"))
            logs = capture(ssh, f'docker logs --since 10m --tail 240 {container} 2>&1')
            result[name] = {
                'status': inspected.get('Status'),
                'exitCode': inspected.get('ExitCode'),
                'health': inspected.get('Health', {}).get('Status'),
                'restartCount': json.loads(capture(
                    ssh, f"docker inspect {container} --format '{{{{json .RestartCount}}}}'")),
                'boundedLogLines': len(logs.splitlines()),
                'errorMarkers': len(re.findall(r'(?i)\b(?:error|fatal|exception)\b', logs))}
        except Exception:
            result[name] = {'diagnosticUnavailable': True}
    return result


def attach_note(error, message):
    """Preserve the primary traceback while recording cleanup/recovery facts."""
    if hasattr(error, 'add_note'):
        error.add_note(message)


def read_core(ssh):
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        return dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                    if '=' in line and not line.startswith('#'))


def effective_env(ssh, container):
    values = json.loads(capture(ssh, f"docker inspect {container} --format '{{{{json .Config.Env}}}}'"))
    return dict(item.split('=', 1) for item in values if '=' in item)


def ensure_identities(ssh):
    """Add scoped keys to complete receiver trust maps; never overwrite an old env."""
    directory = REMOTE_ROOT + '/merchant-after-sales-queries'
    current = {owner: effective_env(ssh, CONTAINERS[owner]) for owner in IDENTITIES}
    with ssh.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)
        if sftp.stat(directory).st_mode & 0o077:
            raise RuntimeError('After-sales identity directory must have mode 700')

        def immutable(path, text):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != text:
                        raise RuntimeError('Existing after-sales identity material differs')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    stream.write(text)
                sftp.chmod(path, 0o600)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('After-sales identity files must have mode 600')

        credentials, paths = {}, {}
        for owner, (key_id, scopes) in IDENTITIES.items():
            credential_path = f'{directory}/{owner}-credentials-v1.json'
            try:
                with sftp.open(credential_path) as stream:
                    credential = json.loads(stream.read())
            except FileNotFoundError:
                private, trust = generate('roamly-finance', key_id, scopes)
                credential = {'privateKey': private, 'trustedKeys': json.loads(trust)}
                immutable(credential_path, json.dumps(credential, separators=(',', ':')))
            if sftp.stat(credential_path).st_mode & 0o077:
                raise RuntimeError('After-sales credential files must have mode 600')
            entry = credential.get('trustedKeys', {}).get(key_id, {})
            if set(credential.get('trustedKeys', {})) != {key_id} \
                    or entry.get('caller') != 'roamly-finance' \
                    or set(entry.get('scopes', [])) != set(scopes):
                raise RuntimeError('After-sales caller or scope differs')
            private = load_der_private_key(base64.b64decode(credential['privateKey']), None)
            if not isinstance(private, Ed25519PrivateKey):
                raise RuntimeError('After-sales key must use Ed25519')
            public = base64.b64encode(private.public_key().public_bytes(
                Encoding.DER, PublicFormat.SubjectPublicKeyInfo)).decode()
            if public != entry.get('publicKey'):
                raise RuntimeError('After-sales private/public key pair differs')
            try:
                trust = json.loads(current[owner].get('INTERNAL_TRUSTED_KEYS_JSON', '{}'))
            except json.JSONDecodeError as error:
                raise RuntimeError(owner + ' effective trust map is malformed') from error
            if key_id in trust and trust[key_id] != entry:
                raise RuntimeError('Existing receiver key ID has different authority')
            trust[key_id] = entry
            receiver = ('INTERNAL_TRUSTED_KEYS_JSON=' + json.dumps(
                trust, sort_keys=True, separators=(',', ':')) + '\n')
            receiver_path = (f'{directory}/{owner}-receiver-'
                             f'{hashlib.sha256(receiver.encode()).hexdigest()[:16]}.env')
            immutable(receiver_path, receiver)
            credentials[owner] = credential
            paths[owner] = {'receiver': receiver_path, 'credentials': credential_path}

        finance = (
            'RAY_INTERNAL_MERCHANT_AFTER_SALES_CALLER=roamly-finance\n'
            f'RAY_INTERNAL_MERCHANT_AFTER_SALES_KEY_ID={IDENTITIES["merchant"][0]}\n'
            f'RAY_INTERNAL_MERCHANT_AFTER_SALES_PRIVATE_KEY={credentials["merchant"]["privateKey"]}\n'
            'RAY_INTERNAL_TRADE_REFUND_READ_CALLER=roamly-finance\n'
            f'RAY_INTERNAL_TRADE_REFUND_READ_KEY_ID={IDENTITIES["trade"][0]}\n'
            f'RAY_INTERNAL_TRADE_REFUND_READ_PRIVATE_KEY={credentials["trade"]["privateKey"]}\n'
            'RAY_TRADE_REFUND_READ_URL=http://trade:8080\n')
        finance_path = (f'{directory}/finance-caller-'
                        f'{hashlib.sha256(finance.encode()).hexdigest()[:16]}.env')
        immutable(finance_path, finance)
        paths['finance'] = {'caller': finance_path}
        if credentials['merchant']['privateKey'] == credentials['trade']['privateKey']:
            raise RuntimeError('Merchant and trade scopes must use independent keys')
    return paths


def query_one(database, sql, values=()):
    with database.cursor() as cursor:
        cursor.execute(sql, values)
        return cursor.fetchone()


def rows(database, sql, values=()):
    with database.cursor() as cursor:
        cursor.execute(sql, values)
        return cursor.fetchall()


def migrations(database):
    return rows(database, 'SELECT version,success FROM flyway_schema_history ORDER BY installed_rank')


def delete_fixture_rows(database, table, column, values, attempts=3):
    """Retry transient MySQL transport failures, never constraint or assertion errors."""
    for index in range(attempts):
        try:
            with database.cursor() as cursor:
                cursor.execute(f'DELETE FROM {table} WHERE {column} IN %s', (tuple(values),))
                cursor.execute(f'SELECT COUNT(*) FROM {table} WHERE {column} IN %s',
                               (tuple(values),))
                if cursor.fetchone()[0]:
                    raise AssertionError('fixture cleanup did not reach zero')
            return
        except pymysql.OperationalError:
            if index + 1 == attempts:
                raise
            time.sleep(index + 1)


def logout_retry(token, attempts=3):
    """Bound a transient Gateway race during fixture-session cleanup."""
    last = None
    for index in range(attempts):
        try:
            request('DELETE', '/v1/merchant/auth/session', token=token, expected=(204, 401))
            return
        except (AssertionError, urllib.error.URLError, TimeoutError) as error:
            last = error
            if index + 1 < attempts:
                time.sleep(index + 1)
    raise RuntimeError('Merchant fixture session cleanup did not stabilize') from last


def fixture_snapshot(databases, ids):
    result = {}
    specs = {
        'merchant': [('shop', 'id', ids['shops']), ('merchant_account', 'id', ids['accounts'])],
        'product': [('voucher_product', 'id', ids['products'])],
        'trade': [('voucher_order', 'id', ids['orders']), ('user_voucher', 'id', ids['vouchers'])],
        'finance': [('payment_transaction', 'id', ids['payments']),
                    ('voucher_refund', 'id', ids['refunds']),
                    ('voucher_refund_item', 'id', ids['items']),
                    ('voucher_refund_attempt', 'id', ids['attempts'])]}
    for owner, tables in specs.items():
        for table, column, values in tables:
            result[f'{owner}.{table}'] = rows(databases[owner],
                f'SELECT * FROM {table} WHERE {column} IN %s ORDER BY {column}', (tuple(values),))
    return result


def login(phone):
    result = request('POST', '/v1/merchant/auth/password-sessions',
                     {'phone': phone, 'password': 'Roamly123'})
    return result['data']['accessToken']


def verify_openapi(ssh):
    documents = {}
    for name in SERVICES:
        document = actual_openapi_stable(ssh, name)
        verify_refs(document)
        operation_ids = []
        for item in document['paths'].values():
            for method, operation in item.items():
                if method in {'get', 'post', 'put', 'patch', 'delete'}:
                    operation_ids.append(operation['operationId'])
        if len(operation_ids) != len(set(operation_ids)):
            raise AssertionError(name + ' deployed operation IDs are not unique')
        with forward(ssh, container_ip(ssh, CONTAINERS[name]), 8080) as port:
            base = f'http://127.0.0.1:{port}'
            request('GET', '/doc.html', expected=200, base=base)
            request('GET', '/swagger-ui.html', expected=404, base=base)
            request('GET', '/swagger-ui/index.html', expected=404, base=base)
        documents[name] = document
    finance = documents['finance']
    for path, operation_id in zip(PATHS, OPERATION_IDS):
        operation = finance['paths'][path]['get']
        if operation['operationId'] != operation_id or operation.get('security') != [{'BearerAuth': []}]:
            raise AssertionError(path + ' public OpenAPI identity/security differs')
        required = {'200', '401', '403', '503'} | ({'404'} if path != PUBLIC else set())
        if not required <= set(operation['responses']):
            raise AssertionError(path + ' public OpenAPI response declarations differ')
    candidate = finance['components']['schemas']['MerchantRefundCandidateVO']['properties']
    if set(candidate) != {'orderId', 'orderNo', 'productTitle', 'status', 'quantity', 'payAmount',
                         'refundable', 'unavailableReason', 'matchedVoucherId', 'vouchers'} \
            or candidate['orderId'].get('type') != 'string':
        raise AssertionError('Candidate deployed schema differs')
    refund = finance['components']['schemas']['VoucherRefundVO']['properties']
    # The public envelope has one result code plus the monolith's 30 data fields.
    if len(refund) + 1 != 31 or any(refund[key].get('type') != 'string'
                                for key in ('id', 'currentHandlerId', 'reviewerAdminId')):
        raise AssertionError('Refund deployed 31-field/string-ID schema differs')
    for owner, paths in CONTRACT_PATHS.items():
        if owner == 'finance':
            continue
        for path in paths:
            operation = documents[owner]['paths'][path]['get']
            expected_security = ({'ServiceIdentity', 'BearerAuth'}
                                 if owner == 'merchant' else {'ServiceIdentity'})
            actual_security = {name for requirement in operation.get('security', [])
                               for name, scopes in requirement.items() if scopes == []}
            if actual_security != expected_security:
                raise AssertionError(owner + ' internal OpenAPI service identity differs')
            request('GET', path.replace('{shopId}', '1').replace('{possibleOrderId}', '1')
                    .replace('{orderId}', '1').replace('{codeHash}', '0' * 64).replace('{orderIds}', '1')
                    .replace('{productIds}', '1'), expected=404)
    return documents


def expect_data(result):
    if not isinstance(result, dict) or 'data' not in result:
        raise AssertionError('Public result envelope differs')
    return result['data']


def wait_query(token, timeout=80):
    deadline, last = time.monotonic() + timeout, None
    while time.monotonic() < deadline:
        try:
            return request('GET', PUBLIC + '?page=1&size=1', token=token)
        except (AssertionError, urllib.error.URLError, TimeoutError) as error:
            last = error
            time.sleep(2)
    raise AssertionError('After-sales dependency did not recover') from last


def verify(ssh, release):
    """Create real cross-service facts, exercise all four GETs, then clean them."""
    core = read_core(ssh)
    base = 8_900_000_000_000_000_000 + secrets.randbelow(10_000_000)
    suffix = f'{secrets.randbelow(10**8):08d}'
    ids = {
        'shops': [base + 1, base + 2], 'accounts': [base + 11, base + 12, base + 13],
        'products': [base + 21, base + 22], 'orders': [base + 31, base + 32],
        'vouchers': [base + 41, base + 42, base + 43], 'payments': [base + 51, base + 52],
        'refunds': [base + 61, base + 62, base + 63, base + 64, base + 65],
        'items': [base + 71, base + 72, base + 73, base + 74, base + 75],
        'attempts': [base + 81]}
    phones = ('137' + suffix, '138' + suffix, '139' + suffix)
    voucher_code = 'AFTER-SALES-' + suffix
    code_hash = hashlib.sha256(voucher_code.encode()).hexdigest()
    databases, histories, tokens, stopped = {}, {}, [], set()
    checks, documents, cleaned = [], {}, False
    primary_error = None
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        try:
            for name in SERVICES:
                databases[name] = pymysql.connect(
                    host='127.0.0.1', port=port, user='roamly_' + name,
                    password=core[name.upper() + '_DB_PASSWORD'], database='roamly_' + name,
                    charset='utf8mb4', autocommit=True)
                histories[name] = migrations(databases[name])
                if not histories[name] or not all(bool(ok) for _, ok in histories[name]):
                    raise AssertionError(name + ' Flyway history is not fully successful')
            cross = {'finance': 'roamly_trade.voucher_order', 'trade': 'roamly_finance.voucher_refund',
                     'merchant': 'roamly_finance.voucher_refund',
                     'product': 'roamly_trade.user_voucher'}
            for name, table in cross.items():
                try:
                    query_one(databases[name], 'SELECT * FROM ' + table + ' LIMIT 1')
                    raise AssertionError(name + ' account unexpectedly reads another database')
                except pymysql.MySQLError as error:
                    if error.args[0] != 1142:
                        raise AssertionError(name + ' cross-database read must fail with 1142') from None

            merchant, product, trade, finance = (databases[name] for name in
                                                  ('merchant', 'product', 'trade', 'finance'))
            with merchant.cursor() as cursor:
                for offset, shop_id in enumerate(ids['shops']):
                    status = 'ACTIVE' if offset == 0 else 'SUSPENDED'
                    cursor.execute("INSERT INTO shop(id,name,type_id,city_code,images,address,x,y,sold,comments,score,status,source_application_id,business_hours_json,activated_at,suspended_at,suspension_reason) VALUES(%s,%s,1,'330100','',%s,120,30,0,0,50,%s,%s,'{}',NOW(),%s,%s)",
                                   (shop_id, '售后验收门店' + str(offset), '验收地址', status,
                                    shop_id, '2026-11-05 08:00:00' if offset else None,
                                    '售后验收停用门店' if offset else None))
                roles = ('TENANT', 'VERIFIER', 'TENANT')
                shop_ids = (ids['shops'][0], ids['shops'][0], ids['shops'][1])
                for account_id, phone, role, shop_id in zip(ids['accounts'], phones, roles, shop_ids):
                    cursor.execute("INSERT INTO merchant_account(id,phone,password_hash,nickname,role,status,shop_id) VALUES(%s,%s,%s,%s,%s,'ACTIVE',%s)",
                                   (account_id, phone, PASSWORD_HASH, '售后验收账号', role, shop_id))
            with product.cursor() as cursor:
                for index, product_id in enumerate(ids['products']):
                    cursor.execute("INSERT INTO voucher_product(id,shop_id,product_type,title,detail_media_ids_json,price_amount,market_amount,total_stock,available_stock,purchase_limit,usage_rules_json,excluded_dates_json,refund_anytime,refund_expired,review_status,sale_status) VALUES(%s,%s,'PACKAGE',%s,'[]',101,120,100,100,10,'{}','[]',1,%s,'APPROVED','ON_SALE')",
                                   (product_id, ids['shops'][index], '当前商品标题' + str(index), index))
            with trade.cursor() as cursor:
                cursor.execute("INSERT INTO voucher_order(id,user_id,product_id,shop_id,product_title,unit_price,quantity,total_amount,pay_amount,status,idempotency_key,request_fingerprint,pay_time) VALUES(%s,7,%s,%s,'历史标题',101,2,101,101,'PAID',%s,%s,NOW())",
                               (ids['orders'][0], ids['products'][0], ids['shops'][0], 'after-sales-order-' + suffix, 'a' * 64))
                cursor.execute("INSERT INTO voucher_order(id,user_id,product_id,shop_id,product_title,unit_price,quantity,total_amount,pay_amount,status,idempotency_key,request_fingerprint,pay_time) VALUES(%s,8,%s,%s,'异店历史标题',100,1,100,100,'PAID',%s,%s,NOW())",
                               (ids['orders'][1], ids['products'][1], ids['shops'][1], 'after-sales-foreign-' + suffix, 'b' * 64))
                voucher_rows = (
                    (ids['vouchers'][0], 7, ids['orders'][0], 1, ids['products'][0], ids['shops'][0], voucher_code, code_hash, 'USED', 50),
                    (ids['vouchers'][1], 7, ids['orders'][0], 2, ids['products'][0], ids['shops'][0], voucher_code + '-2', hashlib.sha256((voucher_code + '-2').encode()).hexdigest(), 'UNUSED', 51),
                    (ids['vouchers'][2], 8, ids['orders'][1], 1, ids['products'][1], ids['shops'][1], voucher_code + '-3', hashlib.sha256((voucher_code + '-3').encode()).hexdigest(), 'UNUSED', 100))
                cursor.executemany("INSERT INTO user_voucher(id,user_id,order_id,sequence_no,product_id,shop_id,voucher_code,voucher_code_hmac,voucher_code_last4,customer_paid_amount,status,expire_time) VALUES(%s,%s,%s,%s,%s,%s,%s,%s,RIGHT(%s,4),%s,%s,DATE_ADD(NOW(),INTERVAL 1 DAY))",
                                   [(a,b,c,d,e,f,g,h,g,j,i) for a,b,c,d,e,f,g,h,i,j in voucher_rows])
            with finance.cursor() as cursor:
                cursor.execute("INSERT INTO payment_transaction(id,order_id,user_id,idempotency_key,provider,status,amount,created_time) VALUES(%s,%s,7,%s,'ALIPAY','SUCCEEDED',101,'2026-11-05 09:00:00'),(%s,%s,7,%s,'WECHAT','FAILED',101,'2026-11-05 10:00:00')",
                               (ids['payments'][1], ids['orders'][0], 'old-' + suffix,
                                ids['payments'][0], ids['orders'][0], 'new-' + suffix))
                statuses = ('REQUESTED', 'FAILED', 'REJECTED', 'SUCCEEDED', 'PROCESSING')
                for index, (refund_id, status) in enumerate(zip(ids['refunds'], statuses)):
                    shop_id = ids['shops'][1] if index == 4 else ids['shops'][0]
                    order_id = ids['orders'][1] if index == 4 else ids['orders'][0]
                    voucher_id = ids['vouchers'][2] if index == 4 else ids['vouchers'][0]
                    decision = 'REJECTED' if status == 'REJECTED' else ('AUTO_APPROVED' if status != 'REQUESTED' else 'PENDING_REVIEW')
                    execution = {'REQUESTED':'WAITING_EXECUTION','FAILED':'FAILED','REJECTED':'NOT_STARTED','SUCCEEDED':'SUCCESS','PROCESSING':'PROCESSING'}[status]
                    cursor.execute("INSERT INTO voucher_refund(id,voucher_id,order_id,user_id,shop_id,source,applicant_id,amount,status,reason,description,failure_code,failure_message,decision_status,execution_status,execution_started_time,last_failure_time,retry_count,idempotency_key,requested_time,approved_time,processed_time,created_time) VALUES(%s,%s,%s,7,%s,'MERCHANT',%s,50,%s,'SHOP_EXCEPTION','门店异常',%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)",
                                   (refund_id, voucher_id, order_id, shop_id, ids['accounts'][0], status,
                                    'CHANNEL_FAILED' if status == 'FAILED' else None,
                                    '渠道失败' if status == 'FAILED' else None, decision, execution,
                                    '2026-11-05 10:10:00' if status in ('FAILED','SUCCEEDED','PROCESSING') else None,
                                    '2026-11-05 10:20:00' if status == 'FAILED' else None,
                                    1 if status == 'FAILED' else 0, f'after-sales-{suffix}-{index}',
                                    f'2026-11-05 10:0{index}:00',
                                    '2026-11-05 10:05:00' if decision == 'AUTO_APPROVED' else None,
                                    '2026-11-05 10:30:00' if status in ('FAILED','SUCCEEDED') else None,
                                    f'2026-11-05 10:0{index}:00'))
                    item_voucher = (ids['vouchers'][1] if index == 0 else
                                    (base + 44 if index == 3 else voucher_id))
                    cursor.execute("INSERT INTO voucher_refund_item(id,refund_id,voucher_id,customer_paid_amount,refundable_amount,refund_amount,status) VALUES(%s,%s,%s,50,50,50,%s)",
                                   (ids['items'][index], refund_id, item_voucher,
                                    'FAILED' if status == 'FAILED' else ('SUCCESS' if status == 'SUCCEEDED' else 'PENDING')))
                cursor.execute("INSERT INTO voucher_refund_attempt(id,refund_id,refund_item_id,idempotency_key,status,request_amount,failure_code,failure_message,retry_count,started_time,finished_time) VALUES(%s,%s,%s,%s,'FAILED',50,'CHANNEL_FAILED','渠道失败',1,'2026-11-05 10:10:00','2026-11-05 10:20:00')",
                               (ids['attempts'][0], ids['refunds'][1], ids['items'][1], 'attempt-' + suffix))

            tokens = [login(phone) for phone in phones]
            before = fixture_snapshot(databases, ids)
            listing = expect_data(request('GET', PUBLIC + '?page=1&size=2', token=tokens[0]))
            items = listing.get('items') or listing.get('list') or listing.get('records')
            if listing.get('total') != 4 or len(items) != 2 \
                    or [item['id'] for item in items] != [str(ids['refunds'][3]), str(ids['refunds'][2])]:
                raise AssertionError('After-sales stable descending pagination differs')
            if len(items[0]) + 1 != 31 or items[0]['productTitle'] != '当前商品标题0' \
                    or items[0]['paymentChannel'] != 'WECHAT':
                raise AssertionError('After-sales current title/latest payment/31 fields differ')
            page2 = expect_data(request('GET', PUBLIC + '?page=2&size=2', token=tokens[0]))
            page2_items = page2.get('items') or page2.get('list') or page2.get('records')
            if [item['id'] for item in page2_items] != [str(ids['refunds'][1]), str(ids['refunds'][0])]:
                raise AssertionError('After-sales second page differs')
            declined = expect_data(request('GET', PUBLIC + '?stage=DECLINED', token=tokens[0]))
            declined_items = declined.get('items') or declined.get('list') or declined.get('records')
            if {item['status'] for item in declined_items} != {'FAILED', 'REJECTED'}:
                raise AssertionError('DECLINED stage mapping differs')
            keyword = expect_data(request('GET', PUBLIC + '?keyword=' + str(ids['refunds'][0]), token=tokens[0]))
            if keyword['total'] != 1:
                raise AssertionError('Numeric exact refund keyword differs')
            by_code = expect_data(request('GET', PUBLIC + '?keyword=' + urllib.parse.quote(voucher_code), token=tokens[0]))
            if by_code['total'] != 4:
                raise AssertionError('Complete voucher-code hash lookup differs')
            item_only = expect_data(request('GET', PUBLIC + '?keyword=' + str(ids['vouchers'][1]), token=tokens[0]))
            if item_only['total'] != 0:
                raise AssertionError('Numeric refund-item voucher must not match keyword')

            candidate = expect_data(request('GET', PUBLIC + '/candidate?keyword=' + str(ids['orders'][0]), token=tokens[0]))
            if candidate['orderId'] != str(ids['orders'][0]) or candidate['matchedVoucherId'] is not None \
                    or candidate['productTitle'] != '历史标题' or candidate['payAmount'] != 101 \
                    or [item['refundAmount'] for item in candidate['vouchers']] != [50, 51] \
                    or not candidate['vouchers'][0]['refundable'] \
                    or candidate['vouchers'][1]['refundable'] \
                    or candidate['vouchers'][1]['unavailableReason'] != '该券已有退款记录':
                raise AssertionError('Candidate ordering, amount allocation or active-refund gate differs')
            by_voucher = expect_data(request('GET', PUBLIC + '/candidate?keyword=' + urllib.parse.quote(voucher_code), token=tokens[0]))
            if by_voucher['matchedVoucherId'] != str(ids['vouchers'][0]):
                raise AssertionError('Voucher-code candidate match differs')
            detail = expect_data(request('GET', PUBLIC + '/' + str(ids['refunds'][1]), token=tokens[0]))
            if len(detail) + 1 != 31 or detail['reasonCode'] != 'SHOP_EXCEPTION' \
                    or detail['reason'] != '商户发起退款' or detail['paymentChannel'] != 'WECHAT':
                raise AssertionError('Detail field/reason/current presentation differs')
            timeline = expect_data(request('GET', PUBLIC + '/' + str(ids['refunds'][1]) + '/timeline', token=tokens[0]))
            if [event['type'] for event in timeline] != ['APPLICATION_CREATED', 'REVIEW_COMPLETED',
                                                         'EXECUTION_STARTED', 'EXECUTION_RESULT']:
                raise AssertionError('Failed refund timeline differs')
            checks.append('four Gateway GETs: stable pagination/stages/exact keyword, candidate amount/rules, 31-field detail and failed timeline')

            request('GET', PUBLIC + '?stage=bad', token=tokens[0], expected=400, code='INVALID_PARAMETER')
            request('GET', PUBLIC + '?page=abc', token=tokens[0], expected=400, code='INVALID_PARAMETER')
            request('GET', PUBLIC + '?page=0', token=tokens[0], expected=400, code='VALIDATION_FAILED')
            request('GET', PUBLIC + '/candidate', token=tokens[0], expected=400, code='INVALID_PARAMETER')
            request('GET', PUBLIC + '/candidate?keyword=', token=tokens[0], expected=400, code='VALIDATION_FAILED')
            request('GET', PUBLIC + '/not-a-number', token=tokens[0], expected=400, code='INVALID_ID')
            request('GET', PUBLIC + '/' + str(ids['refunds'][4]), token=tokens[0], expected=404, code='REFUND_NOT_FOUND')
            request('GET', PUBLIC + '/candidate?keyword=' + str(ids['orders'][1]), token=tokens[0], expected=404, code='REFUND_CANDIDATE_NOT_FOUND')
            for token in (None, 'invalid-after-sales-token'):
                request('GET', PUBLIC + '?page=abc', token=token, expected=401, code='UNAUTHORIZED')
            request('GET', PUBLIC + '?page=abc', token=tokens[2], expected=403,
                    code='MERCHANT_SHOP_SUSPENDED')
            for suffix_path in ('', '/candidate?keyword=' + str(ids['orders'][0]),
                                '/' + str(ids['refunds'][0]), '/' + str(ids['refunds'][0]) + '/timeline'):
                request('GET', PUBLIC + suffix_path, token=tokens[1], expected=403, code='MERCHANT_FORBIDDEN')
            checks.append('error order, invalid parameters, cross-shop 404, unauthenticated and VERIFIER permission denials')

            documents = verify_openapi(ssh)
            checks.append('four actual OpenAPI documents/refs/unique IDs, four public operations, internal security and Knife4j')
            if fixture_snapshot(databases, ids) != before:
                raise AssertionError('Read endpoints changed fixture facts')

            outage_cases = (
                ('merchant', PUBLIC, 'MERCHANT_AUTH_SERVICE_UNAVAILABLE'),
                ('trade', PUBLIC + '/candidate?keyword=' + str(ids['orders'][0]), 'TRADE_AUTHORITY_UNAVAILABLE'),
                ('product', PUBLIC + '/candidate?keyword=' + str(ids['orders'][0]), 'TRADE_AUTHORITY_UNAVAILABLE'))
            for name, path, code in outage_cases:
                if execute(ssh, 'docker stop --time 20 ' + CONTAINERS[name]):
                    raise RuntimeError('Could not stop ' + name)
                stopped.add(name)
                request('GET', path, token=tokens[0], expected=503, code=code)
                if fixture_snapshot(databases, ids) != before:
                    raise AssertionError(name + ' outage changed read facts')
                target(ssh, release, name)
                stopped.remove(name)
                wait_for_discovery(ssh, (name,))
                wait_query(tokens[0])
            checks.append('merchant/trade/product stopped independently: fail-closed 503, zero writes and recovery')
            for name, database in databases.items():
                if migrations(database) != histories[name]:
                    raise AssertionError(name + ' Flyway history changed during read verification')
        except BaseException as error:
            primary_error = error
            raise
        finally:
            failures = []
            for name in tuple(stopped):
                try:
                    target_retry(ssh, release, name)
                    wait_for_discovery(ssh, (name,))
                except Exception:
                    failures.append('restore-' + name)
            for token in tokens:
                try:
                    logout_retry(token)
                except Exception:
                    failures.append('merchant-session')
            cleanup = (
                ('finance', 'voucher_refund_attempt', 'id', ids['attempts']),
                ('finance', 'voucher_refund_item', 'id', ids['items']),
                ('finance', 'voucher_refund', 'id', ids['refunds']),
                ('finance', 'payment_transaction', 'id', ids['payments']),
                ('trade', 'user_voucher', 'id', ids['vouchers']),
                ('trade', 'voucher_order', 'id', ids['orders']),
                ('product', 'voucher_product', 'id', ids['products']),
                ('merchant', 'merchant_account', 'id', ids['accounts']),
                ('merchant', 'shop', 'id', ids['shops']))
            for owner, table, column, values in cleanup:
                if owner not in databases:
                    continue
                try:
                    delete_fixture_rows(databases[owner], table, column, values)
                except Exception:
                    failures.append(owner + '.' + table)
            for name, database in databases.items():
                try:
                    database.close()
                except Exception:
                    failures.append(name + '.connection-close')
            cleaned = not failures
            if failures:
                message = 'After-sales query cleanup failed: ' + ','.join(failures)
                if primary_error is not None:
                    attach_note(primary_error, message)
                else:
                    raise RuntimeError(message)
    checks.append('four service accounts cross-database denied with MySQL1142; Flyway histories unchanged; sessions and fixture rows cleaned')
    return {'checks': checks, 'openApi': documents, 'flywayHistory': histories,
            'fixturesRemaining': 0 if cleaned else None,
            'fixtureRowsCreated': {name: len(values) for name, values in ids.items()}}


def application_snapshot(ssh):
    lines = capture(ssh, "docker ps -a --filter name=roamly-cloud- --format '{{.Names}}|{{.ID}}|{{.Image}}'")
    return {parts[0]: {'containerId': parts[1], 'image': parts[2]}
            for line in lines.splitlines() if len(parts := line.split('|')) == 3
            and parts[0] not in CONTAINERS.values()}


def isolation(ssh, images, untouched):
    names = capture(ssh, "docker ps --filter name=roamly-cloud- --format '{{.Names}}'").splitlines()
    if len(names) != 23:
        raise AssertionError('Expected exactly 23 running cloud components')
    for container in names:
        state = json.loads(capture(ssh, f"docker inspect {container} --format '{{{{json .State}}}}'"))
        if not state.get('Running') or state.get('Health', {}).get('Status', 'healthy') != 'healthy':
            raise AssertionError(container + ' is not healthy')
    for name in SERVICES:
        state = json.loads(capture(ssh, 'docker inspect ' + CONTAINERS[name]))[0]
        if state['Image'] != images[name] or not state['HostConfig']['ReadonlyRootfs'] \
                or state['HostConfig']['PortBindings']:
            raise AssertionError(name + ' image/read-only-root/network isolation differs')
        logs = capture(ssh, f'docker logs --since 45m --tail 1800 {CONTAINERS[name]} 2>&1')
        if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
            raise AssertionError(name + ' bounded logs contain a fatal or credential marker')
    published = [line for line in capture(ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                 if re.search(r'(?:0\.0\.0\.0|\[::\]|127\.0\.0\.1):', line)]
    if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
            or ':18080->' not in published[0]:
        raise AssertionError('Only Gateway port 18080 may be published')
    if application_snapshot(ssh) != untouched:
        raise AssertionError('An unrelated cloud container changed')


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if not re.fullmatch(r'[a-f0-9]{40}', sha):
        raise SystemExit('Invalid Git revision')
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit('Commit after-sales query sources and deployment tool before deployment')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl',
                    ','.join('roamly-' + name for name in SERVICES), '-am',
                    'package', '-DskipTests'], cwd=ROOT, check=True)
    shared = [ROOT / f'{module}/target/{module}-1.0.0-SNAPSHOT.jar'
              for module in ('roamly-api', 'roamly-infrastructure', 'roamly-clients')]
    for jar in JARS.values():
        require_embedded_dependencies(jar, shared)
    runtime = ROOT / '.runtime'
    runtime.mkdir(exist_ok=True)
    subprocess.run(['javac', '--release', '21', '-d', str(runtime),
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
        previous_images = {name: json.loads(capture(
            ssh, 'docker inspect ' + CONTAINERS[name]))[0]['Image'] for name in SERVICES}
        if any(previous_images[name] != evidence[name]['imageId'] for name in SERVICES):
            raise RuntimeError('Running service differs from its verified image')
        if any(composes[name]['services'][name].get('image') != previous_images[name]
               for name in SERVICES):
            raise RuntimeError('Verified Compose image differs from the running service')
        previous_documents = {name: actual_openapi_stable(ssh, name) for name in SERVICES}
        previous_contracts = {name: {path: previous_documents[name]['paths'].get(path)
                              for path in CONTRACT_PATHS[name]}
                              for name in SERVICES}
        untouched = application_snapshot(ssh)
        identity_paths = ensure_identities(ssh)

        compose = copy.deepcopy(composes['finance'])
        if compose.get('name') != 'roamly-cloud':
            raise RuntimeError('Deployment must reuse roamly-cloud Compose project')
        for name in SERVICES:
            if name not in composes[name].get('services', {}):
                raise RuntimeError('Missing Compose service ' + name)
            compose['services'][name] = copy.deepcopy(composes[name]['services'][name])
            for section in ('networks', 'volumes', 'secrets', 'configs'):
                for key, value in composes[name].get(section, {}).items():
                    if key in compose.get(section, {}) and compose[section][key] != value:
                        raise RuntimeError('Compose ' + section + ' differs for ' + key)
                    compose.setdefault(section, {})[key] = copy.deepcopy(value)
        append_env(compose['services']['finance'], identity_paths['finance']['caller'])
        append_env(compose['services']['merchant'], identity_paths['merchant']['receiver'])
        append_env(compose['services']['trade'], identity_paths['trade']['receiver'])
        overrides = {
            'finance': {'RAY_INTERNAL_MERCHANT_AFTER_SALES_CALLER',
                        'RAY_INTERNAL_MERCHANT_AFTER_SALES_KEY_ID',
                        'RAY_INTERNAL_MERCHANT_AFTER_SALES_PRIVATE_KEY',
                        'RAY_INTERNAL_TRADE_REFUND_READ_CALLER',
                        'RAY_INTERNAL_TRADE_REFUND_READ_KEY_ID',
                        'RAY_INTERNAL_TRADE_REFUND_READ_PRIVATE_KEY',
                        'RAY_TRADE_REFUND_READ_URL'},
            'merchant': {'INTERNAL_TRUSTED_KEYS_JSON'},
            'trade': {'INTERNAL_TRUSTED_KEYS_JSON'}}
        for name, keys in overrides.items():
            environment = compose['services'][name].get('environment', {})
            if isinstance(environment, list):
                present = {item.split('=', 1)[0] for item in environment}
            elif isinstance(environment, dict):
                present = set(environment)
            else:
                raise RuntimeError(name + ' Compose environment must be a mapping or list')
            if keys & present:
                raise RuntimeError(name + ' Compose environment would override the immutable env addition')

        release = f'{REMOTE_ROOT}/releases/{sha}/merchant-after-sales-queries'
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
                sftp.put(str(runtime / 'Healthcheck.class'), directory + '/Healthcheck.class')
        base_image = evidence['gateway']['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base_image):
            raise RuntimeError('Invalid immutable runtime image')
        images = {}
        for name in SERVICES:
            if execute(ssh, f'cd {release}/{name} && docker build --build-arg JAVA_RUNTIME_IMAGE={base_image} '
                       f'--label org.opencontainers.image.revision={sha} -t roamly-{name}:{sha} .'):
                raise RuntimeError(name + ' image build failed')
            images[name] = capture(ssh, f"docker image inspect roamly-{name}:{sha} --format '{{{{.Id}}}}'")
            if not re.fullmatch(r'sha256:[a-f0-9]{64}', images[name]):
                raise RuntimeError(name + ' immutable image ID is invalid')
            compose['services'][name]['image'] = images[name]
            compose['services'][name]['pull_policy'] = 'never'
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))
        command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
        try:
            if execute(ssh, command + ' config --quiet && ' + command
                       + ' up -d --no-deps --wait --wait-timeout 300 merchant product trade finance'):
                raise RuntimeError('After-sales query deployment failed readiness')
            wait_for_discovery(ssh, SERVICES)
            verify_openapi(ssh)
            for name in reversed(SERVICES):
                target_retry(ssh, previous[name], name)
            wait_for_discovery(ssh, SERVICES)
            old_documents = {name: actual_openapi_stable(ssh, name) for name in SERVICES}
            restored_contracts = {name: {path: old_documents[name]['paths'].get(path)
                                  for path in CONTRACT_PATHS[name]}
                                  for name in SERVICES}
            restored_images = {name: json.loads(capture(
                ssh, 'docker inspect ' + CONTAINERS[name]))[0]['Image'] for name in SERVICES}
            if restored_images != previous_images or restored_contracts != previous_contracts:
                raise AssertionError('Previous image/endpoint baseline was not restored')
            for name in SERVICES:
                target_retry(ssh, release, name)
            wait_for_discovery(ssh, SERVICES)
            result = verify(ssh, release)
            isolation(ssh, images, untouched)
        except Exception as original:
            diagnostic = bounded_diagnostics(ssh)
            failed = []
            for name in SERVICES:
                try:
                    target_retry(ssh, previous[name], name)
                except Exception:
                    failed.append(name)
            attach_note(original, 'Bounded service diagnostics: '
                        + json.dumps(diagnostic, sort_keys=True, separators=(',', ':')))
            if failed:
                attach_note(original, 'Previous-image restore also failed: ' + ','.join(failed))
            raise

        now = datetime.now(timezone.utc).isoformat()
        checks = [*result['checks'],
                  'four previous image IDs and public endpoint contract baseline restored before current verification',
                  '23 components, four healthy read-only roots, unique Gateway18080 and unrelated container IDs verified']
        delivery = {
            'gitSha': sha, 'verifiedAt': now, 'allPassed': True, 'checks': checks,
            'imageIds': images, 'release': release, 'previousReleases': previous,
            'previousImageIds': previous_images, 'rollbackVerified': True,
            'previousEndpointPresence': {name: {path: value is not None for path, value in contracts.items()}
                                         for name, contracts in previous_contracts.items()},
            'identityKeyIds': {name: data[0] for name, data in IDENTITIES.items()},
            'identityScopes': {name: data[1] for name, data in IDENTITIES.items()},
            'credentialPaths': {name: value.get('credentials') for name, value in identity_paths.items()
                                if value.get('credentials')},
            'credentialsExposed': False, 'publishedPorts': [18080], 'cloudComponents': 23,
            'dependencyOutageVerified': True, 'deployedOpenApiVerified': True,
            'databaseMigrationsChanged': False, 'flywayHistory': result['flywayHistory'],
            'fixtureRowsCreated': result['fixtureRowsCreated'],
            'fixturesRemaining': result['fixturesRemaining'], 'openApi': result['openApi'],
            'notVerified': ['merchant after-sales write endpoints', 'full stage-21 parity',
                            'process kill', 'power loss', 'multi-instance failover', 'TLS']}
        with ssh.open_sftp() as sftp:
            for name in SERVICES:
                current = {**evidence[name], 'gitSha': sha, 'imageId': images[name],
                           'release': release, 'verifiedAt': now,
                           'latestVerificationEvidence': 'docs/verification/merchant-after-sales-queries.json',
                           'deployedOpenApiVerified': True, 'rollbackVerified': True,
                           'merchantAfterSalesQueriesImplemented': True,
                           'merchantAfterSalesQueriesVerified': True}
                with sftp.open(f'{REMOTE_ROOT}/{name}-verified.json', 'w') as stream:
                    stream.write(json.dumps(current, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/merchant-after-sales-queries.json').write_text(
            json.dumps(delivery, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        for name, document in result['openApi'].items():
            (ROOT / f'docs/openapi/{name}-deployed.json').write_text(
                json.dumps(document, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        print(json.dumps({'gitSha': sha, 'checks': len(checks), 'imageIds': images,
                          'fixturesRemaining': 0, 'allPassed': True}, indent=2))


if __name__ == '__main__':
    main()
