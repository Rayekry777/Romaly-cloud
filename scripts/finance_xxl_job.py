"""Provision the finance executor and bounded finance jobs."""
import pymysql

from remote import REMOTE_ROOT
from vm_tunnel import container_ip, forward
from xxl_job_env import ensure_file, ensure_xxl_job_env


OUTBOX_SCHEDULE = '0/5 * * * * ? *'
EXECUTION_SCHEDULE = '0/10 * * * * ? *'
SETTLEMENT_SCHEDULE = '0 0 2 * * ? *'


def ensure_finance_xxl_job(ssh):
    """Create immutable executor configuration and idempotent job definitions."""
    _, _, values = ensure_xxl_job_env(ssh)
    executor_env = REMOTE_ROOT + '/xxl-job/finance-executor.env'
    with ssh.open_sftp() as sftp:
        ensure_file(sftp, executor_env, (
            'XXL_JOB_ENABLED=true\n'
            'XXL_JOB_ADMIN_ADDRESSES=http://xxl-job-admin:8080/xxl-job-admin\n'
            'XXL_JOB_ACCESS_TOKEN=' + values['XXL_JOB_ACCESS_TOKEN'] + '\n'
            'XXL_JOB_EXECUTOR_ADDRESS=http://finance:9995\n'
            'XXL_JOB_EXECUTOR_PORT=9995\n'))

    mysql_ip = container_ip(ssh, 'roamly-cloud-mysql-1')
    with forward(ssh, mysql_ip, 3306) as port:
        with pymysql.connect(host='127.0.0.1', port=port, user='roamly_xxl_job',
                password=values['XXL_JOB_DB_PASSWORD'], database='roamly_xxl_job',
                autocommit=True) as database:
            with database.cursor() as cursor:
                cursor.execute("""
                    INSERT INTO xxl_job_group(app_name,title,address_type,address_list,update_time)
                    SELECT 'roamly-finance','Roamly Finance',0,NULL,NOW()
                    WHERE NOT EXISTS (SELECT 1 FROM xxl_job_group WHERE app_name='roamly-finance')
                    """)
                cursor.execute("SELECT id FROM xxl_job_group WHERE app_name='roamly-finance'")
                group_id = cursor.fetchone()[0]
                definitions = (
                    ('financeOutboxDelivery', '退款事件Outbox投递', OUTBOX_SCHEDULE, 60, 2),
                    ('financeRefundExecution', '退款执行租约与失败恢复', EXECUTION_SCHEDULE, 120, 2),
                    ('financeSettlementGeneration', 'T+1结算批次生成与首次执行',
                     SETTLEMENT_SCHEDULE, 300, 1))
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
                        SELECT id,job_group,schedule_type,schedule_conf,executor_route_strategy,
                               executor_block_strategy,executor_timeout,executor_fail_retry_count
                        FROM xxl_job_info WHERE executor_handler=%s
                        """, (handler,))
                    row = cursor.fetchone()
                    expected = (group_id, 'CRON', schedule, 'FIRST',
                                'SERIAL_EXECUTION', timeout, retries)
                    if row is None or row[1:] != expected:
                        raise RuntimeError('Finance XXL-JOB definition differs: ' + handler)
                    job_ids[handler] = row[0]
    return executor_env, group_id, job_ids
