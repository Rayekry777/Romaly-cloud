"""Initialize only the isolated Nacos namespace/account and verify authorization without printing tokens."""
import json
from pathlib import Path
import urllib.error
import urllib.parse
import urllib.request
from remote import connect, REMOTE_ROOT
from vm_tunnel import container_ip, forward

ROOT=Path(__file__).resolve().parents[1]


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


def verify():
    with connect() as client:
        with client.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT+'/nacos/.env') as stream:
                values=dict(line.split('=',1) for line in stream.read().decode().splitlines())
        with forward(client,container_ip(client,'roamly-cloud-nacos-1'),8848) as port:
            base=f'http://127.0.0.1:{port}/nacos'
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
        content='NACOS_SERVER_ADDR=nacos:8848\nNACOS_USERNAME=roamly-discovery\nNACOS_PASSWORD='+values['NACOS_PASSWORD']+'\n'
        with client.open_sftp() as sftp:
            path=REMOTE_ROOT+'/nacos/client.env'
            try:
                with sftp.open(path) as stream: existing=stream.read().decode()
                if existing!=content: raise RuntimeError('Existing client configuration differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path,'wx') as stream:
                    sftp.chmod(path,0o600); stream.write(content)
            if sftp.stat(path).st_mode & 0o077: raise RuntimeError('Nacos client configuration requires mode 600')
            with sftp.open(REMOTE_ROOT+'/nacos-verified.json') as stream: evidence=json.loads(stream.read())
        evidence.update(namespace='roamly-dev',restrictedClientUser=True,adminApiDenied=True,
                        otherNamespaceDenied=True,anonymousDenied=True,serviceRegistrationVerified=False)
        (ROOT/'docs/verification/nacos-authorization.json').write_text(json.dumps(evidence,indent=2)+'\n',encoding='utf-8')
    print('PASS: Nacos auth, isolated namespace and restricted client; anonymous/admin/cross-namespace access denied.')


if __name__=='__main__': verify()
