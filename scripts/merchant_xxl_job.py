"""Provision the merchant XXL-JOB executor and bounded realtime Outbox delivery job."""
import pymysql

from remote import REMOTE_ROOT
from vm_tunnel import container_ip, forward
from xxl_job_env import ensure_file, ensure_xxl_job_env


SCHEDULE = '0/5 * * * * ? *'
REVIEW_MEDIA_RECOVERY_SCHEDULE = '0/30 * * * * ? *'
APPLICATION_SUBMISSION_RECOVERY_SCHEDULE = '15/30 * * * * ? *'


def ensure_merchant_xxl_job(ssh):
    _, _, values = ensure_xxl_job_env(ssh)
    executor_env = REMOTE_ROOT + '/xxl-job/merchant-executor.env'
    with ssh.open_sftp() as sftp:
        ensure_file(sftp, executor_env, (
            'XXL_JOB_ENABLED=true\n'
            'XXL_JOB_ADMIN_ADDRESSES=http://xxl-job-admin:8080/xxl-job-admin\n'
            'XXL_JOB_ACCESS_TOKEN=' + values['XXL_JOB_ACCESS_TOKEN'] + '\n'
            'XXL_JOB_EXECUTOR_ADDRESS=http://merchant:9997\n'
            'XXL_JOB_EXECUTOR_PORT=9997\n'))

    mysql_ip = container_ip(ssh, 'roamly-cloud-mysql-1')
    with forward(ssh, mysql_ip, 3306) as port:
        with pymysql.connect(host='127.0.0.1', port=port, user='roamly_xxl_job',
                password=values['XXL_JOB_DB_PASSWORD'], database='roamly_xxl_job',
                autocommit=True) as database:
            with database.cursor() as cursor:
                cursor.execute("""
                    INSERT INTO xxl_job_group(app_name,title,address_type,address_list,update_time)
                    SELECT 'roamly-merchant','Roamly Merchant',0,NULL,NOW()
                    WHERE NOT EXISTS (SELECT 1 FROM xxl_job_group WHERE app_name='roamly-merchant')
                    """)
                cursor.execute("SELECT id FROM xxl_job_group WHERE app_name='roamly-merchant'")
                group_id = cursor.fetchone()[0]
                cursor.execute("""
                    INSERT INTO xxl_job_info(job_group,job_desc,add_time,update_time,author,alarm_email,
                      schedule_type,schedule_conf,misfire_strategy,executor_route_strategy,executor_handler,
                      executor_param,executor_block_strategy,executor_timeout,executor_fail_retry_count,
                      glue_type,glue_source,glue_remark,glue_updatetime,child_jobid,trigger_status,
                      trigger_last_time,trigger_next_time)
                    SELECT %s,'商户实时Outbox投递',NOW(),NOW(),'roamly','',
                      'CRON',%s,'DO_NOTHING','FIRST','merchantRealtimeDelivery','',
                      'SERIAL_EXECUTION',60,2,'BEAN','','初始化',NOW(),'',0,0,0
                    WHERE NOT EXISTS (SELECT 1 FROM xxl_job_info WHERE executor_handler='merchantRealtimeDelivery')
                    """, (group_id, SCHEDULE))
                cursor.execute("""
                    SELECT id,job_group,schedule_type,schedule_conf,executor_route_strategy,
                           executor_block_strategy,executor_timeout,executor_fail_retry_count
                    FROM xxl_job_info WHERE executor_handler='merchantRealtimeDelivery'
                    """)
                job = cursor.fetchone()
                cursor.execute("""
                    INSERT INTO xxl_job_info(job_group,job_desc,add_time,update_time,author,alarm_email,
                      schedule_type,schedule_conf,misfire_strategy,executor_route_strategy,executor_handler,
                      executor_param,executor_block_strategy,executor_timeout,executor_fail_retry_count,
                      glue_type,glue_source,glue_remark,glue_updatetime,child_jobid,trigger_status,
                      trigger_last_time,trigger_next_time)
                    SELECT %s,'商户点评媒体提交窗口恢复',NOW(),NOW(),'roamly','',
                      'CRON',%s,'DO_NOTHING','FIRST','merchantReviewMediaRecovery','',
                      'SERIAL_EXECUTION',60,2,'BEAN','','初始化',NOW(),'',0,0,0
                    WHERE NOT EXISTS (SELECT 1 FROM xxl_job_info WHERE executor_handler='merchantReviewMediaRecovery')
                    """, (group_id, REVIEW_MEDIA_RECOVERY_SCHEDULE))
                cursor.execute("""
                    SELECT id,job_group,schedule_type,schedule_conf,executor_route_strategy,
                           executor_block_strategy,executor_timeout,executor_fail_retry_count
                    FROM xxl_job_info WHERE executor_handler='merchantReviewMediaRecovery'
                    """)
                recovery_job = cursor.fetchone()
                cursor.execute("""
                    INSERT INTO xxl_job_info(job_group,job_desc,add_time,update_time,author,alarm_email,
                      schedule_type,schedule_conf,misfire_strategy,executor_route_strategy,executor_handler,
                      executor_param,executor_block_strategy,executor_timeout,executor_fail_retry_count,
                      glue_type,glue_source,glue_remark,glue_updatetime,child_jobid,trigger_status,
                      trigger_last_time,trigger_next_time)
                    SELECT %s,'商户入驻提交窗口恢复',NOW(),NOW(),'roamly','',
                      'CRON',%s,'DO_NOTHING','FIRST','merchantApplicationSubmissionRecovery','',
                      'SERIAL_EXECUTION',60,2,'BEAN','','初始化',NOW(),'',0,0,0
                    WHERE NOT EXISTS (SELECT 1 FROM xxl_job_info
                                      WHERE executor_handler='merchantApplicationSubmissionRecovery')
                    """, (group_id, APPLICATION_SUBMISSION_RECOVERY_SCHEDULE))
                cursor.execute("""
                    SELECT id,job_group,schedule_type,schedule_conf,executor_route_strategy,
                           executor_block_strategy,executor_timeout,executor_fail_retry_count
                    FROM xxl_job_info WHERE executor_handler='merchantApplicationSubmissionRecovery'
                    """)
                application_recovery_job = cursor.fetchone()
    expected = (group_id, 'CRON', SCHEDULE, 'FIRST', 'SERIAL_EXECUTION', 60, 2)
    if job is None or job[1:] != expected:
        raise RuntimeError('Merchant XXL-JOB definition differs from the reviewed contract')
    recovery_expected = (group_id, 'CRON', REVIEW_MEDIA_RECOVERY_SCHEDULE,
                         'FIRST', 'SERIAL_EXECUTION', 60, 2)
    if recovery_job is None or recovery_job[1:] != recovery_expected:
        raise RuntimeError('Merchant review media recovery definition differs from the reviewed contract')
    application_expected = (group_id, 'CRON', APPLICATION_SUBMISSION_RECOVERY_SCHEDULE,
                            'FIRST', 'SERIAL_EXECUTION', 60, 2)
    if application_recovery_job is None or application_recovery_job[1:] != application_expected:
        raise RuntimeError('Merchant application recovery definition differs from the reviewed contract')
    return executor_env, group_id, job[0], recovery_job[0], application_recovery_job[0]
