"""Same real auth operations and audit facts on isolated monolith and microservices."""
import hashlib
import json
import secrets
import time


def exercise(request,identity_db,audit_db=None):
    audit_db=audit_db or identity_db
    names={label:'audit-auth-'+secrets.token_hex(7) for label in ['active','disabled','unknown']}
    ids={}
    with identity_db.cursor() as cur:
        for label in ['active','disabled']:
            cur.execute('INSERT INTO admin_user(username,password_hash,display_name,role,status,force_password_change,version) VALUES (%s,%s,%s,%s,%s,0,0)',
                (names[label],'$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO','审计生产验收','PLATFORM_ADMIN','ACTIVE' if label=='active' else 'DISABLED'))
            ids[label]=str(cur.lastrowid)
    digest=hashlib.sha256(names['unknown'].encode()).hexdigest()[:32]
    cases=[]
    expected=[]
    def fact(label,action,result,reason=None):
        expected.append(dict(actorType='ADMIN',actorId=None if label=='unknown' else '<'+label+'>',action=action,objectType='ADMIN_USER',objectId='<'+label+'>',result=result,reason=reason,traceId=None))
    def call(label,method,path,body=None,token=None,status=200,code=None):
        value=request(method,path,body,token,status)
        if code: assert value['code']==code,label
        cases.append(dict(name=label,status=status,code=code))
        return value
    login='/v1/admin/auth/login';password='/v1/admin/auth/password'
    token=call('login','POST',login,dict(username=names['active'].upper(),password='Roamly123'))['data']['token'];fact('active','ADMIN_LOGIN','SUCCEEDED')
    call('invalid-new-password','PUT',password,dict(currentPassword='Roamly123',newPassword='weak'),token,400,'VALIDATION_FAILED')
    call('wrong-current-password','PUT',password,dict(currentPassword='Wrong123',newPassword='Changed123'),token,400,'CURRENT_PASSWORD_INVALID');fact('active','ADMIN_PASSWORD_CHANGE','FAILED','业务事务已回滚')
    call('unchanged-password','PUT',password,dict(currentPassword='Roamly123',newPassword='Roamly123'),token,400,'PASSWORD_UNCHANGED');fact('active','ADMIN_PASSWORD_CHANGE','FAILED','业务事务已回滚')
    call('committed-password','PUT',password,dict(currentPassword='Roamly123',newPassword='Changed123'),token,204);fact('active','ADMIN_PASSWORD_CHANGE','SUCCEEDED')
    call('old-password-denied','POST',login,dict(username=names['active'],password='Roamly123'),status=401,code='AUTHENTICATION_FAILED');fact('active','ADMIN_LOGIN','FAILED','用户名、密码或账号状态无效')
    token=call('new-password-login','POST',login,dict(username=names['active'],password='Changed123'))['data']['token'];fact('active','ADMIN_LOGIN','SUCCEEDED')
    call('logout','POST','/v1/admin/auth/logout',token=token,status=204);fact('active','ADMIN_LOGOUT','SUCCEEDED')
    for attempt in range(6):
        call('unknown-login-'+str(attempt+1),'POST',login,dict(username=names['unknown'],password='Wrong123'),status=401 if attempt<4 else 429,code='AUTHENTICATION_FAILED' if attempt<4 else 'ADMIN_ACCOUNT_LOCKED')
        fact('unknown','ADMIN_LOGIN','FAILED','登录尝试过于频繁' if attempt==5 else '用户名、密码或账号状态无效')
    call('disabled-login','POST',login,dict(username=names['disabled'],password='Roamly123'),status=401,code='AUTHENTICATION_FAILED');fact('disabled','ADMIN_LOGIN','FAILED','用户名、密码或账号状态无效')
    mapping={ids['active']:'<active>',ids['disabled']:'<disabled>',digest:'<unknown>'}
    deadline=time.monotonic()+45
    while True:
        with audit_db.cursor() as cur:
            cur.execute('SELECT actor_type,CAST(actor_id AS CHAR),action,object_type,object_id,result,reason,trace_id FROM operation_audit_log WHERE object_type=%s AND object_id IN (%s,%s,%s)',('ADMIN_USER',*mapping.keys()))
            actual=[]
            for row in cur.fetchall():
                values=list(row);values[1]=mapping.get(values[1],values[1]);values[4]=mapping.get(values[4],values[4])
                actual.append(dict(zip(['actorType','actorId','action','objectType','objectId','result','reason','traceId'],values)))
        if len(actual)>=len(expected): break
        assert time.monotonic()<deadline,'Audit facts did not arrive within verification window'
        time.sleep(0.25)
    order=lambda row:json.dumps(row,ensure_ascii=False,sort_keys=True)
    assert sorted(actual,key=order)==sorted(expected,key=order),'Original auth audit facts differ'
    cases.append(dict(name='audit-facts',count=len(actual),rows=sorted(actual,key=order),noRawUsernameOrPassword=True))
    return cases
