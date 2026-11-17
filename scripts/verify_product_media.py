"""Verify public voucher media through product, platform and private S3 storage."""
import base64
import hashlib
import json
import shlex
import time
import urllib.error
import urllib.request
import uuid

from cryptography.hazmat.primitives import serialization
import pymysql

from remote import HOST, REMOTE_ROOT
from service_request_trace import signed_trace_context
from vm_tunnel import container_ip, forward


TRACE = '00-12345678901234567890123456789012-1234567890123456-01'
CONTENT = '/internal/v1/business-media/voucher-products/{}/media/{}/content'
BYTES = b'product-media-object'


def request(url, expected, headers=None, timeout=20):
    value = urllib.request.Request(url, headers=headers or {}, method='GET')
    try:
        response = urllib.request.urlopen(value, timeout=timeout)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        status = response.status
        response_headers = {key.lower(): item for key, item in response.headers.items()}
    if status != expected:
        raise AssertionError(f'GET {url}: expected {expected}, got {status}')
    if response_headers.get('content-type', '').startswith('application/json') and raw:
        return json.loads(raw), response_headers
    return raw, response_headers


def capture(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=120)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1200:] or 'Remote product media check failed')
    return value


def object_command(ssh, storage, object_key, action):
    url = '"${S3_ENDPOINT}/${S3_BUCKET}/' + object_key + '"'
    if action == 'put':
        probe = ("printf product-media-object | curl -fsS -X PUT --data-binary @- --aws-sigv4 "
                 "'aws:amz:${S3_REGION}:s3' --user \"${S3_ACCESS_KEY}:${S3_SECRET_KEY}\" " + url)
    else:
        probe = ("status=$(curl -sS -o /dev/null -w '%{http_code}' -X DELETE --aws-sigv4 "
                 "'aws:amz:${S3_REGION}:s3' --user \"${S3_ACCESS_KEY}:${S3_SECRET_KEY}\" "
                 + url + "); test \"$status\" = 204 -o \"$status\" = 404")
    runner = ('docker run --rm --network roamly-cloud_default --read-only '
              '--tmpfs /tmp:rw,noexec,nosuid,size=8m --cap-drop ALL --security-opt no-new-privileges:true '
              '--env-file ' + shlex.quote(storage['platformEnv']) + ' --entrypoint sh '
              + shlex.quote(storage['image']) + ' -c ' + shlex.quote(probe))
    capture(ssh, runner)


def encoded(value):
    return base64.urlsafe_b64encode(('' if value is None else str(value)).encode()).decode().rstrip('=')


def signed_headers(private_key, key_id, caller, path):
    request_id = str(uuid.uuid4())
    trace = signed_trace_context(TRACE)
    prefix = f'v1.{key_id}.{int(time.time())}.{uuid.uuid4()}'
    fields = ['roamly-service-request-v1', prefix, 'roamly-platform', caller, 'GET', path,
              None, request_id, trace, None, None, None, hashlib.sha256(b'').hexdigest()]
    signature = private_key.sign('.'.join(encoded(value) for value in fields).encode())
    return {'X-Roamly-Caller': caller, 'X-Roamly-Request-Id': request_id,
            'traceparent': TRACE, 'X-Roamly-Service-Token': prefix + '.'
            + base64.urlsafe_b64encode(signature).decode().rstrip('=')}


def verify(ssh, credentials_path, unscoped_credentials_path):
    with ssh.open_sftp() as sftp:
        with sftp.open(credentials_path) as stream:
            credentials = json.loads(stream.read())
        with sftp.open(unscoped_credentials_path) as stream:
            unscoped = json.loads(stream.read())
        with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
            core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
        with sftp.open(REMOTE_ROOT + '/seaweedfs-verified.json') as stream:
            storage = json.loads(stream.read())
    private_key = serialization.load_der_private_key(
        base64.b64decode(credentials['privateKey']), password=None)
    wrong_key = serialization.load_der_private_key(
        base64.b64decode(unscoped['privateKey']), password=None)
    fixture = 8_200_000_000 + time.time_ns() % 100_000_000
    approved, pending = fixture, fixture + 1
    cover, wrong_owner, wrong_purpose = fixture + 10, fixture + 11, fixture + 12
    object_key = f'voucher/cover/product-media-{fixture}.png'
    wrong_owner_key = f'voucher/detail/product-media-owner-{fixture}.png'
    wrong_purpose_key = f'onboarding/gallery/product-media-purpose-{fixture}.png'
    checks = []
    gateway = f'http://{HOST}:18080/api'

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-platform-1'), 8080) as platform_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-product-1'), 8080) as product_port:
        product = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_product',
            password=core['PRODUCT_DB_PASSWORD'], database='roamly_product', autocommit=True)
        platform = pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_platform',
            password=core['PLATFORM_DB_PASSWORD'], database='roamly_platform', autocommit=True)
        internal = f'http://127.0.0.1:{platform_port}'
        try:
            with product.cursor() as cursor:
                sql = '''INSERT INTO voucher_product(id,shop_id,product_type,title,detail_media_ids_json,
                    price_amount,market_amount,
                    total_stock,available_stock,sold_count,purchase_limit,usage_rules_json,excluded_dates_json,
                    reservation_required,stackable,refund_anytime,refund_expired,review_status,sale_status)
                    VALUES(%s,1,'PACKAGE',%s,'[]',3900,5000,20,%s,0,2,'[]','[]',0,0,1,0,%s,'OFF_SALE')'''
                cursor.execute(sql, (approved, '已审核下架商品', 0, 'APPROVED'))
                cursor.execute(sql, (pending, '待审核商品', 10, 'PENDING'))
            with platform.cursor() as cursor:
                sql = '''INSERT INTO business_media_asset(id,uploader_merchant_account_id,purpose,status,
                    bucket_name,object_key,original_filename,mime_type,byte_size,width,height,
                    owner_type,owner_id,sort_order,bound_at)
                    VALUES(%s,1,%s,'BOUND','roamly-business',%s,%s,'image/png',%s,320,320,
                    'VOUCHER_PRODUCT',%s,0,NOW(6))'''
                cursor.execute(sql, (cover, 'VOUCHER_COVER', object_key, '券封面.png', len(BYTES), approved))
                cursor.execute(sql, (wrong_owner, 'VOUCHER_DETAIL', wrong_owner_key,
                                     '其他券.png', len(BYTES), approved + 99))
                cursor.execute(sql, (wrong_purpose, 'GALLERY', wrong_purpose_key,
                                     '错误用途.png', len(BYTES), approved))
            object_command(ssh, storage, object_key, 'put')

            public_path = f'/v1/voucher-products/{approved}/media/{cover}/content'
            content, headers = request(gateway + public_path, 200)
            if content != BYTES or headers.get('content-type') != 'image/png' \
                    or headers.get('content-length') != str(len(BYTES)) \
                    or 'max-age=3600' not in headers.get('cache-control', '') \
                    or 'public' not in headers.get('cache-control', '') \
                    or not headers.get('content-disposition', '').startswith('inline'):
                raise AssertionError('Public product media bytes or headers differ')
            checks.append('approved off-sale product media bytes and public headers')

            for product_id, media_id in ((pending, cover), (approved, wrong_owner),
                    (approved, wrong_purpose), (approved, cover + 99)):
                error, _ = request(
                    f'{gateway}/v1/voucher-products/{product_id}/media/{media_id}/content', 404)
                if error.get('code') != 'VOUCHER_MEDIA_NOT_FOUND':
                    raise AssertionError('Hidden product media error differs')
            invalid, _ = request(gateway + '/v1/voucher-products/x/media/9/content', 400)
            if invalid.get('code') != 'INVALID_ID':
                raise AssertionError('Invalid product media ID code differs')
            checks.append('review, ownership, purpose, missing and invalid ID rules')

            path = CONTENT.format(approved, cover)
            direct, direct_headers = request(internal + path, 200,
                signed_headers(private_key, 'product-media-v1', 'roamly-product', path))
            if direct != BYTES or direct_headers.get('content-type') != 'image/png':
                raise AssertionError('Signed platform product media content differs')
            denied, _ = request(internal + path, 403,
                signed_headers(wrong_key, 'content-post-media-v2', 'roamly-content', path))
            if denied.get('code') != 'SERVICE_SCOPE_DENIED':
                raise AssertionError('Cross-scope platform media request was not denied')
            request(gateway + path, 404)
            checks.extend(['dedicated signed platform read', 'cross-scope denial',
                           'Gateway internal path isolation'])

            product_openapi, _ = request(f'http://127.0.0.1:{product_port}/v3/api-docs', 200)
            platform_openapi, _ = request(internal + '/v3/api-docs', 200)
            operation = product_openapi['paths']['/v1/voucher-products/{productId}/media/{mediaId}/content']['get']
            if operation['operationId'] != 'getVoucherProductMediaContent' or operation.get('security') != [] \
                    or not {'200', '400', '404', '500', '503'} <= set(operation['responses']):
                raise AssertionError('Product media OpenAPI differs')
            for status in ('400', '404', '500', '503'):
                schema = operation['responses'][status]['content']['application/json']['schema']
                if schema.get('$ref') != '#/components/schemas/ErrorResult':
                    raise AssertionError('Product media error schema differs')
            internal_operation = platform_openapi['paths'][
                '/internal/v1/business-media/voucher-products/{productId}/media/{mediaId}/content']['get']
            if internal_operation['operationId'] != 'InternalMediaController_productContent':
                raise AssertionError('Platform product media OpenAPI differs')
            checks.append('deployed product and platform OpenAPI')

            capture(ssh, 'docker pause roamly-cloud-platform-1')
            try:
                unavailable, _ = request(gateway + public_path, 503, timeout=30)
                if unavailable.get('code') != 'PRODUCT_MEDIA_SERVICE_UNAVAILABLE':
                    raise AssertionError('Platform outage did not fail closed')
            finally:
                capture(ssh, 'docker unpause roamly-cloud-platform-1')
            time.sleep(2)
            request(gateway + public_path, 200)
            checks.append('platform outage fail-closed and recovery')

            capture(ssh, 'docker pause roamly-cloud-seaweedfs-1')
            try:
                unavailable, _ = request(gateway + public_path, 503, timeout=30)
                if unavailable.get('code') != 'OBJECT_STORAGE_UNAVAILABLE':
                    raise AssertionError('Object storage outage code differs')
            finally:
                capture(ssh, 'docker unpause roamly-cloud-seaweedfs-1')
            time.sleep(2)
            request(gateway + public_path, 200)
            checks.append('object storage outage and recovery')
            openapi = product_openapi
        finally:
            try:
                object_command(ssh, storage, object_key, 'delete')
            finally:
                with platform.cursor() as cursor:
                    cursor.execute('DELETE FROM business_media_asset WHERE id IN %s',
                                   ((cover, wrong_owner, wrong_purpose),))
                with product.cursor() as cursor:
                    cursor.execute('DELETE FROM voucher_product WHERE id IN %s', ((approved, pending),))
                product.close()
                platform.close()
    checks.append('product, platform and S3 fixtures cleaned')
    return {'checks': checks, 'openapi': openapi, 'platformOpenapi': platform_openapi}
