"""Verify post publishing, owned facts and media coordination through Gateway."""
import json
import secrets
import time

import pymysql

from remote import HOST, REMOTE_ROOT, execute
from verify_platform_review_media import _register, _request, _upload
from vm_tunnel import container_ip, forward


GATEWAY_API = f'http://{HOST}:18080/api'


def _wait_healthy(ssh, container, timeout=90):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        _, stdout, _ = ssh.exec_command(
            f"docker inspect {container} --format '{{{{.State.Health.Status}}}}'", timeout=15)
        state = stdout.read().decode().strip()
        if stdout.channel.recv_exit_status() == 0 and state == 'healthy':
            return
        time.sleep(2)
    raise RuntimeError(f'{container} did not recover health')


def verify(ssh, request):
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        environment = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    author_token, author_id = _register(GATEWAY_API)
    other_token, other_id = _register(GATEWAY_API)
    post_ids = []
    uploaded = []
    shop_id = None
    source_id = 7_900_000_000 + secrets.randbelow(800_000_000)
    platform_paused = False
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
                cursor.execute('SELECT current_city_code FROM user_profile WHERE user_id=%s', (author_id,))
                city_code = cursor.fetchone()[0]
            with merchant_db.cursor() as cursor:
                cursor.execute("""
                    INSERT INTO shop(name,type_id,city_code,district_code,images,address,x,y,sold,
                                     comments,score,status,source_application_id,business_hours_json,
                                     activated_at)
                    VALUES(%s,1,'330100','330106','/create-shop.jpg','动态发布门店地址',
                           120.1,30.2,0,0,50,'ACTIVE',%s,'{}',CURRENT_TIMESTAMP)
                    """, ('动态发布门店' + secrets.token_hex(3), source_id))
                shop_id = cursor.lastrowid

            if request('POST', '/v1/posts', {'content': '匿名', 'shopVisit': False},
                       expected=401).get('code') != 'UNAUTHORIZED':
                raise AssertionError('Anonymous publishing was accepted')
            if request('POST', '/v1/posts', {'content': ' ', 'shopVisit': False},
                       token=author_token, expected=400).get('code') != 'VALIDATION_FAILED':
                raise AssertionError('Blank publishing content validation differs')

            ordinary = request('POST', '/v1/posts', {
                'title': '   ', 'content': '  普通动态发布  ', 'mediaIds': [],
                'shopVisit': False, 'locationLabel': '用户选择位置'},
                token=author_token, expected=201)['data']
            ordinary_id = int(ordinary['id'])
            post_ids.append(ordinary_id)
            if ordinary_id <= 9_007_199_254_740_991:
                raise AssertionError('Publishing did not allocate a global Long ID')
            with content_db.cursor() as cursor:
                cursor.execute("""
                    SELECT user_id,section_id,shop_visit,shop_id,city_code,district_code,
                           location_label,title,content,liked_count,comment_count,status
                    FROM post WHERE id=%s
                    """, (ordinary_id,))
                expected = (int(author_id), 1, 0, None, city_code, None,
                            '用户选择位置', None, '普通动态发布', 0, 0, 0)
                actual = cursor.fetchone()
                if actual != expected:
                    raise AssertionError(f'Ordinary publishing facts differ: actual={actual!r}, expected={expected!r}')
                cursor.execute("""
                    SELECT event_id,payload FROM event_outbox
                    WHERE event_type='PostChanged' AND aggregate_type='Post' AND aggregate_id=%s
                    """, (str(ordinary_id),))
                event_id, payload = cursor.fetchone()
                payload = json.loads(payload)
                if payload.get('action') != 'CREATED' or payload.get('userId') != str(author_id):
                    raise AssertionError('PostChanged create event differs')
                cursor.execute("""
                    SELECT COUNT(*) FROM command_deduplication
                    WHERE caller_service='roamly-content' AND command_type='PostMediaCommit'
                      AND idempotency_key=%s AND request_fingerprint=%s
                    """, (event_id, payload['operationId']))
                if cursor.fetchone()[0] != 1:
                    raise AssertionError('Publishing media confirmation receipt is missing')

            first = _upload(GATEWAY_API, author_token, purpose='POST')['data']
            second = _upload(GATEWAY_API, author_token, purpose='POST')['data']
            foreign = _upload(GATEWAY_API, other_token, purpose='POST')['data']
            uploaded.extend([(first, author_token), (second, author_token), (foreign, other_token)])
            if request('POST', '/v1/posts', {
                    'content': '重复媒体', 'mediaIds': [first['id'], first['id']], 'shopVisit': False},
                    token=author_token, expected=400).get('code') != 'INVALID_ARGUMENT':
                raise AssertionError('Duplicate media IDs were accepted')
            if request('POST', '/v1/posts', {
                    'content': '越权媒体', 'mediaIds': [foreign['id']], 'shopVisit': False},
                    token=author_token, expected=403).get('code') != 'MEDIA_NOT_OWNED':
                raise AssertionError('Foreign media was accepted')

            shop_post = request('POST', '/v1/posts', {
                'title': ' 探店发布 ', 'content': ' 探店正文 ',
                'mediaIds': [second['id'], first['id']], 'shopVisit': True,
                'sectionId': '2', 'shopId': str(shop_id),
                'locationLabel': '不应采用客户端位置'}, token=author_token, expected=201)['data']
            shop_post_id = int(shop_post['id'])
            post_ids.append(shop_post_id)
            with content_db.cursor() as cursor:
                cursor.execute("""
                    SELECT shop_id,city_code,district_code,location_label,title,content
                    FROM post WHERE id=%s
                    """, (shop_post_id,))
                if cursor.fetchone() != (shop_id, '330100', '330106',
                                          '动态发布门店地址', '探店发布', '探店正文'):
                    raise AssertionError('Shop publishing placement differs')
                cursor.execute('SELECT media_asset_id,sort FROM post_media WHERE post_id=%s ORDER BY sort',
                               (shop_post_id,))
                if cursor.fetchall() != ((int(second['id']), 0), (int(first['id']), 1)):
                    raise AssertionError('Publishing media order differs')
            with platform_db.cursor() as cursor:
                cursor.execute('SELECT id,status,bound_type,bound_id FROM media_asset WHERE id IN (%s,%s) ORDER BY id',
                               (int(first['id']), int(second['id'])))
                rows = cursor.fetchall()
                if len(rows) != 2 or any(row[1:] != (1, 1, shop_post_id) for row in rows):
                    raise AssertionError('Platform media binding differs')
                cursor.execute('SELECT state FROM media_post_binding_state WHERE post_id=%s', (shop_post_id,))
                if cursor.fetchone()[0] != 'COMMITTED':
                    raise AssertionError('Publishing media operation was not committed')

            with content_db.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM post WHERE user_id=%s', (author_id,))
                before_outage = cursor.fetchone()[0]
            if execute(ssh, 'docker pause roamly-cloud-platform-1'):
                raise RuntimeError('Platform pause failed')
            platform_paused = True
            try:
                unavailable = request('POST', '/v1/posts', {
                    'content': '平台故障', 'mediaIds': [], 'shopVisit': False},
                    token=author_token, expected=503)
                if unavailable.get('code') != 'PLATFORM_MEDIA_SERVICE_UNAVAILABLE':
                    raise AssertionError('Platform outage publishing error differs')
            finally:
                execute(ssh, 'docker unpause roamly-cloud-platform-1')
                platform_paused = False
            _wait_healthy(ssh, 'roamly-cloud-platform-1')
            with content_db.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM post WHERE user_id=%s', (author_id,))
                if cursor.fetchone()[0] != before_outage:
                    raise AssertionError('Platform outage created content facts')
        finally:
            if platform_paused:
                execute(ssh, 'docker unpause roamly-cloud-platform-1')
            for post_id in post_ids:
                with content_db.cursor() as cursor:
                    cursor.execute("""
                        DELETE FROM command_deduplication WHERE caller_service='roamly-content'
                          AND command_type='PostMediaCommit' AND idempotency_key IN (
                            SELECT event_id FROM event_outbox WHERE aggregate_type='Post' AND aggregate_id=%s)
                        """, (str(post_id),))
                    cursor.execute('DELETE FROM post_media WHERE post_id=%s', (post_id,))
                    cursor.execute("DELETE FROM event_outbox WHERE aggregate_type='Post' AND aggregate_id=%s",
                                   (str(post_id),))
                    cursor.execute('DELETE FROM post WHERE id=%s', (post_id,))
                with platform_db.cursor() as cursor:
                    cursor.execute('DELETE FROM media_post_binding_state WHERE post_id=%s', (post_id,))
                    cursor.execute("""
                        DELETE FROM command_deduplication
                        WHERE caller_service='roamly-content' AND command_type LIKE %s
                          AND JSON_UNQUOTE(JSON_EXTRACT(response_json,'$.postId'))=%s
                        """, ('MEDIA_POST_%', str(post_id)))
            for media, token in uploaded:
                try:
                    with platform_db.cursor() as cursor:
                        cursor.execute("""
                            UPDATE media_asset SET status=0,bound_type=NULL,bound_id=NULL,
                              expire_time=DATE_ADD(NOW(6),INTERVAL 1 HOUR) WHERE id=%s
                            """, (int(media['id']),))
                    _request('DELETE', GATEWAY_API + '/v1/media/images/' + media['id'], 204,
                             headers={'Authorization': 'Bearer ' + token})
                except Exception:
                    pass
            if uploaded:
                with platform_db.cursor() as cursor:
                    ids = [int(value[0]['id']) for value in uploaded]
                    cursor.execute('DELETE FROM media_asset WHERE id IN (' + ','.join(['%s'] * len(ids)) + ')', ids)
            if shop_id is not None:
                with merchant_db.cursor() as cursor:
                    cursor.execute('DELETE FROM shop WHERE id=%s AND source_application_id=%s',
                                   (shop_id, source_id))
            for token in (author_token, other_token):
                try:
                    request('DELETE', '/v1/auth/session', token=token, expected=204)
                except Exception:
                    pass
            with identity_db.cursor() as cursor:
                cursor.execute('DELETE FROM user_profile WHERE user_id IN (%s,%s)', (author_id, other_id))
                cursor.execute('DELETE FROM user WHERE id IN (%s,%s)', (author_id, other_id))

        with content_db.cursor() as cursor:
            cursor.execute('SELECT COUNT(*) FROM post WHERE user_id IN (%s,%s)', (author_id, other_id))
            if cursor.fetchone()[0] != 0:
                raise AssertionError('Publishing content fixtures were not cleaned')

    return [
        'publishing authentication and validation',
        'ordinary publishing, global Long ID and normalized facts',
        'PostChanged CREATED outbox and platform confirmation receipt',
        'duplicate and foreign media rejection',
        'shop publishing and authoritative placement',
        'ordered media relations and committed platform bindings',
        'platform outage fail-closed without content facts',
        'four-database publishing fixture cleanup',
    ]
