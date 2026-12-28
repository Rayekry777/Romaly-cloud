from infra import *
for name,prefix,role in [('producer','RAY_MERCHANT_DISCOVERY','merchant-discovery'),('consumer','RAY_DISCOVERY_SHOP','discovery-shop'),('discovery','RAY_DISCOVERY','discovery-product'),('dead-letter','RAY_DISCOVERY_DEAD_LETTER','discovery-dead-letter')]:
 p=C/('proj-'+name+'.env')
 env(p,{prefix+'_ROCKETMQ_'+s:v for s,v in [('NAMESRV_ADDR','rocketmq-nameserver:9876'),('ACCESS_KEY','roamly-'+role),('SECRET_KEY',secret('mq-'+role))]})
 p.chmod(0o444)
