"""Provision the Discovery executor and restartable projection calibration job."""

import pymysql

from remote import REMOTE_ROOT
from vm_tunnel import container_ip, forward
from xxl_job_env import ensure_file, ensure_xxl_job_env


BOOTSTRAP_SCHEDULE = "0 30 3 * * ? *"
BOOTSTRAP_HANDLER = "discoveryProjectionBootstrap"
EXECUTOR_ADDRESS = "http://discovery:9992"


def ensure_discovery_xxl_job(ssh):
    """Create immutable executor configuration and the reviewed daily calibration job."""
    _, _, values = ensure_xxl_job_env(ssh)
    executor_env = REMOTE_ROOT + "/xxl-job/discovery-executor.env"
    with ssh.open_sftp() as sftp:
        ensure_file(sftp, executor_env, (
            "XXL_JOB_ENABLED=true\n"
            "XXL_JOB_ADMIN_ADDRESSES=http://xxl-job-admin:8080/xxl-job-admin\n"
            "XXL_JOB_ACCESS_TOKEN=" + values["XXL_JOB_ACCESS_TOKEN"] + "\n"
            "XXL_JOB_EXECUTOR_ADDRESS=" + EXECUTOR_ADDRESS + "\n"
            "XXL_JOB_EXECUTOR_PORT=9992\n"))

    mysql_ip = container_ip(ssh, "roamly-cloud-mysql-1")
    with forward(ssh, mysql_ip, 3306) as port:
        with pymysql.connect(host="127.0.0.1", port=port, user="roamly_xxl_job",
                password=values["XXL_JOB_DB_PASSWORD"], database="roamly_xxl_job",
                autocommit=True) as database:
            with database.cursor() as cursor:
                cursor.execute("""
                    INSERT INTO xxl_job_group(app_name,title,address_type,address_list,update_time)
                    SELECT 'roamly-discovery','Roamly Discovery',0,NULL,NOW()
                    WHERE NOT EXISTS (SELECT 1 FROM xxl_job_group
                                      WHERE app_name='roamly-discovery')
                    """)
                cursor.execute("SELECT id FROM xxl_job_group WHERE app_name='roamly-discovery'")
                group_id = cursor.fetchone()[0]
                cursor.execute("""
                    INSERT INTO xxl_job_info(job_group,job_desc,add_time,update_time,author,
                      alarm_email,schedule_type,schedule_conf,misfire_strategy,
                      executor_route_strategy,executor_handler,executor_param,
                      executor_block_strategy,executor_timeout,executor_fail_retry_count,
                      glue_type,glue_source,glue_remark,glue_updatetime,child_jobid,
                      trigger_status,trigger_last_time,trigger_next_time)
                    SELECT %s,'发现投影全量校准',NOW(),NOW(),'roamly','','CRON',%s,
                      'DO_NOTHING','FIRST',%s,'','SERIAL_EXECUTION',900,1,
                      'BEAN','','初始化',NOW(),'',0,0,0
                    WHERE NOT EXISTS (SELECT 1 FROM xxl_job_info WHERE executor_handler=%s)
                    """, (group_id, BOOTSTRAP_SCHEDULE, BOOTSTRAP_HANDLER, BOOTSTRAP_HANDLER))
                cursor.execute("""
                    SELECT id,job_group,schedule_type,schedule_conf,misfire_strategy,
                           executor_route_strategy,executor_block_strategy,
                           executor_timeout,executor_fail_retry_count,trigger_status,
                           trigger_next_time
                    FROM xxl_job_info WHERE executor_handler=%s
                    """, (BOOTSTRAP_HANDLER,))
                row = cursor.fetchone()
                expected = (group_id, "CRON", BOOTSTRAP_SCHEDULE, "DO_NOTHING", "FIRST",
                            "SERIAL_EXECUTION", 900, 1)
                if row is None or row[1:9] != expected or row[9] not in (0, 1):
                    raise RuntimeError("Discovery XXL-JOB definition differs")
    return executor_env, group_id, row[0], bool(row[9]), row[10]
