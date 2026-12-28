from infra import *
cmds={
'prometheus':['--config.file=/etc/prometheus/prometheus.yml','--storage.tsdb.path=/prometheus','--storage.tsdb.retention.time=7d'],
'alertmanager':['--config.file=/etc/alertmanager/alertmanager.yml','--storage.path=/alertmanager','--data.retention=120h','--cluster.listen-address='],
'loki':['-config.file=/etc/loki/loki.yml'],
'tempo':['-target=all','-config.file=/etc/tempo/tempo.yml'],
'alloy':['run','--server.http.listen-addr=0.0.0.0:12345','--storage.path=/var/lib/alloy/data','/etc/alloy/config.alloy']}
dirs={'prometheus':'/prometheus','alertmanager':'/alertmanager','loki':'/loki','tempo':'/var/tempo','grafana':'/var/lib/grafana','alloy':'/var/lib/alloy/data'}
memory=dict(prometheus=512,alertmanager=256,loki=512,tempo=768,grafana=512,alloy=384)
obs=dict(name='roamly-cloud',services={},volumes={},networks={'default':{'external':True,'name':'roamly-cloud_default'}})
env(C/'grafana.env',dict(GF_SECURITY_ADMIN_PASSWORD=secret('grafana-admin'),GF_ANALYTICS_REPORTING_ENABLED='false',GF_ANALYTICS_CHECK_FOR_UPDATES='false',GF_PLUGINS_PREINSTALL_DISABLED='true',GF_USERS_ALLOW_SIGN_UP='false',GF_AUTH_ANONYMOUS_ENABLED='false',GF_PATHS_LOGS='/tmp/grafana-logs',GF_SECURITY_DISABLE_GRAVATAR='true',GF_ANALYTICS_CHECK_FOR_PLUGIN_UPDATES='false'))
for s in dirs:
 image=images[s]
 directory=D/s
 for f in directory.rglob('*'):f.chmod(0o755 if f.is_dir() else 0o644)
 files=[str(f)+':/etc/'+s+'/'+str(f.relative_to(directory))+':ro' for f in directory.rglob('*') if f.is_file() and f.suffix in ('.yml','.alloy')]
 if s=='grafana':files+=[str(directory/'dashboards')+':/etc/grafana/dashboards:ro']
 volume=s+'-data'
 obs['volumes'][volume]={}
 item=dict(image=image,pull_policy='never',mem_limit=str(memory[s])+'m',restart='unless-stopped',read_only=True,tmpfs=['/tmp:rw,noexec,nosuid,size=64m'],cap_drop=['ALL'],security_opt=['no-new-privileges:true'],volumes=files+[volume+':'+dirs[s]],logging=dict(driver='json-file',options={'max-size':'10m','max-file':'2'}))
 if s in cmds:item['command']=cmds[s]
 if s=='grafana':item['env_file']=[str(C/'grafana.env')]
 if s=='alloy':
  item.update(user='473:473',group_add=[os.environ['ROAMLY_DOCKER_GID']])
  item['volumes'].append('/var/run/docker.sock:/var/run/docker.sock:ro')
 obs['services'][s]=item
if obs['services']:write('monitor.yaml',yaml.safe_dump(obs))
