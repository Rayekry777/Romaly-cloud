"""Build official checksum-verified Nacos in the verified Java21 base; keep every port internal."""
import base64
import hashlib
import json
from pathlib import Path
import re
import secrets
import subprocess
import tarfile
import urllib.request
import yaml
from remote import connect, execute, REMOTE_ROOT

ROOT=Path(__file__).resolve().parents[1]
VERSION='3.1.1'
CHECKSUM='debde7ee40ecc1d88ee21f7aee87df18e3006cde07482fd81f6a6847f0375442'
URL=f'https://github.com/alibaba/nacos/releases/download/{VERSION}/nacos-server-{VERSION}.tar.gz'
sha=subprocess.check_output(['git','rev-parse','HEAD'],cwd=ROOT,text=True).strip()
if subprocess.check_output(['git','status','--porcelain','--','deploy/nacos','scripts/deploy_nacos.py'],cwd=ROOT,text=True).strip():
    raise SystemExit('Commit Nacos deployment sources before building SHA-tagged image')
archive=ROOT/f'.runtime/nacos-server-{VERSION}.tar.gz'
if not archive.exists():
    with urllib.request.urlopen(URL,timeout=30) as response, archive.open('wb') as output:
        while chunk:=response.read(1024*1024): output.write(chunk)
with archive.open('rb') as stream:
    if hashlib.file_digest(stream,'sha256').hexdigest()!=CHECKSUM:
        raise SystemExit('Official Nacos distribution checksum mismatch')
build=ROOT/'.runtime/nacos-build'
build.mkdir(exist_ok=True)
with tarfile.open(archive) as package:
    # Extract only named regular files; do not trust paths or links in an archive.
    for source,target in [('nacos/target/nacos-server.jar','nacos-server.jar'),
                          ('nacos/conf/application.properties','application.properties'),
                          ('nacos/conf/nacos-logback.xml','nacos-logback.xml')]:
        member=package.getmember(source)
        assert member.isfile()
        (build/target).write_bytes(package.extractfile(member).read())
# Nacos initializes its core SPI from nacos.home/conf/application.properties before
# Spring's additional locations; the required auth placeholders must be in that file.
with (build/'application.properties').open('a',encoding='utf-8') as stream:
    stream.write('\n'+(ROOT/'deploy/nacos/roamly.properties').read_text(encoding='utf-8'))
subprocess.run(['javac','--release','21','-d',str(build),str(ROOT/'deploy/nacos/NacosHealthcheck.java')],check=True)
with connect() as client:
    with client.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT+'/gateway-verified.json') as stream: gateway=json.loads(stream.read())
        base=gateway['baseImage']
        assert re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}',base)
        directory=REMOTE_ROOT+'/nacos'
        release=REMOTE_ROOT+'/releases/'+sha+'/nacos'
        for path in [directory,REMOTE_ROOT+'/releases/'+sha,release]:
            try: sftp.mkdir(path,mode=0o700)
            except IOError: sftp.stat(path)
        try:
            with sftp.open(directory+'/.env') as stream: content=stream.read().decode('ascii')
        except FileNotFoundError:
            values={'NACOS_AUTH_TOKEN':base64.b64encode(secrets.token_bytes(48)).decode(),
                    'NACOS_SERVER_IDENTITY_KEY':'server-'+secrets.token_hex(8),
                    'NACOS_SERVER_IDENTITY_VALUE':secrets.token_hex(32),
                    'NACOS_ADMIN_PASSWORD':secrets.token_hex(24),'NACOS_PASSWORD':secrets.token_hex(24)}
            content=''.join(k+'='+v+'\n' for k,v in values.items())
            with sftp.open(directory+'/.env','wx') as stream:
                sftp.chmod(directory+'/.env',0o600); stream.write(content)
        if sftp.stat(directory+'/.env').st_mode & 0o077: raise RuntimeError('Nacos secrets require mode 600')
        for name in ['nacos-server.jar','application.properties','nacos-logback.xml','NacosHealthcheck.class']:
            sftp.put(str(build/name),release+'/'+name)
        for name in ['Dockerfile','roamly.properties']:
            sftp.put(str(ROOT/'deploy/nacos'/name),release+'/'+name)
        try:
            with sftp.open(REMOTE_ROOT+'/nacos-verified.json') as stream: previous=json.loads(stream.read())
        except FileNotFoundError: previous=None
    if execute(client,f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} --label org.opencontainers.image.revision={sha} -t roamly-nacos:{sha} .'):
        raise SystemExit('Nacos image build failed')
    _,out,_=client.exec_command(f"docker image inspect roamly-nacos:{sha} --format '{{{{.Id}}}}'")
    image=out.read().decode().strip()
    assert re.fullmatch(r'sha256:[a-f0-9]{64}',image)
    compose={'name':'roamly-cloud','services':{'nacos':{
        'image':image,'pull_policy':'never','mem_limit':'768m','restart':'unless-stopped',
        'environment':{k:'${'+k+':?}' for k in ['NACOS_AUTH_TOKEN','NACOS_SERVER_IDENTITY_KEY','NACOS_SERVER_IDENTITY_VALUE']},
        'read_only':True,'tmpfs':['/tmp:rw,noexec,nosuid,size=64m','/opt/nacos/native-tmp:rw,exec,nosuid,nodev,size=64m,uid=10001,gid=10001,mode=0700'],
        'volumes':['nacos-data:/opt/nacos/data','nacos-logs:/opt/nacos/logs'],
        'cap_drop':['ALL'],'security_opt':['no-new-privileges:true'],
        'healthcheck':{'test':['CMD','java','-Xmx32m','-cp','/opt/nacos','NacosHealthcheck'],
                      'interval':'5s','timeout':'4s','retries':40,'start_period':'30s'}}},
        'volumes':{'nacos-data':{},'nacos-logs':{}},
        'networks':{'default':{'external':True,'name':'roamly-cloud_default'}}}
    with client.open_sftp() as sftp:
        with sftp.open(release+'/compose.yaml','w') as stream: stream.write(yaml.safe_dump(compose,sort_keys=False))
    command=f'cd {release} && docker compose --env-file {directory}/.env'
    if execute(client,command+' config --quiet && '+command+' up -d --no-deps --wait --wait-timeout 240 nacos'):
        if previous:
            old=previous['release']; assert old.startswith(REMOTE_ROOT+'/releases/')
            execute(client,f'cd {old} && docker compose --env-file {directory}/.env up -d --no-deps --wait nacos')
        else: execute(client,command+' stop nacos')
        raise SystemExit('Nacos health failed; prior application services and all volumes retained')
    evidence={'gitSha':sha,'imageId':image,'baseImage':base,'release':release,'version':VERSION,
              'distributionUrl':URL,'distributionSha256':CHECKSUM,'readiness':True,'publishedPorts':[],
              'serviceRegistrationVerified':False}
    with client.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT+'/nacos-verified.json','w') as stream: stream.write(json.dumps(evidence,indent=2))
    (ROOT/'docs/verification/nacos-deployment.json').write_text(json.dumps(evidence,indent=2)+'\n',encoding='utf-8')
    print('PASS: checksum-verified official Nacos is healthy with auth enabled and no published ports.')
