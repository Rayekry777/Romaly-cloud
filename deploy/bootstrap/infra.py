import os, sys, subprocess as sp, json, yaml, secrets, base64
from pathlib import Path
os.umask(0o077)
root=Path(os.environ['ROAMLY_ROOT']).resolve()
images=json.loads((root/'build/deploy/images.lock').read_text())
os.chdir(root)
C=root/'credentials'
D=root/'build/deploy'
domains='identity merchant platform content product trade finance support discovery'.split()
def write(p,t):
 p=Path(p)
 if p.exists() and p.read_text()==t:return
 tmp=p.with_suffix(p.suffix+'.tmp')
 tmp.write_text(t);tmp.replace(p)
def values(p):return dict(l.split('=',1) for l in Path(p).read_text().splitlines() if l and not l.startswith('#'))
def env(p,d):write(p,''.join(k+'='+str(v)+'\n' for k,v in d.items()))
def secret(f):
 p=C/f
 if not p.exists():write(p,secrets.token_hex(24))
 return p.read_text().strip()
def run(*args,stdin=None):
 return sp.check_output(args,input=stdin,text=True,stderr=sp.DEVNULL).strip()
def sql(text):
 return run('docker','exec','-i','roamly-cloud-mysql-1','sh','-c','MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot -N -B --default-character-set=utf8mb4',stdin=text)
def prep():
 if not Path('core/.env').exists():
  env('core/.env',{k:secrets.token_hex(24) for k in ['MYSQL_ROOT_PASSWORD','REDIS_PASSWORD']+[s.upper()+'_DB_PASSWORD' for s in domains+['seata','xxl_job']]})
 write('core/compose.yaml',(D/'compose.core.yaml').read_text())
 if not (C/'nacos.env').exists():
  env(C/'nacos.env',dict(NACOS_AUTH_TOKEN=base64.b64encode(secrets.token_bytes(48)).decode(),NACOS_SERVER_IDENTITY_KEY='roamly'+secrets.token_hex(6),NACOS_SERVER_IDENTITY_VALUE=secrets.token_hex(32)))
 env(C/'nacos-client.env',dict(NACOS_SERVER_ADDR='nacos:8848',NACOS_USERNAME='roamly-discovery',NACOS_PASSWORD=secret('nacos-client')))
 creds=values('core/.env')
 env(C/'seata.env',dict(SEATA_DB_PASSWORD=creds['SEATA_DB_PASSWORD']))
 env(C/'xxl.env',dict(SPRING_DATASOURCE_URL='jdbc:mysql://mysql:3306/roamly_xxl_job?useUnicode=true&characterEncoding=UTF-8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai',SPRING_DATASOURCE_USERNAME='roamly_xxl_job',SPRING_DATASOURCE_PASSWORD=creds['XXL_JOB_DB_PASSWORD'],XXL_JOB_ACCESSTOKEN=secret('xxl-token')))
 write(C/'s3.json',json.dumps({'identities':[dict(name='roamly-storage',credentials=[dict(accessKey='roamly-storage',secretKey=secret('s3-secret'))],actions=['Read','List','Write'])]}))
 write(C/'broker-auth.properties','initAuthenticationUser='+json.dumps(dict(username='roamly-mq-admin',password=secret('mq-admin')))+'\ninnerClientAuthenticationCredentials='+json.dumps(dict(accessKey='roamly-mq-internal',secretKey=secret('mq-internal')))+'\n')
 write(C/'tools.yml','accessKey: roamly-mq-admin\nsecretKey: '+secret('mq-admin')+'\n')
 for p in ['broker-auth.properties','tools.yml']:(C/p).chmod(0o444)
def dbinit():
 cred=values('core/.env')
 for s in domains+['xxl_job','seata']:
  name='roamly_'+s
  pw=cred[s.upper()+'_DB_PASSWORD']
  sql(f"CREATE DATABASE IF NOT EXISTS {name} CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;CREATE USER IF NOT EXISTS '{name}'@'%' IDENTIFIED BY '{pw}'; GRANT ALL PRIVILEGES ON {name}.* TO '{name}'@'%';")
 if sql("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='roamly_seata'")=='0':
  sql('USE roamly_seata;\n'+(D/'seata/mysql.sql').read_text()+'\n'+(D/'seata/lock-key-compatibility.sql').read_text())
 if sql("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='roamly_xxl_job'")=='0':
  sql((D/'xxl-job/tables_xxl_job.sql').read_text().replace('`xxl_job`','`roamly_xxl_job`')+"\nUPDATE xxl_job_user SET password=SHA2('"+secret('xxl-admin')+"',256),token=NULL WHERE username='admin';")
 print(sql("select table_schema,count(*) from information_schema.tables where table_schema in ('roamly_seata','roamly_xxl_job') group by 1;"))
def middle():
 m=dict(name='roamly-cloud',services={},volumes={},networks={'default':{'external':True,'name':'roamly-cloud_default'}})
 for s in ['nacos','rocketmq','xxl-job','seata','seaweedfs']:
  image=images[{'rocketmq':'rocketmq-broker','seata':'seata-server','xxl-job':'xxl-job-admin'}.get(s,s)]
  if s=='nacos':
   m['services'][s]=dict(image=image,pull_policy='never',mem_limit='768m',restart='unless-stopped',env_file=[str(C/'nacos.env')],read_only=True,tmpfs=['/tmp:rw,noexec,nosuid,size=64m','/opt/nacos/native-tmp:rw,exec,nosuid,nodev,size=64m,uid=10001,gid=10001,mode=0700'],volumes=['nacos-data:/opt/nacos/data','nacos-logs:/opt/nacos/logs'],healthcheck=dict(test=['CMD','java','-Xmx32m','-cp','/opt/nacos','NacosHealthcheck'],interval='15s',timeout='6s',retries=20,start_period='30s'))
   m['volumes'].update({'nacos-data':{},'nacos-logs':{}})
  else:
   import re
   text=(D/s/'compose.yaml').read_text()
   var=dict(ROCKETMQ_SECURITY_DIR=C,SEAWEEDFS_S3_CONFIG=C/'s3.json',XXL_JOB_ADMIN_ENV=C/'xxl.env',SEATA_SECRET_ENV=C/'seata.env',NACOS_CLIENT_ENV=C/'nacos-client.env')
   text=re.sub(r'\$\{([A-Z_0-9]+):\?[^}]+\}',lambda x:image if x[1].endswith('_DEPLOY_IMAGE') else str(var[x[1]]),text)
   part=yaml.safe_load(text)
   m['services'].update(part['services']);m['volumes'].update(part.get('volumes',{}))
 write('middleware.yaml',yaml.safe_dump(m))
if __name__=='__main__':
 for f in sys.argv[1:]:{'prep':prep,'dbinit':dbinit,'middle':middle}[f]()
