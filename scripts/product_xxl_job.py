"""Provision the product executor and its bounded Outbox maintenance jobs."""
import pymysql

from remote import REMOTE_ROOT
from vm_tunnel import container_ip, forward
from xxl_job_env import ensure_file, ensure_xxl_job_env


AUDIT_DELIVERY_SCHEDULE = '0/5 * * * * ? *'
GLOBAL_OUTCOME_SCHEDULE = '0/5 * * * * ? *'


def ensure_product_xxl_job(ssh):
    """Create immutable executor configuration and idempotent product job definition."""
    _, _, values = ensure_xxl_job_env(ssh)
    executor_env = REMOTE_ROOT + '/xxl-job/product-executor.env'
    with ssh.open_sftp() as sftp:
        ensure_file(sftp, executor_env, (
            'XXL_JOB_ENABLED=true\n'
            'XXL_JOB_ADMIN_ADDRESSES=http://xxl-job-admin:8080/xxl-job-admin\n'
            'XXL_JOB_ACCESS_TOKEN=' + values['XXL_JOB_ACCESS_TOKEN'] + '\n'
            'XXL_JOB_EXECUTOR_ADDRESS=http://product:9993\n'
            'XXL_JOB_EXECUTOR_PORT=9993\n'))

    mysql_ip = container_ip(ssh, 'roamly-cloud-mysql-1')
    with forward(ssh, mysql_ip, 3306) as port:
        with pymysql.connect(host='127.0.0.1', port=port, user='roamly_xxl_job',
                password=values['XXL_JOB_DB_PASSWORD'], database='roamly_xxl_job',
                autocommit=True) as database:
            with database.cursor() as cursor:
                cursor.execute("""
                    INSERT INTO xxl_job_group(app_name,title,address_type,address_list,update_time)
                    SELECT 'roamly-product','Roamly Product',0,NULL,NOW()
                    WHERE NOT EXISTS (SELECT 1 FROM xxl_job_group
                                      WHERE app_name='roamly-product')
                    """)
                cursor.execute("SELECT id FROM xxl_job_group WHERE app_name='roamly-product'")
                group_id = cursor.fetchone()[0]
                cursor.execute("""
                    INSERT INTO xxl_job_info(job_group,job_desc,add_time,update_time,author,
                      alarm_email,schedule_type,schedule_conf,misfire_strategy,
                      executor_route_strategy,executor_handler,executor_param,
                      executor_block_strategy,executor_timeout,executor_fail_retry_count,
                      glue_type,glue_source,glue_remark,glue_updatetime,child_jobid,
                      trigger_status,trigger_last_time,trigger_next_time)
                    SELECT %s,'商品审计Outbox投递',NOW(),NOW(),'roamly','','CRON',%s,
                      'DO_NOTHING','FIRST','productAuditDelivery','','SERIAL_EXECUTION',
                      60,2,'BEAN','','初始化',NOW(),'',0,0,0
                    WHERE NOT EXISTS (SELECT 1 FROM xxl_job_info
                                      WHERE executor_handler='productAuditDelivery')
                    """, (group_id, AUDIT_DELIVERY_SCHEDULE))
                cursor.execute("""SELECT id,job_group,schedule_type,schedule_conf,
                    misfire_strategy,executor_route_strategy,executor_block_strategy,
                    executor_timeout,executor_fail_retry_count FROM xxl_job_info
                    WHERE executor_handler='productAuditDelivery'""")
                row = cursor.fetchone()
                expected = (group_id, 'CRON', AUDIT_DELIVERY_SCHEDULE, 'DO_NOTHING',
                            'FIRST', 'SERIAL_EXECUTION', 60, 2)
                if row is None or row[1:] != expected:
                    raise RuntimeError('Product XXL-JOB definition differs')
                cursor.execute("""
                    INSERT INTO xxl_job_info(job_group,job_desc,add_time,update_time,author,
                      alarm_email,schedule_type,schedule_conf,misfire_strategy,
                      executor_route_strategy,executor_handler,executor_param,
                      executor_block_strategy,executor_timeout,executor_fail_retry_count,
                      glue_type,glue_source,glue_remark,glue_updatetime,child_jobid,
                      trigger_status,trigger_last_time,trigger_next_time)
                    SELECT %s,'商品Seata终态恢复',NOW(),NOW(),'roamly','','CRON',%s,
                      'DO_NOTHING','FIRST','productGlobalOutcomeRecovery','',
                      'SERIAL_EXECUTION',60,2,'BEAN','','初始化',NOW(),'',0,0,0
                    WHERE NOT EXISTS (SELECT 1 FROM xxl_job_info
                                      WHERE executor_handler='productGlobalOutcomeRecovery')
                    """, (group_id, GLOBAL_OUTCOME_SCHEDULE))
                cursor.execute("""SELECT id,job_group,schedule_type,schedule_conf,
                    misfire_strategy,executor_route_strategy,executor_block_strategy,
                    executor_timeout,executor_fail_retry_count FROM xxl_job_info
                    WHERE executor_handler='productGlobalOutcomeRecovery'""")
                outcome = cursor.fetchone()
                outcome_expected = (group_id, 'CRON', GLOBAL_OUTCOME_SCHEDULE,
                                    'DO_NOTHING', 'FIRST', 'SERIAL_EXECUTION', 60, 2)
                if outcome is None or outcome[1:] != outcome_expected:
                    raise RuntimeError('Product global-outcome XXL-JOB definition differs')
    return executor_env, group_id, row[0], outcome[0]
