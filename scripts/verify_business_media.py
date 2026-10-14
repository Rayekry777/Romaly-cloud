"""Verify business-media parity through Gateway, platform, merchant Feign, MySQL and private S3."""
import json
from pathlib import Path
import re
import shlex

import pymysql

from business_media_scenarios import exercise
from remote import HOST, REMOTE_ROOT
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]


def _capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=120)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1200:] or 'Business-media remote check failed')
    return value


def verify_business_media(ssh):
    baseline = json.loads((ROOT / 'docs/baseline/business-media-samples.json').read_text(encoding='utf-8'))
    environment = dict(line.split('=', 1) for line in
        (ROOT / '.runtime/cloud.env').read_text().splitlines() if '=' in line)
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/seaweedfs-verified.json') as stream:
        storage = json.loads(stream.read())
    if storage.get('putGetDeleteVerified') is not True or storage.get('bucket') != 'roamly-business':
        raise RuntimeError('SeaweedFS has not passed the required storage baseline')

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port, \
            pymysql.connect(host='127.0.0.1', port=port, user='roamly_platform',
                password=environment['PLATFORM_DB_PASSWORD'], database='roamly_platform',
                charset='utf8mb4', autocommit=True) as database:
        with database.cursor() as cursor:
            cursor.execute('SELECT COALESCE(MAX(id),0) FROM business_media_asset')
            before = cursor.fetchone()[0]
        cases = exercise(f'http://{HOST}:18080/api')
        if cases != baseline['cases']:
            raise AssertionError('Business-media behavior differs from the isolated monolith baseline')
        with database.cursor() as cursor:
            cursor.execute('''
                SELECT id,uploader_merchant_account_id,purpose,status,bucket_name,object_key,
                       original_filename,mime_type,byte_size,width,height,owner_type,owner_id,
                       expires_at,deleted_at
                FROM business_media_asset WHERE id>%s ORDER BY id
                ''', (before,))
            rows = cursor.fetchall()
    if len(rows) != 1:
        raise AssertionError('Exactly one valid media record must be created by the parity scenarios')
    row = rows[0]
    object_key = row[5]
    if (row[2:5] != ('LICENSE', 'DELETED', 'roamly-business')
            or row[6] != 'license.png' or row[7] != 'image/png'
            or row[9:11] != (320, 320) or row[11] is not None or row[12] is not None
            or row[13] is not None or row[14] is None):
        raise AssertionError('Platform media metadata does not match the committed lifecycle result')
    if not re.fullmatch(r'onboarding/license/[0-9]+/[0-9]{4}/[0-9]{2}/[a-f0-9-]+\.png', object_key):
        raise AssertionError('Platform generated an unexpected private object key')

    image = storage['image']
    if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', image):
        raise AssertionError('Unpinned SeaweedFS verification image')
    platform_env = storage['platformEnv']
    probe = ("code=$(curl -sS -o /dev/null -w '%{http_code}' --aws-sigv4 "
        "'aws:amz:${S3_REGION}:s3' --user \"${S3_ACCESS_KEY}:${S3_SECRET_KEY}\" "
        "\"${S3_ENDPOINT}/${S3_BUCKET}/" + object_key + "\"); test \"$code\" = 404")
    runner = ('docker run --rm --network roamly-cloud_default --read-only '
        '--tmpfs /tmp:rw,noexec,nosuid,size=8m --cap-drop ALL --security-opt no-new-privileges:true '
        '--env-file ' + shlex.quote(platform_env) + ' --entrypoint sh ' + shlex.quote(image)
        + ' -c ' + shlex.quote(probe))
    _capture(ssh, runner)
    return {
        'cases': cases,
        'databaseChecks': ['single valid row', 'platform-owned metadata', 'deleted lifecycle',
                           'cleanup retry marker cleared'],
        'objectChecks': ['authenticated private write/read', 'deleted object absent'],
        'baselineCommit': baseline['sourceCommit']
    }
