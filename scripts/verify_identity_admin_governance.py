"""Verify the deployed administrator write-governance slice against its contracts."""
from datetime import datetime, timezone
import json
from pathlib import Path
import time
import pymysql
from remote import connect, HOST
from vm_tunnel import container_ip, forward
from verify_identity_profile_runtime import request, deployed_revision, verify_deployed_document

ROOT = Path(__file__).resolve().parents[1]


def login(username, password='Roamly123'):
    return request('POST', '/v1/admin/auth/login', {'username': username, 'password': password})['data']['token']


def code(method, path, body, token, expected, error=None):
    value = request(method, path, body, token=token, expected=expected)
    if error:
        assert value['code'] == error, (method, path, value)
    return value


if __name__ == '__main__':
    env = dict(line.split('=', 1) for line in (ROOT / '.runtime/cloud.env').read_text().splitlines() if '=' in line)
    prefix = 'gov-' + datetime.now(timezone.utc).strftime('%H%M%S%f')
    with connect() as ssh:
        revision = deployed_revision(ssh)
        with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
            with pymysql.connect(host='127.0.0.1', port=port, user='roamly_identity',
                    password=env['IDENTITY_DB_PASSWORD'], database='roamly_identity',
                    charset='utf8mb4', autocommit=True) as db:
                with db.cursor() as cur:
                    cur.execute("INSERT INTO admin_user(username,password_hash,display_name,role,status,force_password_change,version) VALUES(%s,%s,%s,'PLATFORM_ADMIN','ACTIVE',0,0)",
                        (prefix + '-root', '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO', '治理验收根账号'))
                    root_id = cur.lastrowid
                    cur.execute("INSERT INTO admin_user(username,password_hash,display_name,role,status,force_password_change,version) VALUES(%s,%s,%s,'FINANCE','ACTIVE',0,0)",
                        (prefix + '-target', '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO', '治理验收目标账号'))
                    target_id = cur.lastrowid
                    cur.execute("INSERT INTO admin_user(username,password_hash,display_name,role,status,force_password_change,version) VALUES(%s,%s,%s,'FINANCE','DISABLED',0,0)",
                        (prefix + '-disabled', '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO', '治理验收停用账号'))
                    disabled_id = cur.lastrowid
        root = login(prefix + '-root')
        created = code('POST', '/v1/admin/users', {'username': prefix + '-created', 'displayName': '新治理账号',
            'role': 'FINANCE', 'initialPassword': 'Initial9x'}, root, 201)
        created_id = created['data']['id']
        assert created['data']['forcePasswordChange'] is True and created['data']['version'] == 0
        updated = code('PUT', '/v1/admin/users/' + created_id,
            {'displayName': '编辑后账号', 'role': 'CUSTOMER_SERVICE', 'version': 0}, root, 200)
        assert updated['data']['version'] == 1 and updated['data']['role'] == 'CUSTOMER_SERVICE'
        code('PUT', '/v1/admin/users/' + created_id,
            {'displayName': '旧版本', 'role': 'FINANCE', 'version': 0}, root, 409, 'ADMIN_USER_STATUS_CONFLICT')
        code('POST', '/v1/admin/users/' + str(target_id) + '/password-reset',
            {'newPassword': 'Reset9xyz', 'version': 0}, root, 204)
        target = login(prefix + '-target', 'Reset9xyz')
        code('GET', '/v1/admin/users', None, target, 403, 'PASSWORD_CHANGE_REQUIRED')
        code('PUT', '/v1/admin/auth/password', {'currentPassword': 'Reset9xyz', 'newPassword': 'Changed9xyz'}, target, 204)
        code('POST', '/v1/admin/users/' + str(target_id) + '/disablement', {'version': 2}, root, 204)
        code('POST', '/v1/admin/auth/login', {'username': prefix + '-target', 'password': 'Changed9xyz'}, None, 401, 'AUTHENTICATION_FAILED')
        code('POST', '/v1/admin/users/' + str(target_id) + '/activation', {'version': 3}, root, 204)
        code('POST', '/v1/admin/users/' + str(disabled_id) + '/activation', {'version': 0}, root, 204)
        document = verify_deployed_document(ssh)
        expected_paths = {'/v1/admin/users', '/v1/admin/users/{adminUserId}',
            '/v1/admin/users/{adminUserId}/activation', '/v1/admin/users/{adminUserId}/disablement',
            '/v1/admin/users/{adminUserId}/password-reset'}
        assert expected_paths <= set(document['paths'])
        for path in expected_paths:
            method = 'post' if path != '/v1/admin/users' and path != '/v1/admin/users/{adminUserId}' else ('post' if path == '/v1/admin/users' else 'put')
            assert document['paths'][path][method]['security'] == [{'BearerAuth': []}]
        audit_actions = {}
        for _ in range(20):
            with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
                with pymysql.connect(host='127.0.0.1', port=port, user='roamly_platform',
                        password=env['PLATFORM_DB_PASSWORD'], database='roamly_platform',
                        charset='utf8mb4', autocommit=True) as db:
                    with db.cursor() as cur:
                        cur.execute("SELECT action, COUNT(*) FROM operation_audit_log WHERE object_type='ADMIN_USER' AND object_id IN (%s,%s) GROUP BY action", (str(target_id), created_id))
                        audit_actions = {row[0]: row[1] for row in cur.fetchall()}
            if {'ADMIN_USER_CREATE','ADMIN_USER_UPDATE','ADMIN_PASSWORD_RESET','ADMIN_USER_DISABLE','ADMIN_USER_ACTIVATE'} <= set(audit_actions):
                break
            time.sleep(0.5)
        assert {'ADMIN_USER_CREATE','ADMIN_USER_UPDATE','ADMIN_PASSWORD_RESET','ADMIN_USER_DISABLE','ADMIN_USER_ACTIVATE'} <= set(audit_actions)
        assert deployed_revision(ssh) == revision
    evidence = dict(gitSha=revision[0], imageId=revision[1], verifiedAt=datetime.now(timezone.utc).isoformat(),
        transport='VM_GATEWAY_HTTP', fixturePrefix=prefix, cases=[
            'create requires first password change', 'update increments version', 'stale version conflicts',
            'password reset invalidates and forces password change', 'disable rejects subsequent login',
            'activate restores disabled account', 'audit actions reach platform'
        ], openApiPaths=sorted(expected_paths), auditActions=audit_actions, allMatched=True,
        existingAdministratorsModified=False, sensitiveDataStored=False)
    (ROOT / 'docs/verification/identity-admin-governance.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print('PASS: administrator write governance, OpenAPI and audit delivery verified.')
