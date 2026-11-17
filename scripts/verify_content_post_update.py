"""Verify complete post replacement and cross-service media recovery through Gateway."""
import hashlib
import json
import secrets
import time
import uuid

import pymysql

from remote import HOST, REMOTE_ROOT, execute
from verify_platform_review_media import _register, _request, _upload
from vm_tunnel import container_ip, forward


GATEWAY_API = f'http://{HOST}:18080/api'


def _wait_healthy(ssh, container, timeout=90):
    deadline = time.monotonic() + timeout
    last = ''
    while time.monotonic() < deadline:
        _, stdout, _ = ssh.exec_command(
            f"docker inspect {container} --format '{{{{.State.Health.Status}}}}'", timeout=15)
        last = stdout.read().decode().strip()
        if stdout.channel.recv_exit_status() == 0 and last == 'healthy':
            return
        time.sleep(2)
    raise RuntimeError(f'{container} did not recover health; last state {last}')


def _fingerprint(section_id, shop_visit, shop_id, city_code, district_code,
                 location_label, title, content, media_ids):
    values = [section_id, shop_visit, shop_id, city_code, district_code,
              location_label, title, content, ','.join(str(value) for value in media_ids)]
    canonical = '\x1f'.join('null' if value is None else str(value) for value in values)
    return hashlib.sha256(canonical.encode()).hexdigest()


def verify(ssh, request):
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        environment = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    author_token, author_id = _register(GATEWAY_API)
    other_token, other_id = _register(GATEWAY_API)
    post_id = None
    shop_id = None
    source_id = 7_100_000_000 + secrets.randbelow(800_000_000)
    uploaded = []
    event_ids = []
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
                    VALUES(%s,1,'330100','330106','/update-shop.jpg','动态更新门店地址',
                           120.1,30.2,0,0,50,'ACTIVE',%s,'{}',CURRENT_TIMESTAMP)
                    """, ('动态更新门店' + secrets.token_hex(3), source_id))
                shop_id = cursor.lastrowid
            with content_db.cursor() as cursor:
                cursor.execute("""
                    INSERT INTO post(user_id,section_id,shop_visit,city_code,title,content,status)
                    VALUES(%s,1,0,%s,'旧标题','旧正文',0)
                    """, (author_id, city_code))
                post_id = cursor.lastrowid

            first = _upload(GATEWAY_API, author_token, purpose='POST')['data']
            second = _upload(GATEWAY_API, author_token, purpose='POST')['data']
            uploaded.extend([first, second])

            invalid = request('PUT', f'/v1/posts/{post_id}', {
                'title': 'x', 'content': ' ', 'mediaIds': [], 'shopVisit': False},
                token=author_token, expected=400)
            if invalid.get('code') != 'VALIDATION_FAILED':
                raise AssertionError('Blank update content validation differs')
            if request('PUT', f'/v1/posts/{post_id}', {
                    'content': '禁止越权', 'mediaIds': [], 'shopVisit': False},
                    token=other_token, expected=403).get('code') != 'FORBIDDEN':
                raise AssertionError('Non-author post update was accepted')
            if request('PUT', f'/v1/posts/{post_id}', {
                    'content': '未登录', 'mediaIds': [], 'shopVisit': False},
                    expected=401).get('code') != 'UNAUTHORIZED':
                raise AssertionError('Anonymous post update was accepted')

            ordinary_body = {'title': '   ', 'content': '  普通动态更新  ',
                             'mediaIds': [], 'shopVisit': False,
                             'locationLabel': '用户选择位置'}
            ordinary = request('PUT', f'/v1/posts/{post_id}', ordinary_body,
                               token=author_token)['data']
            if ordinary.get('title') is not None or ordinary['content'] != '普通动态更新' \
                    or ordinary['shopVisit'] or ordinary['section']['id'] != '1':
                raise AssertionError('Ordinary complete replacement differs')
            with content_db.cursor() as cursor:
                cursor.execute("""
                    SELECT section_id,shop_visit,shop_id,city_code,district_code,location_label,title,content
                    FROM post WHERE id=%s
                    """, (post_id,))
                if cursor.fetchone() != (1, 0, None, city_code, None,
                                          '用户选择位置', None, '普通动态更新'):
                    raise AssertionError('Ordinary placement fact differs')

            shop_body = {'title': '探店更新', 'content': '探店正文',
                         'mediaIds': [first['id']], 'shopVisit': True,
                         'sectionId': '2', 'shopId': str(shop_id),
                         'locationLabel': '不应采用客户端位置'}
            shop = request('PUT', f'/v1/posts/{post_id}', shop_body,
                           token=author_token)['data']
            if not shop['shopVisit'] or shop['section']['id'] != '2' \
                    or shop['shop']['id'] != str(shop_id) \
                    or [item['id'] for item in shop['media']] != [first['id']]:
                raise AssertionError('Shop-visit complete replacement differs')
            with content_db.cursor() as cursor:
                cursor.execute("""
                    SELECT shop_id,city_code,district_code,location_label FROM post WHERE id=%s
                    """, (post_id,))
                if cursor.fetchone() != (shop_id, '330100', '330106', '动态更新门店地址'):
                    raise AssertionError('Shop authoritative placement differs')
            with platform_db.cursor() as cursor:
                cursor.execute('SELECT status,bound_type,bound_id FROM media_asset WHERE id=%s',
                               (int(first['id']),))
                if cursor.fetchone() != (1, 1, post_id):
                    raise AssertionError('Platform did not bind the first post image')

            recovery_title = '恢复窗口更新'
            recovery_content = '恢复窗口正文'
            recovery_label = '恢复位置'
            target_id = int(second['id'])
            operation_id = f'post:{post_id}:' + hashlib.sha256(str(target_id).encode()).hexdigest()[:32]
            event_id = str(uuid.uuid4())
            event_ids.append(event_id)
            fingerprint = _fingerprint(1, 0, None, city_code, None, recovery_label,
                                       recovery_title, recovery_content, [target_id])
            payload = json.dumps({'action': 'UPDATED', 'userId': str(author_id),
                                  'operationId': operation_id,
                                  'requestFingerprint': fingerprint,
                                  'mediaIds': [str(target_id)]}, separators=(',', ':'))
            with platform_db.cursor() as cursor:
                cursor.execute("""
                    INSERT INTO media_post_binding_state(
                      post_id,operation_id,owner_user_id,previous_media_ids,target_media_ids,state)
                    VALUES(%s,%s,%s,%s,%s,'PREPARED')
                    ON DUPLICATE KEY UPDATE operation_id=VALUES(operation_id),
                      owner_user_id=VALUES(owner_user_id),previous_media_ids=VALUES(previous_media_ids),
                      target_media_ids=VALUES(target_media_ids),state='PREPARED'
                    """, (post_id, operation_id, author_id,
                          json.dumps([int(first['id'])]), json.dumps([target_id])))
                cursor.execute("""
                    UPDATE media_asset SET status=1,bound_type=1,bound_id=%s,expire_time=NULL
                    WHERE id=%s AND owner_user_id=%s AND status=0
                    """, (post_id, target_id, author_id))
                if cursor.rowcount != 1:
                    raise AssertionError('Recovery fixture could not prepare the target media')
            with content_db.cursor() as cursor:
                cursor.execute("""
                    UPDATE post SET section_id=1,shop_visit=0,shop_id=NULL,city_code=%s,
                      district_code=NULL,location_label=%s,title=%s,content=%s WHERE id=%s
                    """, (city_code, recovery_label, recovery_title, recovery_content, post_id))
                cursor.execute('DELETE FROM post_media WHERE post_id=%s', (post_id,))
                cursor.execute('INSERT INTO post_media(post_id,media_asset_id,sort) VALUES(%s,%s,0)',
                               (post_id, target_id))
                cursor.execute("""
                    INSERT INTO event_outbox(event_id,event_type,aggregate_type,aggregate_id,
                      aggregate_version,occurred_at,trace_id,producer_service,topic,payload,
                      global_xid,global_outcome)
                    VALUES(%s,'PostChanged','Post',%s,1,NOW(6),%s,'roamly-content',
                      'roamly.domain-event',%s,NULL,'COMMITTED')
                    """, (event_id, str(post_id), event_id, payload))

            recovery_body = {'title': recovery_title, 'content': recovery_content,
                             'mediaIds': [str(target_id)], 'shopVisit': False,
                             'locationLabel': recovery_label}
            recovered = request('PUT', f'/v1/posts/{post_id}', recovery_body,
                                token=author_token)['data']
            if recovered['title'] != recovery_title \
                    or [item['id'] for item in recovered['media']] != [str(target_id)]:
                raise AssertionError('Commit-window retry did not return the committed post')
            with platform_db.cursor() as cursor:
                cursor.execute('SELECT state FROM media_post_binding_state WHERE post_id=%s', (post_id,))
                if cursor.fetchone()[0] != 'COMMITTED':
                    raise AssertionError('Commit-window retry did not confirm platform media')
                cursor.execute('SELECT status FROM media_asset WHERE id=%s', (int(first['id']),))
                if cursor.fetchone()[0] != 2:
                    raise AssertionError('Replaced media did not enter deleted state')
            with content_db.cursor() as cursor:
                cursor.execute("""
                    SELECT COUNT(*) FROM command_deduplication
                    WHERE caller_service='roamly-content' AND command_type='PostMediaCommit'
                      AND idempotency_key=%s AND request_fingerprint=%s
                    """, (event_id, operation_id))
                if cursor.fetchone()[0] != 1:
                    raise AssertionError('Content did not persist the media confirmation receipt')

            with content_db.cursor() as cursor:
                cursor.execute('SELECT title,content FROM post WHERE id=%s', (post_id,))
                before_outage = cursor.fetchone()
            if execute(ssh, 'docker pause roamly-cloud-platform-1'):
                raise RuntimeError('Platform pause failed')
            platform_paused = True
            try:
                unavailable = request('PUT', f'/v1/posts/{post_id}', {
                    'title': '不可提交', 'content': '平台故障', 'mediaIds': [], 'shopVisit': False},
                    token=author_token, expected=503)
                if unavailable.get('code') != 'PLATFORM_MEDIA_SERVICE_UNAVAILABLE':
                    raise AssertionError('Platform outage update error differs')
            finally:
                execute(ssh, 'docker unpause roamly-cloud-platform-1')
                platform_paused = False
            _wait_healthy(ssh, 'roamly-cloud-platform-1')
            with content_db.cursor() as cursor:
                cursor.execute('SELECT title,content FROM post WHERE id=%s', (post_id,))
                if cursor.fetchone() != before_outage:
                    raise AssertionError('Platform outage changed content facts')

            if request('PUT', f'/v1/posts/{post_id}', {
                    'content': '普通动态', 'mediaIds': [], 'shopVisit': False, 'sectionId': '2'},
                    token=author_token, expected=400).get('code') != 'INVALID_ARGUMENT':
                raise AssertionError('Ordinary post accepted sectionId')
            if request('PUT', f'/v1/posts/{post_id}', {
                    'content': '错误分区', 'mediaIds': [], 'shopVisit': True,
                    'sectionId': '1', 'shopId': str(shop_id)},
                    token=author_token, expected=400).get('code') != 'SECTION_NOT_ALLOWED_FOR_SHOP_VISIT':
                raise AssertionError('Shop post accepted a disallowed section')
        finally:
            if platform_paused:
                execute(ssh, 'docker unpause roamly-cloud-platform-1')
            for media in uploaded:
                try:
                    with platform_db.cursor() as cursor:
                        cursor.execute("""
                            UPDATE media_asset SET status=0,bound_type=NULL,bound_id=NULL,
                              expire_time=DATE_ADD(NOW(6),INTERVAL 1 HOUR) WHERE id=%s
                            """, (int(media['id']),))
                    _request('DELETE', GATEWAY_API + '/v1/media/images/' + media['id'], 204,
                             headers={'Authorization': 'Bearer ' + author_token})
                except Exception:
                    pass
            if post_id is not None:
                with content_db.cursor() as cursor:
                    cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-content' "
                                   "AND command_type='PostMediaCommit' AND idempotency_key IN (" +
                                   ','.join(['%s'] * len(event_ids)) + ')', event_ids) if event_ids else None
                    cursor.execute('DELETE FROM post_media WHERE post_id=%s', (post_id,))
                    cursor.execute('DELETE FROM event_outbox WHERE aggregate_type=\'Post\' AND aggregate_id=%s',
                                   (str(post_id),))
                    cursor.execute('DELETE FROM post WHERE id=%s', (post_id,))
                with platform_db.cursor() as cursor:
                    cursor.execute('DELETE FROM media_post_binding_state WHERE post_id=%s', (post_id,))
                    cursor.execute("""
                        DELETE FROM command_deduplication
                        WHERE caller_service='roamly-content' AND command_type LIKE %s
                          AND JSON_UNQUOTE(JSON_EXTRACT(response_json,'$.postId'))=%s
                        """, ('MEDIA_POST_%', str(post_id)))
                    if uploaded:
                        media_ids = [int(media['id']) for media in uploaded]
                        placeholders = ','.join(['%s'] * len(media_ids))
                        cursor.execute(f'DELETE FROM media_asset WHERE id IN ({placeholders})', media_ids)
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
            cursor.execute('SELECT COUNT(*) FROM post WHERE id=%s', (post_id,))
            if cursor.fetchone()[0] != 0:
                raise AssertionError('Post-update content fixture was not cleaned')
        with platform_db.cursor() as cursor:
            cursor.execute('SELECT COUNT(*) FROM media_post_binding_state WHERE post_id=%s', (post_id,))
            if cursor.fetchone()[0] != 0:
                raise AssertionError('Post-update platform fixture was not cleaned')

    return [
        'update authentication, validation and author ownership',
        'ordinary complete replacement and title normalization',
        'identity city preference and merchant city validation',
        'shop section, active shop and authoritative placement',
        'ordered platform POST media binding',
        'prepared commit-window retry and confirmation receipt',
        'replaced media deletion state',
        'platform outage fail-closed without content mutation',
        'ordinary and shop section business errors',
        'four-database fixture and session cleanup',
    ]
