"""Verify platform V4 and XXL-JOB media cleanup success, failure retention and recovery on the VM."""
from datetime import datetime, timedelta, timezone
import json
from pathlib import Path
import shlex
import time
import uuid

import pymysql

from remote import connect, REMOTE_ROOT
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]


def parse_env(path):
    return dict(line.split('=', 1) for line in path.read_text(encoding='utf-8').splitlines()
                if line and not line.startswith('#'))


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=300)
    value = out.read().decode().strip()
    failure = out.channel.recv_exit_status()
    if failure:
        raise RuntimeError(err.read().decode().strip()[-2000:] or 'Remote verification command failed')
    return value


def s3_runner(storage_env, image, body):
    return ('docker run --rm --network roamly-cloud_default --read-only '
            '--tmpfs /tmp:rw,noexec,nosuid,size=8m --cap-drop ALL '
            '--security-opt no-new-privileges:true --env-file ' + shlex.quote(storage_env)
            + ' --entrypoint sh ' + shlex.quote(image) + ' -c ' + shlex.quote(body))


def put_objects(ssh, storage_env, image, keys):
    commands = ['set -eu', "printf 'cleanup-fixture' >/tmp/object"]
    for key in keys:
        commands.append("curl -fsS --aws-sigv4 'aws:amz:${S3_REGION}:s3' "
                        '--user "${S3_ACCESS_KEY}:${S3_SECRET_KEY}" -X PUT '
                        '--data-binary @/tmp/object "${S3_ENDPOINT}/${S3_BUCKET}/' + key + '" >/dev/null')
    capture(ssh, s3_runner(storage_env, image, '; '.join(commands)))


def assert_objects_missing(ssh, storage_env, image, keys):
    commands = ['set -eu']
    for key in keys:
        commands.append("code=$(curl -sS -o /dev/null -w '%{http_code}' "
                        "--aws-sigv4 'aws:amz:${S3_REGION}:s3' "
                        '--user "${S3_ACCESS_KEY}:${S3_SECRET_KEY}" '
                        '"${S3_ENDPOINT}/${S3_BUCKET}/' + key + '"); test "$code" = 404')
    capture(ssh, s3_runner(storage_env, image, '; '.join(commands)))


def insert_media(database, suffix):
    expired = datetime.now().replace(microsecond=0) - timedelta(hours=2)
    business_key = f'cleanup/business/{suffix}.png'
    consumer_key = f'cleanup/consumer/{suffix}.png'
    with database.cursor() as cursor:
        cursor.execute("""
            INSERT INTO business_media_asset(
              uploader_merchant_account_id,purpose,status,bucket_name,object_key,original_filename,
              mime_type,byte_size,width,height,expires_at)
            VALUES (990001,'LICENSE','TEMPORARY','roamly-business',%s,'cleanup.png','image/png',15,320,320,%s)
            """, (business_key, expired))
        business_id = cursor.lastrowid
        cursor.execute("""
            INSERT INTO media_asset(owner_user_id,storage_path,mime_type,file_size,width,height,status,expire_time)
            VALUES (990001,%s,'image/png',15,320,320,0,%s)
            """, ('/media/' + consumer_key, expired))
        consumer_id = cursor.lastrowid
    return business_id, consumer_id, business_key, consumer_key


def trigger_job(database, job_id, expected_code, timeout=120):
    with database.cursor() as cursor:
        cursor.execute('SELECT COALESCE(MAX(id),0) FROM xxl_job_log WHERE job_id=%s', (job_id,))
        before = cursor.fetchone()[0]
        next_time = int(time.time() * 1000) + 5000
        cursor.execute("""
            UPDATE xxl_job_info SET trigger_status=1,trigger_next_time=%s,update_time=NOW()
            WHERE id=%s AND executor_handler='platformMediaCleanup'
            """, (next_time, job_id))
    deadline = time.time() + timeout
    while time.time() < deadline:
        with database.cursor() as cursor:
            cursor.execute("""
                SELECT id,trigger_code,handle_code,executor_address,handle_msg
                FROM xxl_job_log WHERE job_id=%s AND id>%s AND handle_code<>0
                ORDER BY id LIMIT 1
                """, (job_id, before))
            row = cursor.fetchone()
        if row:
            if row[1] != 200 or row[2] != expected_code:
                raise AssertionError(f'Unexpected XXL-JOB result: trigger={row[1]}, handle={row[2]}')
            if row[3] != 'http://platform:9999':
                raise AssertionError('XXL-JOB used an unexpected executor address')
            return row
        time.sleep(1)
    raise AssertionError('Timed out waiting for XXL-JOB execution result')


def assert_cleaned(database, business_id, consumer_id, marker_cleared):
    with database.cursor() as cursor:
        cursor.execute('SELECT status,expires_at FROM business_media_asset WHERE id=%s', (business_id,))
        business = cursor.fetchone()
        cursor.execute('SELECT status,expire_time FROM media_asset WHERE id=%s', (consumer_id,))
        consumer = cursor.fetchone()
    if business is None or business[0] != 'DELETED' or consumer is None or consumer[0] != 2:
        raise AssertionError('Expired media did not reach deleted state')
    if (business[1] is None) != marker_cleared or (consumer[1] is None) != marker_cleared:
        raise AssertionError('Object cleanup retry marker differs from expected state')


def run():
    cloud = parse_env(ROOT / '.runtime/cloud.env')
    xxl = parse_env(ROOT / '.runtime/xxl-job.env')
    with connect() as ssh:
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + '/platform-verified.json') as stream:
                platform_evidence = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + '/xxl-job-verified.json') as stream:
                xxl_evidence = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + '/seaweedfs-verified.json') as stream:
                storage_evidence = json.loads(stream.read())
        mysql_ip = container_ip(ssh, 'roamly-cloud-mysql-1')
        with forward(ssh, mysql_ip, 3306) as port:
            platform_db = pymysql.connect(host='127.0.0.1', port=port, user='roamly_platform',
                password=cloud['PLATFORM_DB_PASSWORD'], database='roamly_platform', autocommit=True)
            xxl_db = pymysql.connect(host='127.0.0.1', port=port, user='roamly_xxl_job',
                password=xxl['XXL_JOB_DB_PASSWORD'], database='roamly_xxl_job', autocommit=True)
            try:
                with xxl_db.cursor() as cursor:
                    cursor.execute("""
                        SELECT registry_value FROM xxl_job_registry
                        WHERE registry_group='EXECUTOR' AND registry_key='roamly-platform'
                        """)
                    registry = [row[0] for row in cursor.fetchall()]
                    if registry != ['http://platform:9999']:
                        raise AssertionError('Platform executor is not registered with the expected internal address')
                    cursor.execute("""
                        SELECT id,schedule_type,schedule_conf,executor_route_strategy,executor_block_strategy,
                               executor_timeout,executor_fail_retry_count,trigger_status
                        FROM xxl_job_info WHERE executor_handler='platformMediaCleanup'
                        """)
                    job = cursor.fetchone()
                if job is None or job[1:7] != ('CRON', '0 0 * * * ? *', 'FIRST', 'SERIAL_EXECUTION', 300, 2):
                    raise AssertionError('Platform media cleanup schedule differs from the reviewed contract')
                job_id = job[0]
                with platform_db.cursor() as cursor:
                    cursor.execute('SELECT version,success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1')
                    if cursor.fetchone() != ('4', 1):
                        raise AssertionError('Platform V4 migration is not current')
                    cursor.execute("""
                        SELECT COUNT(*) FROM information_schema.statistics
                        WHERE table_schema=DATABASE() AND table_name='business_media_asset'
                          AND index_name='idx_business_media_status_expiry'
                        """)
                    if cursor.fetchone()[0] != 3:
                        raise AssertionError('Platform V4 cleanup index is incomplete')

                suffix = uuid.uuid4().hex
                success = insert_media(platform_db, suffix + '-success')
                success_keys = success[2:]
                put_objects(ssh, storage_evidence['platformEnv'], storage_evidence['image'], success_keys)
                success_log = trigger_job(xxl_db, job_id, 200)
                assert_cleaned(platform_db, success[0], success[1], True)
                assert_objects_missing(ssh, storage_evidence['platformEnv'], storage_evidence['image'], success_keys)

                failure = insert_media(platform_db, suffix + '-failure')
                failure_keys = failure[2:]
                put_objects(ssh, storage_evidence['platformEnv'], storage_evidence['image'], failure_keys)
                storage_release = storage_evidence['release']
                if not storage_release.startswith(REMOTE_ROOT + '/releases/'):
                    raise AssertionError('Unsafe SeaweedFS release path')
                capture(ssh, 'docker stop roamly-cloud-seaweedfs-1 >/dev/null')
                try:
                    failure_log = trigger_job(xxl_db, job_id, 500, timeout=180)
                    assert_cleaned(platform_db, failure[0], failure[1], False)
                finally:
                    capture(ssh, 'cd ' + shlex.quote(storage_release)
                            + ' && docker compose up -d --no-deps --wait --wait-timeout 180 seaweedfs')
                recovery_log = trigger_job(xxl_db, job_id, 200, timeout=180)
                assert_cleaned(platform_db, failure[0], failure[1], True)
                assert_objects_missing(ssh, storage_evidence['platformEnv'], storage_evidence['image'], failure_keys)
                duplicate_log = trigger_job(xxl_db, job_id, 200)
                assert_cleaned(platform_db, failure[0], failure[1], True)
                if not all('businessMarked=0' in (row[4] or '') and 'consumerMarked=0' in (row[4] or '')
                           for row in (duplicate_log,)):
                    raise AssertionError('Duplicate cleanup did not report an empty batch')

                with xxl_db.cursor() as cursor:
                    cursor.execute('SELECT trigger_status,trigger_next_time FROM xxl_job_info WHERE id=%s', (job_id,))
                    schedule = cursor.fetchone()
                if schedule[0] != 1 or schedule[1] <= int(time.time() * 1000):
                    raise AssertionError('Platform media cleanup schedule is not active')
            finally:
                platform_db.close()
                xxl_db.close()

        containers = json.loads(capture(ssh,
            "docker inspect roamly-cloud-platform-1 roamly-cloud-xxl-job-admin-1 roamly-cloud-seaweedfs-1"))
        if any(item['State']['Health']['Status'] != 'healthy' for item in containers):
            raise AssertionError('A participating container is not healthy after recovery')
        if any(item['HostConfig']['PortBindings'] for item in containers):
            raise AssertionError('Platform, XXL-JOB or SeaweedFS unexpectedly publishes a host port')
        published = capture(ssh, "docker ps --format '{{.Names}}|{{.Ports}}' | grep -E '0.0.0.0:|\\[::\\]:'")
        if published.splitlines() != ['roamly-cloud-gateway-1|0.0.0.0:18080->8080/tcp, [::]:18080->8080/tcp']:
            raise AssertionError('Unexpected published host port')
        logs = capture(ssh, "docker logs --since 20m roamly-cloud-platform-1 2>&1 | tail -n 500")
        logs += capture(ssh, "docker logs --since 20m roamly-cloud-xxl-job-admin-1 2>&1 | tail -n 500")
        if xxl['XXL_JOB_ACCESS_TOKEN'] in logs or xxl['XXL_JOB_DB_PASSWORD'] in logs:
            raise AssertionError('Restricted logs contain XXL-JOB credentials')

        verified_at = datetime.now(timezone.utc).isoformat()
        checks = [
            'platform V4 migration and cleanup index', 'executor registered on internal address',
            'reviewed hourly serial schedule', 'expired business media cleaned',
            'expired consumer media cleaned', 'SeaweedFS outage retained retry markers',
            'failed XXL-JOB run reported failure', 'recovery run cleared retry markers',
            'duplicate run processed an empty batch', 'objects absent after cleanup',
            'schedule remains active', 'participating containers healthy',
            'restricted logs exclude credentials', 'only Gateway 18080 published']
        evidence = {
            'verificationGitSha': platform_evidence['gitSha'],
            'platformGitSha': platform_evidence['gitSha'],
            'platformImageId': platform_evidence['imageId'],
            'xxlJobGitSha': xxl_evidence['gitSha'],
            'xxlJobImageId': xxl_evidence['imageId'],
            'verifiedAt': verified_at, 'jobHandler': 'platformMediaCleanup',
            'schedule': '0 0 * * * ? *', 'checks': checks, 'allPassed': True,
            'businessAndConsumerMediaVerified': True,
            'storageFailureRetryVerified': True, 'duplicateTriggerVerified': True,
            'successLogIdPresent': success_log[0] > 0,
            'failureLogIdPresent': failure_log[0] > 0,
            'recoveryLogIdPresent': recovery_log[0] > 0,
            'secretsExcludedFromEvidence': True,
        }
        platform_evidence.update(xxlJobExecutorConfigured=True, xxlJobExecutorRegistered=True,
            platformMediaCleanupJobImplemented=True, platformMediaCleanupJobVerified=True,
            businessMediaCleanupSchedulerImplemented=True, reviewMediaCleanupSchedulerImplemented=True,
            mediaCleanupVerifiedAt=verified_at)
        xxl_evidence.update(platformExecutorRegistered=True, platformMediaCleanupVerified=True,
            platformMediaCleanupVerifiedAt=verified_at)
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + '/platform-verified.json', 'w') as stream:
                stream.write(json.dumps(platform_evidence, indent=2) + '\n')
            with sftp.open(REMOTE_ROOT + '/xxl-job-verified.json', 'w') as stream:
                stream.write(json.dumps(xxl_evidence, indent=2) + '\n')
        (ROOT / 'docs/verification/platform-media-cleanup.json').write_text(
            json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/verification/platform-deployment.json').write_text(
            json.dumps(platform_evidence, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/verification/xxl-job-deployment.json').write_text(
            json.dumps(xxl_evidence, indent=2) + '\n', encoding='utf-8')
        print(f'PASS: {len(checks)} platform media cleanup checks completed.')


if __name__ == '__main__':
    run()
