"""Verify that the previous platform rejects SHOP audit objects and the current image recovers them."""
import argparse
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import subprocess
import urllib.request
import uuid

import pymysql

from remote import connect, execute, REMOTE_ROOT
from vm_tunnel import container_ip, forward
from verify_merchant_audit_ingestion import signed, request, run as verify_scope
from verify_platform_audit import platform_revision
from verify_platform_operations import capture

ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--previous-evidence-commit', required=True)
    args = parser.parse_args()
    assert re.fullmatch('[a-f0-9]{7,40}', args.previous_evidence_commit)
    previous = json.loads(subprocess.check_output(
        ['git', 'show', args.previous_evidence_commit + ':docs/verification/platform-deployment.json'],
        cwd=ROOT, text=True, encoding='utf-8'))
    values = dict(line.split('=', 1) for line in
                  (ROOT / '.runtime/cloud.env').read_text().splitlines() if '=' in line)
    marker, key = str(uuid.uuid4()), str(uuid.uuid4())
    payload = dict(actorType='ADMIN', actorId='7', action='SHOP_SUSPENDED', objectType='SHOP',
                   objectId='9001', result='SUCCEEDED', reason='门店治理回滚验收', traceId=marker)
    body = json.dumps(payload, ensure_ascii=False).encode()
    with connect() as ssh:
        revision = platform_revision(ssh)
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + '/platform-verified.json') as stream:
                current = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + '/merchant-platform-audit/credentials.json') as stream:
                merchant = json.loads(stream.read())
        assert previous['gitSha'] != current['gitSha']
        for record in (previous, current):
            assert re.fullmatch(REMOTE_ROOT + r'/releases/[a-f0-9]{40}/platform', record['release'])
        with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port, pymysql.connect(
                host='127.0.0.1', port=port, user='roamly_platform',
                password=values['PLATFORM_DB_PASSWORD'], database='roamly_platform', autocommit=True) as database:
            with database.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM operation_audit_log')
                rows_before = cursor.fetchone()[0]
            try:
                rollback = (f"cd {previous['release']} && docker compose --env-file "
                            f"{REMOTE_ROOT}/core/.env up -d --no-deps --wait --wait-timeout 180 platform")
                assert execute(ssh, rollback) == 0
                assert capture(ssh, "docker inspect roamly-cloud-platform-1 --format '{{.Image}}'").strip() == previous['imageId']
                with forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080) as port:
                    base = f'http://127.0.0.1:{port}'
                    denied = request(base, body, signed(merchant['privateKey'], 'merchant-audit-v1',
                                     'roamly-merchant', body, key), 400)
                    assert denied['code'] == 'VALIDATION_FAILED'
                    with urllib.request.urlopen(base + '/v3/api-docs', timeout=15) as response:
                        old_api = json.load(response)
                old_enum = old_api['components']['schemas']['AuditAppendCommand']['properties']['objectType']['enum']
                assert 'SHOP' not in old_enum
                with database.cursor() as cursor:
                    cursor.execute('SELECT COUNT(*) FROM operation_audit_log WHERE trace_id=%s', (marker,))
                    assert cursor.fetchone()[0] == 0
            finally:
                restore = (f"cd {current['release']} && docker compose --env-file "
                           f"{REMOTE_ROOT}/core/.env up -d --no-deps --wait --wait-timeout 180 platform")
                assert execute(ssh, restore) == 0, 'Current platform recovery failed'
            assert platform_revision(ssh) == revision
            with forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080) as port:
                base = f'http://127.0.0.1:{port}'
                with urllib.request.urlopen(base + '/v3/api-docs', timeout=15) as response:
                    current_api = json.load(response)
                current_enum = current_api['components']['schemas']['AuditAppendCommand']['properties']['objectType']['enum']
                assert 'SHOP' in current_enum
                headers = signed(merchant['privateKey'], 'merchant-audit-v1', 'roamly-merchant', body, key)
                receipt = request(base, body, headers, 200)
                retry = request(base, body, signed(merchant['privateKey'], 'merchant-audit-v1',
                                'roamly-merchant', body, key), 200)
                assert retry == receipt
            scope = verify_scope(ssh)
            with database.cursor() as cursor:
                cursor.execute('SELECT action,object_type,object_id,result FROM operation_audit_log WHERE trace_id=%s',
                               (marker,))
                assert cursor.fetchall() == (('SHOP_SUSPENDED', 'SHOP', '9001', 'SUCCEEDED'),)
                cursor.execute('SELECT COUNT(*) FROM operation_audit_log')
                assert cursor.fetchone()[0] == rows_before + 6
        platform = json.loads(capture(ssh, 'docker inspect roamly-cloud-platform-1'))[0]
        gateway = json.loads(capture(ssh, 'docker inspect roamly-cloud-gateway-1'))[0]
        assert platform['State']['Health']['Status'] == 'healthy'
        assert not (platform['HostConfig']['PortBindings'] or {})
        assert gateway['State']['Health']['Status'] == 'healthy'
        gateway_ports = gateway['HostConfig']['PortBindings'] or {}
        assert set(gateway_ports) == {'8080/tcp'}
        assert all(binding['HostPort'] == '18080' for binding in gateway_ports['8080/tcp'])
    result = dict(gitSha=revision[0], previousGitSha=previous['gitSha'],
                  previousEvidenceCommit=args.previous_evidence_commit,
                  verifiedAt=datetime.now(timezone.utc).isoformat(),
                  previousRejectedShopObject=True, previousOpenApiExcludedShop=True,
                  currentAcceptedShopObject=True, currentOpenApiIncludedShop=True,
                  idempotentReceiptPreserved=True, auditRowsAdded=6,
                  merchantScopeChecks=len(scope['checks']), databaseMigration='V2',
                  platformHealthy=True, publishedPorts={'gateway': [18080]}, databaseDowngraded=False)
    (ROOT / 'docs/verification/platform-shop-audit-rollback.json').write_text(
        json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print('PASS: previous platform rejected SHOP; current platform recovered, persisted once and passed scope checks.')


if __name__ == '__main__':
    main()
