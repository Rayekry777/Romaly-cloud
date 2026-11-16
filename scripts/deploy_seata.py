"""Deploy the internal Seata 2.5.0 coordinator with DB storage and Nacos registration."""
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re
import secrets
import shlex
import subprocess
import time

import pymysql

from remote import connect, execute, REMOTE_ROOT
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
DEPLOY = ROOT / 'deploy/seata'
VERSION = '2.5.0'
BASE_IMAGE = 'apache/seata-server@sha256:e66df08010eccd2b4b5e033b4a075a4e184dcb969efa003f2d0082a1c586d684'
SERVER_SQL_SHA256 = '8ddb7d0294e703de7f07e988e6951f96d30413fefa77028ae6112640631922c7'
LOCK_KEY_SQL_SHA256 = '034f5f5ee5b9b4f4c937896f62cb972e8478b6fa220b6fbb22a83c7dee7867ee'
MYSQL_CONNECTOR_VERSION = '9.7.0'
MYSQL_CONNECTOR_SHA256 = '0353648eaa1c91e0f4020c959abf756bc866ffd583df22ae6b6f6e0cbd43eb44'


def parse_env(content):
    return dict(line.split('=', 1) for line in content.splitlines() if line and not line.startswith('#'))


def ensure_secret_file(sftp):
    directory = REMOTE_ROOT + '/seata'
    try:
        sftp.mkdir(directory, mode=0o700)
    except IOError:
        sftp.stat(directory)
    remote = directory + '/.env'
    local = ROOT / '.runtime/seata.env'
    try:
        with sftp.open(remote) as stream:
            content = stream.read().decode('ascii')
        if local.exists() and local.read_text(encoding='ascii') != content:
            raise RuntimeError('Existing local and remote Seata secrets differ; refusing overwrite')
        if not local.exists():
            local.write_text(content, encoding='ascii')
    except FileNotFoundError:
        content = 'SEATA_DB_PASSWORD=' + secrets.token_hex(24) + '\n'
        local.write_text(content, encoding='ascii')
        with sftp.open(remote, 'wx') as stream:
            stream.write(content)
        sftp.chmod(remote, 0o600)
    if sftp.stat(remote).st_mode & 0o077:
        raise RuntimeError('Seata secret environment requires mode 600')
    values = parse_env(content)
    if not re.fullmatch(r'[a-f0-9]{48}', values.get('SEATA_DB_PASSWORD', '')):
        raise RuntimeError('Invalid Seata database credential')
    return remote, values


def initialize_database(ssh, password):
    core = parse_env((ROOT / '.runtime/cloud.env').read_text(encoding='utf-8'))
    sql_path = DEPLOY / 'mysql.sql'
    if hashlib.sha256(sql_path.read_bytes()).hexdigest() != SERVER_SQL_SHA256:
        raise RuntimeError('Pinned official Seata schema checksum mismatch')
    compatibility_path = DEPLOY / 'lock-key-compatibility.sql'
    if hashlib.sha256(compatibility_path.read_bytes()).hexdigest() != LOCK_KEY_SQL_SHA256:
        raise RuntimeError('Pinned Seata lock-key compatibility checksum mismatch')
    statements = []
    current = []
    for line in sql_path.read_text(encoding='utf-8').splitlines():
        if line.lstrip().startswith('--'):
            continue
        current.append(line)
        if line.rstrip().endswith(';'):
            statements.append('\n'.join(current))
            current = []
    if any(token in '\n'.join(statements).upper() for token in ('DROP ', 'TRUNCATE ', 'DELETE ')):
        raise RuntimeError('Unexpected destructive statement in Seata server schema')
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        with pymysql.connect(host='127.0.0.1', port=port, user='root',
                             password=core['MYSQL_ROOT_PASSWORD'], autocommit=True) as database:
            with database.cursor() as cursor:
                cursor.execute('CREATE DATABASE IF NOT EXISTS `roamly_seata` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci')
                cursor.execute('CREATE USER IF NOT EXISTS %s@%s IDENTIFIED BY %s', ('roamly_seata', '%', password))
                cursor.execute('ALTER USER %s@%s IDENTIFIED BY %s', ('roamly_seata', '%', password))
                cursor.execute('GRANT ALL PRIVILEGES ON `roamly_seata`.* TO %s@%s', ('roamly_seata', '%'))
                cursor.execute('USE `roamly_seata`')
                for statement in statements:
                    # The official seed statements are plain INSERTs. Preserve the
                    # official schema file and make repeated deployment convergent.
                    if statement.lstrip().upper().startswith('INSERT INTO `DISTRIBUTED_LOCK`'):
                        statement = re.sub(r'(?i)^\s*INSERT\s+INTO', 'INSERT IGNORE INTO', statement, count=1)
                    cursor.execute(statement)
                cursor.execute('SELECT (SELECT COUNT(*) FROM global_table),'
                               '(SELECT COUNT(*) FROM branch_table),'
                               '(SELECT COUNT(*) FROM lock_table)')
                if cursor.fetchone() != (0, 0, 0):
                    raise RuntimeError('Refusing Seata lock-key migration with active transactions')
                compatibility_sql = '\n'.join(
                    line for line in compatibility_path.read_text(encoding='utf-8').splitlines()
                    if not line.lstrip().startswith('--'))
                if any(token in compatibility_sql.upper()
                       for token in ('DROP ', 'TRUNCATE ', 'DELETE ')):
                    raise RuntimeError('Unexpected destructive Seata compatibility statement')
                cursor.execute(compatibility_sql)
                cursor.execute("SELECT table_name FROM information_schema.tables WHERE table_schema='roamly_seata' ORDER BY table_name")
                tables = [row[0] for row in cursor.fetchall()]
                cursor.execute("SELECT column_name,character_maximum_length,character_set_name,collation_name "
                               "FROM information_schema.columns WHERE table_schema='roamly_seata' "
                               "AND table_name='lock_table' AND column_name IN ('row_key','pk') "
                               "ORDER BY column_name")
                lock_columns = cursor.fetchall()
    expected = ['branch_table', 'distributed_lock', 'global_table', 'lock_table', 'vgroup_table']
    if tables != expected:
        raise RuntimeError(f'Unexpected Seata system table set: {tables}')
    if lock_columns != (('pk', 512, 'ascii', 'ascii_bin'),
                        ('row_key', 1024, 'ascii', 'ascii_bin')):
        raise RuntimeError(f'Unexpected Seata lock-key schema: {lock_columns}')
    return tables


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    pending = subprocess.check_output(['git', 'status', '--porcelain', '--',
        'deploy/seata', 'scripts/deploy_seata.py'], cwd=ROOT, text=True)
    if pending.strip():
        raise RuntimeError('Commit Seata deployment sources before building a SHA-tagged image')
    with connect() as ssh:
        previous = None
        with ssh.open_sftp() as sftp:
            secret_path, secret = ensure_secret_file(sftp)
            try:
                with sftp.open(REMOTE_ROOT + '/seata-verified.json') as stream:
                    previous = json.loads(stream.read())
            except FileNotFoundError:
                pass
            with sftp.open(REMOTE_ROOT + '/nacos/client.env') as stream:
                nacos_client = parse_env(stream.read().decode('ascii'))
            with sftp.open(REMOTE_ROOT + '/gateway-verified.json') as stream:
                java_image = json.loads(stream.read())['baseImage']
            if nacos_client.get('NACOS_SERVER_ADDR') != 'nacos:8848':
                raise RuntimeError('Unexpected Nacos client address')
            if not re.fullmatch(r'mcr\.microsoft\.com/openjdk/jdk@sha256:[a-f0-9]{64}', java_image):
                raise RuntimeError('Expected verified Java 21 runtime image digest')
        tables = initialize_database(ssh, secret['SEATA_DB_PASSWORD'])
        mysql_connector = Path.home() / '.m2/repository/com/mysql/mysql-connector-j' / MYSQL_CONNECTOR_VERSION / f'mysql-connector-j-{MYSQL_CONNECTOR_VERSION}.jar'
        if not mysql_connector.exists() or hashlib.sha256(mysql_connector.read_bytes()).hexdigest() != MYSQL_CONNECTOR_SHA256:
            raise RuntimeError('Pinned MySQL connector is missing or has an unexpected checksum')
        release = f'{REMOTE_ROOT}/releases/{sha}/seata'
        with ssh.open_sftp() as sftp:
            for directory in [f'{REMOTE_ROOT}/releases/{sha}', release]:
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            for source in (DEPLOY / 'Dockerfile', DEPLOY / 'application.yml'):
                with sftp.open(release + '/' + source.name, 'w') as stream:
                    stream.write(source.read_text(encoding='utf-8').replace('\r\n', '\n'))
            sftp.put(str(mysql_connector), release + '/mysql-connector-j.jar')
        if execute(ssh, f'cd {shlex.quote(release)} && docker build '
                f'--build-arg SEATA_BASE_IMAGE={shlex.quote(BASE_IMAGE)} '
                f'--build-arg JAVA_RUNTIME_IMAGE={shlex.quote(java_image)} '
                f'--label org.opencontainers.image.revision={sha} -t roamly-seata:{sha} .'):
            raise SystemExit('Seata image build failed')
        _, output, _ = ssh.exec_command(f"docker image inspect roamly-seata:{sha} --format '{{{{.Id}}}}'")
        image = output.read().decode().strip()
        if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
            raise RuntimeError('Invalid Seata image ID')
        compose = (DEPLOY / 'compose.yaml').read_text(encoding='utf-8')
        compose = compose.replace('${SEATA_DEPLOY_IMAGE:?required immutable image ID}', image)
        compose = compose.replace('${SEATA_SECRET_ENV:?required mode-600 Seata environment}', secret_path)
        compose = compose.replace('${NACOS_CLIENT_ENV:?required mode-600 Nacos client environment}', REMOTE_ROOT + '/nacos/client.env')
        with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
            stream.write(compose.replace('\r\n', '\n'))
        command = f'cd {shlex.quote(release)} && docker compose'
        if execute(ssh, command + ' config --quiet'):
            raise RuntimeError('Rendered Seata Compose is invalid')
        try:
            if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 240 seata-server'):
                raise RuntimeError('Seata health check failed')
            _, output, _ = ssh.exec_command('docker inspect roamly-cloud-seata-server-1')
            container = json.loads(output.read())[0]
            if container['State']['Health']['Status'] != 'healthy':
                raise RuntimeError('Seata container is not healthy')
            if container['HostConfig']['PortBindings']:
                raise RuntimeError('Seata must not publish host ports')
            if container['Config']['User'] != '10001:10001' or not container['HostConfig']['ReadonlyRootfs']:
                raise RuntimeError('Seata runtime hardening mismatch')
            time.sleep(5)
            _, metrics_out, metrics_err = ssh.exec_command(
                'docker exec roamly-cloud-prometheus-1 wget -T 10 -qO- '
                'http://seata-server:9898/metrics')
            metrics = metrics_out.read().decode('utf-8', errors='replace')
            metrics_error = metrics_err.read().decode('utf-8', errors='replace')
            if metrics_out.channel.recv_exit_status() or metrics_error \
                    or len(metrics.encode('utf-8')) > 1024 * 1024:
                raise RuntimeError('Seata Prometheus metrics endpoint is unavailable')
        except Exception:
            if previous:
                old = previous['release']
                if not old.startswith(REMOTE_ROOT + '/releases/'):
                    raise RuntimeError('Unsafe previous Seata release path')
                execute(ssh, f'cd {shlex.quote(old)} && docker compose up -d --no-deps --wait --wait-timeout 240 seata-server')
            else:
                execute(ssh, command + ' stop seata-server')
            raise
        evidence = {
            'gitSha': sha,
            'version': VERSION,
            'baseImage': BASE_IMAGE,
            'javaRuntimeImage': java_image,
            'javaVersion': 21,
            'mysqlConnectorVersion': MYSQL_CONNECTOR_VERSION,
            'mysqlConnectorSha256': MYSQL_CONNECTOR_SHA256,
            'imageId': image,
            'release': release,
            'verifiedAt': datetime.now(timezone.utc).isoformat(),
            'healthy': True,
            'publishedPorts': [],
            'runtimeUser': '10001:10001',
            'readOnlyRootFilesystem': True,
            'storeMode': 'db',
            'systemDatabase': 'roamly_seata',
            'systemTables': tables,
            'serverSchemaSha256': SERVER_SQL_SHA256,
            'lockKeyCompatibilitySchemaSha256': LOCK_KEY_SQL_SHA256,
            'lockKeyColumns': {'pk': 512, 'rowKey': 1024, 'characterSet': 'ascii'},
            'registry': {'type': 'nacos', 'namespace': 'roamly-dev', 'group': 'SEATA_GROUP'},
            'metrics': {
                'enabled': True,
                'registryType': 'compact',
                'exporter': 'prometheus',
                'internalPort': 9898,
                'privateEndpointVerified': True,
                # The compact registry is in memory and has no transaction
                # series immediately after a fresh process start.  The finite
                # AT probe closes this gate after generating real traffic.
                'transactionMetricVerified': False,
            },
            'clientTransactionProbeVerified': False,
        }
        with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/seata-verified.json', 'w') as stream:
            stream.write(json.dumps(evidence, indent=2) + '\n')
        (ROOT / 'docs/verification/seata-deployment.json').write_text(
            json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
    print('PASS: Seata 2.5.0 is healthy with private Prometheus metrics, isolated DB storage, Nacos registration, and no published ports.')


if __name__ == '__main__':
    main()

