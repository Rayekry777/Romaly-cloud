"""Audit query parity; seed only fresh fixtures using each service's own account."""
import secrets

PATH = '/v1/admin/audit-logs'


def exercise(request, identity_db, audit_db=None, settle_audits=None):
    audit_db = audit_db or identity_db
    cases, tokens, names = [], {}, {}
    for label, role, forced in [('root','PLATFORM_ADMIN',0),('finance','FINANCE',0),
                               ('reviewer','MERCHANT_REVIEWER',0),('support','CUSTOMER_SERVICE',0),
                               ('forced','PLATFORM_ADMIN',1)]:
        name = 'audit-' + secrets.token_hex(9)
        with identity_db.cursor() as cur:
            cur.execute('INSERT INTO admin_user(username,password_hash,display_name,role,status,force_password_change,version) '
                'VALUES(%s,%s,%s,%s,%s,%s,0)',(name,
                '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO','审计查询验收',role,'ACTIVE',forced))
        names[label] = name
        tokens[label] = request('POST','/v1/admin/auth/login',dict(username=name,password='Roamly123'))['data']['token']
    if settle_audits: settle_audits()
    ids = []
    with audit_db.cursor() as cur:
        for actor, actor_id, result, reason in [('ADMIN',9007199254740993,'SUCCEEDED','验收通过'),
                ('MERCHANT',9007199254740994,'FAILED','业务事务已回滚'),('SYSTEM',None,'SUCCEEDED',None)]:
            cur.execute('INSERT INTO operation_audit_log(actor_type,actor_id,action,object_type,object_id,result,reason,trace_id,create_time) '
                "VALUES(%s,%s,'AUDIT_QUERY_VERIFICATION','VERIFICATION',%s,%s,%s,NULL,'2037-12-31 23:59:58')",
                (actor,actor_id,'9007199254740995',result,reason))
            ids.append(str(cur.lastrowid))

    def case(name, query='', token=None, status=200, code=None):
        value = request('GET',PATH+query,token=token,expected=status)
        if code: assert value['code'] == code, name
        item = dict(name=name,method='GET',path=PATH,status=status,errorCode=code)
        if status >= 400:
            item['errorBody'] = value
        cases.append(item)
        return value

    case('anonymous',status=401,code='UNAUTHORIZED')
    case('anonymous-invalid-page','?page=0',status=401,code='UNAUTHORIZED')
    for label in ['finance','reviewer','support']:
        case(label+'-forbidden',token=tokens[label],status=403,code='ADMIN_FORBIDDEN')
    case('forced-password',token=tokens['forced'],status=403,code='PASSWORD_CHANGE_REQUIRED')
    case('forced-password-before-validation','?page=0',tokens['forced'],403,'PASSWORD_CHANGE_REQUIRED')
    for query in ['?page=0','?page=-1','?size=0','?size=101','?page=abc','?page=2147483648']:
        case('invalid-'+query,query,tokens['root'],400,
             'INVALID_PARAMETER' if query.endswith(('abc','2147483648')) else 'VALIDATION_FAILED')
    case('validation-before-audit-permission','?page=0',tokens['finance'],400,'VALIDATION_FAILED')
    for page,size,query in [(1,20,''),(1,2,'?size=2'),(2,2,'?page=2&size=2'),
                           (1,100,'?size=100'),(2147483647,100,'?page=2147483647&size=100')]:
        data=case('page-'+str(page)+'-'+str(size),query,tokens['root'])['data']
        with audit_db.cursor() as cur:
            cur.execute('SELECT COUNT(*) FROM operation_audit_log'); total=cur.fetchone()[0]
            cur.execute('SELECT id,actor_type,actor_id,action,object_type,object_id,result,reason,trace_id,create_time '
                        'FROM operation_audit_log ORDER BY create_time DESC,id DESC LIMIT %s OFFSET %s',(size,(page-1)*size))
            expected=[]
            keys=['id','actorType','actorId','action','objectType','objectId','result','reason','traceId','createTime']
            for row in cur.fetchall():
                values=list(row)
                values[0]=str(values[0]); values[2]=str(values[2]) if values[2] is not None else None
                values[9]=values[9].isoformat(timespec='seconds')
                expected.append({k:v for k,v in zip(keys,values) if v is not None})
        assert data['page'] == page and data['size'] == size and data['total'] == total, 'Audit page metadata differs from facts'
        assert data['items'] == expected, 'Audit rows or paging differ from facts'
        if page==1: assert [x['id'] for x in data['items'][:min(size,3)]] == list(reversed(ids))[:min(size,3)]
        cases[-1].update(page=page,size=size,rowsMatchDatabase=True,nullFieldsOmitted=True,stringIdentifiers=True)
    with identity_db.cursor() as cur:
        cur.execute("UPDATE admin_user SET role='FINANCE' WHERE username=%s",(names['root'],))
    case('role-change-immediate',token=tokens['root'],status=403,code='ADMIN_FORBIDDEN')
    with identity_db.cursor() as cur:
        cur.execute("UPDATE admin_user SET status='DISABLED' WHERE username=%s",(names['root'],))
    case('disabled-immediate',token=tokens['root'],status=401,code='UNAUTHORIZED')
    phone='135'+f'{secrets.randbelow(100_000_000):08d}'
    request('POST','/v1/auth/sms-codes',dict(phone=phone,scene='REGISTRATION'),expected=204)
    token=request('POST','/v1/auth/registrations',dict(phone=phone,code='123456',password='AuditTest123',confirmPassword='AuditTest123'))['data']['accessToken']
    case('consumer-domain-denied',token=token,status=401,code='UNAUTHORIZED')
    request('POST','/v1/admin/auth/logout',token=tokens['finance'],expected=204)
    case('logout-immediate',token=tokens['finance'],status=401,code='UNAUTHORIZED')
    return cases
