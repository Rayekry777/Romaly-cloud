"""Verify content's least-privilege shop summary against the private merchant service."""
import base64
import hashlib
import json
import secrets
import time
import urllib.error
import urllib.request
import uuid

from cryptography.hazmat.primitives import serialization
import pymysql

from remote import HOST, REMOTE_ROOT
from service_request_trace import signed_trace_context
from vm_tunnel import container_ip, forward


TRACE = '00-52345678901234567890123456789012-5234567890123456-01'


def _encoded(value):
    raw = ('' if value is None else str(value)).encode()
    return base64.urlsafe_b64encode(raw).decode().rstrip('=')


def _token(private_key, key_id, caller, request_id, path):
    prefix = f'v1.{key_id}.{int(time.time())}.{uuid.uuid4()}'
    fields = ['roamly-service-request-v1', prefix, 'roamly-merchant', caller, 'GET', path,
              None, request_id, signed_trace_context(TRACE), None, None, None,
              hashlib.sha256(b'').hexdigest()]
    signature = private_key.sign('.'.join(_encoded(value) for value in fields).encode())
    return prefix + '.' + base64.urlsafe_b64encode(signature).decode().rstrip('=')


def _credentials(sftp, path):
    with sftp.open(path) as stream:
        value = json.loads(stream.read())
    key_ids = list(value.get('trustedKeys', {}))
    if len(key_ids) != 1:
        raise RuntimeError('Content shop credential must contain exactly one key')
    return (serialization.load_der_private_key(base64.b64decode(value['privateKey']), password=None),
            key_ids[0])


def _send(base, shop_id, private_key=None, key_id=None, caller=None, expected=200,
          operation='content-summary'):
    path = f'/internal/v1/shops/{shop_id}/{operation}'
    headers = {}
    if private_key:
        request_id = str(uuid.uuid4())
        headers = {
            'X-Roamly-Caller': caller,
            'X-Roamly-Request-Id': request_id,
            'traceparent': TRACE,
            'X-Roamly-Service-Token': _token(private_key, key_id, caller, request_id, path),
        }
    try:
        response = urllib.request.urlopen(
            urllib.request.Request(base + path, headers=headers, method='GET'), timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        if response.status != expected:
            raise AssertionError(f'Shop content query expected {expected}, got {response.status}')
        return json.loads(raw) if raw else None


def _send_city(base, city_code, private_key=None, key_id=None, caller=None, expected=200):
    path = f'/internal/v1/cities/{city_code}/content-availability'
    headers = {}
    if private_key:
        request_id = str(uuid.uuid4())
        headers = {
            'X-Roamly-Caller': caller,
            'X-Roamly-Request-Id': request_id,
            'traceparent': TRACE,
            'X-Roamly-Service-Token': _token(private_key, key_id, caller, request_id, path),
        }
    try:
        response = urllib.request.urlopen(
            urllib.request.Request(base + path, headers=headers, method='GET'), timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        if response.status != expected:
            raise AssertionError(f'City content query expected {expected}, got {response.status}')
        return json.loads(raw) if raw else None


def verify_shop_content(ssh, credentials_path, other_credentials_path):
    with ssh.open_sftp() as sftp:
        content_key, content_key_id = _credentials(sftp, credentials_path)
        platform_key, platform_key_id = _credentials(sftp, other_credentials_path)
        with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
            environment = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    suffix = secrets.randbelow(10**8)
    source_id = 770000000000000000 + suffix
    shop_id = None
    with forward(ssh, container_ip(ssh, 'roamly-cloud-merchant-1'), 8080) as merchant_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            pymysql.connect(host='127.0.0.1', port=mysql_port, user='roamly_merchant',
                password=environment['MERCHANT_DB_PASSWORD'], database='roamly_merchant',
                charset='utf8mb4', autocommit=True) as database:
        base = f'http://127.0.0.1:{merchant_port}'
        try:
            with database.cursor() as cursor:
                cursor.execute("""
                    INSERT INTO shop(name,type_id,city_code,images,address,x,y,sold,comments,score,
                                     status,source_application_id,business_hours_json,version)
                    VALUES('动态摘要停用门店',1,'330100','  /media/shop/a.png ,/media/shop/b.png',
                           '西湖区一号',120.1,30.2,0,0,49,'CLOSED',%s,
                           JSON_OBJECT('MONDAY',JSON_ARRAY()),0)
                    """, (source_id,))
                shop_id = cursor.lastrowid
            result = _send(base, shop_id, content_key, content_key_id, 'roamly-content', 200)
            expected = {'id': str(shop_id), 'name': '动态摘要停用门店', 'typeId': '1',
                        'cover': '/media/shop/a.png', 'address': '西湖区一号', 'score': 49}
            if result != expected:
                raise AssertionError('Shop content summary differs from monolith')
            missing = _send(base, shop_id + 900000000, content_key,
                            content_key_id, 'roamly-content', 404)
            if missing.get('code') != 'SHOP_NOT_FOUND':
                raise AssertionError('Missing shop error differs')
            invalid = _send(base, '9999999999999999999', content_key,
                            content_key_id, 'roamly-content', 400)
            if invalid.get('code') != 'INVALID_ID':
                raise AssertionError('Overflow shop ID error differs')
            denied = _send(base, shop_id, platform_key,
                           platform_key_id, 'roamly-platform', 403)
            if denied.get('code') != 'SERVICE_SCOPE_DENIED':
                raise AssertionError('Cross-scope shop query was not denied')
            unsigned = _send(base, shop_id, expected=401)
            if unsigned.get('code') != 'INVALID_SERVICE_IDENTITY':
                raise AssertionError('Unsigned shop query was not denied')
            unavailable = _send(base, shop_id, content_key, content_key_id,
                                'roamly-content', 404, 'content-availability')
            if unavailable.get('code') != 'SHOP_NOT_FOUND':
                raise AssertionError('Inactive shop availability error differs')
            with database.cursor() as cursor:
                cursor.execute("UPDATE shop SET status='ACTIVE',activated_at=CURRENT_TIMESTAMP WHERE id=%s",
                               (shop_id,))
            available = _send(base, shop_id, content_key, content_key_id,
                              'roamly-content', 200, 'content-availability')
            if available != {'id': str(shop_id)}:
                raise AssertionError('Active shop availability snapshot differs')
            city = _send_city(base, '330100', content_key, content_key_id,
                              'roamly-content', 200)
            if city != {'code': '330100'}:
                raise AssertionError('Enabled city snapshot differs')
            missing_city = _send_city(base, '999999', content_key, content_key_id,
                                      'roamly-content', 404)
            if missing_city.get('code') != 'CITY_NOT_FOUND':
                raise AssertionError('Missing city error differs')
            city_denied = _send_city(base, '330100', platform_key, platform_key_id,
                                     'roamly-platform', 403)
            if city_denied.get('code') != 'SERVICE_SCOPE_DENIED':
                raise AssertionError('Cross-scope city query was not denied')
        finally:
            if shop_id:
                with database.cursor() as cursor:
                    cursor.execute('DELETE FROM shop WHERE id=%s AND source_application_id=%s',
                                   (shop_id, source_id))
        if shop_id:
            with database.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM shop WHERE id=%s', (shop_id,))
                if cursor.fetchone()[0] != 0:
                    raise AssertionError('Shop summary fixture was not cleaned')

    path = f'/internal/v1/shops/{shop_id}/content-summary'
    for internal_path in (path, f'/internal/v1/shops/{shop_id}/content-availability'):
        for url in (f'http://{HOST}:18080{internal_path}', f'http://{HOST}:18080/api{internal_path}'):
            try:
                response = urllib.request.urlopen(url, timeout=20)
            except urllib.error.HTTPError as error:
                response = error
            with response:
                response.read()
                if response.status != 404:
                    raise AssertionError('Gateway exposed internal shop content authority')
    city_path = '/internal/v1/cities/330100/content-availability'
    for url in (f'http://{HOST}:18080{city_path}', f'http://{HOST}:18080/api{city_path}'):
        try:
            response = urllib.request.urlopen(url, timeout=20)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            response.read()
            if response.status != 404:
                raise AssertionError('Gateway exposed internal city authority')
    return {'checks': [
        'dedicated content service identity',
        'closed shop remains readable',
        'active-only shop list availability authority',
        'minimum string-ID shop summary and first image rule',
        'missing shop and overflow ID errors',
        'unsigned request denied',
        'cross-scope caller denied',
        'Gateway internal route isolation',
        'enabled and missing city authority semantics',
        'dedicated city scope and Gateway isolation',
        'merchant fixture cleanup',
    ], 'temporaryCredentialsStored': False}
