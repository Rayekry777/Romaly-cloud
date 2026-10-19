"""Verify author-only post logical deletion through the real Gateway and databases."""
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
        ('137' + f'{secrets.randbelow(100_000_000):08d}', '动态作者' + suffix),
        ('136' + f'{secrets.randbelow(100_000_000):08d}', '其他用户' + suffix),
    ]
    user_ids = []
    tokens = []
    post_ids = []
    media_asset_id = 8_000_000_000 + secrets.randbelow(900_000_000)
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
            author_id, other_id = user_ids
            with content_db.cursor() as cursor:
                for body in ('动态删除验收', '身份故障验收'):
                    cursor.execute("""
                        INSERT INTO post(user_id,section_id,shop_visit,city_code,content,
                                         liked_count,comment_count,status)
                        VALUES(%s,1,0,'330100',%s,1,1,0)
                        """, (author_id, body))
                    post_ids.append(cursor.lastrowid)
                post_id, outage_post_id = post_ids
                cursor.execute('INSERT INTO post_media(post_id,media_asset_id,sort) VALUES(%s,%s,0)',
                               (post_id, media_asset_id))
                cursor.execute('INSERT INTO post_like(post_id,user_id) VALUES(%s,%s)',
                               (post_id, other_id))
                cursor.execute("""
                    INSERT INTO post_comment(post_id,user_id,content,status)
                    VALUES(%s,%s,'保留的评论',0)
                    """, (post_id, other_id))
            for phone, _ in users:
                tokens.append(request('POST', '/v1/auth/password-sessions', {
                    'phone': phone, 'password': 'Roamly123'})['data']['accessToken'])
            author_token, other_token = tokens

            if request('DELETE', '/v1/posts/0', token=author_token,
                       expected=400)['code'] != 'INVALID_ID':
                raise AssertionError('Invalid post ID error differs')
            if request('DELETE', f'/v1/posts/{post_id}', token='Bearer invalid',
                       expected=401)['code'] != 'UNAUTHORIZED':
                raise AssertionError('Invalid post deletion session was accepted')
            if request('DELETE', '/v1/posts/999999999999', token=author_token,
                       expected=404)['code'] != 'POST_NOT_FOUND':
                raise AssertionError('Missing post error differs')
            if request('DELETE', f'/v1/posts/{post_id}', token=other_token,
                       expected=403)['code'] != 'FORBIDDEN':
                raise AssertionError('Non-author post deletion was accepted')
            with content_db.cursor() as cursor:
                cursor.execute('SELECT status FROM post WHERE id=%s', (post_id,))
                if cursor.fetchone()[0] != 0:
                    raise AssertionError('Forbidden deletion changed post state')

            request('DELETE', f'/v1/posts/{post_id}', token=author_token, expected=204)
            if request('DELETE', f'/v1/posts/{post_id}', token=author_token,
                       expected=404)['code'] != 'POST_NOT_FOUND':
                raise AssertionError('Repeated post deletion error differs')
            with content_db.cursor() as cursor:
                cursor.execute('SELECT status,liked_count,comment_count FROM post WHERE id=%s', (post_id,))
                if cursor.fetchone() != (2, 1, 1):
                    raise AssertionError('Logical deletion or post counters differ')
                cursor.execute('SELECT COUNT(*) FROM post_media WHERE post_id=%s', (post_id,))
                media_count = cursor.fetchone()[0]
                cursor.execute('SELECT COUNT(*) FROM post_like WHERE post_id=%s', (post_id,))
                like_count = cursor.fetchone()[0]
                cursor.execute('SELECT COUNT(*) FROM post_comment WHERE post_id=%s', (post_id,))
                comment_count = cursor.fetchone()[0]
            if (media_count, like_count, comment_count) != (1, 1, 1):
                raise AssertionError('Post history relations were removed')

            if execute(ssh, 'docker pause roamly-cloud-identity-1'):
                raise RuntimeError('Identity pause failed')
            identity_paused = True
            try:
                if request('DELETE', f'/v1/posts/{outage_post_id}', token=author_token,
                           expected=503)['code'] != 'CONSUMER_AUTH_SERVICE_UNAVAILABLE':
                    raise AssertionError('Post deletion did not fail closed during identity outage')
            finally:
                execute(ssh, 'docker unpause roamly-cloud-identity-1')
                identity_paused = False
            deadline = time.time() + 75
            while True:
                try:
                    request('GET', '/v1/sections', token=author_token)
                    break
                except Exception:
                    if time.time() >= deadline:
                        raise
                    time.sleep(2)
            with content_db.cursor() as cursor:
                cursor.execute('SELECT status FROM post WHERE id=%s', (outage_post_id,))
                if cursor.fetchone()[0] != 0:
                    raise AssertionError('Identity outage changed post state')
        finally:
            if identity_paused:
                execute(ssh, 'docker unpause roamly-cloud-identity-1')
            for token in tokens:
                try:
                    request('DELETE', '/v1/auth/session', token=token, expected=204)
                except Exception:
                    pass
            if post_ids:
                placeholders = ','.join(['%s'] * len(post_ids))
                with content_db.cursor() as cursor:
                    cursor.execute('DELETE FROM post_comment_like WHERE comment_id IN '
                                   f'(SELECT id FROM post_comment WHERE post_id IN ({placeholders}))', post_ids)
                    cursor.execute(f'DELETE FROM post_comment WHERE post_id IN ({placeholders})', post_ids)
                    cursor.execute(f'DELETE FROM post_like WHERE post_id IN ({placeholders})', post_ids)
                    cursor.execute(f'DELETE FROM post_media WHERE post_id IN ({placeholders})', post_ids)
                    cursor.execute(f'DELETE FROM post WHERE id IN ({placeholders})', post_ids)
            if user_ids:
                placeholders = ','.join(['%s'] * len(user_ids))
                with identity_db.cursor() as cursor:
                    cursor.execute(f'DELETE FROM user_profile WHERE user_id IN ({placeholders})', user_ids)
                    cursor.execute(f'DELETE FROM user WHERE id IN ({placeholders})', user_ids)

        with content_db.cursor() as cursor:
            placeholders = ','.join(['%s'] * len(post_ids))
            cursor.execute(f'SELECT COUNT(*) FROM post WHERE id IN ({placeholders})', post_ids)
            if cursor.fetchone()[0] != 0:
                raise AssertionError('Post-deletion fixtures were not cleaned')

    return [
        'post deletion ID and session validation',
        'missing post and author ownership',
        'status 2 logical deletion and repeated-delete behavior',
        'media, like, comment and counter history retention',
        'identity outage fail-closed without post mutation',
        'post-deletion fixture cleanup',
    ]
