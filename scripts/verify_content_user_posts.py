"""Verify public and current-user post pages against owned databases."""
import secrets

import pymysql

from remote import REMOTE_ROOT, execute
from verify_platform_review_media import _register
from vm_tunnel import container_ip, forward
from verify_content_section_posts import _pause_error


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
                               ('用户动态作者' + suffix, '/user-post-author.png', author_id))
            with content_db.cursor() as cursor:
                for section_id, created, status, body in (
                        (1, '2026-10-21 09:00:00', 0, '较早用户动态'),
                        (2, '2026-10-21 11:00:00', 0, '最新用户动态'),
                        (1, '2026-10-21 12:00:00', 2, '已删除用户动态')):
                    cursor.execute("""
                        INSERT INTO post(user_id,section_id,shop_visit,city_code,content,
                                         liked_count,comment_count,status,create_time)
                        VALUES(%s,%s,0,'330100',%s,0,0,%s,%s)
                        """, (author_id, section_id, body, status, created))
                    post_ids.append(cursor.lastrowid)
                cursor.execute('INSERT INTO post_like(post_id,user_id) VALUES(%s,%s)',
                               (post_ids[1], viewer_id))
                cursor.execute('INSERT INTO follow(user_id,follow_user_id) VALUES(%s,%s)',
                               (viewer_id, author_id))
                cursor.execute('INSERT INTO section_follow(user_id,section_id) VALUES(%s,2)',
                               (viewer_id,))
            with platform_db.cursor() as cursor:
                cursor.execute("""
                    INSERT INTO media_asset(owner_user_id,storage_path,mime_type,file_size,
                                            width,height,status,bound_type,bound_id)
                    VALUES(%s,%s,'image/jpeg',12,640,480,1,1,%s)
                    """, (author_id, f'/media/user-post/{post_ids[1]}.jpg', post_ids[1]))
                media_ids.append(cursor.lastrowid)
            with content_db.cursor() as cursor:
                cursor.execute('INSERT INTO post_media(post_id,media_asset_id,sort) VALUES(%s,%s,0)',
                               (post_ids[1], media_ids[0]))
                cursor.execute('SELECT COUNT(*) FROM post WHERE id IN (%s,%s,%s)', post_ids)
                before = cursor.fetchone()[0]

            public_path = f'/v1/users/{author_id}/posts?page=1&size=1'
            first = request('GET', public_path)['data']
            if first['total'] != 2 or [item['id'] for item in first['items']] != [str(post_ids[1])]:
                raise AssertionError('Public user post first page differs')
            if first['items'][0]['section']['id'] != '2' \
                    or first['items'][0]['media'][0]['id'] != str(media_ids[0]):
                raise AssertionError('User post card section or media differs')
            second = request('GET', f'/v1/users/{author_id}/posts?page=2&size=1')['data']
            if [item['id'] for item in second['items']] != [str(post_ids[0])]:
                raise AssertionError('User post stable page order differs')
            viewed = request('GET', public_path, token=viewer_token)['data']['items'][0]
            if not viewed['likedByMe'] or not viewed['followingAuthor'] \
                    or not viewed['section']['followedByMe']:
                raise AssertionError('Authenticated user post flags differ')
            mine = request('GET', '/v1/users/me/posts?page=1&size=10', token=author_token)['data']
            if mine['total'] != 2 or [item['id'] for item in mine['items']] != [str(post_ids[1]), str(post_ids[0])]:
                raise AssertionError('Current-user post page differs')

            errors = [
                ('/v1/users/0/posts', None, 400, 'INVALID_ID'),
                ('/v1/users/999999999/posts', None, 404, 'USER_NOT_FOUND'),
                (f'/v1/users/{author_id}/posts?page=0', None, 400, 'VALIDATION_FAILED'),
                (f'/v1/users/{author_id}/posts?size=101', None, 400, 'VALIDATION_FAILED'),
                ('/v1/users/me/posts', None, 401, 'UNAUTHORIZED'),
                (public_path, 'Bearer invalid', 401, 'UNAUTHORIZED'),
            ]
            for path, token, status, code in errors:
                if request('GET', path, token=token, expected=status).get('code') != code:
                    raise AssertionError(f'User post error differs for {path}')

            _pause_error(ssh, request, 'roamly-cloud-identity-1', public_path,
                         'CONSUMER_AUTH_SERVICE_UNAVAILABLE')
            _pause_error(ssh, request, 'roamly-cloud-platform-1', public_path,
                         'POST_MEDIA_SERVICE_UNAVAILABLE')
            request('GET', public_path)
            with content_db.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM post WHERE id IN (%s,%s,%s)', post_ids)
                if cursor.fetchone()[0] != before:
                    raise AssertionError('User post query changed content facts')
        finally:
            for container in ('roamly-cloud-identity-1', 'roamly-cloud-platform-1'):
                execute(ssh, f'docker unpause {container} >/dev/null 2>&1 || true')
            if post_ids:
                placeholders = ','.join(['%s'] * len(post_ids))
                with content_db.cursor() as cursor:
                    cursor.execute(f'DELETE FROM post_like WHERE post_id IN ({placeholders})', post_ids)
                    cursor.execute(f'DELETE FROM post_media WHERE post_id IN ({placeholders})', post_ids)
                    cursor.execute('DELETE FROM follow WHERE user_id=%s AND follow_user_id=%s',
                                   (viewer_id, author_id))
                    cursor.execute('DELETE FROM section_follow WHERE user_id=%s AND section_id=2',
                                   (viewer_id,))
                    cursor.execute(f'DELETE FROM post WHERE id IN ({placeholders})', post_ids)
            if media_ids:
                with platform_db.cursor() as cursor:
                    cursor.execute('DELETE FROM media_asset WHERE id=%s', (media_ids[0],))
            for token in (author_token, viewer_token):
                try:
                    request('DELETE', '/v1/auth/session', token=token, expected=204)
                except Exception:
                    pass
            with identity_db.cursor() as cursor:
                cursor.execute('DELETE FROM user_profile WHERE user_id IN (%s,%s)', (author_id, viewer_id))
                cursor.execute('DELETE FROM user WHERE id IN (%s,%s)', (author_id, viewer_id))

    return [
        'public user post page and normal-status filtering',
        'stable create-time and ID page ordering',
        'cross-section cards and ordered media summary',
        'viewer like, author-follow and section-follow flags',
        'current-user authenticated post page',
        'user ID, existence and pagination errors',
        'optional and required authentication errors',
        'identity outage and recovery',
        'platform outage and recovery',
        'read-only facts and three-database fixture cleanup',
    ]
