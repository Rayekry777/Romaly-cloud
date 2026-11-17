"""Deploy and verify merchant redemption notes and reliable trade audit delivery."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import time
import urllib.error
import urllib.request

import pymysql
import yaml

from artifact_integrity import require_embedded_dependencies
from deploy_rocketmq import admin, compose_command, wait_registered
from deploy_trade_redemption_confirmation import (actual_openapi, capture, target,
                                                   wait_for_discovery)
from remote import connect, execute, HOST, REMOTE_ROOT
from rocketmq_security import ensure_security, SECURITY
from trade_xxl_job import ensure_trade_xxl_job
from verify_support_sla import max_log, set_active, wait_healthy
from verify_vm_recovery import SERVICES as ALL_APPS, snapshot, validate_snapshot
from vm_tunnel import container_ip, forward
from xxl_job_env import ensure_xxl_job_env


ROOT = Path(__file__).resolve().parents[1]
SERVICES = ('trade', 'platform')
JARS = {name: ROOT / f'roamly-{name}/target/roamly-{name}-1.0.0-SNAPSHOT.jar'
        for name in SERVICES}
SOURCES = ['roamly-api', 'roamly-clients', 'roamly-infrastructure',
    'roamly-trade', 'roamly-platform', 'pom.xml', 'deploy/Dockerfile.runtime',
    'deploy/Healthcheck.java', 'scripts/deploy_redemption_note.py',
    'scripts/deploy_trade_redemption_confirmation.py', 'scripts/deploy_rocketmq.py',
    'scripts/rocketmq_security.py', 'scripts/trade_xxl_job.py',
    'scripts/xxl_job_env.py', 'scripts/verify_support_sla.py',
    'scripts/verify_vm_recovery.py', 'scripts/artifact_integrity.py',
    'scripts/remote.py', 'scripts/vm_tunnel.py']
HANDLER = 'tradeAuditDelivery'
SCHEDULE = '0/5 * * * * ? *'
PASSWORD = 'Roamly123'
PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'
FIELDS = {'id', 'voucherId', 'orderId', 'productId', 'shopId', 'operatorId',
    'status', 'statusLabel', 'useCount', 'remainingUseCount', 'voucherCode',
    'productTitle', 'productCover', 'shopName', 'operatorName',
    'redemptionMethod', 'merchantNote', 'income', 'canReverse',
    'canAssistRefund', 'refundId', 'orderSource', 'dealChannel', 'promoterRole',
    'promoterName', 'contentAddress', 'orderTime', 'paidTime', 'redeemedTime',
    'reversedTime', 'reversalReason'}


def request(method, path, body=None, token=None, expected=200, timeout=45):
    """Call only the public Gateway and expose no token or response payload in errors."""
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    payload = None if body is None else json.dumps(body, ensure_ascii=False).encode()
    call = urllib.request.Request(f'http://{HOST}:18080/api{path}', data=payload,
                                  headers=headers, method=method)
    try:
        response = urllib.request.urlopen(call, timeout=timeout)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw, status = response.read(), response.status
    data = json.loads(raw) if raw else None
    if status != expected:
        code = data.get('code') if isinstance(data, dict) else None
        raise AssertionError(f'{method} {path}: expected {expected}, got {status}, code={code}')
    return data


def wait_for(query, predicate, label, timeout=120):
    """Poll a bounded database or runtime condition without logging sensitive values."""
    deadline = time.monotonic() + timeout
    last = None
    while time.monotonic() < deadline:
        last = query()
        if predicate(last):
            return last
        time.sleep(.5)
    raise AssertionError(label + '; last=' + repr(last))


def _append_env_file(service, path):
    values = service.get('env_file', [])
    values = [values] if isinstance(values, str) else list(values)
    existing = [value if isinstance(value, str) else value.get('path') for value in values]
    if path not in existing:
        values.append(path)
    service['env_file'] = values


def _job(database):
    with database.cursor() as cursor:
        cursor.execute("""SELECT id,job_group,schedule_type,schedule_conf,
            misfire_strategy,executor_route_strategy,executor_block_strategy,
            executor_timeout,executor_fail_retry_count FROM xxl_job_info
            WHERE executor_handler=%s""", (HANDLER,))
        return cursor.fetchone()


def ensure_trade_audit_job(ssh):
    """Add the bounded audit job without changing existing trade executor jobs."""
    executor_env, group_id, _ = ensure_trade_xxl_job(ssh)
    _, _, values = ensure_xxl_job_env(ssh)
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        with pymysql.connect(host='127.0.0.1', port=port, autocommit=True,
                user='roamly_xxl_job', password=values['XXL_JOB_DB_PASSWORD'],
                database='roamly_xxl_job') as database:
            with database.cursor() as cursor:
                cursor.execute("""
                    INSERT INTO xxl_job_info(job_group,job_desc,add_time,update_time,
                      author,alarm_email,schedule_type,schedule_conf,misfire_strategy,
                      executor_route_strategy,executor_handler,executor_param,
                      executor_block_strategy,executor_timeout,executor_fail_retry_count,
                      glue_type,glue_source,glue_remark,glue_updatetime,child_jobid,
                      trigger_status,trigger_last_time,trigger_next_time)
                    SELECT %s,'交易审计Outbox投递',NOW(),NOW(),'roamly','',
                      'CRON',%s,'DO_NOTHING','FIRST',%s,'','SERIAL_EXECUTION',
                      60,2,'BEAN','','初始化',NOW(),'',0,0,0
                    WHERE NOT EXISTS (SELECT 1 FROM xxl_job_info
                                      WHERE executor_handler=%s)
                    """, (group_id, SCHEDULE, HANDLER, HANDLER))
            row = _job(database)
    expected = (group_id, 'CRON', SCHEDULE, 'DO_NOTHING', 'FIRST',
                'SERIAL_EXECUTION', 60, 2)
    if row is None or row[1:] != expected:
        raise RuntimeError('Trade audit XXL-JOB definition differs')
    return executor_env, group_id, row[0]


def _wait_registration(database, timeout=100):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        with database.cursor() as cursor:
            cursor.execute("""SELECT registry_value FROM xxl_job_registry
                WHERE registry_group='EXECUTOR' AND registry_key='roamly-trade'""")
            rows = cursor.fetchall()
        if len(rows) == 1 and rows[0][0] == 'http://trade:9996':
            return
        time.sleep(1)
    raise AssertionError('Trade executor registration differs')


def _wait_job_log(database, job_id, after, success, timeout=150):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        with database.cursor() as cursor:
            cursor.execute("""SELECT id,trigger_code,handle_code,executor_address
                FROM xxl_job_log WHERE job_id=%s AND id>%s ORDER BY id DESC LIMIT 1""",
                (job_id, after))
            row = cursor.fetchone()
        if row:
            completed = row[1] != 200 or row[2] not in (0, None)
            passed = row[1] == 200 and row[2] == 200
            if (success and passed) or (not success and completed and not passed):
                if row[3] not in (None, 'http://trade:9996'):
                    raise AssertionError('Trade audit job used an unexpected executor')
                return row
        time.sleep(1)
    raise AssertionError('Trade audit job did not report ' + ('success' if success else 'failure'))


def _set_job_enabled(ssh, job_id, enabled):
    """Change only the audit job state, leaving the two established trade jobs untouched."""
    _, _, values = ensure_xxl_job_env(ssh)
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        with pymysql.connect(host='127.0.0.1', port=port, autocommit=True,
                user='roamly_xxl_job', password=values['XXL_JOB_DB_PASSWORD'],
                database='roamly_xxl_job') as scheduler:
            row = _job(scheduler)
            if row is None or row[0] != job_id:
                raise RuntimeError('Trade audit job identity differs')
            set_active(scheduler, job_id, enabled, 5000)


def _http_status(url, expected):
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    try:
        with opener.open(url, timeout=20) as response:
            status = response.status
    except urllib.error.HTTPError as error:
        status = error.code
    if status != expected:
        raise AssertionError(f'{url}: expected {expected}, got {status}')


def verify(ssh, release, broker_release):
    """Exercise public behavior, database ownership, messaging and two outage windows."""
    suffix = str(secrets.randbelow(100_000_000)).zfill(8)
    base = 8_960_000_000_000_000 + int(suffix) * 10
    shops = (base + 1, base + 2)
    accounts = (base + 10, base + 11)
    orders = (base + 20, base + 21)
    vouchers = (base + 30, base + 31)
    redemptions = (base + 40, base + 41)
    phones = ('131' + suffix, '132' + suffix)
    checks, event_ids = [], []
    token = None
    broker_stopped = platform_stopped = finance_stopped = False
    success_log = failure_log = recovery_log = None
    secret_note = '核销备注验收-' + secrets.token_hex(8)
    broker_command = compose_command(broker_release)
    service_command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'

    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
            core = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                        if '=' in line)
        with sftp.open(REMOTE_ROOT + '/xxl-job/secrets.env') as stream:
            xxl = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                       if '=' in line)
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-trade-1'), 8080) as trade_port:
        args = dict(host='127.0.0.1', port=port, autocommit=True, charset='utf8mb4')
        merchant = pymysql.connect(**args, user='roamly_merchant',
            password=core['MERCHANT_DB_PASSWORD'], database='roamly_merchant')
        trade = pymysql.connect(**args, user='roamly_trade',
            password=core['TRADE_DB_PASSWORD'], database='roamly_trade')
        platform = pymysql.connect(**args, user='roamly_platform',
            password=core['PLATFORM_DB_PASSWORD'], database='roamly_platform')
        scheduler = pymysql.connect(**args, user='roamly_xxl_job',
            password=xxl['XXL_JOB_DB_PASSWORD'], database='roamly_xxl_job')

        def row(redemption_id):
            with trade.cursor(pymysql.cursors.DictCursor) as cursor:
                cursor.execute('SELECT * FROM voucher_redemption WHERE id=%s', (redemption_id,))
                return cursor.fetchone()

        def events(redemption_id):
            with trade.cursor() as cursor:
                cursor.execute("""SELECT event_id,delivery_state,attempts,payload
                    FROM event_outbox WHERE producer_service='roamly-trade'
                      AND event_type='OperationAuditRecorded'
                      AND aggregate_type='VoucherRedemption' AND aggregate_id=%s
                    ORDER BY created_at,event_id""", (str(redemption_id),))
                return cursor.fetchall()

        def platform_fact(event_id, redemption_id, result='SUCCEEDED'):
            with platform.cursor() as cursor:
                cursor.execute("""SELECT COUNT(*) FROM event_consumption
                    WHERE consumer_name='roamly-platform-audit' AND event_id=%s""",
                    (event_id,))
                inbox = cursor.fetchone()[0]
                cursor.execute("""SELECT id,reason FROM operation_audit_log
                    WHERE actor_type='MERCHANT' AND action='REDEMPTION_NOTE_UPDATED'
                      AND object_type='VOUCHER_REDEMPTION' AND object_id=%s
                      AND result=%s ORDER BY id""", (str(redemption_id), result))
                facts = cursor.fetchall()
            return inbox, facts

        def wait_new_event(redemption_id, known=(), expected_result='SUCCEEDED'):
            found = wait_for(lambda: events(redemption_id),
                lambda values: any(item[0] not in known for item in values),
                'Trade audit Outbox event missing')
            item = next(value for value in found if value[0] not in known)
            event_ids.append(item[0])
            payload = json.loads(item[3]) if isinstance(item[3], str) else item[3]
            if payload.get('result') != expected_result or secret_note in json.dumps(
                    payload, ensure_ascii=False):
                raise AssertionError('Trade audit payload result or redaction differs')
            return item

        try:
            _wait_registration(scheduler)
            job = _job(scheduler)
            expected_job = ('CRON', SCHEDULE, 'DO_NOTHING', 'FIRST',
                            'SERIAL_EXECUTION', 60, 2)
            if job is None or job[2:] != expected_job:
                raise AssertionError('Trade audit job contract differs')
            job_id = job[0]
            set_active(scheduler, job_id, True, 3000)
            checks.append('five-second serial trade audit job and executor registration')

            with merchant.cursor() as cursor:
                for index, shop_id in enumerate(shops):
                    cursor.execute("""INSERT INTO shop(id,name,type_id,city_code,address,x,y,sold,
                        comments,score,status,source_application_id,business_hours_json,activated_at)
                        VALUES(%s,%s,1,'330100','核销备注验收路',120.1,30.2,0,0,50,
                        'ACTIVE',%s,'{}',NOW())""",
                        (shop_id, '核销备注验收门店' + str(index), shop_id))
                    cursor.execute("""INSERT INTO merchant_account(id,phone,password_hash,nickname,
                        role,status,shop_id,version) VALUES(%s,%s,%s,'备注验收店主',
                        'TENANT','ACTIVE',%s,0)""",
                        (accounts[index], phones[index], PASSWORD_HASH, shop_id))
            token = request('POST', '/v1/merchant/auth/password-sessions',
                {'phone': phones[0], 'password': PASSWORD})['data']['accessToken']
            with trade.cursor() as cursor:
                for index in range(2):
                    cursor.execute("""INSERT INTO voucher_order(id,user_id,product_id,shop_id,
                        product_title,unit_price,quantity,total_amount,merchant_subsidy_amount,
                        platform_discount_amount,pay_amount,order_source,deal_channel,status,
                        idempotency_key,request_fingerprint,create_time,pay_time)
                        VALUES(%s,%s,%s,%s,'核销备注历史商品',1000,1,1000,100,200,700,
                        'ROAMLY','DIRECT','PAID',%s,%s,NOW(),NOW())""",
                        (orders[index], base + 100, base + 200, shops[index],
                         'note-order-' + str(orders[index]), 'e' * 64))
                    code = str(100_000_000_000 + index * 10 + int(suffix[-1]))
                    cursor.execute("""INSERT INTO user_voucher(id,user_id,order_id,sequence_no,
                        product_id,shop_id,voucher_code,voucher_code_last4,total_use_count,
                        remaining_use_count,status,valid_begin_time,expire_time,use_time)
                        VALUES(%s,%s,%s,1,%s,%s,%s,%s,1,0,'USED',
                        DATE_SUB(NOW(),INTERVAL 1 DAY),DATE_ADD(NOW(),INTERVAL 1 DAY),NOW())""",
                        (vouchers[index], base + 100, orders[index], base + 200,
                         shops[index], code, code[-4:]))
                    cursor.execute("""INSERT INTO voucher_redemption(id,voucher_id,order_id,
                        product_id,shop_id,merchant_account_id,product_title,product_cover,
                        shop_name,operator_name,redemption_method,merchant_note,use_count,status,
                        sale_amount,merchant_subsidy_amount,platform_discount_amount,
                        customer_paid_amount,service_fee_base_amount,service_fee_rate_bps,
                        service_fee_amount,estimated_income_amount,idempotency_key,redeemed_time)
                        VALUES(%s,%s,%s,%s,%s,%s,'核销备注历史商品','/note-cover',
                        '历史门店','历史核销员','MANUAL_CODE','原备注',1,'SUCCEEDED',
                        1000,100,200,700,900,500,45,855,%s,NOW())""",
                        (redemptions[index], vouchers[index], orders[index], base + 200,
                         shops[index], accounts[index], 'note-redemption-' + str(redemptions[index])))
            before = row(redemptions[0])
            unauth = request('PUT', '/v1/merchant/redemptions/invalid/note',
                             {'note': 'x'}, expected=401)
            if unauth.get('code') != 'UNAUTHORIZED':
                raise AssertionError('Merchant authentication did not precede ID parsing')
            too_long = request('PUT', f'/v1/merchant/redemptions/{redemptions[0]}/note',
                {'note': 'x' * 501}, token, 400)
            if too_long.get('code') != 'VALIDATION_FAILED' or row(redemptions[0]) != before:
                raise AssertionError('Note length validation changed the redemption')
            foreign = request('PUT', f'/v1/merchant/redemptions/{redemptions[1]}/note',
                {'note': '越权备注'}, token, 404)
            if foreign.get('code') != 'REDEMPTION_NOT_FOUND' \
                    or row(redemptions[1])['merchant_note'] != '原备注':
                raise AssertionError('Cross-shop note isolation differs')
            checks.append('authentication, 500-character validation and cross-shop 404 isolation')

            before_finance_failure = row(redemptions[0])
            if execute(ssh, 'docker stop --time 20 roamly-cloud-finance-1'):
                raise RuntimeError('Could not stop finance')
            finance_stopped = True
            failed_note = secret_note + '-finance-failure'
            failed_response = request('PUT',
                f'/v1/merchant/redemptions/{redemptions[0]}/note',
                {'note': failed_note}, token, 503)
            if failed_response.get('code') != 'FINANCE_AUTHORITY_UNAVAILABLE' \
                    or row(redemptions[0]) != before_finance_failure:
                raise AssertionError('Finance outage changed the redemption or returned a different error')
            failed_event = wait_new_event(redemptions[0], tuple(event_ids), 'FAILED')
            wait_for(lambda: events(redemptions[0]),
                lambda values: next(item for item in values if item[0] == failed_event[0])[1]
                    == 'CONFIRMED',
                'Failed audit event was not confirmed')
            failed_fact = wait_for(
                lambda: platform_fact(failed_event[0], redemptions[0], 'FAILED'),
                lambda value: value[0] == 1 and len(value[1]) == 1,
                'Finance outage failure audit fact missing')
            if failed_note in json.dumps(failed_fact, ensure_ascii=False):
                raise AssertionError('Failure audit fact leaked the rejected note')
            if execute(ssh, 'docker start roamly-cloud-finance-1'):
                raise RuntimeError('Could not restore finance')
            wait_healthy(ssh, 'roamly-cloud-finance-1')
            wait_for_discovery(ssh, ('finance',))
            finance_stopped = False
            checks.append('finance outage returns 503 with zero row write and one redacted FAILED audit fact')

            job_before = max_log(scheduler, job_id)
            updated = request('PUT', f'/v1/merchant/redemptions/{redemptions[0]}/note',
                {'note': '  ' + secret_note + '  '}, token)['data']
            if set(updated) != FIELDS or updated['merchantNote'] != secret_note:
                raise AssertionError('Updated redemption does not preserve the 31-field contract')
            after = row(redemptions[0])
            changed = {key for key in before if before[key] != after[key]}
            if after['merchant_note'] != secret_note or not changed <= {'merchant_note', 'update_time'}:
                raise AssertionError('Note update changed unrelated redemption fields')
            first = wait_new_event(redemptions[0], tuple(event_ids))
            wait_for(lambda: events(redemptions[0]),
                lambda values: next(item for item in values if item[0] == first[0])[1] == 'CONFIRMED',
                'First audit event was not confirmed')
            fact = wait_for(lambda: platform_fact(first[0], redemptions[0]),
                lambda value: value[0] == 1 and len(value[1]) == 1,
                'First audit fact missing')
            if secret_note in json.dumps(fact, ensure_ascii=False):
                raise AssertionError('Audit fact leaked merchant note content')
            success_log = _wait_job_log(scheduler, job_id, job_before, True)
            checks.append('trimmed note, narrow row update and Outbox to one platform audit fact')

            cleared = request('PUT', f'/v1/merchant/redemptions/{redemptions[0]}/note',
                {'note': '   '}, token)['data']
            if cleared['merchantNote'] is not None or row(redemptions[0])['merchant_note'] is not None:
                raise AssertionError('Blank note did not clear the persisted value')
            second = wait_new_event(redemptions[0], tuple(event_ids))
            wait_for(lambda: platform_fact(second[0], redemptions[0]),
                lambda value: value[0] == 1 and len(value[1]) == 2,
                'Clear-note audit fact missing')
            checks.append('blank note clears value and appends a second redacted audit fact')

            before_duplicate = platform_fact(first[0], redemptions[0])
            with trade.cursor() as cursor:
                cursor.execute("""UPDATE event_outbox SET delivery_state='PENDING',
                    available_at=NOW(6),lease_token=NULL,lease_until=NULL,confirmed_at=NULL
                    WHERE event_id=%s""", (first[0],))
            wait_for(lambda: events(redemptions[0]),
                lambda values: next(item for item in values if item[0] == first[0])[1] == 'CONFIRMED',
                'Duplicate event was not republished')
            time.sleep(2)
            if platform_fact(first[0], redemptions[0]) != before_duplicate:
                raise AssertionError('Duplicate delivery created a second Inbox or audit fact')
            checks.append('same eventId replay remains exactly once in platform')

            if execute(ssh, broker_command + ' stop rocketmq-broker rocketmq-nameserver'):
                raise RuntimeError('Could not stop RocketMQ pair')
            broker_stopped = True
            failure_before = max_log(scheduler, job_id)
            broker_note = 'Broker恢复-' + suffix
            known = tuple(event_ids)
            request('PUT', f'/v1/merchant/redemptions/{redemptions[0]}/note',
                    {'note': broker_note}, token)
            third = wait_new_event(redemptions[0], known)
            pending = wait_for(lambda: events(redemptions[0]),
                lambda values: next(item for item in values if item[0] == third[0])
                    if next(item for item in values if item[0] == third[0])[1] != 'CONFIRMED'
                    and next(item for item in values if item[0] == third[0])[2] >= 1 else None,
                'Broker outage did not retain the original event')
            failure_log = _wait_job_log(scheduler, job_id, failure_before, False)
            if row(redemptions[0])['merchant_note'] != broker_note:
                raise AssertionError('Broker outage rolled back committed note')
            if execute(ssh, broker_command + ' up -d --wait --wait-timeout 180 '
                       'rocketmq-nameserver rocketmq-broker'):
                raise RuntimeError('Could not restore RocketMQ pair')
            wait_registered(ssh)
            broker_stopped = False
            recovery_before = max_log(scheduler, job_id)
            wait_for(lambda: events(redemptions[0]),
                lambda values: next(item for item in values if item[0] == third[0])
                    if next(item for item in values if item[0] == third[0])[1] == 'CONFIRMED'
                    and next(item for item in values if item[0] == third[0])[2] >
                    next(item for item in pending if item[0] == third[0])[2] else None,
                'Broker recovery did not confirm the original event')
            wait_for(lambda: platform_fact(third[0], redemptions[0]),
                lambda value: value[0] == 1 and len(value[1]) == 3,
                'Recovered Broker event did not reach platform')
            recovery_log = _wait_job_log(scheduler, job_id, recovery_before, True)
            queried = admin(ssh, ['queryMsgByKey', '-n', 'rocketmq-nameserver:9876',
                                  '-t', 'roamly-domain-event', '-k', third[0]])
            if '#Message ID' not in queried or '#Offset' not in queried:
                raise AssertionError('Recovered audit event is not queryable from Broker')
            checks.append('Broker outage preserves note and original event then recovers exactly once')

            if execute(ssh, 'docker stop --time 20 roamly-cloud-platform-1'):
                raise RuntimeError('Could not stop platform')
            platform_stopped = True
            platform_note = '平台恢复-' + suffix
            known = tuple(event_ids)
            request('PUT', f'/v1/merchant/redemptions/{redemptions[0]}/note',
                    {'note': platform_note}, token)
            fourth = wait_new_event(redemptions[0], known)
            wait_for(lambda: events(redemptions[0]),
                lambda values: next(item for item in values if item[0] == fourth[0])[1] == 'CONFIRMED',
                'Platform outage prevented Broker confirmation')
            if platform_fact(fourth[0], redemptions[0])[0] != 0:
                raise AssertionError('Stopped platform unexpectedly consumed the event')
            if execute(ssh, service_command + ' up -d --no-deps --wait --wait-timeout 180 platform'):
                raise RuntimeError('Could not restore platform')
            wait_for_discovery(ssh, ('platform',))
            platform_stopped = False
            wait_for(lambda: platform_fact(fourth[0], redemptions[0]),
                lambda value: value[0] == 1 and len(value[1]) == 4,
                'Platform recovery did not consume the confirmed event')
            checks.append('platform outage does not roll back note and recovery consumes once')

            document = actual_openapi(ssh, 'trade')
            operation = document['paths']['/v1/merchant/redemptions/{id}/note']['put']
            if operation.get('operationId') != 'updateMerchantRedemptionNote' \
                    or operation.get('security') != [{'BearerAuth': []}]:
                raise AssertionError('Note OpenAPI operation or security differs')
            for status in ('200', '400', '401', '403', '404', '409', '503'):
                if status not in operation.get('responses', {}):
                    raise AssertionError('Note OpenAPI response missing: ' + status)
            body = operation['requestBody']['content']['application/json']['schema']
            schema = document['components']['schemas'][body['$ref'].rsplit('/', 1)[1]]
            if schema['properties']['note'].get('maxLength') != 500:
                raise AssertionError('Note OpenAPI maximum length differs')
            _http_status(f'http://127.0.0.1:{trade_port}/doc.html', 200)
            _http_status(f'http://127.0.0.1:{trade_port}/swagger-ui/index.html', 404)
            request('GET', '/internal/v1/audit-logs', expected=404)
            checks.append('deployed OpenAPI, Knife4j-only UI and Gateway internal isolation')

            for connection, query in ((trade,
                    'SELECT 1 FROM roamly_platform.operation_audit_log LIMIT 1'),
                    (platform, 'SELECT 1 FROM roamly_trade.voucher_redemption LIMIT 1')):
                try:
                    with connection.cursor() as cursor:
                        cursor.execute(query)
                    raise AssertionError('Service account unexpectedly crossed database ownership')
                except pymysql.err.OperationalError as error:
                    if error.args[0] != 1142:
                        raise
            checks.append('trade and platform accounts reject cross-database reads with 1142')
            return {'checks': checks, 'fixtureRows': 0, 'tradeOpenApi': document,
                'eventIds': len(event_ids), 'jobId': job_id,
                'successLogId': success_log[0], 'failureLogId': failure_log[0],
                'recoveryLogId': recovery_log[0]}
        finally:
            if broker_stopped:
                try:
                    execute(ssh, broker_command + ' up -d --wait --wait-timeout 180 '
                            'rocketmq-nameserver rocketmq-broker')
                    wait_registered(ssh)
                except Exception:
                    pass
            if platform_stopped:
                try:
                    execute(ssh, service_command + ' up -d --no-deps --wait '
                            '--wait-timeout 180 platform')
                    wait_healthy(ssh, 'roamly-cloud-platform-1')
                except Exception:
                    pass
            if finance_stopped:
                try:
                    execute(ssh, 'docker start roamly-cloud-finance-1')
                    wait_healthy(ssh, 'roamly-cloud-finance-1')
                except Exception:
                    pass
            try:
                job = _job(scheduler)
                if job:
                    set_active(scheduler, job[0], True, 5000)
                if token:
                    request('POST', '/v1/merchant/auth/logout', token=token, expected=204)
                with platform.cursor() as cursor:
                    if event_ids:
                        placeholders = ','.join(['%s'] * len(event_ids))
                        cursor.execute("DELETE FROM event_consumption WHERE consumer_name="
                            "'roamly-platform-audit' AND event_id IN (" + placeholders + ')',
                            tuple(event_ids))
                        cursor.execute("""DELETE FROM command_deduplication
                            WHERE caller_service='roamly-trade' AND command_type='AUDIT_APPEND'
                              AND idempotency_key IN (""" + placeholders + ')', tuple(event_ids))
                    placeholders = ','.join(['%s'] * len(redemptions))
                    cursor.execute("""DELETE FROM operation_audit_log
                        WHERE action='REDEMPTION_NOTE_UPDATED'
                          AND object_type='VOUCHER_REDEMPTION' AND object_id IN ("""
                        + placeholders + ')', tuple(map(str, redemptions)))
                with trade.cursor() as cursor:
                    cursor.execute("DELETE FROM event_outbox WHERE producer_service='roamly-trade' "
                        "AND event_type='OperationAuditRecorded' AND aggregate_type='VoucherRedemption' "
                        "AND aggregate_id IN (%s,%s)", tuple(map(str, redemptions)))
                    cursor.execute('DELETE FROM voucher_redemption WHERE id IN (%s,%s)', redemptions)
                    cursor.execute('DELETE FROM user_voucher WHERE id IN (%s,%s)', vouchers)
                    cursor.execute('DELETE FROM voucher_order WHERE id IN (%s,%s)', orders)
                with merchant.cursor() as cursor:
                    cursor.execute('DELETE FROM merchant_account WHERE id IN (%s,%s)', accounts)
                    cursor.execute('DELETE FROM shop WHERE id IN (%s,%s)', shops)
            finally:
                merchant.close(); trade.close(); platform.close(); scheduler.close()


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT,
                                  text=True).strip()
    pending = subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES],
                                      cwd=ROOT, text=True)
    if pending.strip():
        raise SystemExit('Commit redemption note sources and deployment tooling first')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl',
                    'roamly-trade,roamly-platform', '-am', 'clean', 'package',
                    '-DskipTests'], cwd=ROOT, check=True)
    shared = [ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
              ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar']
    for jar in JARS.values():
        require_embedded_dependencies(jar, shared)
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        ensure_security(ssh)
        executor_env, group_id, job_id = ensure_trade_audit_job(ssh)
        previous, composes = {}, {}
        with ssh.open_sftp() as sftp:
            for name in ALL_APPS:
                previous[name] = json.loads(sftp.open(
                    f'{REMOTE_ROOT}/{name}-verified.json').read())
            broker = json.loads(sftp.open(
                REMOTE_ROOT + '/rocketmq-verified.json').read())
            for name in SERVICES:
                composes[name] = yaml.safe_load(sftp.open(
                    previous[name]['release'] + '/compose.yaml').read())
        compose = composes['trade']
        for name in SERVICES:
            compose['services'][name] = composes[name]['services'][name]
        trade_service = compose['services']['trade']
        _append_env_file(trade_service, executor_env)
        _append_env_file(trade_service, SECURITY + '/trade-audit.env')
        trade_service['expose'] = list(dict.fromkeys(
            [*trade_service.get('expose', []), '9996']))
        release = f'{REMOTE_ROOT}/releases/{sha}/redemption-note'
        with ssh.open_sftp() as sftp:
            for directory in (f'{REMOTE_ROOT}/releases/{sha}', release,
                    *(release + '/' + name for name in SERVICES)):
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            for name, jar in JARS.items():
                directory = release + '/' + name
                sftp.put(str(jar), directory + '/application.jar')
                sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), directory + '/Dockerfile')
                sftp.put(str(ROOT / '.runtime/Healthcheck.class'), directory + '/Healthcheck.class')
        base = previous['gateway']['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
            raise RuntimeError('Invalid immutable Java runtime image')
        images = {}
        for name in SERVICES:
            directory = release + '/' + name
            if execute(ssh, f'cd {directory} && docker build '
                    f'--build-arg JAVA_RUNTIME_IMAGE={base} '
                    f'--label org.opencontainers.image.revision={sha} '
                    f'-t roamly-{name}:{sha} .'):
                raise RuntimeError(name + ' image build failed')
            image = capture(ssh,
                f"docker image inspect roamly-{name}:{sha} --format '{{{{.Id}}}}'")
            if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
                raise RuntimeError('Invalid image ID for ' + name)
            images[name] = image
            compose['services'][name]['image'] = image
            compose['services'][name]['pull_policy'] = 'never'
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        untouched = {name: capture(ssh, 'docker inspect roamly-cloud-' + name
            + "-1 --format '{{.Id}}'") for name in ALL_APPS
            if name not in (*SERVICES, 'finance')}
        try:
            command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
            if execute(ssh, command + ' config --quiet && ' + command
                    + ' up -d --no-deps --wait --wait-timeout 240 platform trade'):
                raise RuntimeError('Redemption note deployment failed readiness')
            wait_for_discovery(ssh, SERVICES)
            first = verify(ssh, release, broker['release'])

            _set_job_enabled(ssh, job_id, False)
            for name in reversed(SERVICES):
                target(ssh, previous[name]['release'], name)
            wait_for_discovery(ssh, SERVICES)
            previous_paths = actual_openapi(ssh, 'trade').get('paths', {})
            if 'put' in previous_paths.get('/v1/merchant/redemptions/{id}/note', {}):
                raise RuntimeError('Previous trade image unexpectedly exposes note PUT')

            for name in SERVICES:
                target(ssh, release, name)
            wait_for_discovery(ssh, SERVICES)
            restored_trade = actual_openapi(ssh, 'trade')
            restored_platform = actual_openapi(ssh, 'platform')
            if 'put' not in restored_trade.get('paths', {}).get(
                    '/v1/merchant/redemptions/{id}/note', {}):
                raise RuntimeError('Current note PUT was not restored')
            _set_job_enabled(ssh, job_id, True)

            expected = dict(previous)
            for name in SERVICES:
                expected[name] = {'imageId': images[name]}
                logs = capture(ssh, f'docker logs --since 180m --tail 5000 '
                               f'roamly-cloud-{name}-1 2>&1')
                if secret_marker(logs):
                    raise RuntimeError(name + ' bounded logs contain a sensitive marker')
            errors = validate_snapshot(snapshot(ssh), expected)
            if errors:
                raise RuntimeError('; '.join(errors))
            if any(capture(ssh, 'docker inspect roamly-cloud-' + name
                    + "-1 --format '{{.Id}}'") != identity
                    for name, identity in untouched.items()):
                raise RuntimeError('Unrelated application container was recreated')
        except Exception:
            failures = []
            try:
                _set_job_enabled(ssh, job_id, False)
            except Exception:
                failures.append('tradeAuditDelivery-job')
            for name in reversed(SERVICES):
                try:
                    target(ssh, previous[name]['release'], name)
                except Exception:
                    failures.append(name)
            if failures:
                raise RuntimeError('Rollback needs attention: ' + ','.join(failures))
            raise

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = [*first['checks'],
            'previous trade/platform images restored and note PUT absent',
            'current trade/platform images restored and note PUT present',
            '23 components healthy with read-only applications and Gateway-only 18080',
            'unrelated application containers preserved and bounded logs checked']
        delivery = {'gitSha': sha, 'images': images, 'release': release,
            'verifiedAt': verified_at, 'allPassed': True, 'checks': checks,
            'databaseMigrations': {'trade': 'V5', 'platform': 'V6'},
            'fixtureRows': first['fixtureRows'], 'eventCount': first['eventIds'],
            'xxlJobGroupId': group_id, 'xxlJobId': job_id, 'jobHandler': HANDLER,
            'schedule': SCHEDULE, 'successLogId': first['successLogId'],
            'failureLogId': first['failureLogId'],
            'recoveryLogId': first['recoveryLogId'],
            'brokerOutageRecoveryVerified': True,
            'platformOutageRecoveryVerified': True,
            'financeOutageZeroWriteVerified': True,
            'failedAuditFactVerified': True,
            'platformInboxDedupVerified': True,
            'rollbackVerified': True, 'credentialsExposed': False,
            'publishedPorts': [18080],
            'notVerified': ['process kill', 'power loss',
                            'multi-instance scheduling contention',
                            'audit Outbox insertion failure', 'TLS']}
        restored_openapi = {name: actual_openapi(ssh, name) for name in SERVICES}
        with ssh.open_sftp() as sftp:
            for name in SERVICES:
                current = dict(previous[name])
                current.update({'gitSha': sha, 'imageId': images[name],
                    'release': release, 'verifiedAt': verified_at,
                    'redemptionNoteVerified': True,
                    'tradeAuditDeliveryVerified': True,
                    'deployedOpenApiVerified': True, 'rollbackVerified': True,
                    'latestVerificationEvidence':
                        'docs/verification/redemption-note.json',
                    'latestChecks': checks})
                with sftp.open(f'{REMOTE_ROOT}/{name}-verified.json', 'w') as stream:
                    stream.write(json.dumps(current, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/redemption-note.json').write_text(
            json.dumps(delivery, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        for name, document in restored_openapi.items():
            (ROOT / f'docs/openapi/{name}-deployed.json').write_text(
                json.dumps(document, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        execute(ssh, 'docker image prune -f >/dev/null && '
                     'docker builder prune -f --filter until=24h >/dev/null')
        print(json.dumps({'gitSha': sha, 'checks': len(checks),
                          'imageIds': images}, indent=2))


def secret_marker(logs):
    """Recognize only fixed credential markers; never echo matching log text."""
    return bool(re.search(r'BEGIN PRIVATE KEY|PRIVATE_KEY=|'
        r'(?i:authorization\s*[:=]\s*bearer|secret[_-]?key\s*[:=])', logs))


if __name__ == '__main__':
    main()
