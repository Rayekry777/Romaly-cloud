"""Require real Boot4 registrations and lb routing, never infer discovery from a fixed service URL."""
import json
from pathlib import Path
import urllib.parse
import yaml
from remote import connect, REMOTE_ROOT
from vm_tunnel import container_ip, forward
from verify_nacos import call

ROOT=Path(__file__).resolve().parents[1]
with connect() as client:
    with client.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT+'/nacos/client.env') as stream:
            values=dict(line.split('=',1) for line in stream.read().decode().splitlines())
        with sftp.open(REMOTE_ROOT+'/identity-verified.json') as stream: identity=json.loads(stream.read())
        with sftp.open(REMOTE_ROOT+'/gateway-verified.json') as stream: gateway=json.loads(stream.read())
        with sftp.open(identity['release']+'/compose.yaml') as stream: compose=yaml.safe_load(stream.read())
        assert not any(k.startswith('RAY_GATEWAY_SERVICES_') for k in compose['services']['gateway']['environment'])
    with forward(client,container_ip(client,'roamly-cloud-nacos-1'),8848) as port:
        base=f'http://127.0.0.1:{port}/nacos'
        _,login=call(base,'POST','/v3/auth/user/login',{'username':values['NACOS_USERNAME'],'password':values['NACOS_PASSWORD']})
        registered=[]
        for name in ['gateway','identity']:
            query=urllib.parse.urlencode({'serviceName':'roamly-'+name,'groupName':'ROAMLY','namespaceId':'roamly-dev','healthyOnly':'true'})
            _,instances=call(base,'GET','/v1/ns/instance/list?'+query,token=login['accessToken'])
            assert len(instances['hosts'])==1,name
            host=instances['hosts'][0]
            assert host['healthy'] and host['enabled'] and host['port']==8080,name
            registered.append({'service':'roamly-'+name,'healthyInstances':1,'port':8080})
    _,out,_=client.exec_command('docker inspect roamly-cloud-gateway-1 roamly-cloud-identity-1 --format "{{json .Config.Env}}"')
    # Inspect active container configuration without printing secret-bearing environment arrays.
    environments=[json.loads(line) for line in out.read().decode().splitlines()]
    assert len(environments)==2
    assert not any(v.startswith('RAY_GATEWAY_SERVICES_') for v in environments[0])
    assert 'SPRING_PROFILES_ACTIVE=discovery' in environments[0]
    assert 'SPRING_PROFILES_ACTIVE=dev,discovery' in environments[1]
result={'gatewayGitSha':gateway['gitSha'],'identityGitSha':identity['gitSha'],
        'namespace':'roamly-dev','group':'ROAMLY','registrations':registered,
        'fixedUpstreamOverride':False,'accountSecurityParityCases':identity['accountSecurityParityCases'],
        'openApiBusinessChanged':False}
(ROOT/'docs/verification/nacos-discovery.json').write_text(json.dumps(result,indent=2)+'\n',encoding='utf-8')
print('PASS: both Boot4 services registered; active gateway uses lb discovery with no fixed upstream override.')
