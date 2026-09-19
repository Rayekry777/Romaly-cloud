"""Restart only the isolated Nacos container and verify persistent auth plus client re-registration."""
import json
from pathlib import Path
import subprocess
import sys
import time
import urllib.error
import urllib.request
from remote import connect, REMOTE_ROOT, HOST

ROOT=Path(__file__).resolve().parents[1]
with connect() as client:
    _,out,_=client.exec_command('docker restart roamly-cloud-nacos-1')
    if out.channel.recv_exit_status()!=0: raise RuntimeError('Nacos restart failed')
    deadline=time.monotonic()+120
    while time.monotonic()<deadline:
        _,out,_=client.exec_command("docker inspect --format '{{.State.Health.Status}}' roamly-cloud-nacos-1")
        if out.read().decode().strip()=='healthy': break
        time.sleep(2)
    else: raise RuntimeError('Nacos did not recover readiness')
subprocess.run([sys.executable,str(ROOT/'scripts/verify_nacos.py')],cwd=ROOT,check=True)
deadline=time.monotonic()+60
while time.monotonic()<deadline:
    # Registration after a gRPC reconnect is asynchronous. Never print potential credential-bearing output.
    result=subprocess.run([sys.executable,str(ROOT/'scripts/verify_nacos_discovery.py')],cwd=ROOT,capture_output=True)
    if result.returncode==0: break
    time.sleep(2)
else: raise RuntimeError('Clients did not re-register after Nacos restart')
request=urllib.request.Request(f'http://{HOST}:18080/api/v1/auth/sms-codes',
    data=b'{"phone":"invalid","scene":"LOGIN"}',headers={'Content-Type':'application/json'},method='POST')
try: response=urllib.request.urlopen(request,timeout=15)
except urllib.error.HTTPError as error: response=error
assert response.status==400
assert json.loads(response.read())['code']=='VALIDATION_FAILED'
evidence=json.loads((ROOT/'docs/verification/nacos-discovery.json').read_text())
evidence.update(nacosRestarted=True,namespaceAndCredentialsRetained=True,clientsReregistered=True,
                gatewayBusinessRouteAfterRestart=400,volumesReset=False)
(ROOT/'docs/verification/nacos-restart.json').write_text(json.dumps(evidence,indent=2)+'\n',encoding='utf-8')
print('PASS: Nacos restart retained namespace/auth and both clients re-registered; gateway route recovered.')
