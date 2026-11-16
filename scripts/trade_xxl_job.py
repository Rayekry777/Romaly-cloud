"""Provision the trade XXL-JOB executor and its bounded order-expiry scan."""
import pymysql

from remote import REMOTE_ROOT
from vm_tunnel import container_ip, forward
from xxl_job_env import ensure_file, ensure_xxl_job_env


SCHEDULE = '0/30 * * * * ? *'
DELIVERY_SCHEDULE = '0/5 * * * * ? *'
GLOBAL_COMMIT_SCHEDULE = '0/5 * * * * ? *'


def ensure_trade_xxl_job(ssh):
    _, _, values = ensure_xxl_job_env(ssh)
    executor_env = REMOTE_ROOT + '/xxl-job/trade-executor.env'
    with ssh.open_sftp() as sftp:
        ensure_file(sftp, executor_env, (
            'XXL_JOB_ENABLED=true\n'
            'XXL_JOB_ADMIN_ADDRESSES=http://xxl-job-admin:8080/xxl-job-admin\n'
            'XXL_JOB_ACCESS_TOKEN=' + values['XXL_JOB_ACCESS_TOKEN'] + '\n'
            'XXL_JOB_EXECUTOR_ADDRESS=http://trade:9996\n'
            'XXL_JOB_EXECUTOR_PORT=9996\n'))

    mysql_ip = container_ip(ssh, 'roamly-cloud-mysql-1')
    with forward(ssh, mysql_ip, 3306) as port:
        with pymysql.connect(host='127.0.0.1', port=port, user='roamly_xxl_job',
                password=values['XXL_JOB_DB_PASSWORD'], database='roamly_xxl_job',
                autocommit=True) as database:
            with database.cursor() as cursor:
                cursor.execute("""
                    INSERT INTO xxl_job_group(app_name,title,address_type,address_list,update_time)
                    SELECT 'roamly-trade','Roamly Trade',0,NULL,NOW()
                    WHERE NOT EXISTS (SELECT 1 FROM xxl_job_group WHERE app_name='roamly-trade')
                    """)
                cursor.execute("SELECT id FROM xxl_job_group WHERE app_name='roamly-trade'")
                group_id = cursor.fetchone()[0]
                cursor.execute("""
                    INSERT INTO xxl_job_info(job_group,job_desc,add_time,update_time,author,alarm_email,
                      schedule_type,schedule_conf,misfire_strategy,executor_route_strategy,executor_handler,
                      executor_param,executor_block_strategy,executor_timeout,executor_fail_retry_count,
                      glue_type,glue_source,glue_remark,glue_updatetime,child_jobid,trigger_status,
                      trigger_last_time,trigger_next_time)
                    SELECT %s,'过期待支付订单关单与返库补偿',NOW(),NOW(),'roamly','',
                      'CRON',%s,'DO_NOTHING','FIRST','tradeOrderExpiry','',
                      'SERIAL_EXECUTION',60,2,'BEAN','','初始化',NOW(),'',0,0,0
                    WHERE NOT EXISTS (SELECT 1 FROM xxl_job_info WHERE executor_handler='tradeOrderExpiry')
                    """, (group_id, SCHEDULE))
                cursor.execute("""
                    INSERT INTO xxl_job_info(job_group,job_desc,add_time,update_time,author,alarm_email,
                      schedule_type,schedule_conf,misfire_strategy,executor_route_strategy,executor_handler,
                      executor_param,executor_block_strategy,executor_timeout,executor_fail_retry_count,
                      glue_type,glue_source,glue_remark,glue_updatetime,child_jobid,trigger_status,
                      trigger_last_time,trigger_next_time)
                    SELECT %s,'订单延迟关单消息投递',NOW(),NOW(),'roamly','',
                      'CRON',%s,'DO_NOTHING','FIRST','tradeOrderDelayDelivery','',
                      'SERIAL_EXECUTION',60,2,'BEAN','','初始化',NOW(),'',0,0,0
                    WHERE NOT EXISTS (SELECT 1 FROM xxl_job_info
                                      WHERE executor_handler='tradeOrderDelayDelivery')
                    """, (group_id, DELIVERY_SCHEDULE))
                cursor.execute("""
                    SELECT id,job_group,schedule_type,schedule_conf,executor_route_strategy,
                           executor_block_strategy,executor_timeout,executor_fail_retry_count
                    FROM xxl_job_info WHERE executor_handler='tradeOrderExpiry'
                    """)
                job = cursor.fetchone()
                cursor.execute("""
                    SELECT job_group,schedule_type,schedule_conf,executor_route_strategy,
                           executor_block_strategy,executor_timeout,executor_fail_retry_count
                    FROM xxl_job_info WHERE executor_handler='tradeOrderDelayDelivery'
                    """)
                delivery_job = cursor.fetchone()
                cursor.execute("""
                    INSERT INTO xxl_job_info(job_group,job_desc,add_time,update_time,author,alarm_email,
                      schedule_type,schedule_conf,misfire_strategy,executor_route_strategy,executor_handler,
                      executor_param,executor_block_strategy,executor_timeout,executor_fail_retry_count,
                      glue_type,glue_source,glue_remark,glue_updatetime,child_jobid,trigger_status,
                      trigger_last_time,trigger_next_time)
                    SELECT %s,'Product全局提交证据可靠投递',NOW(),NOW(),'roamly','',
                      'CRON',%s,'DO_NOTHING','FIRST','tradeProductGlobalCommitDelivery','',
                      'SERIAL_EXECUTION',60,2,'BEAN','','初始化',NOW(),'',0,0,0
                    WHERE NOT EXISTS (SELECT 1 FROM xxl_job_info
                                      WHERE executor_handler='tradeProductGlobalCommitDelivery')
                    """, (group_id, GLOBAL_COMMIT_SCHEDULE))
                cursor.execute("""
                    SELECT job_group,schedule_type,schedule_conf,executor_route_strategy,
                           executor_block_strategy,executor_timeout,executor_fail_retry_count
                    FROM xxl_job_info WHERE executor_handler='tradeProductGlobalCommitDelivery'
                    """)
                global_commit_job = cursor.fetchone()
    expected = (group_id, 'CRON', SCHEDULE, 'FIRST', 'SERIAL_EXECUTION', 60, 2)
    if job is None or job[1:] != expected:
        raise RuntimeError('Trade order-expiry XXL-JOB definition differs from the reviewed contract')
    delivery_expected = (group_id, 'CRON', DELIVERY_SCHEDULE, 'FIRST', 'SERIAL_EXECUTION', 60, 2)
    if delivery_job != delivery_expected:
        raise RuntimeError('Trade order-delay delivery XXL-JOB definition differs from the reviewed contract')
    global_commit_expected = (group_id, 'CRON', GLOBAL_COMMIT_SCHEDULE, 'FIRST',
                              'SERIAL_EXECUTION', 60, 2)
    if global_commit_job != global_commit_expected:
        raise RuntimeError('Trade product global-commit XXL-JOB definition differs from the reviewed contract')
    return executor_env, group_id, job[0]
