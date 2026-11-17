"""Verify shop post cards, active-shop authority and stable cursor pagination."""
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
    shop_ids = []
    source_ids = []
    mysql_ip = container_ip(ssh, 'roamly-cloud-mysql-1')
    with forward(ssh, mysql_ip, 3306) as port, \
            pymysql.connect(host='127.0.0.1', port=port, user='roamly_identity',
                password=environment['IDENTITY_DB_PASSWORD'], database='roamly_identity',
                charset='utf8mb4', autocommit=True) as identity_db, \
            pymysql.connect(host='127.0.0.1', port=port, user='roamly_content',
                password=environment['CONTENT_DB_PASSWORD'], database='roamly_content',
                charset='utf8mb4', autocommit=True) as content_db, \
            pymysql.connect(host='127.0.0.1', port=port, user='roamly_merchant',
                password=environment['MERCHANT_DB_PASSWORD'], database='roamly_merchant',
                charset='utf8mb4', autocommit=True) as merchant_db, \
            pymysql.connect(host='127.0.0.1', port=port, user='roamly_platform',
                password=environment['PLATFORM_DB_PASSWORD'], database='roamly_platform',
                charset='utf8mb4', autocommit=True) as platform_db:
        try:
            suffix = secrets.token_hex(3)
            source_ids = [780000000000000000 + secrets.randbelow(10**8),
                          790000000000000000 + secrets.randbelow(10**8)]
            with merchant_db.cursor() as cursor:
                for name, status, source_id in (
                        ('门店动态活动门店' + suffix, 'ACTIVE', source_ids[0]),
                        ('门店动态停用门店' + suffix, 'SUSPENDED', source_ids[1])):
                    cursor.execute("""
                        INSERT INTO shop(name,type_id,city_code,address,x,y,sold,comments,score,
                                         status,activated_at,suspended_at,suspension_reason,
                                         source_application_id,business_hours_json,version)
                        VALUES(%s,1,'330100','西湖区二号',120.1,30.2,0,0,49,%s,
                               CASE WHEN %s='ACTIVE' THEN CURRENT_TIMESTAMP ELSE NULL END,
                               CASE WHEN %s='SUSPENDED' THEN CURRENT_TIMESTAMP ELSE NULL END,
                               CASE WHEN %s='SUSPENDED' THEN '专项验收' ELSE NULL END,%s,
                               JSON_OBJECT('MONDAY',JSON_ARRAY()),0)
                        """, (name, status, status, status, status, source_id))
                    shop_ids.append(cursor.lastrowid)
            with identity_db.cursor() as cursor:
                cursor.execute('UPDATE user SET nick_name=%s,icon=%s WHERE id=%s',
                               ('门店动态作者' + suffix, '/shop-post-author.png', author_id))
            with content_db.cursor() as cursor:
                rows = [
                    (shop_ids[0], 1, 0, '2026-10-21 12:00:00', '同时间较新'),
                    (shop_ids[0], 1, 0, '2026-10-21 12:00:00', '同时间较旧'),
                    (shop_ids[0], 1, 0, '2026-10-21 10:00:00', '更早探店'),
                    (shop_ids[0], 0, 0, '2026-10-21 13:00:00', '普通动态'),
                    (shop_ids[0], 1, 2, '2026-10-21 14:00:00', '已删除探店'),
                    (shop_ids[1], 1, 0, '2026-10-21 15:00:00', '停用门店探店'),
                ]
                for shop_id, visit, status, created, body in rows:
                    cursor.execute("""
                        INSERT INTO post(user_id,section_id,shop_visit,shop_id,city_code,content,
                                         liked_count,comment_count,status,create_time)
                        VALUES(%s,2,%s,%s,'330100',%s,0,0,%s,%s)
                        """, (author_id, visit, shop_id, body, status, created))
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
                    """, (author_id, f'/media/shop-post/{post_ids[1]}.jpg', post_ids[1]))
                media_ids.append(cursor.lastrowid)
            with content_db.cursor() as cursor:
                cursor.execute('INSERT INTO post_media(post_id,media_asset_id,sort) VALUES(%s,%s,0)',
                               (post_ids[1], media_ids[0]))
                cursor.execute('SELECT COUNT(*) FROM post WHERE id IN ('
                               + ','.join(['%s'] * len(post_ids)) + ')', post_ids)
                before = cursor.fetchone()[0]

            path = f'/v1/shops/{shop_ids[0]}/posts?size=1'
            first = request('GET', path)['data']
            if [item['id'] for item in first['items']] != [str(post_ids[1])] or not first['hasMore']:
                raise AssertionError('Shop first page ordering or filter differs')
            second = request('GET', path + f'&cursor={first["nextCursor"]}&offset={first["nextOffset"]}')['data']
            if [item['id'] for item in second['items']] != [str(post_ids[0])]:
                raise AssertionError('Shop equal-cursor offset pagination differs')
            viewed = request('GET', f'/v1/shops/{shop_ids[0]}/posts?size=2', token=viewer_token)['data']['items'][0]
            if not viewed['likedByMe'] or not viewed['followingAuthor'] \
                    or not viewed['section']['followedByMe'] \
                    or viewed['media'][0]['id'] != str(media_ids[0]):
                raise AssertionError('Shop authenticated card differs')
            errors = [
                ('/v1/shops/0/posts', 400, 'INVALID_ID'),
                ('/v1/shops/999999999/posts', 404, 'SHOP_NOT_FOUND'),
                (f'/v1/shops/{shop_ids[1]}/posts', 404, 'SHOP_NOT_FOUND'),
                (f'/v1/shops/{shop_ids[0]}/posts?offset=1', 400, 'INVALID_ARGUMENT'),
                (f'/v1/shops/{shop_ids[0]}/posts?size=21', 400, 'VALIDATION_FAILED'),
            ]
            for error_path, status, code in errors:
                if request('GET', error_path, expected=status).get('code') != code:
                    raise AssertionError(f'Shop post error differs for {error_path}')
            if request('GET', path, token='Bearer invalid', expected=401).get('code') != 'UNAUTHORIZED':
                raise AssertionError('Invalid optional Bearer was accepted for shop posts')
            _pause_error(ssh, request, 'roamly-cloud-merchant-1', path, 'SHOP_SERVICE_UNAVAILABLE')
            _pause_error(ssh, request, 'roamly-cloud-identity-1', path,
                         'CONSUMER_AUTH_SERVICE_UNAVAILABLE', viewer_token)
            _pause_error(ssh, request, 'roamly-cloud-platform-1', path,
                         'POST_MEDIA_SERVICE_UNAVAILABLE')
            request('GET', path)
            with content_db.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM post WHERE id IN ('
                               + ','.join(['%s'] * len(post_ids)) + ')', post_ids)
                if cursor.fetchone()[0] != before:
                    raise AssertionError('Shop list changed content facts')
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
                    cursor.execute('DELETE FROM section_follow WHERE user_id=%s AND section_id=2', (viewer_id,))
                    cursor.execute(f'DELETE FROM post WHERE id IN ({placeholders})', post_ids)
            if media_ids:
                with platform_db.cursor() as cursor:
                    cursor.execute('DELETE FROM media_asset WHERE id=%s', (media_ids[0],))
            if shop_ids:
                with merchant_db.cursor() as cursor:
                    placeholders = ','.join(['%s'] * len(shop_ids))
                    cursor.execute(f'DELETE FROM shop WHERE id IN ({placeholders})', shop_ids)
            for token in (author_token, viewer_token):
                try:
                    request('DELETE', '/v1/auth/session', token=token, expected=204)
                except Exception:
                    pass
            with identity_db.cursor() as cursor:
                cursor.execute('DELETE FROM user_profile WHERE user_id IN (%s,%s)', (author_id, viewer_id))
                cursor.execute('DELETE FROM user WHERE id IN (%s,%s)', (author_id, viewer_id))

    return [
        'active shop authority and public timeline',
        'shop-visit and normal-status filtering',
        'stable time cursor and equal-time offset',
        'media and viewer card flags',
        'shop ID, status and pagination errors',
        'invalid optional bearer rejected',
        'merchant outage and recovery',
        'identity outage and recovery',
        'platform outage and recovery',
        'read-only facts and four-database fixture cleanup',
    ]
