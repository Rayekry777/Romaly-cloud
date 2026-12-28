import urllib.request,urllib.parse,urllib.error,json,sys
from infra import secret,run
base='http://'+run('docker','inspect','-f','{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}','roamly-cloud-nacos-1')+':8848/nacos'
values={'NACOS_ADMIN_PASSWORD':secret('nacos-admin'),'NACOS_PASSWORD':secret('nacos-client')}
def call(base,method,path,body=None,token=None,expected=(200,)):
    headers={}
    if token: headers['Authorization']='Bearer '+token
    data=None if body is None else urllib.parse.urlencode(body).encode()
    request=urllib.request.Request(base+path,data=data,headers=headers,method=method)
    try: response=urllib.request.urlopen(request,timeout=15)
    except urllib.error.HTTPError as error: response=error
    raw=response.read()
    # Error response text and URLs may carry secrets; report only route and status.
    if response.status not in expected: raise RuntimeError(f'Nacos {method} {path.split("?")[0]}: status {response.status}')
    value=json.loads(raw) if raw else None
    return response.status,value


call(base,'POST','/v3/auth/user/admin',{'password':values['NACOS_ADMIN_PASSWORD']},expected=(200,409))
_,login=call(base,'POST','/v3/auth/user/login',{'username':'nacos','password':values['NACOS_ADMIN_PASSWORD']})
admin=login['accessToken']
_,namespaces=call(base,'GET','/v3/admin/core/namespace/list',token=admin)
if not any(item['namespace']=='roamly-dev' for item in namespaces['data']):
    _,created=call(base,'POST','/v3/admin/core/namespace',
        {'namespaceId':'roamly-dev','namespaceName':'roamly-dev','namespaceDesc':'Isolated microservice test'},admin)
    assert created['code']==0
_,users=call(base,'GET','/v3/auth/user/list?pageNo=1&pageSize=100&username=roamly-discovery&search=accurate',token=admin)
if not users['data']['pageItems']:
    _,created=call(base,'POST','/v3/auth/user',{'username':'roamly-discovery','password':values['NACOS_PASSWORD']},admin)
    assert created['code']==0
role='ROAMLY_DEV_SERVICES'
_,roles=call(base,'GET','/v3/auth/role/list?pageNo=1&pageSize=100&username=roamly-discovery',token=admin)
if not any(item['role']==role for item in roles['data']['pageItems']):
    _,created=call(base,'POST','/v3/auth/role',{'username':'roamly-discovery','role':role},admin)
    assert created['code']==0
_,permissions=call(base,'GET',f'/v3/auth/permission/list?pageNo=1&pageSize=100&role={role}',token=admin)
resource='roamly-dev:*:*'
if not any(item['resource']==resource and item['action']=='rw' for item in permissions['data']['pageItems']):
    _,created=call(base,'POST','/v3/auth/permission',{'role':role,'resource':resource,'action':'rw'},admin)
    assert created['code']==0
_,login=call(base,'POST','/v3/auth/user/login',{'username':'roamly-discovery','password':values['NACOS_PASSWORD']})
token=login['accessToken']
assert login['globalAdmin'] is False
call(base,'GET','/v3/auth/user/list?pageNo=1&pageSize=10',token=token,expected=(403,))
call(base,'GET','/v3/admin/core/namespace/list',expected=(403,))
# The v1 naming client API remains the protocol used by the official client.
call(base,'GET','/v1/ns/instance/list?serviceName=roamly-identity&namespaceId=roamly-dev',token=token)
call(base,'GET','/v1/ns/instance/list?serviceName=roamly-identity&namespaceId=unrelated',token=token,expected=(403,))
print('Nacos developer namespace and ACL verified')
_,res=call(base,'GET','/v1/ns/service/list?pageNo=1&pageSize=100&groupName=ROAMLY&namespaceId=roamly-dev',token=token)
print(res.get('doms'))
