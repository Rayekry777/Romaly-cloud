"""Verify recommended and following feeds through Gateway and owned databases."""
import secrets

import pymysql

from remote import REMOTE_ROOT, execute
from verify_content_section_posts import _pause_error
from verify_platform_review_media import _register
from vm_tunnel import container_ip, forward


def verify(ssh, request):
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        environment = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    from remote import HOST
    author_token, author_id = _register(f'http://{HOST}:18080/api')
    viewer_token, viewer_id = _register(f'http://{HOST}:18080/api')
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
                               ('Feed作者' + suffix, '/feed-author.png', author_id))
                cursor.execute('UPDATE user SET nick_name=%s WHERE id=%s',
                               ('Feed访客' + suffix, viewer_id))
            with content_db.cursor() as cursor:
                rows = [
                    (author_id, '330100', '330106', '2026-10-21 12:00:00', 2, 0, '同分较旧'),
                    (author_id, '330100', '330106', '2026-10-21 12:00:00', 2, 0, '同分较新'),
                    (author_id, '310100', '310101', '2026-10-21 11:00:00', 100, 0, '其他城市'),
                    (author_id, '330100', '330106', '2026-10-21 15:00:00', 100, 2, '已删除'),
                    (author_id, '630100', '630105', '2026-10-21 10:00:00', 1, 0, '定位同区县'),
                    (author_id, '630100', '630106', '2026-10-21 11:00:00', 3, 0, '定位其他区县'),
                    (viewer_id, '310100', '310101', '2026-10-21 16:00:00', 20, 0, '未关注作者'),
                ]
                for user_id, city, district, created, liked, status, body in rows:
                    cursor.execute("""
                        INSERT INTO post(user_id,section_id,shop_visit,city_code,district_code,
                                         content,liked_count,comment_count,status,create_time)
                        VALUES(%s,2,0,%s,%s,%s,%s,0,%s,%s)
                        """, (user_id, city, district, body, liked, status, created))
                    post_ids.append(cursor.lastrowid)
                cursor.execute('INSERT INTO follow(user_id,follow_user_id) VALUES(%s,%s)',
                               (viewer_id, author_id))
                cursor.execute('INSERT INTO post_like(post_id,user_id) VALUES(%s,%s)',
                               (post_ids[1], viewer_id))
                cursor.execute('INSERT INTO section_follow(user_id,section_id) VALUES(%s,2)',
                               (viewer_id,))
            with platform_db.cursor() as cursor:
                cursor.execute("""
                    INSERT INTO media_asset(owner_user_id,storage_path,mime_type,file_size,
                                            width,height,status,bound_type,bound_id)
                    VALUES(%s,%s,'image/jpeg',12,640,480,1,1,%s)
                    """, (author_id, f'/media/feed/{post_ids[1]}.jpg', post_ids[1]))
                media_ids.append(cursor.lastrowid)
            with content_db.cursor() as cursor:
                cursor.execute('INSERT INTO post_media(post_id,media_asset_id,sort) VALUES(%s,%s,0)',
                               (post_ids[1], media_ids[0]))
                cursor.execute('SELECT COUNT(*) FROM post WHERE id IN ('
                               + ','.join(['%s'] * len(post_ids)) + ')', post_ids)
                before = cursor.fetchone()[0]

            recommended = '/v1/feeds/recommended?cityCode=330100&size=1'
            first = request('GET', recommended)['data']
            if [item['id'] for item in first['items']] != [str(post_ids[1])] or not first['hasMore']:
                raise AssertionError('Recommended city filter or score order differs')
            second = request('GET', recommended
                             + f'&cursor={first["nextCursor"]}&offset={first["nextOffset"]}')['data']
            if [item['id'] for item in second['items']] != [str(post_ids[0])]:
                raise AssertionError('Recommended equal-score cursor pagination differs')
            viewed = request('GET', '/v1/feeds/recommended?cityCode=330100&size=2',
                             token=viewer_token)['data']['items'][0]
            if not viewed['likedByMe'] or not viewed['followingAuthor'] \
                    or not viewed['section']['followedByMe'] \
                    or viewed['media'][0]['id'] != str(media_ids[0]):
                raise AssertionError('Recommended authenticated card differs')
            located = request('GET', '/v1/feeds/recommended?cityCode=330100'
                              '&longitude=101.749746&latitude=36.742782&size=2')['data']
            if [item['id'] for item in located['items']] != [str(post_ids[4]), str(post_ids[5])]:
                raise AssertionError('Resolved city or district soft weighting differs')
            partial = request('GET', '/v1/feeds/recommended?cityCode=330100&longitude=120.1&size=1')['data']
            if partial['items'][0]['id'] != str(post_ids[1]):
                raise AssertionError('Partial coordinates changed requested-city behavior')

            following = '/v1/feeds/following?size=1'
            followed_first = request('GET', following, token=viewer_token)['data']
            if followed_first['items'][0]['id'] != str(post_ids[1]) or not followed_first['hasMore']:
                raise AssertionError('Following relation or first page order differs')
            followed_second = request('GET', following
                    + f'&cursor={followed_first["nextCursor"]}&offset={followed_first["nextOffset"]}',
                    token=viewer_token)['data']
            if followed_second['items'][0]['id'] != str(post_ids[0]):
                raise AssertionError('Following equal-time cursor pagination differs')
            if request('GET', following, expected=401).get('code') != 'UNAUTHORIZED':
                raise AssertionError('Following feed did not require authentication')

            errors = [
                ('/v1/feeds/recommended', 400, 'VALIDATION_FAILED'),
                ('/v1/feeds/recommended?cityCode=999999', 404, 'CITY_NOT_FOUND'),
                ('/v1/feeds/recommended?cityCode=330100&offset=1', 400, 'INVALID_ARGUMENT'),
                ('/v1/feeds/recommended?cityCode=330100&size=21', 400, 'VALIDATION_FAILED'),
                ('/v1/feeds/recommended?cityCode=330100&longitude=181&latitude=30',
                 400, 'VALIDATION_FAILED'),
                ('/v1/feeds/following?offset=1', 400, 'INVALID_ARGUMENT'),
            ]
            for path, status, code in errors:
                token = viewer_token if path.startswith('/v1/feeds/following') else None
                if request('GET', path, token=token, expected=status).get('code') != code:
                    raise AssertionError(f'Feed error differs for {path}')
            for path in ('/v1/feeds/recommended?cityCode=330100', '/v1/feeds/following'):
                if request('GET', path, token='Bearer invalid', expected=401).get('code') != 'UNAUTHORIZED':
                    raise AssertionError(f'Invalid Bearer was accepted for {path}')

            _pause_error(ssh, request, 'roamly-cloud-merchant-1', recommended,
                         'SHOP_SERVICE_UNAVAILABLE')
            _pause_error(ssh, request, 'roamly-cloud-identity-1', recommended,
                         'CONSUMER_AUTH_SERVICE_UNAVAILABLE', viewer_token)
            _pause_error(ssh, request, 'roamly-cloud-platform-1',
                         '/v1/feeds/recommended?cityCode=330100&size=2',
                         'POST_MEDIA_SERVICE_UNAVAILABLE')
            request('GET', recommended)
            request('GET', following, token=viewer_token)
            with content_db.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM post WHERE id IN ('
                               + ','.join(['%s'] * len(post_ids)) + ')', post_ids)
                if cursor.fetchone()[0] != before:
                    raise AssertionError('Feed queries changed content facts')
        finally:
            for container in ('roamly-cloud-merchant-1', 'roamly-cloud-identity-1',
                              'roamly-cloud-platform-1'):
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
                cursor.execute('DELETE FROM user_profile WHERE user_id IN (%s,%s)',
                               (author_id, viewer_id))
                cursor.execute('DELETE FROM user WHERE id IN (%s,%s)', (author_id, viewer_id))

    return [
        'recommended city hard filter and normal-status filter',
        'recommended hot score and equal-score cursor',
        'resolved city and district soft weighting',
        'partial-coordinate compatibility',
        'following authoritative relation and equal-time cursor',
        'media and viewer card flags',
        'public, required and invalid authentication',
        'validation and missing-city errors',
        'merchant, identity and platform outage recovery',
        'read-only facts and three-database fixture cleanup',
    ]
