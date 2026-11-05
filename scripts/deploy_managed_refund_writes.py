"""Deploy committed finance/trade and verify managed refunds on the authorized VM.

Import/py_compile is offline. Secrets are immutable additions, fixtures are owned
by a random suffix, and primary errors survive bounded cleanup/rollback failures.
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
import shutil
import subprocess
import threading
import time
import urllib.error
import urllib.request
import uuid

from cryptography.hazmat.primitives.serialization import load_der_private_key
import pymysql
import yaml

from artifact_integrity import require_embedded_dependencies
from deploy_merchant_after_sales_queries import (
    actual_openapi_stable, attach_note, effective_env, migrations, query_one,
    read_core, rows, target_retry)
from deploy_trade_redemption_confirmation import append_env, capture, wait_for_discovery
from remote import HOST, REMOTE_ROOT, connect, execute
from service_identity_keys import generate
from service_request_trace import signed_trace_context
from verify_finance_refund_query import PASSWORD_HASH, verify_refs
from verify_vm_recovery import snapshot
from verify_trade_redemption_preview import RedisProtocol
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
SERVICES = ('trade', 'finance')
CONTAINERS = {name: 'roamly-cloud-' + name + '-1' for name in SERVICES}
KEY_ID, SCOPE = 'finance-managed-refund-v1', 'trade.refund.managed.write'
INTERNAL = '/internal/v1/refunds/managed-reservations'
PUBLIC = ('/v1/merchant/after-sales', '/v1/admin/refunds', '/v1/admin/refunds/{id}/retry')
OPERATIONS = ('createMerchantAfterSale', 'createAdminRefund', 'retryAdminRefund')
TRACE = '00-12345678901234567890123456789012-1234567890123456-01'
SOURCE_PATHS = ('roamly-api', 'roamly-clients', 'roamly-infrastructure',
                'roamly-trade', 'roamly-finance', 'pom.xml', 'deploy/Dockerfile.runtime',
                'deploy/Healthcheck.java')


def request(method, path, body=None, token=None, key=None, expected=200, code=None,
            base=None, headers=None, raw=None):
    """Bound response size and emit status/code only when a contract assertion fails."""
    values = {'Accept': 'application/json', 'Content-Type': 'application/json',
              'X-Roamly-Request-Id': 'managed-refund-' + uuid.uuid4().hex}
    if token:
        values['Authorization'] = 'Bearer ' + token
    if key:
        values['Idempotency-Key'] = key
    values.update(headers or {})
    payload = raw if raw is not None else None if body is None else json.dumps(
        body, separators=(',', ':')).encode()
    call = urllib.request.Request((base or f'http://{HOST}:18080/api') + path,
                                  data=payload, method=method, headers=values)
    try:
        response = urllib.request.urlopen(call, timeout=40)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        status, content = response.status, response.read(2_000_000)
    try:
        result = json.loads(content) if content else None
    except (ValueError, UnicodeDecodeError):
        result = None
    accepted = expected if isinstance(expected, tuple) else (expected,)
    actual = result.get('code') if isinstance(result, dict) else None
    if status not in accepted or code is not None and actual != code:
        raise AssertionError(f'{method} {path}: expected {expected}/{code}, got {status}/{actual}')
    return result


def eventually(label, read, accept, timeout=120):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        result = read()
        if accept(result):
            return result
        time.sleep(1)
    raise AssertionError(label + ' did not reach the required state')


def verify_fixture_lease(database, attempt_id, future):
    """Check the owned V9 lease relative to the same authoritative database clock."""
    value = query_one(database,
        'SELECT TIMESTAMPDIFF(SECOND,CURRENT_TIMESTAMP(6),lease_until) FROM voucher_refund_attempt WHERE id=%s',
        (attempt_id,))
    remaining = value[0] if value else None
    if remaining is None or future and remaining <= 30 or not future and remaining >= 0:
        raise AssertionError('Owned refund lease fixture does not match database lease time')


def expire_fixture_lease(database, attempt_id):
    """Read back the owned expired lease while holding its row lock, before Worker reclaim."""
    database.begin()
    try:
        with database.cursor() as cursor:
            cursor.execute('UPDATE voucher_refund_attempt SET lease_until=TIMESTAMPADD(SECOND,-120,CURRENT_TIMESTAMP(6)) WHERE id=%s',
                           (attempt_id,))
        verify_fixture_lease(database, attempt_id, False)
        database.commit()
    except BaseException as primary:
        try:
            database.rollback()
        except Exception as secondary:
            attach_note(primary, 'Lease fixture rollback failed: ' + type(secondary).__name__)
        raise


def ensure_identity(ssh):
    """Merge one independent scope into complete effective trust without replacing files."""
    directory = REMOTE_ROOT + '/managed-refund-writes'
    current = effective_env(ssh, CONTAINERS['trade'])
    with ssh.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)
        if sftp.stat(directory).st_mode & 0o077:
            raise RuntimeError('Managed-refund identity directory must be private')

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing managed-refund identity material differs')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    stream.write(content)
                sftp.chmod(path, 0o600)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Managed-refund identity files must be mode600')

        path = directory + '/credentials-v1.json'
        try:
            with sftp.open(path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate('roamly-finance', KEY_ID, [SCOPE])
            credentials = {'privateKey': private, 'trustedKeys': json.loads(trust)}
            immutable(path, json.dumps(credentials, separators=(',', ':')))
        entry = credentials['trustedKeys'].get(KEY_ID, {})
        if set(credentials['trustedKeys']) != {KEY_ID} or entry.get('caller') != 'roamly-finance' \
                or entry.get('scopes') != [SCOPE]:
            raise RuntimeError('Managed-refund credential authority differs')
        trust = json.loads(current['INTERNAL_TRUSTED_KEYS_JSON'])
        if KEY_ID in trust and trust[KEY_ID] != entry:
            raise RuntimeError('Managed-refund receiver key ID conflicts')
        trust[KEY_ID] = entry
        receiver = 'INTERNAL_TRUSTED_KEYS_JSON=' + json.dumps(trust, sort_keys=True, separators=(',', ':')) + '\n'
        caller = ('RAY_INTERNAL_TRADE_MANAGED_REFUND_CALLER=roamly-finance\n'
                  f'RAY_INTERNAL_TRADE_MANAGED_REFUND_KEY_ID={KEY_ID}\n'
                  'RAY_INTERNAL_TRADE_MANAGED_REFUND_PRIVATE_KEY=' + credentials['privateKey'] + '\n'
                  'RAY_TRADE_MANAGED_REFUND_URL=http://trade:8080\n')
        result = {'credentials': path}
        for name, content in (('receiver', receiver), ('caller', caller)):
            result[name] = directory + '/' + name + '-' + hashlib.sha256(content.encode()).hexdigest()[:16] + '.env'
            immutable(result[name], content)
    return result, credentials


def signed_headers(private, key_id, path, payload, key, xid='managed-probe-xid', method='POST'):
    request_id, nonce = str(uuid.uuid4()), str(uuid.uuid4())
    prefix = f'v1.{key_id}.{int(time.time())}.{nonce}'
    fields = ['roamly-service-request-v1', prefix, 'roamly-trade', 'roamly-finance',
              method, path, None, request_id, signed_trace_context(TRACE), None,
              xid, key, hashlib.sha256(payload).hexdigest()]
    encoded = '.'.join(base64.urlsafe_b64encode(('' if value is None else str(value)).encode())
                       .decode().rstrip('=') for value in fields).encode()
    signer = load_der_private_key(base64.b64decode(private), None)
    proof = prefix + '.' + base64.urlsafe_b64encode(signer.sign(encoded)).decode().rstrip('=')
    headers = {'X-Roamly-Caller': 'roamly-finance', 'X-Roamly-Request-Id': request_id,
            'traceparent': TRACE, 'X-Roamly-Service-Token': proof,
            }
    if key is not None:
        headers['Idempotency-Key'] = key
    if xid is not None:
        headers['TX_XID'] = xid
    return headers, nonce


def verify_documents(ssh):
    documents = {name: actual_openapi_stable(ssh, name) for name in SERVICES}
    document = documents['finance']
    verify_refs(document)
    identifiers = []
    for path, operation_id in zip(PUBLIC, OPERATIONS):
        operation = document['paths'].get(path, {}).get('post', {})
        if operation.get('operationId') != operation_id or operation.get('security') != [{'BearerAuth': []}]:
            raise AssertionError('Managed-refund deployed public contract differs: ' + path)
        for status in ('200', '400', '401', '403', '404', '409', '500', '503'):
            if status not in operation.get('responses', {}):
                raise AssertionError('Managed-refund OpenAPI response absent: ' + status)
    for item in document['paths'].values():
        identifiers.extend(value['operationId'] for method, value in item.items()
                           if method in ('get', 'post', 'put', 'patch', 'delete') and 'operationId' in value)
    if len(identifiers) != len(set(identifiers)):
        raise AssertionError('Finance operation IDs must be unique')
    for model in ('AdminRefundDTO', 'MerchantRefundDTO'):
        if document['components']['schemas'][model]['properties']['description'].get('maxLength') != 100:
            raise AssertionError('Managed-refund description schema differs')
    if documents['trade']['paths'].get(INTERNAL, {}).get('post', {}).get('security') != [{'ServiceIdentity': []}]:
        raise AssertionError('Managed-refund internal security contract differs')
    resolution = documents['trade']['paths'].get(
        '/internal/v1/refund-read/consumers/{userId}/vouchers/{voucherId}/order', {}).get('get', {})
    if resolution.get('operationId') != 'resolveConsumerRefundOrder' \
            or resolution.get('security') != [{'ServiceIdentity': []}]:
        raise AssertionError('Consumer refund order-resolution OpenAPI differs')
    if set(documents['trade']['components']['schemas']['ConsumerRefundOrderResolution']['properties']) != {'orderId'}:
        raise AssertionError('Consumer order-resolution schema must expose only orderId')
    for name in SERVICES:
        verify_refs(documents[name])
        with forward(ssh, container_ip(ssh, CONTAINERS[name]), 8080) as port:
            base = f'http://127.0.0.1:{port}'
            with urllib.request.urlopen(base + '/doc.html', timeout=20) as response:
                if response.status != 200:
                    raise AssertionError(name + ' Knife4j is unavailable')
            request('GET', '/swagger-ui.html', expected=404, base=base)
    return documents


def verify(ssh, release, credentials):
    core, suffix = read_core(ssh), secrets.token_hex(6)
    prefix = 'mrefund-' + suffix + '-'
    base = 8_700_000_000_000_000_000 + secrets.randbelow(10_000_000)
    shop_ids = [base + 1, base + 2]
    account_ids = [base + 11 + index for index in range(3)]
    product_id, redemption_id = base + 21, base + 22
    names = ('auto', 'pending', 'admin', 'invalid', 'rollback', 'outage-trade',
             'outage-merchant', 'outage-identity', 'outage-product', 'broker', 'retry', 'concurrent')
    orders = {name: base + 100 + index * 10 for index, name in enumerate(names)}
    vouchers = {name: [order + 1, order + 2] if name in ('auto', 'concurrent') else [order + 1]
                for name, order in orders.items()}
    order_values, voucher_values = tuple(orders.values()), tuple(value for ids in vouchers.values() for value in ids)
    databases, tokens, admins, consumer_ids, checks, stopped, trigger_names, explicit_nonces = {}, [], [], [], [], set(), set(), []
    histories, documents, succeeded, primary, job_states = {}, {}, False, None, []
    started_ms = int(time.time() * 1000)
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        try:
            for owner in ('identity', 'merchant', 'product', 'trade', 'finance', 'platform'):
                databases[owner] = pymysql.connect(host='127.0.0.1', port=port, user='roamly_' + owner,
                    password=core[owner.upper() + '_DB_PASSWORD'], database='roamly_' + owner,
                    autocommit=True, charset='utf8mb4')
                histories[owner] = migrations(databases[owner])
                if not histories[owner] or not all(bool(ok) for _, ok in histories[owner]):
                    raise AssertionError(owner + ' Flyway history is not fully successful')
            databases['root'] = pymysql.connect(host='127.0.0.1', port=port, user='root',
                                               password=core['MYSQL_ROOT_PASSWORD'], autocommit=True)
            with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/xxl-job/secrets.env') as stream:
                xxl_env = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
            databases['xxl'] = pymysql.connect(host='127.0.0.1', port=port, user='roamly_xxl_job',
                    password=xxl_env['XXL_JOB_DB_PASSWORD'], database='roamly_xxl_job', autocommit=True)
            job_states = rows(databases['xxl'], "SELECT id,trigger_status FROM xxl_job_info WHERE executor_handler IN ('financeOutboxDelivery','financeRefundExecution') ORDER BY id")
            if len(job_states) != 2:
                raise AssertionError('Existing finance execution/outbox jobs are required')
            with databases['xxl'].cursor() as cursor:
                for job_id, _ in job_states:
                    cursor.execute('UPDATE xxl_job_info SET trigger_status=1,trigger_next_time=%s,update_time=NOW() WHERE id=%s', (int(time.time() * 1000) + 1000, job_id))
            identity, merchant, product, trade, finance, root = (databases[name] for name in
                                ('identity', 'merchant', 'product', 'trade', 'finance', 'root'))
            for owner, table in (('finance', 'roamly_trade.voucher_order'), ('trade', 'roamly_finance.voucher_refund')):
                try:
                    query_one(databases[owner], 'SELECT * FROM ' + table + ' LIMIT 1')
                    raise AssertionError(owner + ' account unexpectedly reads another service database')
                except pymysql.MySQLError as error:
                    if error.args[0] != 1142:
                        raise AssertionError(owner + ' cross-database read must fail1142') from None
            phones = ['136' + f'{secrets.randbelow(10**8):08d}' for _ in account_ids]
            with merchant.cursor() as cursor:
                for shop in shop_ids:
                    cursor.execute("INSERT INTO shop(id,name,type_id,city_code,images,address,x,y,sold,comments,score,status,source_application_id,business_hours_json,activated_at) VALUES(%s,'退款写验收门店',1,'330100','','验收地址',120,30,0,0,50,'ACTIVE',%s,'{}',NOW())", (shop, shop))
                for account, phone, role, shop in zip(account_ids, phones, ('TENANT', 'VERIFIER', 'TENANT'), (shop_ids[0], shop_ids[0], shop_ids[1])):
                    cursor.execute("INSERT INTO merchant_account(id,phone,password_hash,nickname,role,status,shop_id) VALUES(%s,%s,%s,'退款写验收账号',%s,'ACTIVE',%s)",
                                   (account, phone, PASSWORD_HASH, role, shop))
            with product.cursor() as cursor:
                cursor.execute("INSERT INTO voucher_product(id,shop_id,product_type,title,detail_media_ids_json,price_amount,market_amount,total_stock,available_stock,purchase_limit,usage_rules_json,excluded_dates_json,refund_anytime,refund_expired,review_status,sale_status) VALUES(%s,%s,'PACKAGE','退款当前标题','[]',1000,1200,100,100,10,'{}','[]',1,1,'APPROVED','ON_SALE')", (product_id, shop_ids[0]))
            with identity.cursor() as cursor:
                consumer_phone = '135' + f'{secrets.randbelow(10**8):08d}'
                cursor.execute("INSERT INTO user(phone,password_hash,nick_name,icon) VALUES(%s,%s,'并发退款验收','')", (consumer_phone, PASSWORD_HASH))
                consumer_ids.append(cursor.lastrowid)
                for index, role in enumerate(('FINANCE', 'MERCHANT_REVIEWER', 'FINANCE')):
                    cursor.execute("INSERT INTO admin_user(username,password_hash,display_name,role,status,force_password_change,version) VALUES(%s,%s,'退款写验收管理员',%s,'ACTIVE',%s,0)",
                                   (prefix + 'admin' + str(index), PASSWORD_HASH, role, int(index == 2)))
                    admins.append(cursor.lastrowid)
            with trade.cursor() as cursor:
                for name, order in orders.items():
                    quantity, amount = (2, 1001) if name == 'auto' else (2, 1400) if name == 'concurrent' else (1, 700)
                    cursor.execute("INSERT INTO voucher_order(id,user_id,product_id,shop_id,product_title,unit_price,quantity,total_amount,pay_amount,status,after_sale_status,idempotency_key,request_fingerprint,pay_time) VALUES(%s,7,%s,%s,'历史退款标题',1000,%s,%s,%s,'PAID','NONE',%s,%s,NOW())",
                                   (order, product_id, shop_ids[0], quantity, amount, amount, prefix + name, 'a' * 64))
                    for sequence, voucher in enumerate(vouchers[name], 1):
                        status = 'USED' if name in ('pending', 'admin') else 'UNUSED'
                        cursor.execute("INSERT INTO user_voucher(id,user_id,order_id,sequence_no,product_id,shop_id,voucher_code,customer_paid_amount,sale_amount,platform_discount_amount,merchant_subsidy_amount,status,expire_time,refund_anytime,refund_expired) VALUES(%s,7,%s,%s,%s,%s,%s,%s,1000,200,100,%s,DATE_ADD(NOW(),INTERVAL 1 DAY),0,0)",
                                       (voucher, order, sequence, product_id, shop_ids[0], prefix + str(voucher), 600 if name == 'auto' else 700, status))
                cursor.execute("INSERT INTO voucher_redemption(id,voucher_id,order_id,product_id,shop_id,merchant_account_id,product_title,shop_name,operator_name,status,service_fee_amount,estimated_income_amount,idempotency_key) VALUES(%s,%s,%s,%s,%s,%s,'历史核销标题','核销门店','核销员','SUCCEEDED',20,680,%s)",
                               (redemption_id, vouchers['pending'][0], orders['pending'], product_id, shop_ids[0], account_ids[0], prefix + 'redemption'))
                cursor.execute('UPDATE voucher_order SET user_id=%s WHERE id=%s', (consumer_ids[0], orders['concurrent']))
                cursor.execute('UPDATE user_voucher SET user_id=%s,refund_anytime=1,refund_expired=1 WHERE order_id=%s', (consumer_ids[0], orders['concurrent']))
            with finance.cursor() as cursor:
                for name, order in orders.items():
                    cursor.execute("INSERT INTO payment_transaction(id,order_id,user_id,idempotency_key,provider,status,amount) VALUES(%s,%s,7,%s,'MOCK','SUCCEEDED',%s)",
                                   (order + 3, order, prefix + 'payment-' + name, 1001 if name == 'auto' else 1400 if name == 'concurrent' else 700))
                cursor.execute('UPDATE payment_transaction SET user_id=%s WHERE order_id=%s', (consumer_ids[0], orders['concurrent']))
            merchant_tokens = [request('POST', '/v1/merchant/auth/password-sessions', {'phone': phone, 'password': 'Roamly123'})['data']['accessToken'] for phone in phones]
            tokens.extend(('merchant', token) for token in merchant_tokens)
            admin_tokens = [request('POST', '/v1/admin/auth/login', {'username': prefix + 'admin' + str(index), 'password': 'Roamly123'})['data']['token'] for index in range(3)]
            tokens.extend(('admin', token) for token in admin_tokens)
            mt, verifier, other = merchant_tokens
            at, denied, forced = admin_tokens
            consumer_token = request('POST', '/v1/auth/password-sessions', {'phone': consumer_phone, 'password': 'Roamly123'})['data']['accessToken']
            tokens.append(('consumer', consumer_token))

            def body(name, description=None, selected=None):
                return {'orderId': str(orders[name]), 'voucherIds': [str(value) for value in (selected or vouchers[name])],
                        'reasonCode': 'SHOP_EXCEPTION', 'description': description}

            def create(name, actor=mt, admin=False, description=None, selected=None, expected=200, code=None, key=None):
                return request('POST', PUBLIC[int(admin)], body(name, description, selected), actor,
                               key or prefix + name, expected, code)

            request('POST', PUBLIC[0], raw=b'{', expected=401, code='UNAUTHORIZED')
            request('POST', PUBLIC[1], raw=b'{', expected=401, code='UNAUTHORIZED')
            request('POST', PUBLIC[1], raw=b'{', token=denied, key=prefix + 'denied-json', expected=400)
            create('invalid', actor=denied, admin=True, expected=403, code='ADMIN_FORBIDDEN')
            request('POST', PUBLIC[1], raw=b'{', token=forced, key=prefix + 'forced', expected=403, code='PASSWORD_CHANGE_REQUIRED')
            create('invalid', actor=verifier, expected=403, code='MERCHANT_FORBIDDEN')
            request('POST', PUBLIC[0], raw=b'{', token=verifier, key=prefix + 'verifier-json', expected=400)
            create('invalid', actor=other, expected=404, code='REFUND_NOT_FOUND')
            create('invalid', description='说' * 101, expected=400, code='VALIDATION_FAILED')
            create('invalid', actor=at, admin=True, description='说' * 101, expected=400, code='VALIDATION_FAILED')
            create('invalid', key='short', expected=400, code='VALIDATION_FAILED')
            request('POST', '/v1/admin/refunds/not-an-id/retry', token=at, key=prefix + 'badid', expected=400, code='INVALID_ID')
            request('POST', f'/v1/admin/refunds/{base + 999}/retry', token=at, key=prefix + 'missing-refund', expected=404, code='REFUND_NOT_FOUND')
            with merchant.cursor() as cursor:
                cursor.execute("UPDATE shop SET status='SUSPENDED',suspended_at=NOW(),suspension_reason='验收' WHERE id=%s", (shop_ids[1],))
            request('POST', PUBLIC[0], raw=b'{', token=other, key=prefix + 'shopgate', expected=403, code='MERCHANT_SHOP_SUSPENDED')
            checks.append('session/operating gates precede binding, role permission follows binding, forced password, cross-shop404, description101 and invalid retry ID verified')

            auto = create('auto', description='说' * 100, selected=list(reversed(vouchers['auto'])))['data']
            if auto['amount'] != 1001 or auto['voucherId'] != str(vouchers['auto'][1]) \
                    or auto['decisionStatus'] != 'AUTO_APPROVED' or sum(item['refundableAmount'] for item in auto['items']) != 1200 \
                    or auto['productTitle'] != '退款当前标题' or auto['paymentChannel'] != 'MOCK':
                raise AssertionError('Merchant auto-refund snapshots, order allocation or current display differs')
            replay = create('auto', description='说' * 100)['data']
            if replay['id'] != auto['id']:
                raise AssertionError('Sorted-set replay changed the original refund')
            create('auto', description='', expected=409, code='REFUND_IDEMPOTENCY_CONFLICT')
            pending = create('pending')['data']
            pending_id = int(pending['id'])
            if pending['decisionStatus'] != 'PENDING_REVIEW' or pending['status'] != 'REQUESTED' \
                    or not pending['items'][0]['redeemed'] or pending['items'][0]['serviceFeeAmount'] != 20:
                raise AssertionError('Merchant USED review or redemption snapshot differs')
            if query_one(finance, 'SELECT COUNT(*) FROM voucher_refund_attempt WHERE refund_id=%s', (pending_id,)) != (0,) \
                    or query_one(finance, "SELECT COUNT(*) FROM event_outbox WHERE aggregate_id=%s AND event_type='RefundExecutionRequested'", (str(pending_id),)) != (0,) \
                    or query_one(trade, 'SELECT after_sale_status FROM voucher_order WHERE id=%s', (orders['pending'],)) != ('UNDER_REVIEW',):
                raise AssertionError('Pending review unexpectedly queued execution')
            admin = create('admin', actor=at, admin=True, description='说' * 100)['data']
            if admin['decisionStatus'] != 'MANUAL_APPROVED' or admin['reviewerAdminId'] != str(admins[0]) \
                    or admin['items'][0]['redeemed']:
                raise AssertionError('Admin USED immediate approval or missing-redemption independence differs')
            checks.append('merchant auto1001 versus item1200, input first voucher, current display, replay conflict, USED review/no attempt/no wakeup and admin immediate manual approval verified')

            invalid = body('invalid')
            invalid['voucherIds'] = [None]
            request('POST', PUBLIC[1], invalid, at, prefix + 'nullvoucher', 409, 'VOUCHER_REFUND_NOT_ALLOWED')
            invalid['orderId'] = '-1'
            request('POST', PUBLIC[1], invalid, at, prefix + 'invalidorder', 409, 'REFUND_ORDER_NOT_ELIGIBLE')

            trigger = 'verify_mrefund_create_' + suffix
            trigger_names.add(trigger)
            with root.cursor() as cursor:
                cursor.execute(f"CREATE TRIGGER roamly_finance.{trigger} BEFORE INSERT ON roamly_finance.voucher_refund FOR EACH ROW BEGIN IF NEW.order_id={orders['rollback']} THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='managed verification rollback'; END IF; END")
            create('rollback', expected=500, code='INTERNAL_ERROR')
            eventually('Seata create rollback', lambda: query_one(trade, 'SELECT status FROM user_voucher WHERE id=%s', (vouchers['rollback'][0],)), lambda value: value == ('UNUSED',))
            if query_one(finance, 'SELECT COUNT(*) FROM voucher_refund WHERE order_id=%s', (orders['rollback'],)) != (0,):
                raise AssertionError('Create rollback left a finance fact')
            with root.cursor() as cursor:
                cursor.execute('DROP TRIGGER roamly_finance.' + trigger)
            trigger_names.remove(trigger)
            create('rollback')
            checks.append('late finance insertion failure rolls back trade reservation and same HTTP key recovers')

            consumer_path = f"/v1/users/me/vouchers/{vouchers['concurrent'][0]}/refunds"
            consumer_body = {'reasonCode': 'OTHER', 'description': '并发退款验收', 'quantity': 1}
            consumer_key = prefix + 'concurrent-consumer'
            barrier = threading.Barrier(2)

            def consumer_command():
                barrier.wait(timeout=10)
                return request('POST', consumer_path, consumer_body, consumer_token, consumer_key)['data']

            def admin_command():
                barrier.wait(timeout=10)
                return create('concurrent', actor=at, admin=True, selected=[vouchers['concurrent'][1]])['data']

            deadlocks_before = query_one(root, "SELECT count,status FROM information_schema.INNODB_METRICS WHERE name=%s", ('lock_deadlocks',))
            if deadlocks_before is None or not str(deadlocks_before[0]).isdigit() or deadlocks_before[1] != 'enabled':
                raise AssertionError('MySQL deadlock counter is unavailable')
            concurrent_started = time.monotonic()
            with ThreadPoolExecutor(max_workers=2) as executor:
                futures = [executor.submit(consumer_command), executor.submit(admin_command)]
                consumer_refund, concurrent_admin = [future.result(timeout=45) for future in futures]
            if time.monotonic() - concurrent_started >= 40:
                raise AssertionError('Same-order consumer/managed commands exceeded bounded completion time')
            if query_one(root, "SELECT count,status FROM information_schema.INNODB_METRICS WHERE name=%s", ('lock_deadlocks',)) != deadlocks_before:
                raise AssertionError('MySQL detected a deadlock during same-order refund commands')
            if consumer_refund['id'] == concurrent_admin['id'] or consumer_refund['amount'] != 700 \
                    or concurrent_admin['amount'] != 700:
                raise AssertionError('Concurrent commands returned mixed refund facts')
            facts = rows(finance, 'SELECT id,source,amount,status FROM voucher_refund WHERE order_id=%s ORDER BY id', (orders['concurrent'],))
            if len(facts) != 2 or {row[1] for row in facts} != {'CONSUMER', 'ADMIN'} \
                    or any(row[2] != 700 or row[3] not in ('REQUESTED', 'PROCESSING', 'SUCCEEDED') for row in facts):
                raise AssertionError('Concurrent refund source, amount or state differs')
            links = rows(finance, 'SELECT r.source,i.voucher_id FROM voucher_refund r JOIN voucher_refund_item i ON i.refund_id=r.id WHERE r.order_id=%s ORDER BY r.source', (orders['concurrent'],))
            if dict(links) != {'CONSUMER': vouchers['concurrent'][0], 'ADMIN': vouchers['concurrent'][1]}:
                raise AssertionError('Concurrent command linked the other command voucher')
            concurrent_vouchers = rows(trade, 'SELECT status FROM user_voucher WHERE order_id=%s', (orders['concurrent'],))
            if len(concurrent_vouchers) != 2 or any(row[0] not in ('REFUNDING', 'REFUNDED') for row in concurrent_vouchers) \
                    or query_one(trade, 'SELECT after_sale_status FROM voucher_order WHERE id=%s', (orders['concurrent'],))[0] not in ('REFUNDING', 'PARTIALLY_REFUNDED', 'REFUNDED') \
                    or query_one(finance, 'SELECT COUNT(*) FROM voucher_refund_attempt WHERE refund_id IN %s', (tuple(row[0] for row in facts),)) != (2,):
                raise AssertionError('Concurrent command left illegal voucher/order or duplicate attempt facts')
            checks.append('same-order consumer single-voucher versus admin different-voucher commands completed within40s with no new MySQL deadlock, distinct refunds, correct source/item/amount and legal states')

            for dependency, actor, admin_path in (('trade', mt, False), ('merchant', mt, False), ('identity', at, True), ('product', mt, False)):
                fixture_name = 'outage-' + dependency
                container = 'roamly-cloud-' + dependency + '-1'
                capture(ssh, 'docker stop ' + container)
                stopped.add(dependency)
                try:
                    create(fixture_name, actor=actor, admin=admin_path, expected=503)
                    if query_one(trade, 'SELECT status FROM user_voucher WHERE id=%s', (vouchers[fixture_name][0],)) != ('UNUSED',) \
                            or query_one(finance, 'SELECT COUNT(*) FROM voucher_refund WHERE order_id=%s', (orders[fixture_name],)) != (0,):
                        raise AssertionError('Dependency outage changed a voucher')
                    if dependency == 'trade':
                        replay = request('POST', consumer_path, consumer_body, consumer_token, consumer_key)['data']
                        if replay['id'] != consumer_refund['id']:
                            raise AssertionError('Completed single-voucher replay depended on unavailable trade or changed its result')
                finally:
                    capture(ssh, 'docker start ' + container)
                    eventually(dependency + ' healthy', lambda: snapshot(ssh)[dependency], lambda state: state['running'] and state['health'] == 'healthy')
                    wait_for_discovery(ssh, (dependency,))
                    stopped.remove(dependency)
                create(fixture_name, actor=actor, admin=admin_path)
            checks.append('trade, merchant, identity and product outages fail503 with zero changed trade/finance facts and same key succeeds after recovery; completed consumer single-key replay succeeds during trade outage')

            capture(ssh, 'docker stop roamly-cloud-rocketmq-broker-1')
            stopped.add('rocketmq-broker')
            try:
                broker = create('broker')['data']
                if query_one(finance, 'SELECT COUNT(*) FROM event_outbox WHERE aggregate_id=%s', (broker['id'],))[0] < 3:
                    raise AssertionError('Broker outage lost local Outbox facts')
            finally:
                capture(ssh, 'docker start roamly-cloud-rocketmq-broker-1')
                eventually('Broker healthy', lambda: snapshot(ssh)['rocketmq-broker'], lambda state: state['running'] and state['health'] == 'healthy')
                stopped.remove('rocketmq-broker')
            eventually('MQ delivery after Broker restore', lambda: query_one(finance,
                "SELECT COUNT(*) FROM event_outbox o JOIN event_consumption c ON c.event_id=o.event_id WHERE o.aggregate_id=%s AND o.event_type='RefundExecutionRequested' AND c.consumer_name='roamly-finance-refund-execution' AND o.delivery_state='CONFIRMED'", (broker['id'],)), lambda row: row == (1,))
            checks.append('real RocketMQ outage retained Outbox and restored Broker delivered to deduplicated finance consumer')

            retry_id, attempt_id = base + 400, base + 401
            with trade.cursor() as cursor:
                cursor.execute("UPDATE user_voucher SET status='REFUNDING' WHERE id=%s", (vouchers['retry'][0],))
                cursor.execute("UPDATE voucher_order SET after_sale_status='REFUND_FAILED' WHERE id=%s", (orders['retry'],))
            channel_key = prefix + 'first-channel'
            with finance.cursor() as cursor:
                cursor.execute("INSERT INTO voucher_refund(id,voucher_id,order_id,user_id,shop_id,source,applicant_id,amount,status,reason,description,decision_status,execution_status,retry_count,approved_amount,payment_provider,version,idempotency_key,requested_time,approved_time) VALUES(%s,%s,%s,7,%s,'MERCHANT',%s,700,'FAILED','OTHER','人工重试','MANUAL_APPROVED','MANUAL_REQUIRED',3,700,'MOCK',4,%s,NOW(),NOW())",
                               (retry_id, vouchers['retry'][0], orders['retry'], shop_ids[0], account_ids[0], prefix + 'retry-application'))
                cursor.execute("INSERT INTO voucher_refund_item(id,refund_id,voucher_id,customer_paid_amount,refundable_amount,status) VALUES(%s,%s,%s,700,700,'FAILED')", (base + 402, retry_id, vouchers['retry'][0]))
                cursor.execute("INSERT INTO voucher_refund_attempt(id,refund_id,idempotency_key,status,mock_scenario,request_amount,retry_count,lease_owner,lease_until) VALUES(%s,%s,%s,'MANUAL_REQUIRED','ALWAYS_FAIL',700,3,'old-worker',TIMESTAMPADD(SECOND,600,CURRENT_TIMESTAMP(6)))", (attempt_id, retry_id, channel_key))
            verify_fixture_lease(finance, attempt_id, True)
            retry_path = f'/v1/admin/refunds/{retry_id}/retry'
            request('POST', retry_path, token=at, key=prefix + 'valid-lease', expected=409, code='REFUND_EXECUTION_STATE_CONFLICT')
            expire_fixture_lease(finance, attempt_id)
            trigger = 'verify_mrefund_result_' + suffix
            trigger_names.add(trigger)
            with root.cursor() as cursor:
                cursor.execute(f"CREATE TRIGGER roamly_finance.{trigger} BEFORE INSERT ON roamly_finance.fund_ledger_entry FOR EACH ROW BEGIN IF NEW.order_id={orders['retry']} THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='managed result rollback'; END IF; END")
            retried = request('POST', retry_path, token=at, key=prefix + 'manual-retry')['data']
            if retried['status'] != 'PROCESSING' or query_one(trade, 'SELECT after_sale_status FROM voucher_order WHERE id=%s', (orders['retry'],)) != ('REFUNDING',):
                raise AssertionError('Manual retry did not restore refund/order state')
            request('POST', retry_path, token=at, key=prefix + 'duplicate-retry')

            def lease():
                return query_one(finance, 'SELECT status,lease_owner,retry_count,idempotency_key,mock_scenario FROM voucher_refund_attempt WHERE id=%s', (attempt_id,))
            first = eventually('first unique lease', lease, lambda row: row[0] == 'PROCESSING' and row[1] and row[1].startswith('lease-'))
            if first[3:] != (channel_key, 'SUCCESS'):
                raise AssertionError('Manual retry changed channel key or retained old Mock failure')
            expire_fixture_lease(finance, attempt_id)
            second = eventually('new lease after recovery', lease, lambda row: row[0] == 'PROCESSING' and row[1] and row[1] != first[1])
            if second[3] != channel_key:
                raise AssertionError('Recovery changed stable channel key')
            with root.cursor() as cursor:
                cursor.execute('DROP TRIGGER roamly_finance.' + trigger)
            trigger_names.remove(trigger)
            expire_fixture_lease(finance, attempt_id)
            eventually('manual retry final success', lambda: query_one(finance, 'SELECT status FROM voucher_refund WHERE id=%s', (retry_id,)), lambda row: row == ('SUCCEEDED',))
            if query_one(finance, 'SELECT COUNT(*),MIN(id),MIN(idempotency_key) FROM voucher_refund_attempt WHERE refund_id=%s', (retry_id,)) != (1, attempt_id, channel_key):
                raise AssertionError('Manual retry created a second attempt or channel key')
            event = query_one(finance, "SELECT event_id FROM event_outbox WHERE aggregate_id=%s AND event_type='RefundExecutionRequested' ORDER BY created_at LIMIT 1", (str(retry_id),))[0]
            eventually('retry execution message confirmed', lambda: query_one(finance,
                "SELECT delivery_state FROM event_outbox WHERE event_id=%s", (event,)), lambda row: row == ('CONFIRMED',))
            with finance.cursor() as cursor:
                cursor.execute("UPDATE event_outbox SET delivery_state='PENDING',available_at=NOW(),lease_until=NULL,lease_token=NULL WHERE event_id=%s", (event,))
            eventually('same event replay', lambda: query_one(finance, 'SELECT delivery_state FROM event_outbox WHERE event_id=%s', (event,)), lambda row: row == ('CONFIRMED',))
            if query_one(finance, "SELECT COUNT(*) FROM event_consumption WHERE consumer_name='roamly-finance-refund-execution' AND event_id=%s", (event,)) != (1,) \
                    or query_one(finance, 'SELECT COUNT(*) FROM fund_ledger_entry WHERE order_id=%s', (orders['retry'],)) != (1,):
                raise AssertionError('Duplicate MQ replay changed Inbox or ledger')
            checks.append('FAILED retry rejects valid old lease, reuses original attempt/key, refreshes MockSUCCESS, recovers through distinct real lease tokens and commits one ledger; duplicate MQ event deduplicated')

            with forward(ssh, container_ip(ssh, CONTAINERS['trade']), 8080) as trade_port:
                internal_base = f'http://127.0.0.1:{trade_port}'
                request('POST', INTERNAL, raw=b'{}', base=internal_base, expected=401, code='INVALID_SERVICE_IDENTITY')
                payload, key = b'{}', prefix + 'signed-probe'
                headers, nonce = signed_headers(credentials['privateKey'], KEY_ID, INTERNAL, payload, key)
                explicit_nonces.append(nonce)
                request('POST', INTERNAL, raw=payload, headers=headers, base=internal_base, expected=400)
                request('POST', INTERNAL, raw=payload, headers=headers, base=internal_base, expected=401, code='SERVICE_REQUEST_REPLAYED')
                old = effective_env(ssh, CONTAINERS['finance'])
                wrong, nonce = signed_headers(old['RAY_INTERNAL_TRADE_REFUND_PRIVATE_KEY'], old['RAY_INTERNAL_TRADE_REFUND_KEY_ID'], INTERNAL, payload, prefix + 'wrong-scope')
                request('POST', INTERNAL, raw=payload, headers=wrong, base=internal_base, expected=403, code='SERVICE_SCOPE_DENIED')
                alias = INTERNAL + '/'
                alias_headers, nonce = signed_headers(credentials['privateKey'], KEY_ID, alias, payload, prefix + 'alias')
                request('POST', alias, raw=payload, headers=alias_headers, base=internal_base, expected=403, code='SERVICE_SCOPE_DENIED')
                read_path = f"/internal/v1/refund-read/consumers/{consumer_ids[0]}/vouchers/{vouchers['concurrent'][0]}/order"
                request('GET', read_path, base=internal_base, expected=401, code='INVALID_SERVICE_IDENTITY')
                read_private, read_key = old['RAY_INTERNAL_TRADE_REFUND_READ_PRIVATE_KEY'], old['RAY_INTERNAL_TRADE_REFUND_READ_KEY_ID']

                def read_headers(private=read_private, key_id=read_key):
                    headers, nonce = signed_headers(private, key_id, read_path, b'', None, xid=None, method='GET')
                    explicit_nonces.append(nonce)
                    return headers

                resolved = request('GET', read_path, headers=read_headers(), base=internal_base)
                if resolved != {'orderId': str(orders['concurrent'])}:
                    raise AssertionError('Consumer order resolution returned fields beyond the minimum DTO')
                request('GET', read_path, headers=read_headers(credentials['privateKey'], KEY_ID), base=internal_base, expected=403, code='SERVICE_SCOPE_DENIED')
                for forbidden in ({'Authorization': 'Bearer external-not-a-service-identity'},
                                  {'TX_XID': 'forbidden-xid'}, {'Idempotency-Key': prefix + 'forbidden-read'}):
                    headers = {**read_headers(), **forbidden}
                    request('GET', read_path, headers=headers, base=internal_base, expected=403, code='SERVICE_SCOPE_DENIED')
                request('GET', read_path + '?untrusted=1', headers=read_headers(), base=internal_base, expected=403, code='SERVICE_SCOPE_DENIED')
                request('GET', read_path, raw=b'{}', headers=read_headers(), base=internal_base, expected=403, code='SERVICE_SCOPE_DENIED')
            request('POST', '/internal/v1/refunds/managed-reservations', raw=b'{}', expected=404)
            request('GET', read_path, expected=404)
            checks.append('independent managed scope, anonymous identity rejection, wrong-scope denial, signed nonce replay, alias denial and Gateway internal404 verified; new consumer order GET rejects anonymous/wrong-scope/Bearer/XID/idempotency/query/body')
            documents = verify_documents(ssh)
            for owner, history in histories.items():
                if migrations(databases[owner]) != history:
                    raise AssertionError(owner + ' migration history changed')
            succeeded = True
        except BaseException as error:
            primary = error
            raise
        finally:
            failures = []
            for name in tuple(stopped):
                try:
                    capture(ssh, 'docker start roamly-cloud-' + name + '-1')
                    eventually(name + ' recovery', lambda name=name: snapshot(ssh)[name], lambda state: state['running'] and state['health'] == 'healthy')
                    if name not in ('rocketmq-broker',):
                        wait_for_discovery(ssh, (name,))
                except Exception as error:
                    failures.append(('restore-' + name, error))
            root = databases.get('root')
            for trigger in tuple(trigger_names):
                try:
                    with root.cursor() as cursor:
                        cursor.execute('DROP TRIGGER IF EXISTS roamly_finance.' + trigger)
                except Exception as error:
                    failures.append(('trigger-' + trigger, error))
            for domain, token in tokens:
                try:
                    if domain == 'consumer':
                        request('DELETE', '/v1/auth/session', token=token, expected=(204, 401))
                    else:
                        request('POST', '/v1/' + domain + '/auth/logout', token=token, expected=(204, 401))
                except Exception as error:
                    failures.append((domain + '-session', error))
            cleanup_safe = True
            if root is not None:
                try:
                    eventually('global transaction drain', lambda: query_one(root,
                        "SELECT COUNT(*) FROM roamly_seata.global_table WHERE application_id='roamly-finance' AND begin_time>=%s", (started_ms,)), lambda row: row == (0,), 90)
                except Exception as error:
                    cleanup_safe = False
                    if primary is not None:
                        setattr(primary, 'managed_cleanup_unsafe', True)
                    failures.append(('global-drain-facts-preserved', error))
            if cleanup_safe and 'finance' in databases:
                try:
                    finance, trade = databases['finance'], databases['trade']
                    refund_ids = tuple(row[0] for row in rows(finance, 'SELECT id FROM voucher_refund WHERE order_id IN %s', (order_values,)))
                    if refund_ids:
                        events = tuple(row[0] for row in rows(finance, 'SELECT event_id FROM event_outbox WHERE aggregate_id IN %s', (tuple(map(str, refund_ids)),)))
                        if events:
                            for owner in ('finance', 'platform'):
                                with databases[owner].cursor() as cursor:
                                    cursor.execute('DELETE FROM event_consumption WHERE event_id IN %s', (events,))
                        with finance.cursor() as cursor:
                            cursor.execute('DELETE FROM event_outbox WHERE aggregate_id IN %s', (tuple(map(str, refund_ids)),))
                            cursor.execute('DELETE FROM voucher_refund_attempt WHERE refund_id IN %s', (refund_ids,))
                            cursor.execute('DELETE FROM voucher_refund_item WHERE refund_id IN %s', (refund_ids,))
                    cleanup = (
                        ('finance', 'fund_ledger_entry', 'order_id', order_values),
                        ('finance', 'voucher_refund', 'order_id', order_values),
                        ('finance', 'payment_transaction', 'order_id', order_values),
                        ('finance', 'refund_order_decision_guard', 'order_id', order_values),
                        ('trade', 'voucher_redemption', 'id', (redemption_id,)),
                        ('trade', 'user_voucher', 'id', voucher_values),
                        ('trade', 'voucher_order', 'id', order_values),
                        ('product', 'voucher_product', 'id', (product_id,)),
                        ('merchant', 'merchant_account', 'id', tuple(account_ids)),
                        ('merchant', 'shop', 'id', tuple(shop_ids)))
                    for owner, table, column, values in cleanup:
                        with databases[owner].cursor() as cursor:
                            cursor.execute(f'DELETE FROM {table} WHERE {column} IN %s', (values,))
                            cursor.execute(f'SELECT COUNT(*) FROM {table} WHERE {column} IN %s', (values,))
                            if cursor.fetchone() != (0,):
                                raise AssertionError(owner + '.' + table + ' fixture cleanup did not reach zero')
                    for owner in ('trade', 'finance'):
                        with databases[owner].cursor() as cursor:
                            cursor.execute('DELETE FROM command_deduplication WHERE idempotency_key LIKE %s', (prefix + '%',))
                    if admins:
                        with databases['identity'].cursor() as cursor:
                            actor_values = tuple(map(str, admins))
                            owned_audits = rows(databases['identity'], "SELECT event_id FROM event_outbox WHERE JSON_UNQUOTE(JSON_EXTRACT(payload,'$.actorId')) IN %s OR (aggregate_type='AdminSession' AND aggregate_id IN %s)", (actor_values, actor_values))
                            if owned_audits:
                                owned_events = tuple(row[0] for row in owned_audits)
                                eventually('fixture admin audit drain', lambda: query_one(databases['identity'], "SELECT COUNT(*) FROM event_outbox WHERE event_id IN %s AND delivery_state<>'CONFIRMED'", (owned_events,)), lambda row: row == (0,), 90)
                                with databases['platform'].cursor() as platform_cursor:
                                    platform_cursor.execute('DELETE FROM event_consumption WHERE event_id IN %s', (owned_events,))
                                cursor.execute('DELETE FROM event_outbox WHERE event_id IN %s', (owned_events,))
                            with databases['platform'].cursor() as platform_cursor:
                                platform_cursor.execute("DELETE FROM operation_audit_log WHERE actor_type='ADMIN' AND actor_id IN %s", (tuple(admins),))
                            cursor.execute('DELETE FROM admin_user WHERE id IN %s', (tuple(admins),))
                    if consumer_ids:
                        with databases['identity'].cursor() as cursor:
                            cursor.execute('DELETE FROM user_profile WHERE user_id IN %s', (tuple(consumer_ids),))
                            cursor.execute('DELETE FROM user WHERE id IN %s', (tuple(consumer_ids),))
                except Exception as error:
                    failures.append(('fixture-cleanup', error))
            if explicit_nonces:
                try:
                    # No broad nonce deletion: only explicit probe nonces are removed.
                    keys = ['roamly:trade:service-nonce:' + nonce for nonce in explicit_nonces]
                    with forward(ssh, container_ip(ssh, 'roamly-cloud-redis-1'), 6379) as redis_port:
                        client = RedisProtocol(redis_port, core['REDIS_PASSWORD'], 3)
                        try:
                            client.command('DEL', *keys)
                            if client.command('EXISTS', *keys) != 0:
                                raise AssertionError('Explicit managed probe nonces remain')
                        finally:
                            client.close()
                except Exception as error:
                    failures.append(('explicit-nonce-cleanup', error))
            if 'xxl' in databases:
                try:
                    with databases['xxl'].cursor() as cursor:
                        for job_id, status in job_states:
                            cursor.execute('UPDATE xxl_job_info SET trigger_status=%s,trigger_next_time=%s,update_time=NOW() WHERE id=%s',
                                           (status, int(time.time() * 1000) + 5000 if status else 0, job_id))
                except Exception as error:
                    failures.append(('restore-finance-schedule-states', error))
            for database in databases.values():
                try:
                    database.close()
                except Exception as error:
                    failures.append(('database-close', error))
            if failures:
                if primary is not None:
                    for name, error in failures:
                        attach_note(primary, 'Secondary ' + name + ' failed: ' + type(error).__name__)
                else:
                    first_name, first_error = failures[0]
                    for name, error in failures[1:]:
                        attach_note(first_error, 'Secondary ' + name + ' failed: ' + type(error).__name__)
                    raise RuntimeError('Managed refund ' + first_name + ' failed') from first_error
    if not succeeded:
        raise AssertionError('Managed refund verification incomplete')
    return {'checks': checks, 'openApi': documents, 'flywayHistory': histories,
            'fixturesRemaining': 0, 'scopedProbeNoncesRemaining': 0,
            'fixtureOrdersCreated': len(order_values), 'fixtureVouchersCreated': len(voucher_values)}


def isolation(ssh, images, untouched):
    current = snapshot(ssh)
    if len(current) != 23 or any(not item['running'] for item in current.values()):
        raise AssertionError('Expected23 running cloud components')
    published = []
    for name, value in current.items():
        for port, bindings in (value['ports'] or {}).items():
            published.extend((name, port, binding['HostPort']) for binding in bindings or [])
        if name in SERVICES and (value['health'] != 'healthy' or not value['readOnlyRoot'] or value['imageId'] != images[name]):
            raise AssertionError(name + ' deployment isolation differs')
    if not published or any(item != ('gateway', '8080/tcp', '18080') for item in published):
        raise AssertionError('Only Gateway18080 may be published')
    running_ids = dict(line.split('|', 1) for line in capture(ssh,
        "docker ps -a --filter label=com.docker.compose.project=roamly-cloud --format '{{.Names}}|{{.ID}}'").splitlines())
    if any(running_ids.get(name) != identifier for name, identifier in untouched.items()):
        raise AssertionError('Unrelated container was recreated')
    for name in SERVICES:
        logs = capture(ssh, f'docker logs --since 30m --tail 1600 {CONTAINERS[name]} 2>&1')
        if re.search(r'BEGIN PRIVATE KEY|(?i:PRIVATE_KEY\s*=|Authorization\s*[:=]\s*Bearer)|\bFATAL\b|NoSuchMethodError|\bOutOfMemoryError\b', logs):
            raise AssertionError(name + ' bounded log security/runtime check failed')


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if not re.fullmatch(r'[a-f0-9]{40}', sha) or subprocess.check_output(
            ['git', 'status', '--porcelain', '--', *SOURCE_PATHS], cwd=ROOT, text=True).strip():
        raise SystemExit('Deploy only committed finance/trade sources')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-trade,roamly-finance', '-am',
                    'package', '-DskipTests'], cwd=ROOT, check=True)
    shared = [ROOT / f'{name}/target/{name}-1.0.0-SNAPSHOT.jar'
              for name in ('roamly-api', 'roamly-clients', 'roamly-infrastructure')]
    jars = {name: ROOT / f'roamly-{name}/target/roamly-{name}-1.0.0-SNAPSHOT.jar' for name in SERVICES}
    for jar in jars.values():
        require_embedded_dependencies(jar, shared)
    runtime = ROOT / '.runtime'
    runtime.mkdir(exist_ok=True)
    subprocess.run(['javac', '--release', '21', '-d', str(runtime), str(ROOT / 'deploy/Healthcheck.java')], check=True)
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
        previous_images = {name: snapshot(ssh)[name]['imageId'] for name in SERVICES}
        if any(previous_images[name] != evidence[name]['imageId'] or composes[name]['services'][name]['image'] != previous_images[name] for name in SERVICES):
            raise RuntimeError('Verified/running/Compose previous image baselines differ')
        previous_documents = {name: actual_openapi_stable(ssh, name) for name in SERVICES}
        untouched = dict(line.split('|', 1) for line in capture(ssh,
            "docker ps -a --filter label=com.docker.compose.project=roamly-cloud --format '{{.Names}}|{{.ID}}'").splitlines()
            if line.split('|', 1)[0] not in CONTAINERS.values())
        paths, credentials = ensure_identity(ssh)
        compose = copy.deepcopy(composes['finance'])
        if compose.get('name') != 'roamly-cloud':
            raise RuntimeError('Managed refund must reuse existing Compose project')
        for name in SERVICES:
            compose['services'][name] = copy.deepcopy(composes[name]['services'][name])
            for section in ('networks', 'volumes', 'secrets', 'configs'):
                for key, value in composes[name].get(section, {}).items():
                    if key in compose.get(section, {}) and compose[section][key] != value:
                        raise RuntimeError('Compose shared section differs')
                    compose.setdefault(section, {})[key] = copy.deepcopy(value)
        append_env(compose['services']['trade'], paths['receiver'])
        append_env(compose['services']['finance'], paths['caller'])
        for name, blocked in (('trade', {'INTERNAL_TRUSTED_KEYS_JSON'}),
                ('finance', {'RAY_INTERNAL_TRADE_MANAGED_REFUND_CALLER', 'RAY_INTERNAL_TRADE_MANAGED_REFUND_KEY_ID',
                             'RAY_INTERNAL_TRADE_MANAGED_REFUND_PRIVATE_KEY', 'RAY_TRADE_MANAGED_REFUND_URL'})):
            environment = compose['services'][name].setdefault('environment', {})
            if not isinstance(environment, dict) or blocked & set(environment):
                raise RuntimeError(name + ' environment would override immutable scoped identity')
            environment['SEATA_ENABLED'] = 'true'
        release = f'{REMOTE_ROOT}/releases/{sha}/managed-refund-writes'
        with ssh.open_sftp() as sftp:
            for directory in (f'{REMOTE_ROOT}/releases/{sha}', release, *(release + '/' + name for name in SERVICES)):
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            for name in SERVICES:
                for local, remote in ((jars[name], 'application.jar'), (ROOT / 'deploy/Dockerfile.runtime', 'Dockerfile'),
                                      (runtime / 'Healthcheck.class', 'Healthcheck.class')):
                    sftp.put(str(local), release + '/' + name + '/' + remote)
        base_image = evidence['gateway']['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base_image):
            raise RuntimeError('Invalid immutable runtime image')
        images = {}
        for name in SERVICES:
            if execute(ssh, f'cd {release}/{name} && docker build --build-arg JAVA_RUNTIME_IMAGE={base_image} '
                       f'--label org.opencontainers.image.revision={sha} -t roamly-{name}:{sha} .'):
                raise RuntimeError(name + ' immutable image build failed')
            images[name] = capture(ssh, f"docker image inspect roamly-{name}:{sha} --format '{{{{.Id}}}}'")
            if not re.fullmatch(r'sha256:[a-f0-9]{64}', images[name]):
                raise RuntimeError('Invalid application image ID')
            compose['services'][name]['image'], compose['services'][name]['pull_policy'] = images[name], 'never'
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))
        try:
            command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet && ' + command + ' up -d --no-deps --wait --wait-timeout 300 trade finance'):
                raise RuntimeError('Managed refund readiness failed')
            wait_for_discovery(ssh, SERVICES)
            verify_documents(ssh)
            for name in reversed(SERVICES):
                target_retry(ssh, previous[name], name)
            wait_for_discovery(ssh, SERVICES)
            for name in SERVICES:
                if snapshot(ssh)[name]['imageId'] != previous_images[name] \
                        or actual_openapi_stable(ssh, name).get('paths') != previous_documents[name].get('paths'):
                    raise AssertionError('Old image/endpoint contract was not restored: ' + name)
            for name in SERVICES:
                target_retry(ssh, release, name)
            wait_for_discovery(ssh, SERVICES)
            result = verify(ssh, release, credentials)
            isolation(ssh, images, untouched)
        except BaseException as primary:
            if getattr(primary, 'managed_cleanup_unsafe', False):
                attach_note(primary, 'Previous-image rollback skipped: unresolved fixture global transactions require current recovery code')
            else:
                for name in reversed(SERVICES):
                    try:
                        target_retry(ssh, previous[name], name)
                    except Exception as secondary:
                        attach_note(primary, 'Secondary previous-image recovery failed for ' + name + ': ' + type(secondary).__name__)
            raise
        now = datetime.now(timezone.utc).isoformat()
        delivery = {'gitSha': sha, 'verifiedAt': now, 'allPassed': True, 'release': release,
                    'imageIds': images, 'previousReleases': previous, 'previousImageIds': previous_images,
                    'checks': [*result['checks'], 'old immutable image contracts restored and current images reverified',
                               '23 running components, unchanged unrelated container IDs, healthy read-only applications and only Gateway18080'],
                    'rollbackVerified': True, 'deployedOpenApiVerified': True, 'credentialsExposed': False,
                    'independentKeyId': KEY_ID, 'scope': SCOPE, 'credentialPath': paths['credentials'],
                    'publishedPorts': [18080], 'fixturesRemaining': 0, 'scopedProbeNoncesRemaining': 0,
                    'databaseMigrationsChanged': False, 'flywayHistory': result['flywayHistory'],
                    'leaseFixtureClock': 'MySQL CURRENT_TIMESTAMP(6), financeV9 absolute lease semantics',
                    'leaseFixtureValidation': 'SQL TIMESTAMPDIFF sign readback, valid+600seconds and expired-120seconds',
                    'absoluteLeaseClockEvidence': 'docs/verification/finance-execution-lease-clock.json',
                    'notVerified': ['real payment/refund channel', 'process kill during external call',
                                    'power failure', 'multi-instance contention', 'full stage21 parity', 'TLS',
                                    'next_retry_at and other non-lease business timestamp timezone semantics']}
        with ssh.open_sftp() as sftp:
            for name in SERVICES:
                current = {**evidence[name], 'gitSha': sha, 'imageId': images[name], 'release': release,
                           'verifiedAt': now, 'latestVerificationEvidence': 'docs/verification/managed-refund-writes.json',
                           'deployedOpenApiVerified': True, 'rollbackVerified': True,
                           'managedRefundWritesVerified': True}
                with sftp.open(f'{REMOTE_ROOT}/{name}-verified.json', 'w') as stream:
                    stream.write(json.dumps(current, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/managed-refund-writes.json').write_text(
            json.dumps(delivery, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        for name, document in result['openApi'].items():
            (ROOT / f'docs/openapi/{name}-deployed.json').write_text(
                json.dumps(document, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        print(json.dumps({'gitSha': sha, 'checks': len(delivery['checks']), 'fixturesRemaining': 0,
                          'allPassed': True, 'imageIds': images}, indent=2))


if __name__ == '__main__':
    main()
