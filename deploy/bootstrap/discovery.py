from infra import *
for cls,prefix,mounts in [('DiscoveryAclProbe','/run/roamly',{'admin.yml':'tools.yml','product.env':'product-audit.env','discovery.env':'proj-discovery.env','dead-letter.env':'proj-dead-letter.env'}),('ShopAclProbe','/run',{'admin.yml':'tools.yml','producer.env':'proj-producer.env','consumer.env':'proj-consumer.env','dead-letter.env':'proj-dead-letter.env'})]:
 cmd='docker run --rm --network roamly-cloud_default --memory 384m --read-only --cap-drop ALL --security-opt no-new-privileges:true --tmpfs /tmp:rw,noexec,nosuid,size=64m --entrypoint sh'.split()
 for k,f in mounts.items():cmd+=['-v',str(C/f)+':'+prefix+'/'+k+':ro']
 cmd+=['-v',str(D/'bootstrap'/(cls+'.java'))+':/work/'+cls+'.java:ro',images['rocketmq-broker'],'-c',f'mkdir -p /tmp/classes && javac -cp "/opt/rocketmq/lib/*" -d /tmp/classes /work/{cls}.java && java -cp "/tmp/classes:/opt/rocketmq/lib/*" {cls} setup']
 p=sp.run(cmd,capture_output=True,text=True,timeout=75)
 print(cls,p.returncode,[x for x in (p.stdout+p.stderr).splitlines() if x.startswith('ROAMLY_')][:1])
 if p.returncode:raise SystemExit('ACL provisioning failed')
