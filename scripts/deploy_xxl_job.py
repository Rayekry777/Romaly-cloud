"""Deploy an internal-only XXL-JOB 3.4.2 admin on Java 21 with isolated MySQL storage."""
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re
import shlex
import subprocess

import pymysql

from remote import connect, execute, REMOTE_ROOT
from vm_tunnel import container_ip, forward
from xxl_job_env import ensure_xxl_job_env


ROOT = Path(__file__).resolve().parents[1]
DEPLOY = ROOT / 'deploy/xxl-job'
VERSION = '3.4.2'
BASE_IMAGE = 'xuxueli/xxl-job-admin@sha256:fa6ad9343f41be414446685f00c28456444577c8209948760c8089b493c39e35'
SCHEMA_SHA256 = '6fb3b764bd63a66e63f23c4cb6254a5cb277fa0db23bec14586935699fb60483'
EXPECTED_TABLES = [
    'xxl_job_group', 'xxl_job_info', 'xxl_job_lock', 'xxl_job_log',
    'xxl_job_log_report', 'xxl_job_logglue', 'xxl_job_registry', 'xxl_job_user']


def parse_env(path):
    return dict(line.split('=', 1) for line in path.read_text(encoding='utf-8').splitlines()
                if line and not line.startswith('#'))


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=300)
    value = out.read().decode().strip()
    failure = out.channel.recv_exit_status()
    if failure:
        raise RuntimeError(err.read().decode().strip()[-2000:] or 'XXL-JOB command failed')
    return value


def statements(path):
    content = path.read_text(encoding='utf-8')
    if hashlib.sha256(path.read_bytes()).hexdigest() != SCHEMA_SHA256:
        raise RuntimeError('Pinned official XXL-JOB schema checksum mismatch')
    if any(token in content.upper() for token in ('DROP TABLE', 'TRUNCATE TABLE', 'DELETE FROM')):
        raise RuntimeError('Unexpected destructive statement in XXL-JOB schema')
    result = []
    current = []
    for line in content.splitlines():
        if line.lstrip().startswith('#'):
            continue
        current.append(line)
        if line.rstrip().endswith(';'):
            statement = '\n'.join(current).strip()
            current = []
            upper = statement.upper()
            if upper.startswith('CREATE DATABASE') or upper.startswith('USE '):
                continue
            result.append(statement)
    return result


def create_table_statements(path):
    """Return the pinned schema's CREATE TABLE statements keyed by table name."""
    result = {}
    for statement in statements(path):
        match = re.match(r'CREATE\s+TABLE\s+`([^`]+)`', statement, re.IGNORECASE)
        if match:
            result[match.group(1)] = statement
    if sorted(result) != EXPECTED_TABLES:
        raise RuntimeError('Pinned XXL-JOB schema table set is unexpected')
    return result


def recovery_statements(path, existing):
    """Select non-destructive schema statements for an empty or partially restored database."""
    unexpected = sorted(set(existing) - set(EXPECTED_TABLES))
    if unexpected:
        raise RuntimeError('XXL-JOB system schema contains unexpected tables')
    if not existing:
        return statements(path)
    schema = create_table_statements(path)
    return [schema[table] for table in sorted(set(EXPECTED_TABLES) - set(existing))]


def initialize_database(ssh, values):
    core = parse_env(ROOT / '.runtime/cloud.env')
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        with pymysql.connect(host='127.0.0.1', port=port, user='root',
                             password=core['MYSQL_ROOT_PASSWORD'], autocommit=True) as database:
            with database.cursor() as cursor:
                cursor.execute('CREATE DATABASE IF NOT EXISTS `roamly_xxl_job` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci')
                cursor.execute('CREATE USER IF NOT EXISTS %s@%s IDENTIFIED BY %s',
                               ('roamly_xxl_job', '%', values['XXL_JOB_DB_PASSWORD']))
                cursor.execute('ALTER USER %s@%s IDENTIFIED BY %s',
                               ('roamly_xxl_job', '%', values['XXL_JOB_DB_PASSWORD']))
                cursor.execute('GRANT ALL PRIVILEGES ON `roamly_xxl_job`.* TO %s@%s',
                               ('roamly_xxl_job', '%'))
                cursor.execute('USE `roamly_xxl_job`')
                cursor.execute("SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE() ORDER BY table_name")
                existing = [row[0] for row in cursor.fetchall()]
                for statement in recovery_statements(DEPLOY / 'tables_xxl_job.sql', existing):
                    cursor.execute(statement)
                cursor.execute("UPDATE xxl_job_user SET password=SHA2(%s,256),token=NULL WHERE username='admin'",
                               (values['XXL_JOB_ADMIN_PASSWORD'],))
                cursor.execute("""
                    INSERT INTO xxl_job_group(app_name,title,address_type,address_list,update_time)
                    SELECT 'roamly-platform','Roamly Platform',0,NULL,NOW()
                    WHERE NOT EXISTS (SELECT 1 FROM xxl_job_group WHERE app_name='roamly-platform')
                    """)
                cursor.execute("SELECT id FROM xxl_job_group WHERE app_name='roamly-platform'")
                group_id = cursor.fetchone()[0]
                cursor.execute("""
                    INSERT INTO xxl_job_info(job_group,job_desc,add_time,update_time,author,alarm_email,
                      schedule_type,schedule_conf,misfire_strategy,executor_route_strategy,executor_handler,
                      executor_param,executor_block_strategy,executor_timeout,executor_fail_retry_count,
                      glue_type,glue_source,glue_remark,glue_updatetime,child_jobid,trigger_status,
                      trigger_last_time,trigger_next_time)
                    SELECT %s,'平台媒体过期与失败删除清理',NOW(),NOW(),'roamly','',
                      'CRON','0 0 * * * ? *','DO_NOTHING','FIRST','platformMediaCleanup','',
                      'SERIAL_EXECUTION',300,2,'BEAN','','初始化',NOW(),'',0,0,0
                    WHERE NOT EXISTS (SELECT 1 FROM xxl_job_info WHERE executor_handler='platformMediaCleanup')
                    """, (group_id,))
                cursor.execute("SELECT id FROM xxl_job_info WHERE executor_handler='platformMediaCleanup'")
                job_id = cursor.fetchone()[0]
                cursor.execute("SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE() ORDER BY table_name")
                tables = [row[0] for row in cursor.fetchall()]
    if tables != EXPECTED_TABLES:
        raise RuntimeError('Unexpected XXL-JOB system table set')
    return group_id, job_id, tables


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    sources = ['deploy/xxl-job', 'scripts/deploy_xxl_job.py', 'scripts/test_deploy_xxl_job.py',
               'scripts/xxl_job_env.py']
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *sources], cwd=ROOT, text=True).strip():
        raise RuntimeError('Commit XXL-JOB deployment sources before building a SHA-tagged image')
    (ROOT / '.runtime').mkdir(exist_ok=True)
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(DEPLOY / 'XxlJobHealthcheck.java')], check=True)
    with connect() as ssh:
        previous = None
        with ssh.open_sftp() as sftp:
            admin_env, executor_env, values = ensure_xxl_job_env(ssh)
            try:
                with sftp.open(REMOTE_ROOT + '/xxl-job-verified.json') as stream:
                    previous = json.loads(stream.read())
            except FileNotFoundError:
                pass
            with sftp.open(REMOTE_ROOT + '/gateway-verified.json') as stream:
                java_image = json.loads(stream.read())['baseImage']
        group_id, job_id, tables = initialize_database(ssh, values)
        capture(ssh, 'docker pull ' + shlex.quote(BASE_IMAGE) + ' >/dev/null')
        release = f'{REMOTE_ROOT}/releases/{sha}/xxl-job'
        with ssh.open_sftp() as sftp:
            for directory in (f'{REMOTE_ROOT}/releases/{sha}', release):
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            sftp.put(str(DEPLOY / 'Dockerfile'), release + '/Dockerfile')
            sftp.put(str(ROOT / '.runtime/XxlJobHealthcheck.class'), release + '/XxlJobHealthcheck.class')
        if execute(ssh, f'cd {shlex.quote(release)} && docker build '
                f'--build-arg XXL_JOB_BASE_IMAGE={shlex.quote(BASE_IMAGE)} '
                f'--build-arg JAVA_RUNTIME_IMAGE={shlex.quote(java_image)} '
                f'--label org.opencontainers.image.revision={sha} -t roamly-xxl-job:{sha} .'):
            raise RuntimeError('XXL-JOB image build failed')
        image = capture(ssh, f"docker image inspect roamly-xxl-job:{sha} --format '{{{{.Id}}}}'")
        if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
            raise RuntimeError('Invalid XXL-JOB image ID')
        compose = (DEPLOY / 'compose.yaml').read_text(encoding='utf-8')
        compose = compose.replace('${XXL_JOB_DEPLOY_IMAGE:?required immutable image ID}', image)
        compose = compose.replace('${XXL_JOB_ADMIN_ENV:?required mode-600 admin environment}', admin_env)
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(compose.replace('\r\n', '\n'))
        command = f'cd {shlex.quote(release)} && docker compose'
        capture(ssh, command + ' config --quiet')
        try:
            capture(ssh, command + ' up -d --no-deps --wait --wait-timeout 240 xxl-job-admin')
            container = json.loads(capture(ssh, 'docker inspect roamly-cloud-xxl-job-admin-1'))[0]
            if container['State']['Health']['Status'] != 'healthy':
                raise RuntimeError('XXL-JOB admin is not healthy')
            if container['HostConfig']['PortBindings']:
                raise RuntimeError('XXL-JOB admin must not publish host ports')
            if container['Config']['User'] != '10001:10001' or not container['HostConfig']['ReadonlyRootfs']:
                raise RuntimeError('XXL-JOB runtime hardening mismatch')
            capture(ssh, command + ' up -d --force-recreate --no-deps --wait --wait-timeout 240 xxl-job-admin')
            published = capture(ssh, "docker ps --format '{{.Names}}|{{.Ports}}' | grep -E '0.0.0.0:|\\[::\\]:'")
            if published.splitlines() != ['roamly-cloud-gateway-1|0.0.0.0:18080->8080/tcp, [::]:18080->8080/tcp']:
                raise RuntimeError('Unexpected published host port')
        except Exception:
            if previous:
                old = previous['release']
                if not re.fullmatch(re.escape(REMOTE_ROOT) + r'/releases/[a-f0-9]{40}/xxl-job', old):
                    raise RuntimeError('Unsafe previous XXL-JOB release path')
                execute(ssh, f'cd {shlex.quote(old)} && docker compose up -d --no-deps --wait --wait-timeout 240 xxl-job-admin')
            else:
                execute(ssh, command + ' stop xxl-job-admin')
            raise
        evidence = {
            'gitSha': sha, 'version': VERSION, 'baseImage': BASE_IMAGE,
            'javaRuntimeImage': java_image, 'javaVersion': 21, 'imageId': image,
            'release': release, 'verifiedAt': datetime.now(timezone.utc).isoformat(),
            'healthy': True, 'publishedPorts': [], 'runtimeUser': '10001:10001',
            'readOnlyRootFilesystem': True, 'systemDatabase': 'roamly_xxl_job',
            'systemTables': tables, 'officialSchemaSha256': SCHEMA_SHA256,
            'secretsExcludedFromEvidence': True,
            'platformGroupId': group_id, 'platformMediaCleanupJobId': job_id,
            'platformExecutorRegistered': False, 'platformMediaCleanupVerified': False,
            'executorEnv': executor_env, 'recreatePersistenceVerified': True,
        }
        with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/xxl-job-verified.json', 'w') as stream:
            stream.write(json.dumps(evidence, indent=2) + '\n')
        (ROOT / 'docs/verification/xxl-job-deployment.json').write_text(
            json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
    print('PASS: XXL-JOB 3.4.2 is healthy, internal-only, Java 21, persistent and ready for executor registration.')


if __name__ == '__main__':
    main()
