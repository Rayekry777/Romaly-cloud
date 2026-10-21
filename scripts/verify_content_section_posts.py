"""Verify section post cards, stable cursors and cross-service failure semantics."""
import secrets
import time

import pymysql

from remote import REMOTE_ROOT, execute
from verify_platform_review_media import _register
from vm_tunnel import container_ip, forward


def _wait_healthy(ssh, name, timeout=90):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        _, out, _ = ssh.exec_command(
            f"docker inspect {name} --format '{{{{.State.Health.Status}}}}'", timeout=15)
        state = out.read().decode().strip()
        if out.channel.recv_exit_status() == 0 and state == 'healthy':
            return
        time.sleep(2)
    raise RuntimeError(f'{name} did not recover health')


def _pause_error(ssh, request, container, path, code, token=None):
    if execute(ssh, f'docker pause {container}'):
        raise RuntimeError(f'{container} pause failed')
    try:
        result = request('GET', path, token=token, expected=503)
        if result.get('code') != code:
            raise AssertionError(f'{container} outage error differs')
    finally:
        execute(ssh, f'docker unpause {container}')
    _wait_healthy(ssh, container)


def verify(ssh, request):
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        environment = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    from remote import HOST
    gateway = f'http://{HOST}:18080/api'
    author_token, author_id = _register(gateway)
    viewer_token, viewer_id = _register(gateway)
    post_ids = []
    media_ids = []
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
                charset='utf8mb4', autocommit=True) as platform_db:
        try:
            suffix = secrets.token_hex(3)
            with identity_db.cursor() as cursor:
                cursor.execute('UPDATE user SET nick_name=%s,icon=%s WHERE id=%s',
                               ('分区作者' + suffix, '/section-author.png', author_id))
                cursor.execute('UPDATE user SET nick_name=%s WHERE id=%s', ('分区访客' + suffix, viewer_id))
            with content_db.cursor() as cursor:
                rows = [
                    ('2026-10-21 10:00:00', 1, 0, '第一条正文'),
                    ('2026-10-21 12:00:00', 0, 2, '第二条正文'),
                    ('2026-10-21 12:00:00', 3, 0, '旅' * 241),
                ]
                for created, liked, commented, body in rows:
                    cursor.execute("""
                        INSERT INTO post(user_id,section_id,shop_visit,city_code,title,content,
                                         liked_count,comment_count,status,create_time)
                        VALUES(%s,1,0,'330100',%s,%s,%s,%s,0,%s)
                        """, (author_id, '分区标题' + str(len(post_ids) + 1), body,
                              liked, commented, created))
                    post_ids.append(cursor.lastrowid)
                cursor.execute("""
                    INSERT INTO post(user_id,section_id,shop_visit,city_code,content,status,create_time)
                    VALUES(%s,1,0,'310100','其他城市',0,'2026-10-21 13:00:00')
                    """, (author_id,))
                post_ids.append(cursor.lastrowid)
                cursor.execute("""
                    INSERT INTO post(user_id,section_id,shop_visit,city_code,content,status,create_time)
                    VALUES(%s,1,0,'330100','隐藏动态',1,'2026-10-21 14:00:00')
                    """, (author_id,))
                post_ids.append(cursor.lastrowid)
                cursor.execute('INSERT INTO post_like(post_id,user_id) VALUES(%s,%s)',
                               (post_ids[2], viewer_id))
                cursor.execute('INSERT INTO follow(user_id,follow_user_id) VALUES(%s,%s)',
                               (viewer_id, author_id))
                cursor.execute('INSERT INTO section_follow(user_id,section_id) VALUES(%s,1)', (viewer_id,))
                cursor.execute("""
                    INSERT INTO post_comment(post_id,user_id,content,liked_count,reply_count,
                                             author_replied,status,create_time)
                    VALUES(%s,%s,'热门评论',3,0,0,0,'2026-10-21 12:30:00')
                    """, (post_ids[2], viewer_id))
            with platform_db.cursor() as cursor:
                for index in range(2):
                    cursor.execute("""
                        INSERT INTO media_asset(owner_user_id,storage_path,mime_type,file_size,
                                                width,height,status,bound_type,bound_id)
                        VALUES(%s,%s,'image/jpeg',12,%s,%s,1,1,%s)
                        """, (author_id, f'/media/section/{post_ids[2]}/{index}.jpg',
                              640 + index, 480 + index, post_ids[2]))
                    media_ids.append(cursor.lastrowid)
            with content_db.cursor() as cursor:
                for sort, media_id in enumerate(reversed(media_ids)):
                    cursor.execute('INSERT INTO post_media(post_id,media_asset_id,sort) VALUES(%s,%s,%s)',
                                   (post_ids[2], media_id, sort))
                cursor.execute('SELECT COUNT(*) FROM post WHERE id IN (' + ','.join(['%s'] * len(post_ids)) + ')', post_ids)
                before_posts = cursor.fetchone()[0]

            path = '/v1/sections/1/posts?cityCode=330100&sort=LATEST&size=1'
            first = request('GET', path)['data']
            if [item['id'] for item in first['items']] != [str(post_ids[2])] or not first['hasMore']:
                raise AssertionError('Latest first page ordering differs')
            card = first['items'][0]
            if len(card['contentPreview']) != 241 or not card['contentPreview'].endswith('…'):
                raise AssertionError('Unicode content preview differs')
            if [item['id'] for item in card['media']] != [str(media_ids[1]), str(media_ids[0])]:
                raise AssertionError('Ordered media card differs')
            if card['highlightComment']['contentPreview'] != '热门评论':
                raise AssertionError('Highlight comment differs')
            second_path = (f'/v1/sections/1/posts?cityCode=330100&sort=LATEST&size=1'
                           f'&cursor={first["nextCursor"]}&offset={first["nextOffset"]}')
            second = request('GET', second_path)['data']
            if [item['id'] for item in second['items']] != [str(post_ids[1])]:
                raise AssertionError('Equal-cursor offset pagination differs')

            hot = request('GET', '/v1/sections/1/posts?cityCode=330100&sort=HOT&size=3')['data']
            if [item['id'] for item in hot['items']] != [str(post_ids[1]), str(post_ids[2]), str(post_ids[0])]:
                raise AssertionError('Hot ordering differs')
            viewed = request('GET', '/v1/sections/1/posts?cityCode=330100&sort=LATEST&size=3',
                             token=viewer_token)['data']['items'][0]
            if not viewed['likedByMe'] or not viewed['followingAuthor'] \
                    or not viewed['section']['followedByMe']:
                raise AssertionError('Authenticated card flags differ')
            if viewed['author'] != {'id': str(author_id), 'nickName': '分区作者' + suffix,
                                    'icon': '/section-author.png'}:
                raise AssertionError('Author summary differs')

            expected_errors = [
                ('/v1/sections/1/posts', 400, 'INVALID_ARGUMENT'),
                ('/v1/sections/0/posts?cityCode=330100', 400, 'INVALID_ID'),
                ('/v1/sections/999999/posts?cityCode=330100', 404, 'SECTION_NOT_FOUND'),
                ('/v1/sections/1/posts?cityCode=999999', 404, 'CITY_NOT_FOUND'),
                ('/v1/sections/1/posts?cityCode=330100&sort=OTHER', 400, 'INVALID_PARAMETER'),
                ('/v1/sections/1/posts?cityCode=330100&offset=1', 400, 'INVALID_ARGUMENT'),
                ('/v1/sections/1/posts?cityCode=330100&size=21', 400, 'VALIDATION_FAILED'),
            ]
            for error_path, status, code in expected_errors:
                if request('GET', error_path, expected=status).get('code') != code:
                    raise AssertionError(f'Error contract differs for {error_path}')
            if request('GET', path, token='Bearer invalid', expected=401).get('code') != 'UNAUTHORIZED':
                raise AssertionError('Invalid optional Bearer was accepted')

            _pause_error(ssh, request, 'roamly-cloud-merchant-1', path,
                         'SHOP_SERVICE_UNAVAILABLE')
            _pause_error(ssh, request, 'roamly-cloud-identity-1', path,
                         'CONSUMER_AUTH_SERVICE_UNAVAILABLE', viewer_token)
            _pause_error(ssh, request, 'roamly-cloud-platform-1', path,
                         'POST_MEDIA_SERVICE_UNAVAILABLE')
            request('GET', path)
            with content_db.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM post WHERE id IN (' + ','.join(['%s'] * len(post_ids)) + ')', post_ids)
                if cursor.fetchone()[0] != before_posts:
                    raise AssertionError('Section list changed post facts')
        finally:
            for container in ('roamly-cloud-merchant-1', 'roamly-cloud-identity-1',
                              'roamly-cloud-platform-1'):
                execute(ssh, f'docker unpause {container} >/dev/null 2>&1 || true')
            if post_ids:
                placeholders = ','.join(['%s'] * len(post_ids))
                with content_db.cursor() as cursor:
                    cursor.execute(f'DELETE FROM post_comment WHERE post_id IN ({placeholders})', post_ids)
                    cursor.execute(f'DELETE FROM post_like WHERE post_id IN ({placeholders})', post_ids)
                    cursor.execute(f'DELETE FROM post_media WHERE post_id IN ({placeholders})', post_ids)
                    cursor.execute('DELETE FROM follow WHERE user_id=%s AND follow_user_id=%s',
                                   (viewer_id, author_id))
                    cursor.execute('DELETE FROM section_follow WHERE user_id=%s AND section_id=1', (viewer_id,))
                    cursor.execute(f'DELETE FROM post WHERE id IN ({placeholders})', post_ids)
            if media_ids:
                placeholders = ','.join(['%s'] * len(media_ids))
                with platform_db.cursor() as cursor:
                    cursor.execute(f'DELETE FROM media_asset WHERE id IN ({placeholders})', media_ids)
            for token in (author_token, viewer_token):
                try:
                    request('DELETE', '/v1/auth/session', token=token, expected=204)
                except Exception:
                    pass
            with identity_db.cursor() as cursor:
                cursor.execute('DELETE FROM user_profile WHERE user_id IN (%s,%s)', (author_id, viewer_id))
                cursor.execute('DELETE FROM user WHERE id IN (%s,%s)', (author_id, viewer_id))

    return [
        'section latest and hot ordering',
        'equal-score cursor offset pagination',
        'Unicode preview and ordered media summaries',
        'highlight comment card',
        'viewer like, author-follow and section-follow flags',
        'section, city, sort and pagination errors',
        'invalid optional bearer rejected',
        'merchant city authority outage and recovery',
        'identity outage and recovery',
        'platform media outage and recovery',
        'read-only facts and four-database fixture cleanup',
    ]
