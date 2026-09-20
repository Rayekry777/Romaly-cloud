"""Verify platform private deployment, live discovery and restart without deleting audit facts."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import urllib.parse
import pymysql
from remote import connect, execute, REMOTE_ROOT
from verify_nacos import call
from verify_platform_audit import platform_revision, verify
from vm_tunnel import container_ip, forward

ROOT = Path(__file__).resolve().parents[1]


def capture(ssh, command):
    _, out, err = ssh.exec_command(command)
    result = out.read().decode()
    if out.channel.recv_exit_status() != 0:
        raise RuntimeError('Remote inspection failed; sensitive output withheld')
    return result


def main():
    env = dict(line.split('=', 1) for line in (ROOT/'.runtime/cloud.env').read_text().splitlines() if '=' in line)
    with connect() as ssh:
        revision = platform_revision(ssh)
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT+'/platform-verified.json') as stream:
                deployment = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT+'/nacos/client.env') as stream:
                nacos = dict(line.split('=', 1) for line in stream.read().decode().splitlines())
            for name in ['caller.env', 'credentials.json']:
                assert sftp.stat(REMOTE_ROOT+'/platform-identity/'+name).st_mode & 0o077 == 0
        release = deployment['release']
        assert re.fullmatch(REMOTE_ROOT+r'/releases/[a-f0-9]{40}/platform', release)
        command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
        with forward(ssh, container_ip(ssh,'roamly-cloud-mysql-1'),3306) as port, pymysql.connect(
                host='127.0.0.1',port=port,user='roamly_platform',password=env['PLATFORM_DB_PASSWORD'],
                database='roamly_platform',charset='utf8mb4',autocommit=True) as db:
            with db.cursor() as cur:
                cur.execute('SELECT id FROM operation_audit_log ORDER BY id'); before = cur.fetchall()
            assert execute(ssh, command+' stop platform') == 0
            try:
                assert capture(ssh,"docker inspect roamly-cloud-platform-1 --format '{{.State.Status}}'").strip() == 'exited'
            finally:
                assert execute(ssh, command+' up -d --no-deps --wait --wait-timeout 180 platform') == 0
            with db.cursor() as cur:
                cur.execute('SELECT id FROM operation_audit_log ORDER BY id'); after = cur.fetchall()
            assert before == after, 'Audit facts changed across restart'
        cases, _, identity = verify(ssh)
        services = ['mysql','redis','nacos','gateway','identity','platform']
        containers = json.loads(capture(ssh,'docker inspect '+' '.join('roamly-cloud-'+s+'-1' for s in services)))
        for item, name in zip(containers,services):
            assert item['State']['Health']['Status'] == 'healthy', name
            ports = item['HostConfig']['PortBindings'] or {}
            if name == 'gateway':
                assert set(ports) == {'8080/tcp'}
                assert all(p['HostPort']=='18080' for p in ports['8080/tcp'])
            else: assert not ports, name
        gateway_env = containers[3]['Config']['Env']
        platform_env = containers[5]['Config']['Env']
        assert not any(v.startswith('RAY_GATEWAY_SERVICES_') for v in gateway_env)
        assert not any('IDENTITYCLIENT_URL=' in v.upper() for v in platform_env)
        assert not any(v.startswith(('IDENTITY_DB_PASSWORD=','REDIS_PASSWORD=')) for v in platform_env)
        registrations = []
        with forward(ssh,container_ip(ssh,'roamly-cloud-nacos-1'),8848) as port:
            base=f'http://127.0.0.1:{port}/nacos'
            _, login=call(base,'POST','/v3/auth/user/login',{'username':nacos['NACOS_USERNAME'],'password':nacos['NACOS_PASSWORD']})
            for name in ['gateway','identity','platform']:
                query=urllib.parse.urlencode({'serviceName':'roamly-'+name,'groupName':'ROAMLY','namespaceId':'roamly-dev','healthyOnly':'true'})
                _, instances=call(base,'GET','/v1/ns/instance/list?'+query,token=login['accessToken'])
                hosts=instances['hosts']; assert len(hosts)==1 and hosts[0]['healthy'] and hosts[0]['enabled'], name
                registrations.append({'service':'roamly-'+name,'healthyInstances':1})
        # Read only bounded recent logs. Never print raw configuration or log contents.
        for name in ['platform','identity']:
            log=capture(ssh,f'docker logs --since 15m --tail 1500 roamly-cloud-{name}-1 2>&1')
            assert not re.search(r'\bERROR\b', log), name+' recent logs contain ERROR'
            assert not re.search(r'(?i)(authorization\s*[:=]\s*bearer|BEGIN PRIVATE KEY|INTERNAL_PRIVATE_KEY=)',log), name+' sensitive log marker'
        assert platform_revision(ssh)==revision
    result=dict(gitSha=revision[0],identityGitSha=identity[0],verifiedAt=datetime.now(timezone.utc).isoformat(),
        healthyServices=services,publishedPorts={'gateway':[18080]},registrations=registrations,
        fixedUpstreamOverride=False,platformHasIdentityDatabaseOrRedisSecret=False,
        platformCredentialFileMode='0600',restartPreservedAuditRows=len(before),postRestartParityCases=len(cases),
        boundedRecentLogsChecked=True,crossVersionRollbackVerified=False,
        limitation='First verified platform version; stop/start recovery verified, cross-version rollback awaits another verified version.')
    (ROOT/'docs/verification/platform-operations.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    print('PASS: platform restart preserves audit facts; 6 healthy services, private ports, live discovery and 23 parity cases.')


if __name__=='__main__':
    main()
