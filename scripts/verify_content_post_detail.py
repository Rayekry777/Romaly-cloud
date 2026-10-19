"""Verify post detail parity through Gateway and four independently owned databases."""
import secrets
import time

import pymysql

from remote import REMOTE_ROOT, execute
from verify_content_follows import PASSWORD_HASH
from vm_tunnel import container_ip, forward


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


def _pause_expect(ssh, request, container, post_id, expected_code):
    if execute(ssh, f'docker pause {container}'):
        raise RuntimeError(f'{container} pause failed')
    try:
        result = request('GET', f'/v1/posts/{post_id}', expected=503)
        if result.get('code') != expected_code:
            raise AssertionError(f'{container} outage error differs')
    finally:
        execute(ssh, f'docker unpause {container}')
    _wait_healthy(ssh, container)


def verify(ssh, request):
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        environment = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    suffix = secrets.token_hex(3)
    users = [
        ('131' + f'{secrets.randbelow(100_000_000):08d}', '详情作者' + suffix),
        ('132' + f'{secrets.randbelow(100_000_000):08d}', '详情访客' + suffix),
    ]
    user_ids = []
    tokens = []
    post_ids = []
    media_ids = []
    shop_id = None
    section_id = 5
    section_status = None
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
                for phone, nickname in users:
                    cursor.execute("""
                        INSERT INTO user(phone,password_hash,nick_name,icon)
                        VALUES(%s,%s,%s,%s)
                        """, (phone, PASSWORD_HASH, nickname, '/avatar.png'))
                    user_ids.append(cursor.lastrowid)
            author_id, viewer_id = user_ids
            with merchant_db.cursor() as cursor:
                source_id = 7_000_000_000 + secrets.randbelow(900_000_000)
                cursor.execute("""
                    INSERT INTO shop(name,type_id,city_code,images,address,x,y,sold,comments,score,
                                     status,source_application_id,business_hours_json)
                    VALUES(%s,1,'330100','/shop-one.jpg,/shop-two.jpg','详情地址',120.1,30.2,
                           12,3,48,'CLOSED',%s,'{}')
                    """, ('详情门店' + suffix, source_id))
                shop_id = cursor.lastrowid
            with content_db.cursor() as cursor:
                cursor.execute('SELECT status FROM content_section WHERE id=%s', (section_id,))
                section_status = cursor.fetchone()[0]
                cursor.execute('UPDATE content_section SET status=0 WHERE id=%s', (section_id,))
                cursor.execute("""
                    INSERT INTO post(user_id,section_id,shop_visit,shop_id,city_code,title,content,
                                     liked_count,comment_count,status,create_time)
                    VALUES(%s,%s,1,%s,'330100','详情标题','完整正文',1,2,0,'2026-10-01 12:00:00')
                    """, (author_id, section_id, shop_id))
                post_ids.append(cursor.lastrowid)
                post_id = post_ids[-1]
                for status, body in ((1, '隐藏动态'), (2, '删除动态')):
                    cursor.execute("""
                        INSERT INTO post(user_id,section_id,shop_visit,city_code,content,status)
                        VALUES(%s,1,0,'330100',%s,%s)
                        """, (author_id, body, status))
                    post_ids.append(cursor.lastrowid)
                missing_author_id = 8_000_000_000 + secrets.randbelow(900_000_000)
                cursor.execute("""
                    INSERT INTO post(user_id,section_id,shop_visit,city_code,content,status)
                    VALUES(%s,1,0,'330100','注销作者动态',0)
                    """, (missing_author_id,))
                post_ids.append(cursor.lastrowid)
                missing_author_post_id = post_ids[-1]
            with platform_db.cursor() as cursor:
                for index, name in enumerate(('first', 'second')):
                    cursor.execute("""
                        INSERT INTO media_asset(owner_user_id,storage_path,mime_type,file_size,
                                                width,height,status,bound_type,bound_id)
                        VALUES(%s,%s,'image/jpeg',12,%s,%s,1,1,%s)
                        """, (author_id, f'/media/post/{post_id}/{name}.jpg',
                              640 + index, 480 + index, post_id))
                    media_ids.append(cursor.lastrowid)
            missing_media_id = max(media_ids) + 700_000_000
            with content_db.cursor() as cursor:
                for sort, media_id in enumerate((media_ids[1], missing_media_id, media_ids[0])):
                    cursor.execute('INSERT INTO post_media(post_id,media_asset_id,sort) VALUES(%s,%s,%s)',
                                   (post_id, media_id, sort))
                cursor.execute('INSERT INTO post_like(post_id,user_id) VALUES(%s,%s)',
                               (post_id, viewer_id))
                cursor.execute('INSERT INTO follow(user_id,follow_user_id) VALUES(%s,%s)',
                               (viewer_id, author_id))
                cursor.execute("""
                    SELECT user_id,section_id,shop_visit,shop_id,title,content,liked_count,
                           comment_count,status,create_time,update_time FROM post WHERE id=%s
                    """, (post_id,))
                original_post = cursor.fetchone()

            anonymous = request('GET', f'/v1/posts/{post_id}')['data']
            expected_media = [str(media_ids[1]), str(media_ids[0])]
            if anonymous['id'] != str(post_id) or anonymous['author'] != {
                    'id': str(author_id), 'nickName': users[0][1], 'icon': '/avatar.png'}:
                raise AssertionError('Anonymous post or author summary differs')
            if anonymous['section']['id'] != str(section_id) \
                    or anonymous['section']['followedByMe'] \
                    or [item['id'] for item in anonymous['media']] != expected_media:
                raise AssertionError('Historical section or ordered media summary differs')
            if anonymous['media'][0]['width'] != 641 or anonymous['media'][1]['width'] != 640:
                raise AssertionError('Post media dimensions differ')
            if anonymous['shop'] != {'id': str(shop_id), 'name': '详情门店' + suffix,
                    'typeId': '1', 'cover': '/shop-one.jpg', 'address': '详情地址', 'score': 48}:
                raise AssertionError('Closed shop summary differs')
            if (anonymous['title'], anonymous['content'], anonymous['shopVisit'],
                    anonymous['likedCount'], anonymous['commentCount'], anonymous['likedByMe'],
                    anonymous['followingAuthor'], anonymous['editable'], anonymous['deletable'],
                    anonymous['defaultCommentSort']) != (
                    '详情标题', '完整正文', True, 1, 2, False, False, False, False, 'HOT'):
                raise AssertionError('Anonymous post detail fields differ')

            for phone, _ in users:
                tokens.append(request('POST', '/v1/auth/password-sessions', {
                    'phone': phone, 'password': 'Roamly123'})['data']['accessToken'])
            author_token, viewer_token = tokens
            viewer = request('GET', f'/v1/posts/{post_id}', token=viewer_token)['data']
            if not viewer['likedByMe'] or not viewer['followingAuthor'] \
                    or viewer['editable'] or viewer['deletable']:
                raise AssertionError('Viewer relation flags differ')
            author = request('GET', f'/v1/posts/{post_id}', token=author_token)['data']
            if not author['editable'] or not author['deletable'] or author['followingAuthor']:
                raise AssertionError('Author permissions or self-follow flag differ')
            if request('GET', '/v1/posts/0', expected=400)['code'] != 'INVALID_ID':
                raise AssertionError('Invalid post detail ID error differs')
            for hidden_id in post_ids[1:3]:
                if request('GET', f'/v1/posts/{hidden_id}', expected=404)['code'] != 'POST_NOT_FOUND':
                    raise AssertionError('Hidden or deleted post remained visible')
            if request('GET', '/v1/posts/999999999999', expected=404)['code'] != 'POST_NOT_FOUND':
                raise AssertionError('Missing post detail error differs')
            if request('GET', f'/v1/posts/{post_id}', token='Bearer invalid',
                       expected=401)['code'] != 'UNAUTHORIZED':
                raise AssertionError('Invalid optional Bearer was accepted')
            placeholder = request('GET', f'/v1/posts/{missing_author_post_id}')['data']['author']
            if placeholder != {'id': str(missing_author_id), 'nickName': '已注销用户', 'icon': ''}:
                raise AssertionError('Deleted author placeholder differs')

            with content_db.cursor() as cursor:
                cursor.execute('UPDATE post SET shop_id=%s WHERE id=%s',
                               (shop_id + 700_000_000, post_id))
            if request('GET', f'/v1/posts/{post_id}')['data']['shop'] is not None:
                raise AssertionError('Missing historical shop was not represented as null')
            with content_db.cursor() as cursor:
                cursor.execute('UPDATE post SET shop_id=%s,update_time=%s WHERE id=%s',
                               (shop_id, original_post[-1], post_id))

            _pause_expect(ssh, request, 'roamly-cloud-platform-1', post_id,
                          'POST_MEDIA_SERVICE_UNAVAILABLE')
            _pause_expect(ssh, request, 'roamly-cloud-merchant-1', post_id,
                          'SHOP_SERVICE_UNAVAILABLE')
            _pause_expect(ssh, request, 'roamly-cloud-identity-1', post_id,
                          'CONSUMER_AUTH_SERVICE_UNAVAILABLE')
            request('GET', f'/v1/posts/{post_id}')

            with content_db.cursor() as cursor:
                cursor.execute("""
                    SELECT user_id,section_id,shop_visit,shop_id,title,content,liked_count,
                           comment_count,status,create_time,update_time FROM post WHERE id=%s
                    """, (post_id,))
                if cursor.fetchone() != original_post:
                    raise AssertionError('Post detail read changed the post fact')
                cursor.execute('SELECT COUNT(*) FROM post_media WHERE post_id=%s', (post_id,))
                media_relation_count = cursor.fetchone()[0]
                cursor.execute('SELECT COUNT(*) FROM post_like WHERE post_id=%s', (post_id,))
                like_count = cursor.fetchone()[0]
                cursor.execute('SELECT COUNT(*) FROM follow WHERE user_id=%s AND follow_user_id=%s',
                               (viewer_id, author_id))
                follow_count = cursor.fetchone()[0]
            if (media_relation_count, like_count, follow_count) != (3, 1, 1):
                raise AssertionError('Post detail read changed content relations')
        finally:
            for container in ('roamly-cloud-identity-1', 'roamly-cloud-platform-1',
                              'roamly-cloud-merchant-1'):
                execute(ssh, f'docker unpause {container} >/dev/null 2>&1 || true')
            if section_status is not None:
                with content_db.cursor() as cursor:
                    cursor.execute('UPDATE content_section SET status=%s WHERE id=%s',
                                   (section_status, section_id))
            for token in tokens:
                try:
                    request('DELETE', '/v1/auth/session', token=token, expected=204)
                except Exception:
                    pass
            if post_ids:
                placeholders = ','.join(['%s'] * len(post_ids))
                with content_db.cursor() as cursor:
                    cursor.execute(f'DELETE FROM post_like WHERE post_id IN ({placeholders})', post_ids)
                    cursor.execute(f'DELETE FROM post_media WHERE post_id IN ({placeholders})', post_ids)
                    if len(user_ids) >= 2:
                        cursor.execute('DELETE FROM follow WHERE user_id=%s AND follow_user_id=%s',
                                       (user_ids[1], user_ids[0]))
                    cursor.execute(f'DELETE FROM post WHERE id IN ({placeholders})', post_ids)
            if media_ids:
                placeholders = ','.join(['%s'] * len(media_ids))
                with platform_db.cursor() as cursor:
                    cursor.execute(f'DELETE FROM media_asset WHERE id IN ({placeholders})', media_ids)
            if shop_id:
                with merchant_db.cursor() as cursor:
                    cursor.execute('DELETE FROM shop WHERE id=%s', (shop_id,))
            if user_ids:
                placeholders = ','.join(['%s'] * len(user_ids))
                with identity_db.cursor() as cursor:
                    cursor.execute(f'DELETE FROM user_profile WHERE user_id IN ({placeholders})', user_ids)
                    cursor.execute(f'DELETE FROM user WHERE id IN ({placeholders})', user_ids)

        if post_ids:
            with content_db.cursor() as cursor:
                placeholders = ','.join(['%s'] * len(post_ids))
                cursor.execute(f'SELECT COUNT(*) FROM post WHERE id IN ({placeholders})', post_ids)
                if cursor.fetchone()[0] != 0:
                    raise AssertionError('Post-detail content fixtures were not cleaned')
        if media_ids:
            with platform_db.cursor() as cursor:
                placeholders = ','.join(['%s'] * len(media_ids))
                cursor.execute(f'SELECT COUNT(*) FROM media_asset WHERE id IN ({placeholders})', media_ids)
                if cursor.fetchone()[0] != 0:
                    raise AssertionError('Post-detail media fixtures were not cleaned')

    return [
        'anonymous full post detail and string IDs',
        'disabled historical section and closed shop summary',
        'ordered media with missing-reference skip',
        'viewer like and follow flags',
        'author edit and delete permissions',
        'deleted-author placeholder and missing-shop null',
        '400, 401 and 404 detail errors',
        'platform outage explicit 503 and recovery',
        'merchant outage explicit 503 and recovery',
        'identity outage explicit 503 and recovery',
        'read-only facts and four-database fixture cleanup',
    ]
