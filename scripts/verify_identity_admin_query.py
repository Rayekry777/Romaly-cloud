"""Verify administrator-read parity and capture the actual deployed contract."""
from datetime import datetime, timezone
import json
from pathlib import Path
import pymysql
from identity_admin_query_scenarios import exercise
from remote import connect
from vm_tunnel import container_ip, forward
from verify_identity_profile_runtime import request, deployed_revision, verify_deployed_document

ROOT = Path(__file__).resolve().parents[1]

if __name__ == '__main__':
    env = dict(line.split('=',1) for line in (ROOT / '.runtime/cloud.env').read_text().splitlines() if '=' in line)
    baseline = json.loads((ROOT / 'docs/baseline/identity-admin-query-samples.json').read_text(encoding='utf-8'))
    with connect() as ssh, forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        revision = deployed_revision(ssh)
        with pymysql.connect(host='127.0.0.1',port=port,user='roamly_identity',password=env['IDENTITY_DB_PASSWORD'],
                database='roamly_identity',charset='utf8mb4',autocommit=True) as db:
            cases = exercise(request, db)
        assert cases == baseline['cases'], 'Administrator read behavior differs from the real monolith'
        document = verify_deployed_document(ssh)
        for path in ['/v1/admin/users', '/v1/admin/users/{adminUserId}']:
            assert document['paths'][path]['get']['security'] == [{'BearerAuth': []}]
            assert {'200','400','401','403','500'} <= set(document['paths'][path]['get']['responses'])
        assert '404' in document['paths']['/v1/admin/users/{adminUserId}']['get']['responses']
        assert deployed_revision(ssh) == revision, 'Deployment changed during verification'
    evidence = dict(gitSha=revision[0],imageId=revision[1],baselineCommit=baseline['sourceCommit'],
        verifiedAt=datetime.now(timezone.utc).isoformat(),transport='VM_GATEWAY_HTTP',cases=cases,allMatched=True,
        sensitiveDataStored=False,existingAdministratorsModified=False,deployedOpenApiVerified=True,
        notImplemented=['administrator write governance','platform audit and realtime integration'])
    (ROOT / 'docs/verification/identity-admin-query.json').write_text(
        json.dumps(evidence,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    (ROOT / 'docs/openapi/identity-deployed.json').write_text(
        json.dumps(document,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    print(f'PASS: {len(cases)} administrator read cases match the isolated monolith; deployed OpenAPI verified.')
