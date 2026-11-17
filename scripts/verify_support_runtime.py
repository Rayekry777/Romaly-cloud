"""Verify the private support runtime, schema ownership and documentation surface."""
import json
import urllib.error
import urllib.parse
import urllib.request

import pymysql

from remote import HOST, REMOTE_ROOT
from verify_nacos import call as nacos_call
from vm_tunnel import container_ip, forward


BUSINESS_TABLES = {
    'customer_service_ticket', 'customer_service_message',
    'customer_service_attachment', 'customer_service_read_cursor',
    'customer_service_tag', 'customer_service_ticket_tag',
    'customer_service_transfer', 'customer_service_quick_reply'
}
INFRASTRUCTURE_TABLES = {
    'flyway_schema_history', 'undo_log', 'event_outbox',
    'event_consumption', 'command_deduplication'
}


def status(url, expected):
    try:
        response = urllib.request.urlopen(url, timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        if response.status != expected:
            raise AssertionError(f'Expected HTTP {expected}, got {response.status}')
        content_type = response.headers.get_content_type()
        if raw and (content_type == 'application/json' or content_type.endswith('+json')):
            return json.loads(raw)
        return raw or None


def verify(ssh):
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
            core = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                        if '=' in line)
        with sftp.open(REMOTE_ROOT + '/nacos/client.env') as stream:
            nacos = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                         if '=' in line)

    container = 'roamly-cloud-support-1'
    with forward(ssh, container_ip(ssh, container), 8080) as app_port, \
            forward(ssh, container_ip(ssh, container), 9090) as management_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port:
        base = f'http://127.0.0.1:{app_port}'
        health = status(
            f'http://127.0.0.1:{management_port}/actuator/health/readiness', 200)
        if health.get('status') != 'UP':
            raise AssertionError('Support readiness is not UP')
        document = status(base + '/v3/api-docs', 200)
        if document.get('info', {}).get('title') != 'Roamly support API':
            raise AssertionError('Support OpenAPI identity differs')
        schemes = document.get('components', {}).get('securitySchemes', {})
        if set(schemes) != {'BearerAuth', 'ServiceIdentity'}:
            raise AssertionError('Support security schemes differ')
        if document.get('paths'):
            raise AssertionError('Support baseline unexpectedly exposes business paths')
        status(base + '/doc.html', 200)
        discovery = status(base + '/v3/api-docs/swagger-config', 200)
        if discovery != {'urls': [{'name': 'support', 'url': '/v3/api-docs'}]}:
            raise AssertionError('Support Knife4j discovery differs')
        status(base + '/swagger-ui.html', 404)
        status(base + '/internal/v1/customer-service/tickets', 404)

        with pymysql.connect(host='127.0.0.1', port=mysql_port,
                user='roamly_support', password=core['SUPPORT_DB_PASSWORD'],
                database='roamly_support', charset='utf8mb4',
                autocommit=True) as database, database.cursor() as cursor:
            cursor.execute('SHOW TABLES')
            tables = {row[0] for row in cursor.fetchall()}
            expected = BUSINESS_TABLES | INFRASTRUCTURE_TABLES
            if tables != expected:
                raise AssertionError(
                    f'Support table ownership differs: {sorted(tables ^ expected)}')
            cursor.execute(
                'SELECT version, success FROM flyway_schema_history ORDER BY installed_rank')
            flyway = cursor.fetchall()
            if [str(row[0]) for row in flyway if row[1]] != ['1', '2']:
                raise AssertionError('Support Flyway history differs')
            row_counts = {}
            for table in BUSINESS_TABLES:
                cursor.execute(f'SELECT COUNT(*) FROM `{table}`')
                row_counts[table] = cursor.fetchone()[0]
            try:
                cursor.execute('SELECT COUNT(*) FROM roamly_identity.user')
            except pymysql.MySQLError as error:
                if error.args[0] != 1142:
                    raise
            else:
                raise AssertionError('Support account can read identity database')

    for path in ['/internal/v1/customer-service/tickets',
                 '/api/internal/v1/customer-service/tickets']:
        status(f'http://{HOST}:18080{path}', 404)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-nacos-1'), 8848) as nacos_port:
        base = f'http://127.0.0.1:{nacos_port}/nacos'
        _, login = nacos_call(base, 'POST', '/v3/auth/user/login', {
            'username': nacos['NACOS_USERNAME'],
            'password': nacos['NACOS_PASSWORD']
        })
        query = urllib.parse.urlencode({
            'serviceName': 'roamly-support',
            'groupName': 'ROAMLY',
            'namespaceId': 'roamly-dev',
            'healthyOnly': 'true'
        })
        _, instances = nacos_call(base, 'GET', '/v1/ns/instance/list?' + query,
                                  token=login['accessToken'])
        hosts = instances['hosts']
        if len(hosts) != 1 or not hosts[0]['healthy'] or hosts[0]['port'] != 8080:
            raise AssertionError('Support is not registered as one healthy Nacos instance')

    return {
        'checks': [
            'readiness UP', 'actual empty business OpenAPI', 'Knife4j only',
            'no internal support command exposed', 'Gateway internal paths denied',
            'dedicated support tables only', 'Flyway V1/V2 successful',
            'support account denied cross-database read',
            'Nacos single healthy registration'
        ],
        'openApi': document,
        'flywayVersions': [str(row[0]) for row in flyway if row[1]],
        'businessRowCounts': row_counts
    }
