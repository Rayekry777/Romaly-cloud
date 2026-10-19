"""Verify post likes against real Gateway, identity and the content-owned database."""
import concurrent.futures
import secrets
import time

import pymysql

from remote import REMOTE_ROOT, execute
from verify_content_follows import PASSWORD_HASH
from vm_tunnel import container_ip, forward


def verify(ssh, request):
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        environment = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    suffix = secrets.token_hex(3)
    users = [
        ('134' + f'{secrets.randbelow(100_000_000):08d}', '点赞用户' + suffix),
        ('133' + f'{secrets.randbelow(100_000_000):08d}', '待注销用户' + suffix),
    ]
    user_ids = []
    post_id = None
    comment_id = None
    token = None
    identity_paused = False
    mysql_ip = container_ip(ssh, 'roamly-cloud-mysql-1')
    with forward(ssh, mysql_ip, 3306) as port, \
            pymysql.connect(host='127.0.0.1', port=port, user='roamly_identity',
                password=environment['IDENTITY_DB_PASSWORD'], database='roamly_identity',
                charset='utf8mb4', autocommit=True) as identity_db, \
            pymysql.connect(host='127.0.0.1', port=port, user='roamly_content',
                password=environment['CONTENT_DB_PASSWORD'], database='roamly_content',
                charset='utf8mb4', autocommit=True) as content_db:
        try:
            with identity_db.cursor() as cursor:
                for phone, nickname in users:
                    cursor.execute("""
                        INSERT INTO user(phone,password_hash,nick_name,icon)
                        VALUES(%s,%s,%s,'')
                        """, (phone, PASSWORD_HASH, nickname))
                    user_ids.append(cursor.lastrowid)
            liker_id, deleted_id = user_ids
            with content_db.cursor() as cursor:
                cursor.execute("""
                    INSERT INTO post(user_id,section_id,shop_visit,city_code,content,status)
                    VALUES(%s,1,0,'330100','点赞验收动态',0)
                    """, (liker_id,))
                post_id = cursor.lastrowid
                cursor.execute("""
                    INSERT INTO post_comment(post_id,user_id,content,status)
                    VALUES(%s,%s,'评论点赞验收',0)
                    """, (post_id, liker_id))
                comment_id = cursor.lastrowid

            token = request('POST', '/v1/auth/password-sessions', {
                'phone': users[0][0], 'password': 'Roamly123'})['data']['accessToken']
            with concurrent.futures.ThreadPoolExecutor(max_workers=3) as executor:
                results = list(executor.map(lambda _: request(
                    'PUT', f'/v1/posts/{post_id}/like', token=token, expected=204), range(3)))
            if results != [None, None, None]:
                raise AssertionError('Concurrent like response differs')
            with content_db.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM post_like WHERE post_id=%s AND user_id=%s',
                               (post_id, liker_id))
                relation_count = cursor.fetchone()[0]
                cursor.execute('SELECT liked_count FROM post WHERE id=%s', (post_id,))
                liked_count = cursor.fetchone()[0]
            if relation_count != 1 or liked_count != 1:
                raise AssertionError('Concurrent likes did not converge to one relation and one count')

            with concurrent.futures.ThreadPoolExecutor(max_workers=3) as executor:
                comment_results = list(executor.map(lambda _: request(
                    'PUT', f'/v1/comments/{comment_id}/like', token=token, expected=204), range(3)))
            if comment_results != [None, None, None]:
                raise AssertionError('Concurrent comment-like response differs')
            with content_db.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM post_comment_like WHERE comment_id=%s AND user_id=%s',
                               (comment_id, liker_id))
                comment_relation_count = cursor.fetchone()[0]
                cursor.execute('SELECT liked_count FROM post_comment WHERE id=%s', (comment_id,))
                comment_liked_count = cursor.fetchone()[0]
            if comment_relation_count != 1 or comment_liked_count != 1:
                raise AssertionError('Concurrent comment likes did not converge to one relation and one count')

            listed = request('GET', f'/v1/posts/{post_id}/likes')['data']
            if listed != {'items': [{'id': str(liker_id), 'nickName': users[0][1], 'icon': ''}],
                           'page': 1, 'size': 10, 'total': 1}:
                raise AssertionError('Anonymous like list or identity summary differs')
            if request('GET', f'/v1/posts/{post_id}/likes', token='Bearer invalid', expected=401)['code'] \
                    != 'UNAUTHORIZED':
                raise AssertionError('Invalid optional Bearer was not rejected')
            for query in ('page=0', 'size=0', 'size=101'):
                if request('GET', f'/v1/posts/{post_id}/likes?{query}', expected=400)['code'] \
                        != 'VALIDATION_FAILED':
                    raise AssertionError('Like-list pagination validation differs')

            # A historical like remains visible when its identity row no longer exists.
            with content_db.cursor() as cursor:
                cursor.execute('INSERT INTO post_like(post_id,user_id) VALUES(%s,%s)', (post_id, deleted_id))
                cursor.execute('UPDATE post SET liked_count=liked_count+1 WHERE id=%s', (post_id,))
            with identity_db.cursor() as cursor:
                cursor.execute('DELETE FROM user WHERE id=%s', (deleted_id,))
            page_two = request('GET', f'/v1/posts/{post_id}/likes?page=2&size=1')['data']
            if page_two != {'items': [{'id': str(deleted_id), 'nickName': '已注销用户', 'icon': ''}],
                              'page': 2, 'size': 1, 'total': 2}:
                raise AssertionError('Deleted-user placeholder or ascending pagination differs')

            if execute(ssh, 'docker pause roamly-cloud-identity-1'):
                raise RuntimeError('Identity pause failed')
            identity_paused = True
            try:
                if request('PUT', f'/v1/posts/{post_id}/like', token=token, expected=503)['code'] \
                        != 'CONSUMER_AUTH_SERVICE_UNAVAILABLE':
                    raise AssertionError('Like command did not fail closed during identity outage')
                if request('PUT', f'/v1/comments/{comment_id}/like', token=token, expected=503)['code'] \
                        != 'CONSUMER_AUTH_SERVICE_UNAVAILABLE':
                    raise AssertionError('Comment-like command did not fail closed during identity outage')
                if request('GET', f'/v1/posts/{post_id}/likes', expected=503)['code'] \
                        != 'CONSUMER_AUTH_SERVICE_UNAVAILABLE':
                    raise AssertionError('Like summaries did not fail closed during identity outage')
            finally:
                execute(ssh, 'docker unpause roamly-cloud-identity-1')
                identity_paused = False
            deadline = time.time() + 75
            while True:
                try:
                    request('GET', f'/v1/posts/{post_id}/likes', token=token)
                    break
                except Exception:
                    if time.time() >= deadline:
                        raise
                    time.sleep(2)

            request('DELETE', f'/v1/posts/{post_id}/like', token=token, expected=204)
            request('DELETE', f'/v1/posts/{post_id}/like', token=token, expected=204)
            with content_db.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM post_like WHERE post_id=%s AND user_id=%s',
                               (post_id, liker_id))
                relation_count = cursor.fetchone()[0]
                cursor.execute('SELECT liked_count FROM post WHERE id=%s', (post_id,))
                liked_count = cursor.fetchone()[0]
            if relation_count != 0 or liked_count != 1:
                raise AssertionError('Repeated unlike removed another relation or decremented twice')

            request('DELETE', f'/v1/comments/{comment_id}/like', token=token, expected=204)
            request('DELETE', f'/v1/comments/{comment_id}/like', token=token, expected=204)
            with content_db.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM post_comment_like WHERE comment_id=%s', (comment_id,))
                comment_relation_count = cursor.fetchone()[0]
                cursor.execute('SELECT liked_count FROM post_comment WHERE id=%s', (comment_id,))
                comment_liked_count = cursor.fetchone()[0]
            if comment_relation_count != 0 or comment_liked_count != 0:
                raise AssertionError('Repeated comment unlike did not converge to zero')
            with content_db.cursor() as cursor:
                cursor.execute('UPDATE post_comment SET status=1 WHERE id=%s', (comment_id,))
            if request('PUT', f'/v1/comments/{comment_id}/like', token=token, expected=409)['code'] \
                    != 'COMMENT_STATUS_CONFLICT':
                raise AssertionError('Deleted comment conflict differs')
            with content_db.cursor() as cursor:
                cursor.execute('UPDATE post_comment SET status=2 WHERE id=%s', (comment_id,))
            if request('DELETE', f'/v1/comments/{comment_id}/like', token=token, expected=404)['code'] \
                    != 'COMMENT_NOT_FOUND':
                raise AssertionError('Hidden comment error differs')
            if request('PUT', '/v1/comments/0/like', token=token, expected=400)['code'] != 'INVALID_ID':
                raise AssertionError('Invalid comment ID error differs')

            with content_db.cursor() as cursor:
                cursor.execute('UPDATE post SET status=1 WHERE id=%s', (post_id,))
            for method, suffix_path, auth in (
                    ('GET', 'likes', None), ('PUT', 'like', token), ('DELETE', 'like', token)):
                result = request(method, f'/v1/posts/{post_id}/{suffix_path}', token=auth, expected=404)
                if result['code'] != 'POST_NOT_FOUND':
                    raise AssertionError('Hidden post error differs')
            if request('GET', '/v1/posts/0/likes', expected=400)['code'] != 'INVALID_ID':
                raise AssertionError('Invalid post ID error differs')
        finally:
            if identity_paused:
                execute(ssh, 'docker unpause roamly-cloud-identity-1')
            if token:
                try:
                    request('DELETE', '/v1/auth/session', token=token, expected=204)
                except Exception:
                    pass
            if post_id:
                with content_db.cursor() as cursor:
                    if comment_id:
                        cursor.execute('DELETE FROM post_comment_like WHERE comment_id=%s', (comment_id,))
                        cursor.execute('DELETE FROM post_comment WHERE id=%s', (comment_id,))
                    cursor.execute('DELETE FROM post_like WHERE post_id=%s', (post_id,))
                    cursor.execute('DELETE FROM post WHERE id=%s', (post_id,))
            if user_ids:
                placeholders = ','.join(['%s'] * len(user_ids))
                with identity_db.cursor() as cursor:
                    cursor.execute(f'DELETE FROM user_profile WHERE user_id IN ({placeholders})', user_ids)
                    cursor.execute(f'DELETE FROM user WHERE id IN ({placeholders})', user_ids)

        with content_db.cursor() as cursor:
            cursor.execute('SELECT COUNT(*) FROM post WHERE id=%s', (post_id,))
            if cursor.fetchone()[0] != 0:
                raise AssertionError('Post-like fixtures were not cleaned')
            cursor.execute('SELECT COUNT(*) FROM post_like WHERE post_id=%s', (post_id,))
            if cursor.fetchone()[0] != 0:
                raise AssertionError('Post-like relations were not cleaned')
            cursor.execute('SELECT COUNT(*) FROM post_comment WHERE id=%s', (comment_id,))
            if cursor.fetchone()[0] != 0:
                raise AssertionError('Comment-like fixtures were not cleaned')

    return [
        'concurrent idempotent post like and count',
        'anonymous ordered like pagination and identity summaries',
        'deleted-user placeholder',
        'optional Bearer and pagination validation',
        'identity outage fail-closed and recovery',
        'idempotent unlike and count',
        'hidden and invalid post handling',
        'post-like fixture cleanup',
        'concurrent idempotent comment like and count',
        'comment-like identity outage fail-closed',
        'idempotent comment unlike and statuses',
        'comment-like fixture cleanup',
    ]
