"""Rehearse an image/config rollback and restoration while retaining a newly registered account."""
import argparse
import json
from pathlib import Path
import re
import time
import urllib.request
import urllib.error
from remote import connect,execute,REMOTE_ROOT,HOST

ROOT=Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--previous-sha',required=True)
args=parser.parse_args()
if not re.fullmatch('[a-f0-9]{40}',args.previous_sha): raise SystemExit('Expected a full previously verified Git SHA')

def request(path,body=None,token=None,method='POST',expected=200):
    headers={'Content-Type':'application/json'}
    if token: headers['Authorization']='Bearer '+token
    req=urllib.request.Request(f'http://{HOST}:18080/api/v1/auth/'+path,
        data=None if body is None else json.dumps(body).encode(),headers=headers,method=method)
    try: response=urllib.request.urlopen(req,timeout=20)
    except urllib.error.HTTPError as error: response=error
    payload=response.read()
    if response.status!=expected: raise RuntimeError('Rollback HTTP verification failed at '+path)
    return json.loads(payload) if payload else None

with connect() as client:
    with client.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT+'/identity-verified.json') as f: latest=json.loads(f.read())
        previous=REMOTE_ROOT+'/releases/'+args.previous_sha+'/identity'
        sftp.stat(previous+'/compose.yaml')
    if latest['gitSha']==args.previous_sha: raise SystemExit('Rollback requires two distinct releases')
    if not re.fullmatch(REMOTE_ROOT+r'/releases/[a-f0-9]{40}/identity',latest['release']): raise RuntimeError('Invalid latest release path')
    phone='135'+str(time.time_ns())[-8:]
    request('sms-codes',{'phone':phone,'scene':'REGISTRATION'},expected=204)
    request('registrations',{'phone':phone,'code':'123456','password':'Rollback123','confirmPassword':'Rollback123'})
    def deploy(release):
        if execute(client,f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env config --quiet && docker compose --env-file {REMOTE_ROOT}/core/.env up -d --no-deps --wait --wait-timeout 180 identity gateway'):
            raise RuntimeError('Release failed readiness')
    def verify(expected_sha):
        _,out,_=client.exec_command('docker inspect -f \'{{index .Config.Labels "org.opencontainers.image.revision"}}\' roamly-cloud-identity-1')
        assert out.read().decode().strip()==expected_sha
        session=request('password-sessions',{'phone':phone,'password':'Rollback123'})
        request('session',token=session['data']['accessToken'],method='DELETE',expected=204)
    try:
        deploy(previous);verify(args.previous_sha)
    finally:
        deploy(latest['release'])
    verify(latest['gitSha'])
    evidence={'rolledBackFrom':latest['gitSha'],'rolledBackTo':args.previous_sha,'restoredTo':latest['gitSha'],
        'accountCreatedBeforeRollbackRemainsUsable':True,'previousAndRestoredHealthVerified':True,
        'databaseDowngradePerformed':False,'dataVolumesRemoved':False}
    (ROOT/'docs/verification/identity-rollback.json').write_text(json.dumps(evidence,indent=2)+'\n',encoding='utf-8')
    print('PASS: rollback to previous SHA and restore latest SHA; original account remains usable, no database downgrade or volume removal.')
