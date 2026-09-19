"""Verify the VM gateway's TCP client address drives the original Redis login window."""
import hashlib
import json
from pathlib import Path
import secrets
import shlex
import socket
import urllib.error
import urllib.request
from remote import HOST, connect, REMOTE_ROOT

ROOT = Path(__file__).resolve().parents[1]
with socket.create_connection((HOST,18080),timeout=10) as connection:
    address=connection.getsockname()[0]
phone='131'+f'{secrets.randbelow(100_000_000):08d}'
statuses=[]
for attempt in range(5):
    headers={'Content-Type':'application/json','X-Forwarded-For':f'203.0.113.{attempt+1}',
             'Forwarded':f'for=203.0.113.{attempt+1}',
             'X-Roamly-Internal-Client-Address':f'203.0.113.{attempt+1}',
             'X-Roamly-Internal-Client-Proof':'forged'}
    request=urllib.request.Request(f'http://{HOST}:18080/api/v1/auth/password-sessions',
        data=json.dumps(dict(phone=phone,password='Incorrect123')).encode(),headers=headers,method='POST')
    try: response=urllib.request.urlopen(request,timeout=20)
    except urllib.error.HTTPError as error: response=error
    value=json.loads(response.read())
    expected=429 if attempt==4 else 401
    assert response.status==expected,(attempt,response.status)
    assert value['code']==('PASSWORD_LOGIN_LIMITED' if attempt==4 else 'AUTHENTICATION_FAILED')
    statuses.append(response.status)

key='roamly:consumer:password-failure:'+hashlib.sha256((phone+'|'+address).encode()).hexdigest()[:32]
with connect() as client:
    command='REDISCLI_AUTH="$REDIS_PASSWORD" redis-cli --raw GET '+shlex.quote(key)
    _,out,err=client.exec_command('docker exec roamly-cloud-redis-1 sh -c '+shlex.quote(command))
    count=out.read().decode().strip()
    assert out.channel.recv_exit_status()==0 and count=='5','Redis window does not match the real client address'
    with client.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT+'/gateway-verified.json') as stream: gateway=json.loads(stream.read())
        with sftp.open(REMOTE_ROOT+'/identity-verified.json') as stream: identity=json.loads(stream.read())
result={'gatewayGitSha':gateway['gitSha'],'identityGitSha':identity['gitSha'],
        'transport':'VM_GATEWAY_HTTP','statuses':statuses,'realTcpAddressKeyCount':5,
        'forgedHeadersBypassLimit':False,'phoneAndTokenRetained':False}
(ROOT/'docs/verification/gateway-address.json').write_text(json.dumps(result,indent=2)+'\n',encoding='utf-8')
print('PASS: forged forwarding headers cannot evade the five-attempt window; Redis key uses actual TCP client address.')
