"""Deploy only public shop merchant/product images and verify real VM parity.

No existing secret environment or data volume is replaced. Run only after the
scoped sources and this script have been committed; failures restore the two
previous verified images and all fixture writes are owned by this invocation.
"""
from datetime import datetime, timezone
import hashlib
import json
import math
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import urllib.error
import urllib.parse
import urllib.request

import pymysql
import yaml

from artifact_integrity import require_embedded_dependencies
from deploy_trade_redemption_confirmation import (actual_openapi, append_env,
                                                  capture, target,
                                                  wait_for_discovery)
from remote import HOST, REMOTE_ROOT, connect, execute
from service_identity_keys import generate
from verify_finance_refund_query import verify_refs
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
SERVICES = ('merchant', 'product')
CONTAINER = {name: f'roamly-cloud-{name}-1' for name in SERVICES}
JARS = {name: ROOT / f'roamly-{name}/target/roamly-{name}-1.0.0-SNAPSHOT.jar'
        for name in SERVICES}
INTERNAL_PATH = '/internal/v1/products/{productId}/applicable-shops'
PUBLIC_PATHS = ('/v1/shops', '/v1/shops/{shopId}')
SCOPE = 'product.shop-applicability.read'
KEY_ID = 'merchant-product-applicability-v1'
SOURCES = ['roamly-api', 'roamly-clients', 'roamly-infrastructure',
           'roamly-merchant', 'roamly-product', 'pom.xml',
           'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java',
           'deploy/public-shops.env.example', 'scripts/deploy_public_shops.py',
           'scripts/deploy_trade_redemption_confirmation.py',
           'scripts/verify_finance_refund_query.py', 'scripts/verify_nacos.py',
           'scripts/artifact_integrity.py', 'scripts/service_identity_keys.py',
           'scripts/remote.py', 'scripts/vm_tunnel.py']


def ensure_identity(ssh):
    """Append independent immutable caller/receiver files; never rewrite old env."""
    directory = REMOTE_ROOT + '/public-shops'
    with ssh.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)
        if sftp.stat(directory).st_mode & 0o077:
            raise RuntimeError('Public shop identity directory requires mode 700')

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing public shop identity differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Public shop identity file requires mode 600')

        credentials_path = directory + '/credentials-v1.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate('roamly-merchant', KEY_ID, [SCOPE])
            credentials = {'privateKey': private, 'trustedKeys': json.loads(trust)}
            immutable(credentials_path, json.dumps(credentials, separators=(',', ':')))
        trusted = credentials.get('trustedKeys', {})
        entry = trusted.get(KEY_ID, {})
        if set(trusted) != {KEY_ID} or entry.get('caller') != 'roamly-merchant' \
                or entry.get('scopes') != [SCOPE]:
            raise RuntimeError('Public shop identity caller or scope differs')
        from cryptography.hazmat.primitives.serialization import (
            Encoding, PublicFormat, load_der_private_key)
        import base64
        key = load_der_private_key(base64.b64decode(credentials['privateKey']), None)
        if base64.b64encode(key.public_key().public_bytes(
                Encoding.DER, PublicFormat.SubjectPublicKeyInfo)).decode() != entry['publicKey']:
            raise RuntimeError('Public shop private/public key pair differs')
        caller_content = ('RAY_INTERNAL_PRODUCT_SHOP_APPLICABILITY_CALLER=roamly-merchant\n'
                          'RAY_INTERNAL_PRODUCT_SHOP_APPLICABILITY_KEY_ID=' + KEY_ID + '\n'
                          'RAY_INTERNAL_PRODUCT_SHOP_APPLICABILITY_PRIVATE_KEY='
                          + credentials['privateKey'] + '\n')
        receiver_content = ('RAY_INTERNAL_PRODUCT_SHOP_APPLICABILITY_TRUSTED_KEYS='
                            + json.dumps(trusted, sort_keys=True, separators=(',', ':')) + '\n')
        paths = []
        for label, content in (('merchant', caller_content), ('product', receiver_content)):
            path = directory + '/' + label + '-' + hashlib.sha256(content.encode()).hexdigest()[:16] + '.env'
            immutable(path, content)
            paths.append(path)
        if sftp.stat(credentials_path).st_mode & 0o077:
            raise RuntimeError('Public shop credentials require mode 600')
    return *paths, credentials_path


def request(path, expected=200, bearer=False):
    """Exercise only Gateway; failures expose status/code, never payloads or tokens."""
    headers = {'Accept': 'application/json'}
    if bearer:
        headers['Authorization'] = 'Bearer invalid-public-shop-token'
    call = urllib.request.Request(f'http://{HOST}:18080/api{path}', headers=headers)
    try:
        response = urllib.request.urlopen(call, timeout=25)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        value = json.loads(raw) if raw else None
        if response.status != expected:
            code = value.get('code') if isinstance(value, dict) else None
            raise AssertionError(f'Public shop request expected {expected}, got {response.status} ({code})')
        return value


def listing(city, **parameters):
    return '/v1/shops?' + urllib.parse.urlencode({'cityCode': city, **parameters})


def expect_ids(value, expected, total=None):
    data = value['data']
    if [item['id'] for item in data['items']] != [str(item) for item in expected] \
            or data['total'] != (len(expected) if total is None else total):
        raise AssertionError('Public shop filtered order or total differs')
    return data


def expect_error(path, status, code):
    value = request(path, status)
    if value.get('code') != code:
        raise AssertionError('Public shop error code differs: expected ' + code)


def read_core(ssh):
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        return dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                    if '=' in line and not line.startswith('#'))


def direct_docs(ssh, name):
    with forward(ssh, container_ip(ssh, CONTAINER[name]), 8080) as port:
        for path, expected in (('/doc.html', 200), ('/swagger-ui.html', 404)):
            try:
                response = urllib.request.urlopen(f'http://127.0.0.1:{port}{path}', timeout=20)
            except urllib.error.HTTPError as error:
                response = error
            with response:
                response.read()
                if response.status != expected:
                    raise AssertionError(name + ' documentation exposure differs')


def verify(ssh, release):
    """Use service-owned accounts and isolated fixtures; cleanup is unconditional."""
    core = read_core(ssh)
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    base = 9_007_199_254_740_993 + int(suffix) * 100
    city, other_city, disabled_city = 'PS' + suffix, 'PX' + suffix, 'PZ' + suffix
    district = 'PD' + suffix
    types = (base + 20, base + 21)
    shops = tuple(base + index for index in range(1, 7))
    products = tuple(base + index for index in (70, 71, 72))
    missing_product = base + 73
    prefix = '公开门店' + suffix
    checks, migrations, documents = [], {}, {}
    created = {table: [] for table in ('city', 'district', 'shop_type', 'shop', 'voucher_product')}
    stopped = False
    fixture_zero = False
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        databases = {}
        try:
            for name in SERVICES:
                databases[name] = pymysql.connect(host='127.0.0.1', port=port,
                    user='roamly_' + name, password=core[name.upper() + '_DB_PASSWORD'],
                    database='roamly_' + name, autocommit=True)
            merchant, product = databases['merchant'], databases['product']
            for name, database in databases.items():
                with database.cursor() as cursor:
                    cursor.execute('SELECT version,success FROM flyway_schema_history ORDER BY installed_rank')
                    migrations[name] = [(str(version), bool(ok)) for version, ok in cursor.fetchall()]
                    if not migrations[name] or not all(ok for _, ok in migrations[name]):
                        raise AssertionError(name + ' Flyway history invalid')
                    other = 'product.voucher_product' if name == 'merchant' else 'merchant.shop'
                    try:
                        cursor.execute('SELECT id FROM roamly_' + other + ' LIMIT 1')
                        raise AssertionError(name + ' account unexpectedly reads another service database')
                    except pymysql.MySQLError as error:
                        if error.args[0] != 1142:
                            raise AssertionError('Cross-database denial must be MySQL 1142') from None
            checks.append('merchant/product service accounts deny cross-database SELECT with MySQL 1142')

            with merchant.cursor() as cursor:
                for code, label, status in ((city, prefix + '城市', 1), (other_city, prefix + '隔离城市', 1),
                                             (disabled_city, prefix + '停用城市', 0)):
                    cursor.execute('INSERT INTO city(code,name,status,sort) VALUES(%s,%s,%s,0)', (code, label, status))
                    created['city'].append(code)
                cursor.execute('INSERT INTO district(code,city_code,name,center_longitude,center_latitude,service_radius_km,status,sort) '
                               'VALUES(%s,%s,%s,165,5,100,1,0)', (district, city, prefix + '区县'))
                created['district'].append(district)
                for type_id, parent, label in ((types[0], None, '验收主类' + suffix), (types[1], types[0], '验收子类' + suffix)):
                    cursor.execute('INSERT INTO shop_type(id,parent_id,name,sort) VALUES(%s,%s,%s,0)', (type_id, parent, label))
                    created['shop_type'].append(type_id)
                for index, shop_id in enumerate(shops):
                    state = 'CLOSED' if index == 4 else 'ACTIVE'
                    target_city = other_city if index == 5 else city
                    sold, comments, score = ((40, 3, 40), (40, 7, 49), (10, 15, 49),
                                             (1, 1, 30), (999, 999, 50), (999, 999, 50))[index]
                    cursor.execute('''INSERT INTO shop(id,name,type_id,city_code,district_code,images,area,address,x,y,
                        avg_price,sold,comments,score,open_hours,status,source_application_id,business_hours_json,activated_at)
                        VALUES(%s,%s,%s,%s,%s,' a.png,b.png ','验收商圈','验收地址',%s,5,88,%s,%s,%s,
                        '09:00-21:00',%s,%s,'[]',IF(%s='ACTIVE',CURRENT_TIMESTAMP,NULL))''',
                        (shop_id, prefix + chr(65 + index), types[1] if index == 3 else types[0], target_city,
                         district if index < 5 else None, 165 + (index + 1) / 100,
                         sold, comments, score, state, base + 30 + index, state))
                    created['shop'].append(shop_id)
            with product.cursor() as cursor:
                for product_id, shop_id, state, sale in ((products[0], shops[0], 'DRAFT', None),
                        (products[1], shops[1], 'REJECTED', 'OFF_SALE'),
                        (products[2], shops[5], 'APPROVED', 'SOLD_OUT')):
                    cursor.execute('''INSERT INTO voucher_product(id,shop_id,product_type,title,detail_media_ids_json,
                        usage_rules_json,excluded_dates_json,total_stock,available_stock,sold_count,purchase_limit,
                        review_status,sale_status,version) VALUES(%s,%s,'CASH',%s,'[]','[]','[]',0,0,0,1,%s,%s,0)''',
                        (product_id, shop_id, prefix, state, sale))
                    created['voucher_product'].append(product_id)

            a, b, c, d = shops[:4]
            popular = expect_ids(request(listing(city)), [b, a, c, d])
            expect_ids(request(listing(city), bearer=True), [b, a, c, d])
            if popular['page'] != 1 or popular['size'] != 10:
                raise AssertionError('Default page/size differs')
            expect_ids(request(listing(city, page=2, size=2)), [c, d], 4)
            expect_ids(request(listing(city, page=2147483647, size=100)), [], 4)
            expect_ids(request(listing(city, sort='SCORE')), [b, c, a, d])
            expect_ids(request(listing(city, sort='DISTANCE', longitude=165, latitude=5)), [a, b, c, d])
            expect_ids(request(listing(other_city)), [shops[5]])
            expect_ids(request(listing(other_city, longitude=165, latitude=5)), [b, a, c, d])
            expect_ids(request(listing(city, typeId=str(types[0]))), [b, a, c])
            expect_ids(request(listing(city, typeId=str(types[1]))), [d])
            expect_ids(request(listing(city, keyword=' ' + prefix + 'A ')), [a])
            expect_ids(request(listing(city, keyword='%_')), [b, a, c, d])
            expect_ids(request(listing(city, keyword='not-found-' + suffix)), [])
            expect_ids(request(listing(city, productId=str(products[0]))), [a])
            expect_ids(request(listing(city, productId=str(products[1]))), [b])
            expect_ids(request(listing(city, productId=str(products[2]))), [])
            expect_ids(request(listing(city, productId=str(missing_product))), [])
            expect_ids(request(listing(city, productId=' ')), [b, a, c, d])
            expect_ids(request(listing(city, longitude='', latitude='')), [b, a, c, d])
            checks.append('Gateway city/type/LIKE/three stable sorts/full product applicability/count/page/large-page parity')
            checks.append('complete location overrides supplied city; blank product and empty coordinate pair preserve defaults')

            detail = request('/v1/shops/' + str(a))['data']
            invalid_bearer = request('/v1/shops/' + str(a), bearer=True)['data']
            empty_coordinates = request('/v1/shops/' + str(a) + '?longitude=&latitude=')['data']
            if detail != invalid_bearer or detail != empty_coordinates or detail.get('distance') is not None:
                raise AssertionError('Anonymous/invalid Bearer/no/empty coordinate detail differs')
            allowed = {'id', 'name', 'typeId', 'images', 'area', 'address', 'longitude', 'latitude',
                       'avgPrice', 'sold', 'comments', 'score', 'openHours', 'distance'}
            if set(detail) - allowed or not isinstance(detail['id'], str) \
                    or not isinstance(detail['typeId'], str) or detail['images'] != ' a.png,b.png ' \
                    or detail['avgPrice'] != 88:
                raise AssertionError('Public shop fields, ID serialization or amount unit differs')
            located = request('/v1/shops/' + str(a) + '?longitude=165&latitude=5')['data']
            lat, lon = math.radians(0), math.radians(.01)
            haversine = math.sin(lat / 2)**2 + math.cos(math.radians(5))**2 * math.sin(lon / 2)**2
            expected_distance = 6_371_000 * 2 * math.atan2(math.sqrt(haversine), math.sqrt(1 - haversine))
            if not math.isclose(located['distance'], expected_distance, abs_tol=.0001):
                raise AssertionError('Detail Haversine radius differs')
            distances = request(listing(city, sort='DISTANCE', longitude=165, latitude=5))['data']['items']
            with merchant.cursor() as cursor:
                cursor.execute('SELECT id,ST_Distance_Sphere(POINT(x,y),POINT(165,5)) AS distance '
                               "FROM shop WHERE city_code=%s AND status='ACTIVE' ORDER BY distance,id", (city,))
                expected = cursor.fetchall()
            if len(expected) != len(distances) or any(str(row[0]) != item['id'] or not math.isclose(
                    float(row[1]), item['distance'], abs_tol=.0001) for row, item in zip(expected, distances)):
                raise AssertionError('Real MySQL ST_Distance_Sphere list distance differs')
            checks.append('public 14-field contract, string IDs, unchanged image strings/yuan and original two distance algorithms')

            for path, status, code in (
                    ('/v1/shops/not-a-number', 400, 'INVALID_ID'),
                    ('/v1/shops/' + str(shops[4]), 404, 'SHOP_NOT_FOUND'),
                    ('/v1/shops/9223372036854775807', 404, 'SHOP_NOT_FOUND'),
                    ('/v1/shops/' + str(a) + '?longitude=165', 400, 'INCOMPLETE_COORDINATES'),
                    ('/v1/shops/' + str(a) + '?longitude=181&latitude=5', 400, 'INVALID_COORDINATES'),
                    (listing(disabled_city), 404, 'CITY_NOT_FOUND'),
                    (listing('PN' + suffix), 404, 'CITY_NOT_FOUND'),
                    (listing(city, sort='DISTANCE'), 400, 'DISTANCE_REQUIRES_COORDINATES'),
                    (listing(city, longitude=165), 400, 'INCOMPLETE_COORDINATES'),
                    (listing(city, longitude=165, latitude=''), 400, 'INCOMPLETE_COORDINATES'),
                    (listing(city, typeId=''), 400, 'INVALID_ID'),
                    (listing(city, productId='invalid'), 400, 'INVALID_ID'),
                    (listing(city, sort='popular'), 400, 'INVALID_PARAMETER'),
                    (listing(city, page=0), 400, 'VALIDATION_FAILED'),
                    (listing(city, size=101), 400, 'VALIDATION_FAILED')):
                expect_error(path, status, code)
            checks.append('Gateway hidden shops, missing/disabled cities, invalid IDs/coordinates/sort/page/size errors')

            for name in SERVICES:
                documents[name] = actual_openapi(ssh, name)
                verify_refs(documents[name])
                direct_docs(ssh, name)
            merchant_paths = documents['merchant']['paths']
            for path, operation_id in zip(PUBLIC_PATHS, ('ShopController_list', 'ShopController_get')):
                operation = merchant_paths[path]['get']
                if operation['operationId'] != operation_id or operation.get('security') not in (None, []) \
                        or not {'200', '400', '404', '500', '503'} <= set(operation['responses']):
                    raise AssertionError('Actual public shop OpenAPI operation differs')
            schema = documents['merchant']['components']['schemas']['ShopVO']['properties']
            if set(schema) != allowed or schema['id'].get('type') != 'string' \
                    or schema['typeId'].get('type') != 'string':
                raise AssertionError('Actual ShopVO OpenAPI fields differ')
            internal = documents['product']['paths'][INTERNAL_PATH]['get']
            if internal['operationId'] != 'getProductApplicableShops' \
                    or internal.get('security') != [{'ServiceIdentity': []}]:
                raise AssertionError('Actual product applicability OpenAPI differs')
            request('/internal/v1/products/' + str(products[0]) + '/applicable-shops', 404)
            with forward(ssh, container_ip(ssh, CONTAINER['product']), 8080) as service_port:
                try:
                    urllib.request.urlopen(f'http://127.0.0.1:{service_port}/internal/v1/products/{products[0]}/applicable-shops', timeout=15)
                    raise AssertionError('Unsigned internal product request unexpectedly succeeded')
                except urllib.error.HTTPError as error:
                    if error.code != 401:
                        raise AssertionError('Unsigned product authority must return 401') from None
            checks.append('actual merchant/product OpenAPI references, public/internal security, Knife4j and Gateway internal denial')

            if execute(ssh, 'docker stop --time 20 ' + CONTAINER['product']):
                raise RuntimeError('Could not stop product for bounded outage test')
            stopped = True
            expect_error(listing(city, productId=str(products[0])), 503, 'PRODUCT_AUTHORITY_UNAVAILABLE')
            expect_ids(request(listing(city)), [b, a, c, d])
            expect_ids(request(listing(city, keyword='not-found-' + suffix, productId=str(products[0]))), [])
            request('/v1/shops/' + str(a))
            target(ssh, release, 'product')
            stopped = False
            wait_for_discovery(ssh, SERVICES)
            expect_ids(request(listing(city, productId=str(products[0]))), [a])
            checks.append('stopped product fails filtered read with 503; detail/unfiltered/empty candidates stay available; recovery succeeds')
            for name, database in databases.items():
                with database.cursor() as cursor:
                    cursor.execute('SELECT version,success FROM flyway_schema_history ORDER BY installed_rank')
                    if [(str(version), bool(ok)) for version, ok in cursor.fetchall()] != migrations[name]:
                        raise AssertionError('Read-only batch changed Flyway history')
        finally:
            try:
                if stopped:
                    target(ssh, release, 'product')
            finally:
                cleanup_errors = []
                try:
                    if 'product' in databases:
                        try:
                            with databases['product'].cursor() as cursor:
                                if created['voucher_product']:
                                    values = tuple(created['voucher_product'])
                                    cursor.execute('DELETE FROM voucher_product WHERE id IN %s', (values,))
                                    cursor.execute('SELECT COUNT(*) FROM voucher_product WHERE id IN %s', (values,))
                                    if cursor.fetchone()[0]:
                                        raise AssertionError('Product fixture cleanup did not reach zero')
                        except Exception:
                            cleanup_errors.append('product.voucher_product')
                    if 'merchant' in databases:
                        with databases['merchant'].cursor() as cursor:
                            for table, column in (('shop', 'id'), ('shop_type', 'id'), ('district', 'code'), ('city', 'code')):
                                if not created[table]:
                                    continue
                                values = tuple(created[table])
                                try:
                                    cursor.execute(f'DELETE FROM {table} WHERE {column} IN %s', (values,))
                                    cursor.execute(f'SELECT COUNT(*) FROM {table} WHERE {column} IN %s', (values,))
                                    if cursor.fetchone()[0]:
                                        raise AssertionError('Merchant fixture cleanup did not reach zero')
                                except Exception:
                                    cleanup_errors.append('merchant.' + table)
                    fixture_zero = not cleanup_errors
                finally:
                    for database in databases.values():
                        database.close()
                if cleanup_errors:
                    raise RuntimeError('Public shop fixture cleanup failed: ' + ','.join(cleanup_errors))
    checks.append('all six shops, three products, two types, one district and three cities cleaned to zero')
    return {'checks': checks, 'openApi': documents, 'flywayHistory': migrations,
            'fixtureRowsCreated': {'shop': 6, 'voucher_product': 3, 'shop_type': 2, 'district': 1, 'city': 3},
            'fixturesRemaining': 0 if fixture_zero else None}


def application_snapshot(ssh):
    lines = capture(ssh, "docker ps -a --filter name=roamly-cloud- --format '{{.Names}}|{{.ID}}|{{.Image}}'")
    return {fields[0]: {'containerId': fields[1], 'image': fields[2]}
            for line in lines.splitlines() if len(fields := line.split('|')) == 3
            and fields[0] not in CONTAINER.values()}


def isolation(ssh, images, untouched):
    for name in SERVICES:
        state = json.loads(capture(ssh, 'docker inspect ' + CONTAINER[name]))[0]
        if state['Image'] != images[name] or state['State'].get('Health', {}).get('Status') != 'healthy' \
                or not state['HostConfig']['ReadonlyRootfs'] or state['HostConfig']['PortBindings']:
            raise AssertionError(name + ' current image, health or container isolation differs')
        logs = capture(ssh, f'docker logs --since 30m --tail 1600 {CONTAINER[name]} 2>&1')
        if re.search(r'\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
            raise AssertionError(name + ' bounded log security check failed')
    published = [line for line in capture(ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                 if '0.0.0.0:' in line or '[::]:' in line or '127.0.0.1:' in line]
    if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') \
            or not re.search(r':18080->', published[0]):
        raise AssertionError('Only Gateway port 18080 may be published')
    if application_snapshot(ssh) != untouched:
        raise AssertionError('An unrelated application or infrastructure container changed')


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if not re.fullmatch(r'[a-f0-9]{40}', sha):
        raise SystemExit('Invalid Git revision')
    if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES], cwd=ROOT, text=True).strip():
        raise SystemExit('Commit public shop sources and deployment tooling before deployment')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-merchant,roamly-product', '-am',
                    'package', '-DskipTests'], cwd=ROOT, check=True)
    shared = [ROOT / f'{module}/target/{module}-1.0.0-SNAPSHOT.jar'
              for module in ('roamly-api', 'roamly-infrastructure', 'roamly-clients')]
    for jar in JARS.values():
        require_embedded_dependencies(jar, shared)
    subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                    str(ROOT / 'deploy/Healthcheck.java')], check=True)

    with connect() as ssh:
        evidence, composes = {}, {}
        with ssh.open_sftp() as sftp:
            for name in (*SERVICES, 'gateway'):
                with sftp.open(f'{REMOTE_ROOT}/{name}-verified.json') as stream:
                    evidence[name] = json.loads(stream.read())
                if name in SERVICES:
                    with sftp.open(evidence[name]['release'] + '/compose.yaml') as stream:
                        composes[name] = yaml.safe_load(stream.read())
        previous = {name: evidence[name]['release'] for name in SERVICES}
        untouched = application_snapshot(ssh)
        caller, receiver, credential_path = ensure_identity(ssh)
        compose = composes['merchant']
        compose['services']['merchant'] = composes['merchant']['services']['merchant']
        compose['services']['product'] = composes['product']['services']['product']
        release = f'{REMOTE_ROOT}/releases/{sha}/public-shops'
        with ssh.open_sftp() as sftp:
            for directory in (f'{REMOTE_ROOT}/releases/{sha}', release,
                              *(release + '/' + name for name in SERVICES)):
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            for name in SERVICES:
                directory = release + '/' + name
                sftp.put(str(JARS[name]), directory + '/application.jar')
                sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), directory + '/Dockerfile')
                sftp.put(str(ROOT / '.runtime/Healthcheck.class'), directory + '/Healthcheck.class')
        base_image = evidence['gateway']['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base_image):
            raise RuntimeError('Invalid immutable Java runtime image')
        images = {}
        for name in SERVICES:
            if execute(ssh, f'cd {release}/{name} && docker build --build-arg JAVA_RUNTIME_IMAGE={base_image} '
                       f'--label org.opencontainers.image.revision={sha} -t roamly-{name}:{sha} .'):
                raise RuntimeError(name + ' image build failed')
            images[name] = capture(ssh, f"docker image inspect roamly-{name}:{sha} --format '{{{{.Id}}}}'")
            if not re.fullmatch(r'sha256:[a-f0-9]{64}', images[name]):
                raise RuntimeError('Invalid immutable application image')
            compose['services'][name]['image'] = images[name]
            compose['services'][name]['pull_policy'] = 'never'
        append_env(compose['services']['merchant'], caller)
        append_env(compose['services']['product'], receiver)
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))
        command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
        try:
            if execute(ssh, command + ' config --quiet && ' + command
                       + ' up -d --no-deps --wait --wait-timeout 240 product merchant'):
                raise RuntimeError('Public shop deployment failed readiness')
            wait_for_discovery(ssh, SERVICES)
            result = verify(ssh, release)
            for name in reversed(SERVICES):
                target(ssh, previous[name], name)
            wait_for_discovery(ssh, SERVICES)
            if any('get' in actual_openapi(ssh, 'merchant')['paths'].get(path, {}) for path in PUBLIC_PATHS) \
                    or INTERNAL_PATH in actual_openapi(ssh, 'product')['paths']:
                raise AssertionError('Previous images unexpectedly expose new public shop routes')
            request('/v1/shops', 404)
            request('/v1/shops/not-a-number', 404)
            for name in SERVICES:
                target(ssh, release, name)
            wait_for_discovery(ssh, SERVICES)
            restored = {name: actual_openapi(ssh, name) for name in SERVICES}
            if any('get' not in restored['merchant']['paths'].get(path, {}) for path in PUBLIC_PATHS) \
                    or INTERNAL_PATH not in restored['product']['paths']:
                raise AssertionError('Current public shop routes were not restored')
            expect_error('/v1/shops/not-a-number', 400, 'INVALID_ID')
            expect_error('/v1/shops', 400, 'INVALID_PARAMETER')
            isolation(ssh, images, untouched)
        except Exception as original:
            failed = []
            for name in SERVICES:
                try:
                    target(ssh, previous[name], name)
                except Exception:
                    failed.append(name)
            if failed:
                raise RuntimeError('Public shop verification failed; previous-image restore also failed: '
                                   + ','.join(failed)) from original
            raise

        now = datetime.now(timezone.utc).isoformat()
        checks = [*result['checks'], 'old-image endpoint absence and current-image restore verified',
                  'healthy read-only roots, bounded logs, only Gateway 18080 and untouched container IDs verified']
        delivery = {'gitSha': sha, 'verifiedAt': now, 'allPassed': True, 'checks': checks,
                    'imageIds': images, 'release': release, 'previousReleases': previous,
                    'credentialPath': credential_path, 'identityKeyId': KEY_ID, 'identityScopes': [SCOPE],
                    'credentialsExposed': False, 'publishedPorts': [18080],
                    'untouchedContainers': untouched, 'rollbackVerified': True,
                    'publicShopListVerified': True, 'publicShopDetailVerified': True,
                    'productApplicabilityVerified': True, 'dependencyOutageVerified': True,
                    'deployedOpenApiVerified': True, 'databaseMigrationsChanged': False,
                    'flywayHistory': result['flywayHistory'], 'fixtureRowsCreated': result['fixtureRowsCreated'],
                    'fixturesRemaining': result['fixturesRemaining'], 'openApi': restored,
                    'notVerified': ['discovery projections', 'full stage-21 parity', 'process kill', 'power loss', 'TLS']}
        with ssh.open_sftp() as sftp:
            for name in SERVICES:
                current = {**evidence[name], 'gitSha': sha, 'imageId': images[name], 'release': release,
                           'verifiedAt': now, 'latestVerificationEvidence': 'docs/verification/public-shops.json',
                           'deployedOpenApiVerified': True, 'rollbackVerified': True}
                if name == 'merchant':
                    current.update(publicShopListImplemented=True, publicShopListVerified=True,
                                   publicShopDetailImplemented=True, publicShopDetailVerified=True)
                else:
                    current.update(productShopApplicabilityImplemented=True,
                                   productShopApplicabilityVerified=True)
                with sftp.open(f'{REMOTE_ROOT}/{name}-verified.json', 'w') as stream:
                    stream.write(json.dumps(current, ensure_ascii=False, indent=2))
        (ROOT / 'docs/verification/public-shops.json').write_text(
            json.dumps(delivery, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        for name, document in restored.items():
            (ROOT / f'docs/openapi/{name}-deployed.json').write_text(
                json.dumps(document, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        print(json.dumps({'gitSha': sha, 'checks': len(checks), 'imageIds': images,
                          'fixturesRemaining': 0, 'allPassed': True}, indent=2))


if __name__ == '__main__':
    main()
