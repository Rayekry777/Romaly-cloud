"""Verify the comment core through the real Gateway, identity and content database."""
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
        ('132' + f'{secrets.randbelow(100_000_000):08d}', '动态作者' + suffix),
        ('131' + f'{secrets.randbelow(100_000_000):08d}', '评论用户' + suffix),
    ]
    user_ids = []
    tokens = []
    post_id = None
    comment_ids = []
    hidden_id = None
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
            author_id, commenter_id = user_ids
            with content_db.cursor() as cursor:
                cursor.execute("""
                    INSERT INTO post(user_id,section_id,shop_visit,city_code,content,status)
                    VALUES(%s,1,0,'330100','评论主流程验收动态',0)
                    """, (author_id,))
                post_id = cursor.lastrowid
            for phone, _ in users:
                tokens.append(request('POST', '/v1/auth/password-sessions', {
                    'phone': phone, 'password': 'Roamly123'})['data']['accessToken'])
            author_token, commenter_token = tokens

            empty = request('GET', f'/v1/posts/{post_id}/comments')['data']
            if empty != {'items': [], 'nextCursor': 0, 'nextOffset': 0, 'hasMore': False}:
                raise AssertionError('Anonymous empty comment page differs')
            if request('GET', f'/v1/posts/{post_id}/comments',
                       token='Bearer invalid', expected=401)['code'] != 'UNAUTHORIZED':
                raise AssertionError('Invalid optional comment Bearer was not rejected')

            root = request('POST', f'/v1/posts/{post_id}/comments',
                           {'content': '  第一条评论  '}, token=commenter_token, expected=201)['data']
            root_id = int(root['id'])
            comment_ids.append(root_id)
            if root['content'] != '第一条评论' or root['rootId'] != root['id'] \
                    or root['author']['id'] != str(commenter_id) or root['postAuthor'] \
                    or not root['deletable']:
                raise AssertionError('Created root comment view differs')
            with content_db.cursor() as cursor:
                cursor.execute('SELECT comment_count FROM post WHERE id=%s', (post_id,))
                if cursor.fetchone()[0] != 1:
                    raise AssertionError('Root creation did not increment post comment count')

            invalid_cases = [
                ('POST', f'/v1/posts/{post_id}/comments', {'content': '   '}),
                ('POST', f'/v1/comments/{root_id}/replies', {'content': 'a' * 1001}),
            ]
            for method, path, body in invalid_cases:
                if request(method, path, body, token=commenter_token,
                           expected=400)['code'] != 'VALIDATION_FAILED':
                    raise AssertionError('Comment body validation differs')
            for query in ('size=21', 'offset=1', 'cursor=-1'):
                result = request('GET', f'/v1/posts/{post_id}/comments?{query}', expected=400)
                expected_code = 'VALIDATION_FAILED' if query == 'size=21' else 'INVALID_ARGUMENT'
                if result['code'] != expected_code:
                    raise AssertionError('Root comment cursor validation differs')
            if request('GET', '/v1/posts/0/comments', expected=400)['code'] != 'INVALID_ID':
                raise AssertionError('Invalid post ID error differs')

            reply_one = request('POST', f'/v1/comments/{root_id}/replies',
                                {'content': '第一条回复'}, token=commenter_token, expected=201)['data']
            reply_one_id = int(reply_one['id'])
            comment_ids.append(reply_one_id)
            reply_two = request('POST', f'/v1/comments/{root_id}/replies',
                                {'content': '作者回复'}, token=author_token, expected=201)['data']
            reply_two_id = int(reply_two['id'])
            comment_ids.append(reply_two_id)
            reply_three = request('POST', f'/v1/comments/{reply_two_id}/replies',
                                  {'content': '回复作者'}, token=commenter_token, expected=201)['data']
            reply_three_id = int(reply_three['id'])
            comment_ids.append(reply_three_id)
            if reply_three['rootId'] != str(root_id) or reply_three['replyToUser']['id'] != str(author_id):
                raise AssertionError('Nested reply hierarchy or direct target summary differs')
            with content_db.cursor() as cursor:
                cursor.execute('SELECT comment_count FROM post WHERE id=%s', (post_id,))
                post_count = cursor.fetchone()[0]
                cursor.execute('SELECT reply_count,author_replied FROM post_comment WHERE id=%s', (root_id,))
                root_state = cursor.fetchone()
            if post_count != 4 or root_state != (3, 1):
                raise AssertionError('Reply counters or author participation differ')

            hot = request('GET', f'/v1/posts/{post_id}/comments?sort=HOT',
                          token=commenter_token)['data']
            latest = request('GET', f'/v1/posts/{post_id}/comments?sort=LATEST')['data']
            fallback = request('GET', f'/v1/posts/{post_id}/comments?sort=UNKNOWN')['data']
            if len(hot['items']) != 1 or len(hot['items'][0]['previewReplies']) != 2 \
                    or not hot['items'][0]['hasMoreReplies'] or hot['items'][0]['replyCount'] != 3:
                raise AssertionError('Root thread preview differs')
            if latest['items'][0]['root']['id'] != str(root_id) \
                    or fallback['items'][0]['root']['id'] != str(root_id):
                raise AssertionError('LATEST or unknown-sort normalization differs')
            first_page = request('GET', f'/v1/comments/{reply_one_id}/replies?size=2')['data']
            if [item['id'] for item in first_page['items']] != [str(reply_one_id), str(reply_two_id)] \
                    or not first_page['hasMore']:
                raise AssertionError('Reply ascending page differs')
            second_page = request(
                'GET', f"/v1/comments/{root_id}/replies?size=2&cursor={first_page['nextCursor']}"
                       f"&offset={first_page['nextOffset']}")['data']
            if [item['id'] for item in second_page['items']] != [str(reply_three_id)] \
                    or second_page['hasMore']:
                raise AssertionError('Reply cursor continuation differs')

            if request('DELETE', f'/v1/comments/{root_id}',
                       token=author_token, expected=403)['code'] != 'FORBIDDEN':
                raise AssertionError('Comment author ownership error differs')
            request('DELETE', f'/v1/comments/{reply_two_id}', token=author_token, expected=204)
            request('DELETE', f'/v1/comments/{reply_two_id}', token=author_token, expected=204)
            with content_db.cursor() as cursor:
                cursor.execute('SELECT comment_count FROM post WHERE id=%s', (post_id,))
                post_count = cursor.fetchone()[0]
                cursor.execute('SELECT reply_count,author_replied FROM post_comment WHERE id=%s', (root_id,))
                root_state = cursor.fetchone()
            if post_count != 3 or root_state != (2, 0):
                raise AssertionError('Reply deletion counters or author recalculation differ')

            request('DELETE', f'/v1/comments/{root_id}', token=commenter_token, expected=204)
            request('DELETE', f'/v1/comments/{root_id}', token=commenter_token, expected=204)
            with content_db.cursor() as cursor:
                cursor.execute('SELECT comment_count FROM post WHERE id=%s', (post_id,))
                if cursor.fetchone()[0] != 2:
                    raise AssertionError('Root deletion did not decrement the post count exactly once')
            deleted_thread = request('GET', f'/v1/posts/{post_id}/comments')['data']['items'][0]
            deleted_root = deleted_thread['root']
            if deleted_root['content'] is not None or not deleted_root['deleted'] \
                    or deleted_root['likedCount'] != 0 or deleted_root['deletable'] \
                    or deleted_thread['replyCount'] != 2:
                raise AssertionError('Deleted root placeholder differs')
            if request('POST', f'/v1/comments/{root_id}/replies', {'content': '不可回复'},
                       token=commenter_token, expected=409)['code'] != 'COMMENT_STATUS_CONFLICT':
                raise AssertionError('Reply to deleted root conflict differs')

            with content_db.cursor() as cursor:
                cursor.execute("""
                    INSERT INTO post_comment(post_id,user_id,content,status)
                    VALUES(%s,%s,'隐藏评论',2)
                    """, (post_id, commenter_id))
                hidden_id = cursor.lastrowid
            if request('GET', f'/v1/comments/{hidden_id}/replies', expected=404)['code'] \
                    != 'COMMENT_NOT_FOUND':
                raise AssertionError('Hidden comment query error differs')
            if request('DELETE', f'/v1/comments/{hidden_id}', token=commenter_token,
                       expected=404)['code'] != 'COMMENT_NOT_FOUND':
                raise AssertionError('Hidden comment delete error differs')

            with content_db.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM post_comment WHERE post_id=%s', (post_id,))
                before_outage = cursor.fetchone()[0]
            if execute(ssh, 'docker pause roamly-cloud-identity-1'):
                raise RuntimeError('Identity pause failed')
            identity_paused = True
            try:
                if request('GET', f'/v1/posts/{post_id}/comments', expected=503)['code'] \
                        != 'CONSUMER_AUTH_SERVICE_UNAVAILABLE':
                    raise AssertionError('Comment summaries did not fail closed during identity outage')
                if request('POST', f'/v1/posts/{post_id}/comments', {'content': '故障期间'},
                           token=commenter_token, expected=503)['code'] \
                        != 'CONSUMER_AUTH_SERVICE_UNAVAILABLE':
                    raise AssertionError('Comment command did not fail closed during identity outage')
            finally:
                execute(ssh, 'docker unpause roamly-cloud-identity-1')
                identity_paused = False
            deadline = time.time() + 75
            while True:
                try:
                    request('GET', f'/v1/posts/{post_id}/comments', token=commenter_token)
                    break
                except Exception:
                    if time.time() >= deadline:
                        raise
                    time.sleep(2)
            with content_db.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM post_comment WHERE post_id=%s', (post_id,))
                if cursor.fetchone()[0] != before_outage:
                    raise AssertionError('Identity outage wrote a comment fact')
        finally:
            if identity_paused:
                execute(ssh, 'docker unpause roamly-cloud-identity-1')
            for token in tokens:
                try:
                    request('DELETE', '/v1/auth/session', token=token, expected=204)
                except Exception:
                    pass
            if post_id:
                with content_db.cursor() as cursor:
                    cursor.execute('DELETE FROM post_comment_like WHERE comment_id IN '
                                   '(SELECT id FROM post_comment WHERE post_id=%s)', (post_id,))
                    cursor.execute('DELETE FROM post_comment WHERE post_id=%s', (post_id,))
                    cursor.execute('DELETE FROM post_like WHERE post_id=%s', (post_id,))
                    cursor.execute('DELETE FROM post WHERE id=%s', (post_id,))
            if user_ids:
                placeholders = ','.join(['%s'] * len(user_ids))
                with identity_db.cursor() as cursor:
                    cursor.execute(f'DELETE FROM user_profile WHERE user_id IN ({placeholders})', user_ids)
                    cursor.execute(f'DELETE FROM user WHERE id IN ({placeholders})', user_ids)

        with content_db.cursor() as cursor:
            cursor.execute('SELECT COUNT(*) FROM post WHERE id=%s', (post_id,))
            post_count = cursor.fetchone()[0]
            cursor.execute('SELECT COUNT(*) FROM post_comment WHERE post_id=%s', (post_id,))
            comment_count = cursor.fetchone()[0]
        if post_count or comment_count:
            raise AssertionError('Comment-core fixtures were not cleaned')

    return [
        'anonymous root list and optional authentication',
        'root creation and post count',
        'comment body, ID and cursor validation',
        'nested replies and direct-target summaries',
        'root reply count and author participation',
        'HOT/LATEST root cursor and two-reply preview',
        'ascending reply cursor continuation',
        'author-only and idempotent logical deletion',
        'deleted-root placeholder and reply conflict',
        'hidden comment handling',
        'identity outage fail-closed without writes',
        'comment-core fixture cleanup',
    ]
