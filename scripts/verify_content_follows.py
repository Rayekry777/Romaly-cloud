"""Verify content-owned consumer follows through Gateway and identity summaries."""
import concurrent.futures
import secrets

import pymysql

from remote import REMOTE_ROOT
from vm_tunnel import container_ip, forward


PASSWORD_HASH = '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO'


def verify(ssh, request):
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        environment = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    suffix = secrets.token_hex(3)
    users = [
        ('136' + f'{secrets.randbelow(100_000_000):08d}', '关注当前' + suffix),
        ('137' + f'{secrets.randbelow(100_000_000):08d}', '关注对比' + suffix),
        ('138' + f'{secrets.randbelow(100_000_000):08d}', '共同关注' + suffix),
        ('135' + f'{secrets.randbelow(100_000_000):08d}', '单独关注' + suffix),
    ]
    user_ids = []
    token = None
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
            current_id, other_id, common_id, separate_id = user_ids
            with content_db.cursor() as cursor:
                cursor.execute('INSERT INTO follow(user_id,follow_user_id) VALUES(%s,%s)',
                               (other_id, common_id))

            login = request('POST', '/v1/auth/password-sessions', {
                'phone': users[0][0], 'password': 'Roamly123'})
            token = login['data']['accessToken']
            if request('GET', f'/v1/users/me/following/{common_id}', token=token)['data']['following']:
                raise AssertionError('Fresh follow status was not false')

            with concurrent.futures.ThreadPoolExecutor(max_workers=3) as executor:
                results = list(executor.map(lambda _: request(
                    'PUT', f'/v1/users/me/following/{common_id}', token=token), range(3)))
            if any(item.get('code') != 'OK' or item.get('data') is not None for item in results):
                raise AssertionError('Concurrent follow response differs')
            request('PUT', f'/v1/users/me/following/{separate_id}', token=token)
            with content_db.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM follow WHERE user_id=%s AND follow_user_id=%s',
                               (current_id, common_id))
                if cursor.fetchone()[0] != 1:
                    raise AssertionError('Concurrent follow did not converge to one relation')

            status = request('GET', f'/v1/users/me/following/{common_id}', token=token)
            if not status['data']['following']:
                raise AssertionError('Follow status did not become true')
            common = request('GET', f'/v1/users/{other_id}/common-following', token=token)['data']
            if common != [{'id': str(common_id), 'nickName': users[2][1], 'icon': ''}]:
                raise AssertionError('Common-following identity summary differs')

            # The monolith does not pre-validate the target or reject self-follow; keep that behavior explicit.
            missing_id = 9_223_372_036_854_775_000
            request('PUT', f'/v1/users/me/following/{missing_id}', token=token)
            request('PUT', f'/v1/users/me/following/{current_id}', token=token)
            with content_db.cursor() as cursor:
                cursor.execute('SELECT follow_user_id FROM follow WHERE user_id=%s ORDER BY follow_user_id',
                               (current_id,))
                owned_targets = [row[0] for row in cursor.fetchall()]
            if owned_targets != sorted([current_id, common_id, separate_id, missing_id]):
                raise AssertionError('Monolith-compatible target behavior changed')

            request('DELETE', f'/v1/users/me/following/{common_id}', token=token, expected=204)
            request('DELETE', f'/v1/users/me/following/{common_id}', token=token, expected=204)
            if request('GET', f'/v1/users/me/following/{common_id}', token=token)['data']['following']:
                raise AssertionError('Repeated unfollow did not converge')
            if request('GET', f'/v1/users/{other_id}/common-following', token=token)['data'] != []:
                raise AssertionError('Common-following did not reflect the authoritative relation removal')

            if request('GET', '/v1/users/me/following/0', token=token, expected=400)['code'] != 'INVALID_ID':
                raise AssertionError('Invalid target ID error differs')
            if request('GET', f'/v1/users/me/following/{common_id}', expected=401)['code'] != 'UNAUTHORIZED':
                raise AssertionError('Follow status unexpectedly allowed anonymous access')
        finally:
            if token:
                try:
                    request('DELETE', '/v1/auth/session', token=token, expected=204)
                except Exception:
                    pass
            if user_ids:
                placeholders = ','.join(['%s'] * len(user_ids))
                with content_db.cursor() as cursor:
                    cursor.execute(f'DELETE FROM follow WHERE user_id IN ({placeholders}) '
                                   f'OR follow_user_id IN ({placeholders})', user_ids + user_ids)
                with identity_db.cursor() as cursor:
                    cursor.execute(f'DELETE FROM user_profile WHERE user_id IN ({placeholders})', user_ids)
                    cursor.execute(f'DELETE FROM user WHERE id IN ({placeholders})', user_ids)

        with content_db.cursor() as cursor:
            placeholders = ','.join(['%s'] * len(user_ids))
            cursor.execute(f'SELECT COUNT(*) FROM follow WHERE user_id IN ({placeholders}) '
                           f'OR follow_user_id IN ({placeholders})', user_ids + user_ids)
            if cursor.fetchone()[0] != 0:
                raise AssertionError('Follow fixtures were not cleaned')
        with identity_db.cursor() as cursor:
            placeholders = ','.join(['%s'] * len(user_ids))
            cursor.execute(f'SELECT COUNT(*) FROM user WHERE id IN ({placeholders})', user_ids)
            if cursor.fetchone()[0] != 0:
                raise AssertionError('Identity fixtures were not cleaned')

    return [
        'consumer follow status',
        'concurrent idempotent consumer follow',
        'identity-backed common following',
        'monolith-compatible target behavior',
        'idempotent consumer unfollow',
        'consumer follow authentication and validation',
        'consumer follow fixture cleanup'
    ]
