"""Verify the deployed merchant-only audit scope without printing credentials."""
import base64
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import time
import urllib.error
import urllib.request
import uuid

from cryptography.hazmat.primitives.serialization import load_der_private_key
import pymysql

from remote import connect, HOST, REMOTE_ROOT
from service_request_trace import signed_trace_context
from vm_tunnel import container_ip, forward
from verify_platform_audit import platform_revision

ROOT = Path(__file__).resolve().parents[1]
PATH = '/internal/v1/audit-logs'
TRACE = '00-1234567890abcdef1234567890abcdef-1234567890abcdef-01'


def encoded(value):
    return base64.urlsafe_b64encode(value.encode()).decode().rstrip('=')


def signed(private_key, key_id, caller, body, key):
    request_id = str(uuid.uuid4())
    prefix = f'v1.{key_id}.{int(time.time())}.{uuid.uuid4()}'
    fields = ['roamly-service-request-v1', prefix, 'roamly-platform', caller, 'POST', PATH, '',
              request_id, signed_trace_context(TRACE), '', '', key, hashlib.sha256(body).hexdigest()]
    private = load_der_private_key(base64.b64decode(private_key), password=None)
    signature = base64.urlsafe_b64encode(
        private.sign('.'.join(encoded(value) for value in fields).encode())).decode().rstrip('=')
    return {'Content-Type': 'application/json', 'X-Roamly-Caller': caller,
            'X-Roamly-Service-Token': prefix + '.' + signature,
            'X-Roamly-Request-Id': request_id, 'traceparent': TRACE, 'Idempotency-Key': key}


def request(base, body, headers, expected):
    call = urllib.request.Request(base + PATH, data=body, headers=headers, method='POST')
    try:
        response = urllib.request.urlopen(call, timeout=15)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        if response.status != expected:
            raise RuntimeError(f'Merchant audit expected {expected}, got {response.status}')
        raw = response.read()
        return json.loads(raw) if raw else None


def run(ssh):
    values = dict(line.split('=', 1) for line in
                  (ROOT / '.runtime/cloud.env').read_text().splitlines() if '=' in line)
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/merchant-platform-audit/credentials.json') as stream:
            merchant = json.loads(stream.read())
        with sftp.open(REMOTE_ROOT + '/audit-ingestion/credentials.json') as stream:
            verification = json.loads(stream.read())
    allowed = (
        ('MERCHANT_APPLICATION_SENSITIVE_VIEWED', 'MERCHANT_APPLICATION'),
        ('MERCHANT_APPLICATION_APPROVED', 'MERCHANT_APPLICATION'),
        ('MERCHANT_APPLICATION_REJECTED', 'MERCHANT_APPLICATION'),
        ('SHOP_SUSPENDED', 'SHOP'),
        ('SHOP_ACTIVATED', 'SHOP'),
    )
    facts = []
    checks = []
    with forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080) as port:
        base = f'http://127.0.0.1:{port}'
        for action, object_type in allowed:
            marker, key = str(uuid.uuid4()), str(uuid.uuid4())
            payload = dict(actorType='ADMIN', actorId='7', action=action,
                           objectType=object_type, objectId='9001', result='SUCCEEDED',
                           reason=None, traceId=marker)
            body = json.dumps(payload, ensure_ascii=False).encode()
            headers = signed(merchant['privateKey'], 'merchant-audit-v1', 'roamly-merchant', body, key)
            first = request(base, body, headers, 200)
            assert first['auditId'].isdigit()
            retry = request(base, body,
                signed(merchant['privateKey'], 'merchant-audit-v1', 'roamly-merchant', body, key), 200)
            assert retry == first
            facts.append((marker, key, action, object_type))
        checks.append('merchant scope appends three application and two shop governance facts')
        checks.append('all allowed actions preserve semantic retry receipts')
        marker, key, _, _ = facts[0]
        payload = dict(actorType='ADMIN', actorId='7', action=allowed[0][0],
                       objectType='MERCHANT_APPLICATION', objectId='9001', result='SUCCEEDED',
                       reason=None, traceId=marker)
        body = json.dumps(payload, ensure_ascii=False).encode()
        headers = signed(merchant['privateKey'], 'merchant-audit-v1', 'roamly-merchant', body, key)
        identity_payload = json.dumps(dict(payload, action='ADMIN_USER_CREATE',
                                           objectType='ADMIN_USER')).encode()
        denied = request(base, identity_payload,
            signed(merchant['privateKey'], 'merchant-audit-v1', 'roamly-merchant',
                   identity_payload, str(uuid.uuid4())), 403)
        assert denied['code'] == 'AUDIT_ACTION_DENIED'
        checks.append('merchant caller cannot append identity action')
        identity = verification['allowed']
        denied = request(base, body,
            signed(identity['privateKey'], 'audit-allowed-v1', 'roamly-audit-verification',
                   body, str(uuid.uuid4())), 403)
        assert denied['code'] == 'AUDIT_ACTION_DENIED'
        checks.append('identity verification caller cannot append merchant action')
        wrong_shop_object = json.dumps(dict(payload, action='SHOP_SUSPENDED')).encode()
        denied = request(base, wrong_shop_object,
            signed(merchant['privateKey'], 'merchant-audit-v1', 'roamly-merchant',
                   wrong_shop_object, str(uuid.uuid4())), 403)
        assert denied['code'] == 'AUDIT_ACTION_DENIED'
        wrong_application_object = json.dumps(dict(payload, objectType='SHOP')).encode()
        denied = request(base, wrong_application_object,
            signed(merchant['privateKey'], 'merchant-audit-v1', 'roamly-merchant',
                   wrong_application_object, str(uuid.uuid4())), 403)
        assert denied['code'] == 'AUDIT_ACTION_DENIED'
        checks.append('cross-object merchant action pairs are rejected')
        unrelated = json.dumps(dict(payload, action='SHOP_DELETED', objectType='SHOP')).encode()
        denied = request(base, unrelated,
            signed(merchant['privateKey'], 'merchant-audit-v1', 'roamly-merchant',
                   unrelated, str(uuid.uuid4())), 403)
        assert denied['code'] == 'AUDIT_ACTION_DENIED'
        checks.append('merchant caller cannot append unrelated governance action')
    for prefix in ('', '/api'):
        request(f'http://{HOST}:18080{prefix}', body, headers, 404)
    checks.append('gateway rejects both internal paths')
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port, pymysql.connect(
            host='127.0.0.1', port=port, user='roamly_platform',
            password=values['PLATFORM_DB_PASSWORD'], database='roamly_platform', autocommit=True) as database:
        with database.cursor() as cursor:
            for marker, key, action, object_type in facts:
                cursor.execute('SELECT action,object_type,object_id,result FROM operation_audit_log WHERE trace_id=%s',
                               (marker,))
                assert cursor.fetchall() == ((action, object_type, '9001', 'SUCCEEDED'),)
                cursor.execute("SELECT COUNT(*) FROM command_deduplication WHERE caller_service='roamly-merchant' AND command_type='AUDIT_APPEND' AND idempotency_key=%s", (key,))
                assert cursor.fetchone()[0] == 1
    checks.append('platform database contains one fact and receipt per allowed action')
    return {'checks': checks, 'allPassed': True, 'databaseMigration': 'V2',
            'merchantAuditScope': 'platform.audit.merchant',
            'allowedActionObjects': [dict(action=action, objectType=object_type)
                                     for action, object_type in allowed]}


if __name__ == '__main__':
    with connect() as ssh:
        revision = platform_revision(ssh)
        evidence = run(ssh)
        assert platform_revision(ssh) == revision
    evidence.update(gitSha=revision[0], imageId=revision[1],
                    verifiedAt=datetime.now(timezone.utc).isoformat())
    (ROOT / 'docs/verification/merchant-audit-ingestion.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(f"PASS: {len(evidence['checks'])} merchant audit scope checks")
