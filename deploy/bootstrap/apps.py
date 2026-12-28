from infra import *
sys.path.insert(0,'build/scripts')
from service_identity_keys import generate
from configure_agent129 import configure as configure_agent
from collections import defaultdict
services=domains+['voice','gateway']
core=values('core/.env')
shared=values(C/'nacos-client.env')
E={s:dict(shared,SPRING_PROFILES_ACTIVE='dev,discovery',JAVA_TOOL_OPTIONS='-XX:ActiveProcessorCount=2 -XX:MaxRAMPercentage=60 -XX:+ExitOnOutOfMemoryError -Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8 -Duser.home=/tmp',MANAGEMENT_SERVER_PORT='9090',MANAGEMENT_ENDPOINT_HEALTH_PROBES_ENABLED='true',MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE='health,info,prometheus',SERVER_PORT='8080',REDIS_HOST='redis',REDIS_PASSWORD=core['REDIS_PASSWORD'],GATEWAY_FORWARDING_KEY=secret('forwarding'),RAY_INTERNAL_CALLER='roamly-'+s) for s in services}
for s in domains:
 d=E[s];k=s.upper()+'_DB_PASSWORD'
 d[k]=core[k]
 d.update(DB_HOST='mysql',SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE='1',SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE='7')
 if s in ['identity','merchant','platform','trade','product','finance','support','discovery']:
  d.update(XXL_JOB_ENABLED='true',XXL_JOB_ADMIN_ADDRESSES='http://xxl-job-admin:8080/xxl-job-admin',XXL_JOB_ACCESS_TOKEN=secret('xxl-token'),XXL_JOB_EXECUTOR_PORT='9999',XXL_JOB_EXECUTOR_ADDRESS='http://'+s+':9999')
 if s in ['trade','product','finance']:d['SEATA_ENABLED']='true'
E['platform'].update(S3_ENABLED='true',S3_ACCESS_KEY='roamly-storage',S3_BUCKET='roamly-business',S3_ENDPOINT='http://seaweedfs:8333',S3_REGION='us-east-1',S3_SECRET_KEY=secret('s3-secret'),RAY_REALTIME_REDIS_FANOUT_SECRET=secret('realtime-fanout'),RAY_REALTIME_REDIS_FANOUT_ENABLED='true')
E['merchant']['RAY_MERCHANT_INVITATION_HMAC_SECRET']=secret('invitation')
E['trade'].update(RAY_QR_HMAC_SECRET=secret('qr-hmac'),RAY_TRADE_AUDIT_ACCESS_KEY='roamly-trade-audit',RAY_TRADE_AUDIT_SECRET_KEY=secret('mq-trade_audit_password'),VOICE_ACTIONS_ENABLED='true')
E['gateway'].update(GATEWAY_RATE_LIMIT_ENABLED='true',GATEWAY_DOCS_ENABLED='true')
# Prometheus scrapes voice:9090. Alloy receives traces, not the default localhost metrics push.
E['voice'].update(SPRING_CLOUD_OPENFEIGN_MICROMETER_ENABLED='false',
                  MANAGEMENT_OTLP_METRICS_EXPORT_ENABLED='false',
                  VOICE_ENABLED='true',VOICE_DOCS_ENABLED='true')
trust=defaultdict(dict)
def pair(src,field,kid,scopes,destvar='INTERNAL_TRUSTED_KEYS_JSON',primary=False):
 owner='roamly-'+src
 target=scopes.split('.')[0]
 p=C/(kid+'.json')
 if not p.exists():
  priv,trustkey=generate(owner,kid,scopes.split())
  write(p,json.dumps([priv,json.loads(trustkey)]))
 priv,key=json.loads(p.read_text())
 assert key[kid]['caller']==owner and key[kid]['scopes']==scopes.split()
 trust[target,destvar].update(key)
 if kid=='platform-v1':trust['merchant','INTERNAL_TRUSTED_KEYS_JSON'][kid]=dict(key[kid],scopes=['merchant.session.verify'])
 pre=field if field.startswith(('RAY_DISCOVERY','VOICE_TRADE')) else 'RAY_INTERNAL'+('_'+field if field!='-' else '')
 for k,v in [('CALLER',owner),('PRIVATE_KEY',priv),('KEY_ID',kid)]:E[src][pre+'_'+k]=v
 if primary:E[src].update(INTERNAL_PRIVATE_KEY=priv,RAY_INTERNAL_KEY_ID=kid,RAY_INTERNAL_PRIVATE_KEY=priv)
for line in """
identity - identity-audit-v1 platform.audit.identity AUDIT_TRUSTED_KEYS_JSON *
identity USER_AVATAR identity-user-avatar-v1 platform.media.user-avatar RAY_INTERNAL_USER_AVATAR_TRUSTED_KEYS
identity PROFILE_COUNTS identity-profile-counts-v1 content.user-profile.read RAY_INTERNAL_PROFILE_COUNTS_TRUSTED_KEYS
identity PROFILE_CITY identity-profile-city-v1 merchant.city.profile-read RAY_INTERNAL_PROFILE_CITY_TRUSTED_KEYS
platform - platform-v1 identity.admin.verify default *
platform CONSUMER_IDENTITY platform-identity-consumer-v1 identity.consumer.verify
merchant IDENTITY merchant-identity-review-v1 identity.admin.verify,identity.admin.summary default *
merchant CONSUMER_IDENTITY merchant-identity-review-consumer-v1 identity.consumer.verify,identity.consumer.summary
merchant TRADE merchant-trade-review-v1 trade.consumption-eligibility.read
merchant REVIEW_MEDIA merchant-review-media-v1 platform.media.review MEDIA_TRUSTED_KEYS_JSON
merchant MEDIA merchant-media-v2 platform.media.application,platform.media.merchant-avatar MEDIA_TRUSTED_KEYS_JSON
merchant AUDIT merchant-audit-v1 platform.audit.merchant AUDIT_TRUSTED_KEYS_JSON
merchant PRODUCT_SHOP_APPLICABILITY merchant-product-applicability-v1 product.shop-applicability.read RAY_INTERNAL_PRODUCT_SHOP_APPLICABILITY_TRUSTED_KEYS
content CONSUMER_IDENTITY content-identity-consumer-v3 identity.consumer.verify,identity.consumer.summary,identity.consumer.content-profile default *
content POST_MEDIA content-post-media-v2 platform.media.post-read,platform.media.post-write MEDIA_TRUSTED_KEYS_JSON
content SHOP_CONTENT content-shop-v3 merchant.shop.content-read,merchant.post.placement,merchant.city.content-read
product IDENTITY product-identity-admin-v2 identity.admin.summary,identity.admin.verify
product MERCHANT product-merchant-session-v1 merchant.session.verify
product PRODUCT_MEDIA product-media-v2 platform.media.product-read,platform.media.product-write MEDIA_TRUSTED_KEYS_JSON
product SHOP_PRODUCT product-shop-v1 merchant.shop.product-read
product TRADE_PRODUCT product-trade-order-v1 trade.product-order.read
trade IDENTITY trade-identity-admin-v1 identity.admin.verify
trade CONSUMER_IDENTITY trade-identity-consumer-v1 identity.consumer.verify default *
trade SHOP_TRADE trade-shop-v1 merchant.shop.trade-read
trade MERCHANT_SESSION trade-redemption-session-v1 merchant.session.verify
trade PRODUCT_TRADE trade-product-v1 product.trade.read,product.trade.write RAY_INTERNAL_PRODUCT_TRADE_TRUSTED_KEYS
trade FINANCE_PAYMENT trade-finance-v1 finance.payment.write RAY_INTERNAL_PAYMENT_TRUSTED_KEYS
trade FINANCE_REDEMPTION trade-finance-redemption-v1 finance.redemption.write RAY_INTERNAL_PAYMENT_TRUSTED_KEYS
trade FINANCE_REDEMPTION_READ trade-finance-redemption-read-v1 finance.redemption.read RAY_INTERNAL_REDEMPTION_READ_TRUSTED_KEYS
finance - finance-identity-consumer-v1 identity.consumer.verify
finance IDENTITY_ADMIN finance-identity-admin-v1 identity.admin.verify
finance MERCHANT_SESSION finance-merchant-session-v1 merchant.session.verify
finance TRADE_REFUND finance-trade-refund-v1 trade.refund.write
finance TRADE_MANAGED_REFUND finance-managed-refund-v1 trade.refund.managed.write
finance TRADE_FINANCE finance-trade-summary-v1 trade.finance-summary.read
support ADMIN_IDENTITY support-identity-admin-v1 identity.admin.verify
support CONSUMER_IDENTITY support-identity-consumer-v1 identity.consumer.verify default *
support MERCHANT_SESSION support-merchant-session-v1 merchant.session.verify
support SUPPORT_TRADE_CONTEXT support-trade-context-v1 trade.support-context.read
support SUPPORT_REFUND_CONTEXT support-finance-context-v1 finance.support-context.read RAY_INTERNAL_SUPPORT_TRUSTED_KEYS
support SUPPORT_MEDIA support-media-v1 platform.media.support MEDIA_TRUSTED_KEYS_JSON
support AUDIT support-audit-v1 platform.audit.support AUDIT_TRUSTED_KEYS_JSON
discovery RAY_DISCOVERY_MERCHANT discovery-merchant-reference-v1 merchant.discovery.reference-read
discovery RAY_DISCOVERY_PRODUCT discovery-product-snapshot-v1 product.discovery.snapshot-read RAY_INTERNAL_DISCOVERY_TRUSTED_KEYS
voice - voice-identity-v1 identity.consumer.verify
voice VOICE_TRADE voice-trade-v1 trade.voice.propose
""".strip().splitlines():
 src,field,kid,scope,*rest=line.split()
 pair(src,field,kid,scope.replace(',',' '),rest[0] if rest and rest[0]!='default' else 'INTERNAL_TRUSTED_KEYS_JSON','*' in rest)
agent_options=C/'voice-agent.env'
configure_agent(E,pair,{'ROAMLY_MONITOR_CLOUD':'true',**(values(agent_options) if agent_options.is_file() else {})})
fact=C/'subscription-fact.json'
if not fact.exists():
 private,public=generate(key_id='fact')
 write(fact,json.dumps([private,json.loads(public)['fact']['publicKey']]))
private,public=json.loads(fact.read_text())
E['identity'].update(WECHAT_FACT_PRIVATE_KEY=private,WECHAT_SUBSCRIBE_STATE='disabled')
for service in ['finance','trade','support']:E[service]['WECHAT_FACT_PUBLIC_KEY']=public
if (C/'wechat.env').exists():
 options=values(C/'wechat.env')
 for key in ['WECHAT_MINIAPP_APP_ID','WECHAT_MINIAPP_APP_SECRET']:E['identity'][key]=options[key]
for (s,k),v in trust.items():E[s][k]=json.dumps(v,separators=(',',':'))
for unit in 'merchant-realtime platform-realtime platform-audit platform-dead-letter trade-order-delay trade-audit product-audit identity-audit finance-refund-execution'.split():
 E[unit.split('-')[0]].update(values(C/(unit+'.env')))
for role in ['consumer','discovery','dead-letter']:E['discovery'].update(values(C/('proj-'+role+'.env')))
E['merchant'].update(values(C/'proj-producer.env'))
E['merchant']['RAY_MERCHANT_DISCOVERY_EVENTS_ENABLED']='true'
E['discovery'].update(RAY_DISCOVERY_SHOP_EVENTS_ENABLED='true',RAY_DISCOVERY_EVENTS_ENABLED='true')
E['support']['RAY_AUDIT_TRANSPORT']='http-outbox'
for s,d in E.items():
 d.update(OTEL_SERVICE_NAME='roamly-'+s,OTEL_RESOURCE_ATTRIBUTES='deployment.environment=test',MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT='http://alloy:4318/v1/traces',MANAGEMENT_TRACING_EXPORT_ENABLED='true',MANAGEMENT_TRACING_EXPORT_OTLP_ENABLED='true',MANAGEMENT_TRACING_SAMPLING_PROBABILITY='1.0',MANAGEMENT_TRACING_PROPAGATION_TYPE='W3C')
apps=dict(name='roamly-cloud',services={},networks={'default':{'external':True,'name':'roamly-cloud_default'}})
for s,d in E.items():
 path=C/(s+'.env')
 env(path,d)
 item=dict(image=images[s],pull_policy='never',env_file=[dict(path=str(path),format='raw')],mem_limit='768m' if s in ['trade','product','finance','platform'] else '640m',read_only=True,tmpfs=['/tmp:rw,nosuid,size=96m,uid=10001,gid=10001,mode=0700'],cap_drop=['ALL'],security_opt=['no-new-privileges:true'],restart='unless-stopped',healthcheck=dict(test=['CMD','java','-Xmx32m','-cp','/app','Healthcheck'],interval='30s',timeout='10s',retries=6,start_period='60s'),logging=dict(driver='json-file',options={'max-size':'15m','max-file':'3'}))
 if s=='gateway':item['ports']=[os.environ['ROAMLY_BIND']+':8080']
 apps['services'][s]=item
write('apps.yaml',yaml.safe_dump(apps))
print(len(apps['services']),'application images ready')
