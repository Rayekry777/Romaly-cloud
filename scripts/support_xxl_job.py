"""Provision the support executor and reviewed customer-service maintenance jobs."""
import pymysql

from remote import REMOTE_ROOT
from vm_tunnel import container_ip, forward
from xxl_job_env import ensure_file, ensure_xxl_job_env


SLA_SCHEDULE = '0 * * * * ? *'
IDLE_CLOSE_SCHEDULE = '0 0 * * * ? *'
AUDIT_DELIVERY_SCHEDULE = '0/5 * * * * ? *'


def ensure_support_xxl_job(ssh):
    """Create immutable executor configuration and idempotent support job definitions."""
    _, _, values = ensure_xxl_job_env(ssh)
    executor_env = REMOTE_ROOT + '/xxl-job/support-executor.env'
    with ssh.open_sftp() as sftp:
        ensure_file(sftp, executor_env, (
            'XXL_JOB_ENABLED=true\n'
            'XXL_JOB_ADMIN_ADDRESSES=http://xxl-job-admin:8080/xxl-job-admin\n'
            'XXL_JOB_ACCESS_TOKEN=' + values['XXL_JOB_ACCESS_TOKEN'] + '\n'
            'XXL_JOB_EXECUTOR_ADDRESS=http://support:9994\n'
            'XXL_JOB_EXECUTOR_PORT=9994\n'))

    mysql_ip = container_ip(ssh, 'roamly-cloud-mysql-1')
    with forward(ssh, mysql_ip, 3306) as port:
        with pymysql.connect(host='127.0.0.1', port=port, user='roamly_xxl_job',
                password=values['XXL_JOB_DB_PASSWORD'], database='roamly_xxl_job',
                autocommit=True) as database:
            with database.cursor() as cursor:
                cursor.execute("""
                    INSERT INTO xxl_job_group(app_name,title,address_type,address_list,update_time)
                    SELECT 'roamly-support','Roamly Support',0,NULL,NOW()
                    WHERE NOT EXISTS (SELECT 1 FROM xxl_job_group
                                      WHERE app_name='roamly-support')
                    """)
                cursor.execute("SELECT id FROM xxl_job_group WHERE app_name='roamly-support'")
                group_id = cursor.fetchone()[0]
                definitions = (
                    ('supportSlaRefresh', '客服工单SLA超时刷新', SLA_SCHEDULE, 60, 2),
                    ('supportIdleClose', '客服工单七天空闲关闭', IDLE_CLOSE_SCHEDULE, 120, 2),
                    ('supportAuditDelivery', '客服审计Outbox投递',
                     AUDIT_DELIVERY_SCHEDULE, 60, 2))
                job_ids = {}
                for handler, description, schedule, timeout, retries in definitions:
                    cursor.execute("""
                        INSERT INTO xxl_job_info(job_group,job_desc,add_time,update_time,author,
                          alarm_email,schedule_type,schedule_conf,misfire_strategy,
                          executor_route_strategy,executor_handler,executor_param,
                          executor_block_strategy,executor_timeout,executor_fail_retry_count,
                          glue_type,glue_source,glue_remark,glue_updatetime,child_jobid,
                          trigger_status,trigger_last_time,trigger_next_time)
                        SELECT %s,%s,NOW(),NOW(),'roamly','','CRON',%s,'DO_NOTHING','FIRST',%s,'',
                          'SERIAL_EXECUTION',%s,%s,'BEAN','','初始化',NOW(),'',0,0,0
                        WHERE NOT EXISTS (SELECT 1 FROM xxl_job_info WHERE executor_handler=%s)
                        """, (group_id, description, schedule, handler, timeout, retries, handler))
                    cursor.execute("""
                        SELECT id,job_group,schedule_type,schedule_conf,misfire_strategy,
                               executor_route_strategy,executor_block_strategy,
                               executor_timeout,executor_fail_retry_count
                        FROM xxl_job_info WHERE executor_handler=%s
                        """, (handler,))
                    row = cursor.fetchone()
                    expected = (group_id, 'CRON', schedule, 'DO_NOTHING', 'FIRST',
                                'SERIAL_EXECUTION', timeout, retries)
                    if row is None or row[1:] != expected:
                        raise RuntimeError('Support XXL-JOB definition differs: ' + handler)
                    job_ids[handler] = row[0]
    return executor_env, group_id, job_ids
