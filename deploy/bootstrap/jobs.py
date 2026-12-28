from infra import *
from datetime import datetime,timedelta
from zoneinfo import ZoneInfo
now=datetime.now(ZoneInfo('Asia/Shanghai'))
tasks={
 'identity':{'identityAuditDelivery':5,'identityAvatarRecovery':5},
 'merchant':{'merchantRealtimeDelivery':5,'merchantReviewMediaRecovery':30,'merchantDiscoveryDelivery':5,'merchantApplicationSubmissionRecovery':-30},
 'product':{'productAuditDelivery':5,'productGlobalOutcomeRecovery':5},
 'discovery':{'discoveryProjectionBootstrap':'0 30 3 * * ? *'},
 'platform':{'platformMediaCleanup':'0 0 * * * ? *'},
 'trade':{'tradeOrderExpiry':30,'tradeOrderDelayDelivery':5,'tradeProductGlobalCommitDelivery':5,'tradeAuditDelivery':5},
 'finance':{'financeOutboxDelivery':5,'financeRefundExecution':10,'financeSettlementGeneration':'0 0 2 * * ? *'},
 'support':{'supportSlaRefresh':'0 * * * * ? *','supportIdleClose':'0 0 * * * ? *','supportAuditDelivery':5}}
assert sum(len(t) for t in tasks.values())==20
query=['USE roamly_xxl_job;START TRANSACTION;']
for s,handlers in tasks.items():
 name='roamly-'+s
 query.append(f"""INSERT INTO xxl_job_group(app_name,title,address_type,address_list,update_time)
 SELECT '{name}','Roamly {s}',0,'http://{s}:9999',NOW() WHERE NOT EXISTS(SELECT 1 FROM xxl_job_group WHERE app_name='{name}');
 SET @g=(SELECT id FROM xxl_job_group WHERE app_name='{name}');""")
 for h,period in handlers.items():
  if isinstance(period,int):
   first=15 if period<0 else 0
   cron=f'{first}/{abs(period)} * * * * ? *'
   t=(int(now.timestamp())+10-first)//abs(period)*abs(period)+abs(period)+first
  else:
   cron=period
   dt=now.replace(second=0,microsecond=0)
   if h=='supportSlaRefresh':dt+=timedelta(minutes=1)
   elif h in ('platformMediaCleanup','supportIdleClose'):dt=dt.replace(minute=0)+timedelta(hours=1)
   else:
    dt=dt.replace(hour=int(cron.split()[2]),minute=int(cron.split()[1]))
    if dt<=now:dt+=timedelta(days=1)
   t=int(dt.timestamp())
  query.append(f"""INSERT INTO xxl_job_info(job_group,job_desc,add_time,update_time,author,alarm_email,schedule_type,schedule_conf,misfire_strategy,executor_route_strategy,executor_handler,executor_param,executor_block_strategy,executor_timeout,executor_fail_retry_count,glue_type,glue_source,glue_remark,glue_updatetime,child_jobid,trigger_status,trigger_last_time,trigger_next_time)
  SELECT @g,'{h}',NOW(),NOW(),'roamly','','CRON','{cron}','DO_NOTHING','FIRST','{h}','','SERIAL_EXECUTION',{900 if h=='discoveryProjectionBootstrap' else 120},1,'BEAN','','Roamly',NOW(),'',1,0,{t*1000}
  WHERE NOT EXISTS (SELECT 1 FROM xxl_job_info WHERE executor_handler='{h}');""")
query.append('COMMIT;SELECT COUNT(*) FROM xxl_job_info WHERE trigger_status=1;')
assert sql("SELECT COUNT(DISTINCT registry_key) FROM roamly_xxl_job.xxl_job_registry WHERE registry_key LIKE 'roamly-%';")=='8'
print('Active jobs',sql('\n'.join(query)))
