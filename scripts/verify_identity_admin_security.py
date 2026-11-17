"""Verify admin password rules through Gateway using identity-owned test fixtures."""
from datetime import datetime, timezone
import json
from pathlib import Path
import pymysql
from identity_admin_security_scenarios import exercise
from remote import connect
from vm_tunnel import container_ip, forward
from verify_identity_profile_runtime import request, deployed_revision

ROOT = Path(__file__).resolve().parents[1]

if __name__ == '__main__':
    env = dict(line.split('=', 1) for line in (ROOT / '.runtime/cloud.env').read_text().splitlines() if '=' in line)
    baseline = json.loads((ROOT / 'docs/baseline/identity-admin-security-samples.json').read_text(encoding='utf-8'))
    with connect() as ssh, forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        revision = deployed_revision(ssh)
        with pymysql.connect(host='127.0.0.1', port=port, user='roamly_identity',
                password=env['IDENTITY_DB_PASSWORD'], database='roamly_identity',
                charset='utf8mb4', autocommit=True) as db:
            cases = exercise(request, db)
        assert cases == baseline['cases'], 'Administrator HTTP behavior differs from the isolated monolith'
        assert deployed_revision(ssh) == revision, 'Deployment changed during verification'
    evidence = dict(gitSha=revision[0], imageId=revision[1], baselineCommit=baseline['sourceCommit'],
        verifiedAt=datetime.now(timezone.utc).isoformat(), transport='VM_GATEWAY_HTTP', cases=cases,
        allMatched=True, sensitiveDataStored=False, existingAdministratorsModified=False,
        databaseChecks=['password version increments once', 'forced-change flag cleared'],
        notVerified=['platform audit delivery', 'realtime session disconnection', 'shared Redis outage on VM'])
    (ROOT / 'docs/verification/identity-admin-security.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(f'PASS: {len(cases)} administrator password/session cases match the isolated monolith.')
