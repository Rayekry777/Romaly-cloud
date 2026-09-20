"""Read-only verification of active production audit identities, discovery, queue and private ports."""
from datetime import datetime,timezone
import json
from pathlib import Path
import re
import urllib.parse
import pymysql
from remote import connect,REMOTE_ROOT
from verify_platform_operations import capture
from verify_nacos import call
from verify_identity_audit import wait_for
from verify_identity_profile_runtime import deployed_revision
from verify_platform_audit import platform_revision
from vm_tunnel import container_ip,forward

ROOT=Path(__file__).resolve().parents[1]


def main():
    values=dict(line.split('=',1) for line in (ROOT/'.runtime/cloud.env').read_text().splitlines() if '=' in line)
    services=['mysql','redis','nacos','gateway','identity','platform']
    with connect() as ssh:
        identity_revision=deployed_revision(ssh);platform_version=platform_revision(ssh)
        containers=json.loads(capture(ssh,'docker inspect '+' '.join('roamly-cloud-'+s+'-1' for s in services)))
        for name,item in zip(services,containers):
            assert item['State']['Health']['Status']=='healthy',name
            ports=item['HostConfig']['PortBindings'] or {}
            if name=='gateway': assert set(ports)=={'8080/tcp'} and all(p['HostPort']=='18080' for p in ports['8080/tcp'])
            else: assert not ports,name
        identity_env=dict(v.split('=',1) for v in containers[4]['Config']['Env'])
        platform_env=dict(v.split('=',1) for v in containers[5]['Config']['Env'])
        assert 'PLATFORM_DB_PASSWORD' not in identity_env and 'IDENTITY_DB_PASSWORD' not in platform_env
        assert not any('PLATFORMAUDITCLIENT_URL' in k.upper() for k in identity_env)
        with ssh.open_sftp() as sftp:
            for name in ['caller.env','credentials.json']:
                assert sftp.stat(REMOTE_ROOT+'/identity-audit/'+name).st_mode & 0o077 == 0
            with sftp.open(REMOTE_ROOT+'/identity-audit/credentials.json') as stream: credentials=json.loads(stream.read())
            with sftp.open(REMOTE_ROOT+'/nacos/client.env') as stream: nacos=dict(line.split('=',1) for line in stream.read().decode().splitlines())
        assert identity_env['INTERNAL_PRIVATE_KEY']==credentials['privateKey']
        key=json.loads(platform_env['AUDIT_TRUSTED_KEYS_JSON'])['identity-audit-v1']
        assert key==credentials['trustedKeys']['identity-audit-v1'] and key['scopes']==['platform.audit.identity']
        registrations=[]
        with forward(ssh,container_ip(ssh,'roamly-cloud-nacos-1'),8848) as port:
            base=f'http://127.0.0.1:{port}/nacos'
            _,login=call(base,'POST','/v3/auth/user/login',{'username':nacos['NACOS_USERNAME'],'password':nacos['NACOS_PASSWORD']})
            for service in ['gateway','identity','platform']:
                query=urllib.parse.urlencode(dict(serviceName='roamly-'+service,groupName='ROAMLY',namespaceId='roamly-dev',healthyOnly='true'))
                _,result=call(base,'GET','/v1/ns/instance/list?'+query,token=login['accessToken'])
                assert len(result['hosts'])==1 and result['hosts'][0]['healthy'] and result['hosts'][0]['enabled']
                registrations.append('roamly-'+service)
        with forward(ssh,container_ip(ssh,'roamly-cloud-mysql-1'),3306) as port, pymysql.connect(host='127.0.0.1',port=port,
                user='roamly_identity',password=values['IDENTITY_DB_PASSWORD'],database='roamly_identity',autocommit=True) as db:
            def pending():
                with db.cursor() as cur:
                    cur.execute("SELECT COUNT(*) FROM event_outbox WHERE producer_service='roamly-identity' AND event_type='AdminAuditRecorded' AND delivery_state<>'CONFIRMED'")
                    return cur.fetchone()[0]
            wait_for(pending,lambda n:n==0,'Audit queue not drained')
        for service in ['identity','platform']:
            log=capture(ssh,f'docker logs --since 10m --tail 1500 roamly-cloud-{service}-1 2>&1')
            assert not re.search(r'\bERROR\b|(?i:authorization\s*[:=]\s*bearer|BEGIN PRIVATE KEY|INTERNAL_PRIVATE_KEY=)',log),'Bounded log marker found'
            assert identity_env['INTERNAL_PRIVATE_KEY'] not in log and platform_env['INTERNAL_PRIVATE_KEY'] not in log
        assert deployed_revision(ssh)==identity_revision and platform_revision(ssh)==platform_version
    evidence=dict(identityGitSha=identity_revision[0],platformGitSha=platform_version[0],verifiedAt=datetime.now(timezone.utc).isoformat(),
        healthyServices=services,publishedPorts={'gateway':[18080]},registeredServices=registrations,
        activeProductionKeyMatchesReceiver=True,productionScopes=['platform.audit.identity'],credentialFileMode='0600',
        noForeignDatabaseCredentials=True,noFixedPlatformFeignUrl=True,pendingAuditCommands=0,boundedRecentLogsChecked=True)
    (ROOT/'docs/verification/identity-audit-operations.json').write_text(json.dumps(evidence,indent=2)+'\n',encoding='utf-8')
    print('PASS: active audit keys/scopes, Nacos discovery, drained queue, bounded logs and private ports.')


if __name__=='__main__': main()
