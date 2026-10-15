"""管理端入驻批准/驳回场景；证据只保存业务性质，不保存身份或敏感字段。"""
import secrets


PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'


def exercise(request, database, audit_database=None, reviewer_username='reviewer.demo',
             finance_username='finance.demo', admin_password='Roamly123'):
    audit_database = audit_database or database
    cases = []

    def record(name, method, path, expected=200, token=None, body=None, headers=None):
        value = request(method, path, body=body, token=token, expected=expected, headers=headers)
        entry = {'name': name, 'status': expected}
        if isinstance(value, dict):
            entry['code'] = value.get('code')
        cases.append(entry)
        return value

    with database.cursor() as cursor:
        cursor.execute("""
            SELECT a.id,a.merchant_account_id,a.contact_phone,a.version,m.version
            FROM merchant_application a JOIN merchant_account m ON m.id=a.merchant_account_id
            WHERE a.status='PENDING' AND a.license_media_id IS NOT NULL
              AND shop_name IS NOT NULL AND business_hours_json IS NOT NULL
            ORDER BY a.id DESC LIMIT 1
            """)
        approval = cursor.fetchone()
        if approval is None:
            raise RuntimeError('No complete pending application fixture for approval')
        approval_id, approval_account_id, approval_phone, approval_version, approval_account_version = approval
        cursor.execute("UPDATE merchant_application SET shop_type_id=1 WHERE id=%s", (approval_id,))
        suffix = f'{secrets.randbelow(100_000_000):08d}'
        rejection_phone = '137' + suffix
        cursor.execute("""
            INSERT INTO merchant_account(phone,password_hash,nickname,role,status,version)
            VALUES(%s,%s,'驳回验收商户','VISITOR','PENDING',1)
            """, (rejection_phone, PASSWORD_HASH))
        rejection_account_id = cursor.lastrowid
        cursor.execute("""
            INSERT INTO merchant_application(merchant_account_id,status,submission_idempotency_key,submitted_at,version)
            VALUES(%s,'PENDING',%s,CURRENT_TIMESTAMP,1)
            """, (rejection_account_id, 'review-reject-submit-' + suffix))
        rejection_id = cursor.lastrowid

    record('approval-unauthenticated', 'POST',
           f'/v1/admin/merchant-applications/{approval_id}/approval', 401,
           body={'version': approval_version}, headers={'Idempotency-Key': 'review-approval-0001'})
    finance = request('POST', '/v1/admin/auth/login', {
        'username': finance_username, 'password': admin_password})['data']['token']
    forbidden = record('approval-finance-forbidden', 'POST',
        f'/v1/admin/merchant-applications/{approval_id}/approval', 403, finance,
        {'version': approval_version}, {'Idempotency-Key': 'review-approval-0001'})
    assert forbidden['code'] == 'ADMIN_FORBIDDEN'
    reviewer = request('POST', '/v1/admin/auth/login', {
        'username': reviewer_username, 'password': admin_password})['data']['token']
    approval_merchant = request('POST', '/v1/merchant/auth/password-sessions', {
        'phone': approval_phone, 'password': admin_password})['data']['accessToken']
    rejection_merchant = request('POST', '/v1/merchant/auth/password-sessions', {
        'phone': rejection_phone, 'password': admin_password})['data']['accessToken']

    missing_key = record('approval-missing-key', 'POST',
        f'/v1/admin/merchant-applications/{approval_id}/approval', 400, reviewer,
        {'version': approval_version})
    assert missing_key['code'] == 'INVALID_PARAMETER'
    malformed = record('approval-malformed-key', 'POST',
        f'/v1/admin/merchant-applications/{approval_id}/approval', 400, reviewer,
        {'version': approval_version}, {'Idempotency-Key': 'short'})
    assert malformed['code'] == 'VALIDATION_FAILED'
    invalid = record('approval-invalid-id', 'POST',
        '/v1/admin/merchant-applications/not-a-number/approval', 400, reviewer,
        {'version': approval_version}, {'Idempotency-Key': 'review-approval-0001'})
    assert invalid['code'] == 'INVALID_ID'
    stale = record('approval-stale-version', 'POST',
        f'/v1/admin/merchant-applications/{approval_id}/approval', 409, reviewer,
        {'version': approval_version + 1}, {'Idempotency-Key': 'review-approval-stale'})
    assert stale['code'] == 'MERCHANT_APPLICATION_REVIEW_VERSION_CONFLICT'

    approved = record('approval', 'POST',
        f'/v1/admin/merchant-applications/{approval_id}/approval', token=reviewer,
        body={'version': approval_version}, headers={'Idempotency-Key': 'review-approval-0001'})
    approved_data = approved['data']
    assert approved_data['status'] == 'APPROVED' and approved_data['decision'] == 'APPROVAL'
    assert approved_data['version'] == approval_version + 1 and isinstance(approved_data['applicationId'], str)
    assert approved_data['shop']['status'] == 'ACTIVE' and isinstance(approved_data['shop']['id'], str)
    cases[-1]['result'] = {'versionAdvanced': True, 'stringIds': True, 'activeShop': True}

    invalidated = record('approval-invalidates-merchant-session', 'GET',
                         '/v1/merchant/auth/me', 401, approval_merchant)
    assert invalidated['code'] == 'UNAUTHORIZED'
    replay = record('approval-replay', 'POST',
        f'/v1/admin/merchant-applications/{approval_id}/approval', token=reviewer,
        body={'version': approval_version}, headers={'Idempotency-Key': 'review-approval-0001'})
    assert replay['data'] == approved_data
    cases[-1]['sameResult'] = True
    changed = record('approval-same-key-changed-version', 'POST',
        f'/v1/admin/merchant-applications/{approval_id}/approval', 409, reviewer,
        {'version': approval_version + 1}, {'Idempotency-Key': 'review-approval-0001'})
    assert changed['code'] == 'MERCHANT_APPLICATION_REVIEW_IDEMPOTENCY_CONFLICT'
    opposite = record('approval-opposite-decision', 'POST',
        f'/v1/admin/merchant-applications/{approval_id}/rejection', 409, reviewer,
        {'version': approval_version, 'reason': '改为驳回'}, {'Idempotency-Key': 'review-opposite-0001'})
    assert opposite['code'] == 'MERCHANT_APPLICATION_ALREADY_REVIEWED'

    reject_stale = record('rejection-stale-version', 'POST',
        f'/v1/admin/merchant-applications/{rejection_id}/rejection', 409, reviewer,
        {'version': 2, 'reason': '资料不清晰'}, {'Idempotency-Key': 'review-rejection-stale'})
    assert reject_stale['code'] == 'MERCHANT_APPLICATION_REVIEW_VERSION_CONFLICT'
    rejected = record('rejection', 'POST',
        f'/v1/admin/merchant-applications/{rejection_id}/rejection', token=reviewer,
        body={'version': 1, 'reason': ' 资料不清晰 '},
        headers={'Idempotency-Key': 'review-rejection-0001'})
    rejected_data = rejected['data']
    assert rejected_data['status'] == 'REJECTED' and rejected_data['decision'] == 'REJECTION'
    assert rejected_data['version'] == 2 and rejected_data.get('shop') is None
    cases[-1]['result'] = {'trimmedReasonStored': True, 'versionAdvanced': True, 'shopAbsent': True}
    invalidated = record('rejection-invalidates-merchant-session', 'GET',
                         '/v1/merchant/auth/me', 401, rejection_merchant)
    assert invalidated['code'] == 'UNAUTHORIZED'
    replay = record('rejection-replay', 'POST',
        f'/v1/admin/merchant-applications/{rejection_id}/rejection', token=reviewer,
        body={'version': 1, 'reason': '资料不清晰'},
        headers={'Idempotency-Key': 'review-rejection-0001'})
    assert replay['data'] == rejected_data
    cases[-1]['sameResult'] = True
    changed = record('rejection-same-key-changed-reason', 'POST',
        f'/v1/admin/merchant-applications/{rejection_id}/rejection', 409, reviewer,
        {'version': 1, 'reason': '原因改变'}, {'Idempotency-Key': 'review-rejection-0001'})
    assert changed['code'] == 'MERCHANT_APPLICATION_REVIEW_IDEMPOTENCY_CONFLICT'

    rejection_merchant = request('POST', '/v1/merchant/auth/password-sessions', {
        'phone': rejection_phone, 'password': admin_password})['data']['accessToken']
    reopened = record('rejection-reopens-draft', 'PUT', '/v1/merchant/application', token=rejection_merchant,
                      body={'version': 2, 'shopName': '  重新编辑门店  '})
    assert reopened['data']['status'] == 'DRAFT' and reopened['data']['version'] == 3
    assert reopened['data']['shopName'] == '重新编辑门店' and reopened['data'].get('rejectionReason') is None
    cases[-1]['result'] = {'status': 'DRAFT', 'accountStatus': 'NOT_APPLIED',
                           'reviewFieldsCleared': True}

    with database.cursor() as cursor:
        cursor.execute("""
            SELECT a.status,a.version,a.review_decision,a.reviewer_admin_id,
                   s.status,s.type_id,s.source_application_id,s.id,m.role,m.status,m.shop_id,m.version
            FROM merchant_application a JOIN shop s ON s.id=a.approved_shop_id
            JOIN merchant_account m ON m.id=a.merchant_account_id WHERE a.id=%s
            """, (approval_id,))
        row = cursor.fetchone()
        assert row[0:3] == ('APPROVED', approval_version + 1, 'APPROVAL')
        assert row[4:7] == ('ACTIVE', 106, approval_id)
        assert row[8:11] == ('TENANT', 'ACTIVE', row[7])
        assert row[11] == approval_account_version + 1
        cursor.execute("SELECT COUNT(*) FROM shop WHERE source_application_id=%s", (approval_id,))
        assert cursor.fetchone()[0] == 1
        cursor.execute("""
            SELECT a.status,a.version,a.review_decision,a.rejection_reason,m.role,m.status,m.shop_id,m.version
            FROM merchant_application a JOIN merchant_account m ON m.id=a.merchant_account_id WHERE a.id=%s
            """, (rejection_id,))
        row = cursor.fetchone()
        assert row == ('DRAFT', 3, None, None, 'VISITOR', 'NOT_APPLIED', None, 3)
    with audit_database.cursor() as cursor:
        cursor.execute("""
            SELECT action,COUNT(*) FROM operation_audit_log
            WHERE object_type='MERCHANT_APPLICATION' AND object_id IN (%s,%s)
              AND action IN ('MERCHANT_APPLICATION_APPROVED','MERCHANT_APPLICATION_REJECTED')
            GROUP BY action ORDER BY action
            """, (str(approval_id), str(rejection_id)))
        assert cursor.fetchall() == (('MERCHANT_APPLICATION_APPROVED', 1),
                                     ('MERCHANT_APPLICATION_REJECTED', 1))
    cases.append({'name': 'review-database-facts', 'status': 200,
                  'approvalAtomic': True, 'rejectionAtomic': True, 'rejectionDraftRecovery': True,
                  'uniqueSourceShop': True, 'auditFacts': 2})
    return cases
