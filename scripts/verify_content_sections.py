"""Verify the content section/follow slice through the real Gateway and private MySQL."""
import json
import secrets
import time
import urllib.error
import urllib.parse
import urllib.request

import pymysql

from remote import HOST, REMOTE_ROOT
from verify_nacos import call as nacos_call
from vm_tunnel import container_ip, forward
from verify_content_follows import verify as verify_follows
from verify_content_likes import verify as verify_likes
from verify_content_comments import verify as verify_comments
from verify_content_post_delete import verify as verify_post_delete
from verify_content_post_detail import verify as verify_post_detail
from verify_content_post_update import verify as verify_post_update
from verify_content_post_create import verify as verify_post_create
from verify_content_section_posts import verify as verify_section_posts
from verify_content_user_posts import verify as verify_user_posts
from verify_content_shop_posts import verify as verify_shop_posts
from verify_content_feeds import verify as verify_feeds


EXPECTED = [
    ('1', 'ROAM_DAILY', '漫游日常', False),
    ('2', 'FOOD_DISCOVERY', '美食探店', True),
    ('3', 'COFFEE_DESSERT', '咖啡甜品', True),
    ('4', 'WEEKEND_ESCAPE', '周末去哪', True),
    ('5', 'VALUE_DEALS', '省钱团购', True),
]


def request(method, path, body=None, token=None, expected=200):
    headers = {'Content-Type': 'application/json'}
    if token is not None:
        headers['Authorization'] = token if token.startswith('Bearer ') else 'Bearer ' + token
    request_value = urllib.request.Request(
        f'http://{HOST}:18080/api{path}',
        data=None if body is None else json.dumps(body).encode(), headers=headers, method=method)
    try:
        response = urllib.request.urlopen(request_value, timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        if response.status != expected:
            raise AssertionError(f'{method} {path}: expected {expected}, got {response.status}')
        return json.loads(raw) if raw else None


def direct(base, path, expected=200):
    try:
        response = urllib.request.urlopen(base + path, timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        if response.status != expected:
            raise AssertionError(f'{path}: expected {expected}, got {response.status}')
        return json.loads(raw) if raw and response.headers.get_content_type() == 'application/json' else raw


def verify(ssh):
    checks = []
    anonymous = request('GET', '/v1/sections')['data']
    actual = [(item['id'], item['code'], item['name'], item['allowShopVisit']) for item in anonymous]
    if actual != EXPECTED or any(item['followedByMe'] for item in anonymous):
        raise AssertionError('Anonymous section catalog differs from the monolith baseline')
    checks.append('anonymous catalog and stable ordering')

    detail = request('GET', '/v1/sections/1')['data']
    if (detail['id'], detail['code'], detail['description'], detail['followedByMe']) != (
            '1', 'ROAM_DAILY', '记录日常生活与城市漫游', False):
        raise AssertionError('Section detail differs')
    checks.append('anonymous detail and string ID')
    if request('GET', '/v1/sections/0', expected=400)['code'] != 'INVALID_ID':
        raise AssertionError('Invalid section ID error differs')
    if request('GET', '/v1/sections/999999', expected=404)['code'] != 'SECTION_NOT_FOUND':
        raise AssertionError('Missing section error differs')
    checks.append('400 invalid ID and 404 missing section')
    if request('GET', '/v1/sections', token='Bearer invalid', expected=401)['code'] != 'UNAUTHORIZED':
        raise AssertionError('Invalid optional Bearer was not rejected')
    if request('GET', '/v1/sections?followedOnly=true', expected=401)['code'] != 'UNAUTHORIZED':
        raise AssertionError('followedOnly did not require login')
    checks.append('optional and required authentication semantics')

    phone = '139' + str(time.time_ns())[-8:]
    request('POST', '/v1/auth/sms-codes', {'phone': phone, 'scene': 'REGISTRATION'}, expected=204)
    session = request('POST', '/v1/auth/registrations', {
        'phone': phone, 'code': '123456', 'password': 'VmTest123', 'confirmPassword': 'VmTest123'})
    token = session['data']['accessToken']
    user_id = request('GET', '/v1/users/me', token=token)['data']['id']

    import concurrent.futures
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as executor:
        results = list(executor.map(lambda _: request('PUT', '/v1/users/me/section-follows/2', token=token,
                                                      expected=204), range(2)))
    if results != [None, None]:
        raise AssertionError('Concurrent follow response differs')
    followed = request('GET', '/v1/sections?followedOnly=true', token=token)['data']
    if len(followed) != 1 or followed[0]['id'] != '2' or not followed[0]['followedByMe']:
        raise AssertionError('Followed-only catalog differs')
    if not request('GET', '/v1/sections/2', token=token)['data']['followedByMe']:
        raise AssertionError('Authenticated detail follow flag differs')
    checks.append('concurrent idempotent follow and followed-only query')
    request('DELETE', '/v1/users/me/section-follows/2', token=token, expected=204)
    request('DELETE', '/v1/users/me/section-follows/2', token=token, expected=204)
    if request('GET', '/v1/sections?followedOnly=true', token=token)['data'] != []:
        raise AssertionError('Idempotent unfollow did not converge')
    checks.append('idempotent unfollow')

    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
            core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
        with sftp.open(REMOTE_ROOT + '/nacos/client.env') as stream:
            nacos = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        with pymysql.connect(host='127.0.0.1', port=port, user='roamly_content',
                password=core['CONTENT_DB_PASSWORD'], database='roamly_content', autocommit=True) as database:
            with database.cursor() as cursor:
                cursor.execute('SELECT version, success FROM flyway_schema_history ORDER BY installed_rank')
                flyway = [(str(version), bool(success)) for version, success in cursor.fetchall()]
                cursor.execute('SELECT COUNT(*) FROM content_section')
                if cursor.fetchone()[0] != 5: raise AssertionError('Official section seed count differs')
                cursor.execute('UPDATE content_section SET status=0 WHERE id=5')
                try:
                    if request('GET', '/v1/sections/5', expected=404)['code'] != 'SECTION_NOT_FOUND':
                        raise AssertionError('Disabled section detail error differs')
                    active = request('GET', '/v1/sections')['data']
                    if len(active) != 4 or any(item['id'] == '5' for item in active):
                        raise AssertionError('Disabled section remained visible')
                finally:
                    cursor.execute('UPDATE content_section SET status=1 WHERE id=5')
                if len(request('GET', '/v1/sections')['data']) != 5:
                    raise AssertionError('Section fixture status was not restored')
                cursor.execute('SELECT COUNT(*) FROM section_follow WHERE user_id=%s', (user_id,))
                if cursor.fetchone()[0] != 0: raise AssertionError('Follow fixture was not cleaned')
                cursor.execute("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='roamly_content'")
                table_count = cursor.fetchone()[0]
        try:
            with pymysql.connect(host='127.0.0.1', port=port, user='roamly_merchant',
                    password=core['MERCHANT_DB_PASSWORD'], database='roamly_content'):
                raise AssertionError('Merchant account unexpectedly opened content database')
        except pymysql.err.OperationalError:
            pass
    if flyway != [('1', True), ('2', True), ('3', True)] or table_count != 13:
        raise AssertionError('Content Flyway history or owned table count differs')
    checks.extend(['Flyway V1/V2/V3 successful', 'disabled section hidden and restored',
                   'database account isolation'])

    with forward(ssh, container_ip(ssh, 'roamly-cloud-content-1'), 8080) as port:
        base = f'http://127.0.0.1:{port}'
        openapi = direct(base, '/v3/api-docs')
        direct(base, '/doc.html')
        direct(base, '/swagger-ui.html', 404)
    expected_ops = {
        ('/v1/sections', 'get', 'listSections'),
        ('/v1/sections/{sectionId}', 'get', 'getSection'),
        ('/v1/users/me/section-follows/{sectionId}', 'put', 'followSection'),
        ('/v1/users/me/section-follows/{sectionId}', 'delete', 'unfollowSection'),
        ('/v1/users/me/following/{userId}', 'put', 'followUser'),
        ('/v1/users/me/following/{userId}', 'delete', 'unfollowUser'),
        ('/v1/users/me/following/{userId}', 'get', 'getFollowStatus'),
        ('/v1/users/{userId}/common-following', 'get', 'listCommonFollowing'),
        ('/v1/posts/{postId}/like', 'put', 'likePost'),
        ('/v1/posts/{postId}/like', 'delete', 'unlikePost'),
        ('/v1/posts/{postId}/likes', 'get', 'listPostLikes'),
        ('/v1/comments/{commentId}/like', 'put', 'likeComment'),
        ('/v1/comments/{commentId}/like', 'delete', 'unlikeComment'),
        ('/v1/posts/{postId}/comments', 'get', 'listPostComments'),
        ('/v1/posts/{postId}/comments', 'post', 'createPostComment'),
        ('/v1/comments/{commentId}/replies', 'get', 'listCommentReplies'),
        ('/v1/comments/{commentId}/replies', 'post', 'createCommentReply'),
        ('/v1/comments/{commentId}', 'delete', 'deleteComment'),
        ('/v1/posts/{postId}', 'delete', 'deletePost'),
        ('/v1/posts/{postId}', 'get', 'getPost'),
        ('/v1/posts/{postId}', 'put', 'updatePost'),
        ('/v1/posts', 'post', 'createPost'),
        ('/v1/sections/{sectionId}/posts', 'get', 'listSectionPosts'),
        ('/v1/users/me/posts', 'get', 'listMyPosts'),
        ('/v1/users/{userId}/posts', 'get', 'listUserPosts'),
        ('/v1/shops/{shopId}/posts', 'get', 'listShopPosts'),
        ('/v1/feeds/recommended', 'get', 'listRecommendedFeed'),
        ('/v1/feeds/following', 'get', 'listFollowingFeed'),
    }
    actual_ops = {(path, method, operation['operationId']) for path, item in openapi['paths'].items()
                  for method, operation in item.items()}
    if actual_ops != expected_ops or openapi['servers'] != [{'url': '/api'}]:
        raise AssertionError('Deployed content OpenAPI differs')
    if openapi['components']['schemas']['SectionVO']['properties']['id']['type'] != 'string':
        raise AssertionError('Section ID OpenAPI type differs')
    paths = openapi['paths']
    if paths['/v1/sections']['get'].get('security', []) != []:
        raise AssertionError('Public section list OpenAPI security differs')
    for method in ('put', 'delete'):
        operation = paths['/v1/users/me/section-follows/{sectionId}'][method]
        if operation.get('security') != [{'BearerAuth': []}]:
            raise AssertionError('Follow command OpenAPI security differs')
        if not {'204', '400', '401', '404', '500', '503'} <= set(operation['responses']):
            raise AssertionError('Follow command OpenAPI responses are incomplete')
    for follow_path, methods in {
            '/v1/users/me/following/{userId}': ('get', 'put', 'delete'),
            '/v1/users/{userId}/common-following': ('get',)}.items():
        for method in methods:
            operation = paths[follow_path][method]
            if operation.get('security') != [{'BearerAuth': []}]:
                raise AssertionError('Consumer follow OpenAPI security differs')
            if not {'400', '401', '500', '503'} <= set(operation['responses']):
                raise AssertionError('Consumer follow OpenAPI responses are incomplete')
    for method in ('put', 'delete'):
        operation = paths['/v1/posts/{postId}/like'][method]
        if operation.get('security') != [{'BearerAuth': []}]:
            raise AssertionError('Post-like command OpenAPI security differs')
        if not {'204', '400', '401', '404', '409', '500', '503'} <= set(operation['responses']):
            raise AssertionError('Post-like command OpenAPI responses are incomplete')
    like_list = paths['/v1/posts/{postId}/likes']['get']
    if like_list.get('security', []) != []:
        raise AssertionError('Post-like list must remain public')
    if not {'200', '400', '401', '404', '500', '503'} <= set(like_list['responses']):
        raise AssertionError('Post-like list OpenAPI responses are incomplete')
    for method in ('put', 'delete'):
        operation = paths['/v1/comments/{commentId}/like'][method]
        if operation.get('security') != [{'BearerAuth': []}]:
            raise AssertionError('Comment-like command OpenAPI security differs')
        if not {'204', '400', '401', '404', '409', '500', '503'} <= set(operation['responses']):
            raise AssertionError('Comment-like command OpenAPI responses are incomplete')
    comment_list = paths['/v1/posts/{postId}/comments']['get']
    reply_list = paths['/v1/comments/{commentId}/replies']['get']
    for operation in (comment_list, reply_list):
        if operation.get('security', []) != []:
            raise AssertionError('Comment query must remain public')
        if not {'200', '400', '401', '404', '500', '503'} <= set(operation['responses']):
            raise AssertionError('Comment query OpenAPI responses are incomplete')
    for path, method in (('/v1/posts/{postId}/comments', 'post'),
                         ('/v1/comments/{commentId}/replies', 'post')):
        operation = paths[path][method]
        if operation.get('security') != [{'BearerAuth': []}]:
            raise AssertionError('Comment creation OpenAPI security differs')
        expected_responses = {'201', '400', '401', '404', '500', '503'}
        if method == 'post' and 'replies' in path:
            expected_responses.add('409')
        if not expected_responses <= set(operation['responses']):
            raise AssertionError('Comment creation OpenAPI responses are incomplete')
    delete_comment = paths['/v1/comments/{commentId}']['delete']
    if delete_comment.get('security') != [{'BearerAuth': []}] \
            or not {'204', '400', '401', '403', '404', '409', '500', '503'} \
            <= set(delete_comment['responses']):
        raise AssertionError('Comment deletion OpenAPI contract differs')
    delete_post = paths['/v1/posts/{postId}']['delete']
    if delete_post.get('security') != [{'BearerAuth': []}] \
            or not {'204', '400', '401', '403', '404', '409', '500', '503'} \
            <= set(delete_post['responses']):
        raise AssertionError('Post deletion OpenAPI contract differs')
    get_post = paths['/v1/posts/{postId}']['get']
    if get_post.get('security', []) != [] \
            or not {'200', '400', '401', '404', '500', '503'} <= set(get_post['responses']):
        raise AssertionError('Post detail OpenAPI contract differs')
    update_post = paths['/v1/posts/{postId}']['put']
    if update_post.get('security') != [{'BearerAuth': []}] \
            or not {'200', '400', '401', '403', '404', '409', '500', '503'} \
            <= set(update_post['responses']):
        raise AssertionError('Post update OpenAPI contract differs')
    schemas = openapi['components']['schemas']
    if schemas['CommentCreateDTO']['properties']['content'].get('maxLength') != 1000 \
            or 'content' not in schemas['CommentCreateDTO'].get('required', []):
        raise AssertionError('Comment request OpenAPI validation differs')
    for field in ('id', 'rootId'):
        if schemas['CommentVO']['properties'][field].get('type') != 'string':
            raise AssertionError('Comment ID OpenAPI type differs')
    detail = schemas['PostDetailVO']
    expected_detail_fields = {
        'id', 'author', 'section', 'title', 'content', 'media', 'shopVisit', 'shop',
        'createdTime', 'likedCount', 'commentCount', 'likedByMe', 'followingAuthor',
        'editable', 'deletable', 'defaultCommentSort'
    }
    if set(detail['properties']) != expected_detail_fields \
            or detail['properties']['id'].get('type') != 'string' \
            or detail['properties']['defaultCommentSort'].get('enum') != ['HOT', 'LATEST']:
        raise AssertionError('Post detail OpenAPI schema differs')
    if schemas['PostMediaVO']['properties']['id'].get('type') != 'string' \
            or schemas['ShopSummaryVO']['properties']['id'].get('type') != 'string' \
            or schemas['ShopSummaryVO']['properties']['typeId'].get('type') != 'string':
        raise AssertionError('Post detail nested ID schema differs')
    update_schema = schemas['PostUpdateDTO']
    if not {'content', 'shopVisit'} <= set(update_schema.get('required', [])) \
            or update_schema['properties']['content'].get('minLength') != 1 \
            or update_schema['properties']['content'].get('maxLength') != 5000 \
            or update_schema['properties']['mediaIds'].get('maxItems') != 9 \
            or not update_schema['properties']['mediaIds'].get('uniqueItems'):
        raise AssertionError('Post update OpenAPI validation differs')
    create_post = paths['/v1/posts']['post']
    if create_post.get('security') != [{'BearerAuth': []}] \
            or not {'201', '400', '401', '403', '404', '409', '500', '503'} \
            <= set(create_post['responses']):
        raise AssertionError('Post publishing OpenAPI contract differs')
    create_schema = schemas['PostCreateDTO']
    if not {'content', 'shopVisit'} <= set(create_schema.get('required', [])) \
            or create_schema['properties']['content'].get('minLength') != 1 \
            or create_schema['properties']['content'].get('maxLength') != 5000 \
            or create_schema['properties']['mediaIds'].get('maxItems') != 9 \
            or not create_schema['properties']['mediaIds'].get('uniqueItems'):
        raise AssertionError('Post publishing OpenAPI validation differs')
    section_posts = paths['/v1/sections/{sectionId}/posts']['get']
    if section_posts.get('security', []) != [] \
            or not {'200', '400', '401', '404', '500', '503'} <= set(section_posts['responses']):
        raise AssertionError('Section post list OpenAPI contract differs')
    shop_posts = paths['/v1/shops/{shopId}/posts']['get']
    if shop_posts.get('operationId') != 'listShopPosts' \
            or shop_posts.get('security', []) != [] \
            or not {'200', '400', '401', '404', '500', '503'} <= set(shop_posts['responses']):
        raise AssertionError('Shop post list OpenAPI contract differs')
    recommended_feed = paths['/v1/feeds/recommended']['get']
    if recommended_feed.get('operationId') != 'listRecommendedFeed' \
            or recommended_feed.get('security', []) != [] \
            or not {'200', '400', '401', '404', '500', '503'} \
            <= set(recommended_feed['responses']):
        raise AssertionError('Recommended feed OpenAPI contract differs')
    following_feed = paths['/v1/feeds/following']['get']
    if following_feed.get('operationId') != 'listFollowingFeed' \
            or following_feed.get('security') != [{'BearerAuth': []}] \
            or not {'200', '400', '401', '500', '503'} <= set(following_feed['responses']):
        raise AssertionError('Following feed OpenAPI contract differs')
    post_card = schemas['PostCardVO']
    if post_card['properties']['id'].get('type') != 'string' \
            or schemas['HighlightCommentVO']['properties']['id'].get('type') != 'string':
        raise AssertionError('Section post card ID schema differs')
    checks.extend(['actual OpenAPI', 'Knife4j only'])
    with forward(ssh, container_ip(ssh, 'roamly-cloud-nacos-1'), 8848) as nacos_port:
        base = f'http://127.0.0.1:{nacos_port}/nacos'
        _, login = nacos_call(base, 'POST', '/v3/auth/user/login',
                              {'username': nacos['NACOS_USERNAME'], 'password': nacos['NACOS_PASSWORD']})
        query = urllib.parse.urlencode({'serviceName': 'roamly-content', 'groupName': 'ROAMLY',
                                        'namespaceId': 'roamly-dev', 'healthyOnly': 'true'})
        _, instances = nacos_call(base, 'GET', '/v1/ns/instance/list?' + query,
                                  token=login['accessToken'])
        hosts = instances['hosts']
        if len(hosts) != 1 or not hosts[0]['healthy'] or hosts[0]['port'] != 8080:
            raise AssertionError('Content is not registered as one healthy Nacos instance')
    checks.append('Nacos single healthy registration')
    request('GET', '/internal/v1/content', expected=404)
    checks.append('Gateway internal paths denied')
    checks.extend(verify_follows(ssh, request))
    checks.extend(verify_likes(ssh, request))
    checks.extend(verify_comments(ssh, request))
    checks.extend(verify_post_delete(ssh, request))
    checks.extend(verify_post_detail(ssh, request))
    post_update_checks = verify_post_update(ssh, request)
    checks.extend(post_update_checks)
    post_create_checks = verify_post_create(ssh, request)
    checks.extend(post_create_checks)
    section_post_checks = verify_section_posts(ssh, request)
    checks.extend(section_post_checks)
    user_post_checks = verify_user_posts(ssh, request)
    checks.extend(user_post_checks)
    shop_post_checks = verify_shop_posts(ssh, request)
    checks.extend(shop_post_checks)
    feed_checks = verify_feeds(ssh, request)
    checks.extend(feed_checks)
    return {'checks': checks, 'flywayVersions': [version for version, _ in flyway],
            'openApi': openapi, 'consumerFixtureId': user_id,
            'postUpdateChecks': post_update_checks, 'postCreateChecks': post_create_checks,
            'sectionPostChecks': section_post_checks, 'userPostChecks': user_post_checks,
            'shopPostChecks': shop_post_checks, 'feedChecks': feed_checks}
