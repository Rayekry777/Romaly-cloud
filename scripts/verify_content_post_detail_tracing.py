"""Verify one Gateway -> content -> identity/platform/merchant post-detail trace."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import secrets
import subprocess
import time
import urllib.error
import urllib.request

import pymysql

from remote import connect, HOST, REMOTE_ROOT
from verify_content_follows import PASSWORD_HASH
from verify_content_tracing import flatten, remote_json, tempo_ip
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
SOURCES = [
    'roamly-content', 'roamly-api', 'roamly-infrastructure', 'roamly-clients', 'pom.xml',
    'scripts/verify_content_post_detail_tracing.py'
]
FORBIDDEN_ATTRIBUTE_PARTS = {
    'authorization', 'password', 'token', 'secret', 'phone',
    'request.body', 'response.body', 'idempotency'
}


def request_detail(post_id, traceparent):
    request = urllib.request.Request(
        f'http://{HOST}:18080/api/v1/posts/{post_id}', headers={'traceparent': traceparent})
    try:
        response = urllib.request.urlopen(request, timeout=30)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        payload = response.read()
        if response.status != 200:
            raise RuntimeError(f'Post detail trace trigger returned {response.status}')
        return json.loads(payload)


def wait_trace(ssh, trace_id, timeout=120):
    address = f'http://{tempo_ip(ssh)}:3200/api/traces/{trace_id}'
    expected = {'roamly-gateway', 'roamly-content', 'roamly-identity',
                'roamly-platform', 'roamly-merchant'}
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        try:
            trace = remote_json(ssh, address)
            spans, keys = flatten(trace)
            if expected <= {span['service'] for span in spans}:
                return trace, spans, keys
        except (RuntimeError, json.JSONDecodeError, urllib.error.URLError):
            pass
        time.sleep(3)
    raise RuntimeError('Tempo did not return all five post-detail services')


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if subprocess.check_output(
            ['git', 'status', '--porcelain', '--', *SOURCES], cwd=ROOT, text=True).strip():
        raise SystemExit('Commit post-detail tracing sources before VM verification')
    trace_id = secrets.token_hex(16)
    traceparent = f'00-{trace_id}-{secrets.token_hex(8)}-01'
    user_id = post_id = shop_id = media_id = None
    phone = '133' + f'{secrets.randbelow(100_000_000):08d}'
    nickname = '详情链路' + secrets.token_hex(3)

    with connect() as ssh:
        with ssh.open_sftp() as sftp:
            deployed = {}
            for service in ('gateway', 'identity', 'content', 'platform', 'merchant'):
                with sftp.open(REMOTE_ROOT + f'/{service}-verified.json') as stream:
                    deployed[service] = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
                environment = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                                   if '=' in line)
        content_sha = deployed['content'].get('gitSha', '')
        if not re.fullmatch(r'[a-f0-9]{40}', content_sha):
            raise RuntimeError('Content deployment has no valid Git SHA')
        if subprocess.run(['git', 'merge-base', '--is-ancestor', content_sha, sha], cwd=ROOT).returncode:
            raise RuntimeError('Content deployment is not an ancestor of the trace source')
        if subprocess.run(['git', 'diff', '--quiet', content_sha, sha, '--',
                           'roamly-content', 'roamly-api', 'roamly-infrastructure',
                           'roamly-clients', 'pom.xml'], cwd=ROOT).returncode:
            raise RuntimeError('Deploy content after the latest service source changes')

        mysql_ip = container_ip(ssh, 'roamly-cloud-mysql-1')
        with forward(ssh, mysql_ip, 3306) as port, \
                pymysql.connect(host='127.0.0.1', port=port, user='roamly_identity',
                    password=environment['IDENTITY_DB_PASSWORD'], database='roamly_identity',
                    charset='utf8mb4', autocommit=True) as identity_db, \
                pymysql.connect(host='127.0.0.1', port=port, user='roamly_content',
                    password=environment['CONTENT_DB_PASSWORD'], database='roamly_content',
                    charset='utf8mb4', autocommit=True) as content_db, \
                pymysql.connect(host='127.0.0.1', port=port, user='roamly_platform',
                    password=environment['PLATFORM_DB_PASSWORD'], database='roamly_platform',
                    charset='utf8mb4', autocommit=True) as platform_db, \
                pymysql.connect(host='127.0.0.1', port=port, user='roamly_merchant',
                    password=environment['MERCHANT_DB_PASSWORD'], database='roamly_merchant',
                    charset='utf8mb4', autocommit=True) as merchant_db:
            try:
                with identity_db.cursor() as cursor:
                    cursor.execute("""
                        INSERT INTO user(phone,password_hash,nick_name,icon)
                        VALUES(%s,%s,%s,'')
                        """, (phone, PASSWORD_HASH, nickname))
                    user_id = cursor.lastrowid
                with merchant_db.cursor() as cursor:
                    source_id = 8_000_000_000 + secrets.randbelow(900_000_000)
                    cursor.execute("""
                        INSERT INTO shop(name,type_id,city_code,images,address,x,y,sold,comments,score,
                                         status,source_application_id,business_hours_json)
                        VALUES('链路门店',1,'330100','/trace-shop.jpg','链路地址',120.1,30.2,
                               0,0,50,'CLOSED',%s,'{}')
                        """, (source_id,))
                    shop_id = cursor.lastrowid
                with content_db.cursor() as cursor:
                    cursor.execute("""
                        INSERT INTO post(user_id,section_id,shop_visit,shop_id,city_code,content,status)
                        VALUES(%s,1,1,%s,'330100','链路详情',0)
                        """, (user_id, shop_id))
                    post_id = cursor.lastrowid
                with platform_db.cursor() as cursor:
                    cursor.execute("""
                        INSERT INTO media_asset(owner_user_id,storage_path,mime_type,file_size,
                                                width,height,status,bound_type,bound_id)
                        VALUES(%s,%s,'image/jpeg',12,640,480,1,1,%s)
                        """, (user_id, f'/media/post/{post_id}/trace.jpg', post_id))
                    media_id = cursor.lastrowid
                with content_db.cursor() as cursor:
                    cursor.execute('INSERT INTO post_media(post_id,media_asset_id,sort) VALUES(%s,%s,0)',
                                   (post_id, media_id))

                detail = request_detail(post_id, traceparent)
                if detail.get('code') != 'OK' or detail['data']['id'] != str(post_id) \
                        or detail['data']['author']['id'] != str(user_id) \
                        or detail['data']['media'][0]['id'] != str(media_id) \
                        or detail['data']['shop']['id'] != str(shop_id):
                    raise RuntimeError('Post detail trace trigger changed the business result')
                trace, spans, attribute_keys = wait_trace(ssh, trace_id)
            finally:
                if post_id:
                    with content_db.cursor() as cursor:
                        cursor.execute('DELETE FROM post_media WHERE post_id=%s', (post_id,))
                        cursor.execute('DELETE FROM post WHERE id=%s', (post_id,))
                if media_id:
                    with platform_db.cursor() as cursor:
                        cursor.execute('DELETE FROM media_asset WHERE id=%s', (media_id,))
                if shop_id:
                    with merchant_db.cursor() as cursor:
                        cursor.execute('DELETE FROM shop WHERE id=%s', (shop_id,))
                if user_id:
                    with identity_db.cursor() as cursor:
                        cursor.execute('DELETE FROM user_profile WHERE user_id=%s', (user_id,))
                        cursor.execute('DELETE FROM user WHERE id=%s', (user_id,))

        serialized = json.dumps(trace, ensure_ascii=False, separators=(',', ':'))
        if any(value in serialized for value in (phone, nickname)):
            raise RuntimeError('A verification profile value was captured in the trace')
        forbidden = sorted(key for key in attribute_keys
                           if any(part in key for part in FORBIDDEN_ATTRIBUTE_PARTS))
        if forbidden:
            raise RuntimeError('A forbidden sensitive or high-cardinality trace attribute was exported')
        by_id = {span['spanId']: span for span in spans if span['spanId']}
        edges = {(by_id[span['parentSpanId']]['service'], span['service'])
                 for span in spans if span['parentSpanId'] in by_id
                 and by_id[span['parentSpanId']]['service'] != span['service']}
        expected_edges = {
            ('roamly-gateway', 'roamly-content'),
            ('roamly-content', 'roamly-identity'),
            ('roamly-content', 'roamly-platform'),
            ('roamly-content', 'roamly-merchant'),
        }
        if not expected_edges <= edges:
            raise RuntimeError('Post detail trace is missing one or more service edges')

        verified_at = datetime.now(timezone.utc).isoformat()
        content_deployment = dict(deployed['content'])
        content_deployment.update({
            'contentTracingVerified': True,
            'contentPostDetailTracingVerified': True,
            'contentPostDetailTracingVerifiedAt': verified_at,
            'contentPostDetailTracingEvidence': 'docs/verification/content-post-detail-tracing.json'
        })
        temporary = REMOTE_ROOT + '/content-verified.json.tmp'
        with ssh.open_sftp() as sftp:
            with sftp.open(temporary, 'w') as stream:
                stream.write(json.dumps(content_deployment, ensure_ascii=False, indent=2))
            sftp.chmod(temporary, 0o600)
            sftp.posix_rename(temporary, REMOTE_ROOT + '/content-verified.json')

    evidence = {
        'sourceGitSha': sha,
        'contentDeploymentGitSha': content_sha,
        'verifiedAt': verified_at,
        'businessTrigger': 'GET /api/v1/posts/{postId}',
        'businessResult': {'status': 200, 'code': 'OK'},
        'businessFactWritten': False,
        'traceIdPreserved': True,
        'services': sorted({span['service'] for span in spans}),
        'spanCount': len(spans),
        'spanNames': sorted({span['name'] for span in spans}),
        'serviceEdges': sorted([list(edge) for edge in edges]),
        'requiredServiceEdges': sorted([list(edge) for edge in expected_edges]),
        'forbiddenAttributeKeys': forbidden,
        'credentialOrProfileCaptured': False,
        'fixturesCleaned': True,
        'serviceGitShas': {service: value['gitSha'] for service, value in deployed.items()}
    }
    (ROOT / 'docs/verification/content-post-detail-tracing.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/content-sections.json').write_text(
        json.dumps(content_deployment, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print('PASS: post detail spans Gateway, content, identity, platform and merchant in one trace.')


if __name__ == '__main__':
    main()
