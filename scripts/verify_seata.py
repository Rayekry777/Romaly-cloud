"""Verify the deployed Seata coordinator without starting any business transaction."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shlex
import time
import urllib.error
import urllib.parse
import urllib.request

import pymysql

from remote import connect, REMOTE_ROOT
from verify_nacos import call
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
EXPECTED_TABLES = ['branch_table', 'distributed_lock', 'global_table', 'lock_table', 'vgroup_table']
REQUIRED_LOCK_SEEDS = {'AsyncCommitting', 'RetryCommitting', 'RetryRollbacking', 'TxTimeoutCheck'}


def read_env(path):
    return dict(line.split('=', 1) for line in path.read_text(encoding='utf-8').splitlines()
                if line and not line.startswith('#'))


def inspect(ssh, name):
    _, output, _ = ssh.exec_command('docker inspect ' + name)
    if output.channel.recv_exit_status():
        raise RuntimeError(f'Cannot inspect {name}')
    return json.loads(output.read())[0]


def wait_healthy(ssh, name, timeout=90):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        state = inspect(ssh, name)['State']
        if state.get('Health', {}).get('Status') == 'healthy':
            return
        if not state.get('Running'):
            raise RuntimeError(f'{name} stopped during health wait')
        time.sleep(2)
    raise RuntimeError(f'{name} did not become healthy')


def nacos_registration(ssh, nacos):
    with forward(ssh, container_ip(ssh, 'roamly-cloud-nacos-1'), 8848) as port:
        base = f'http://127.0.0.1:{port}/nacos'
        _, login = call(base, 'POST', '/v3/auth/user/login',
                        {'username': nacos['NACOS_USERNAME'], 'password': nacos['NACOS_PASSWORD']})
        query = urllib.parse.urlencode({
            'serviceName': 'seata-server', 'groupName': 'SEATA_GROUP',
            'namespaceId': 'roamly-dev', 'healthyOnly': 'true'})
        _, result = call(base, 'GET', '/v1/ns/instance/list?' + query, token=login['accessToken'])
        hosts = result.get('hosts', [])
        if len(hosts) != 1 or not hosts[0].get('healthy') or hosts[0].get('port') != 8091:
            raise RuntimeError('Expected one healthy Seata registration')
        return {'healthyInstances': 1, 'port': 8091, 'cluster': hosts[0].get('clusterName')}


def database_boundary(ssh, cloud, seata):
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        with pymysql.connect(host='127.0.0.1', port=port, user='roamly_seata',
                             password=seata['SEATA_DB_PASSWORD'], database='roamly_seata') as database:
            with database.cursor() as cursor:
                cursor.execute("SELECT table_name FROM information_schema.tables WHERE table_schema='roamly_seata' ORDER BY table_name")
                tables = [row[0] for row in cursor.fetchall()]
                cursor.execute('SELECT lock_key FROM distributed_lock ORDER BY lock_key')
                seeds = [row[0] for row in cursor.fetchall()]
                cursor.execute('SELECT COUNT(*) FROM global_table')
                global_rows = cursor.fetchone()[0]
                cursor.execute("SELECT column_name,character_maximum_length,character_set_name,collation_name "
                               "FROM information_schema.columns WHERE table_schema='roamly_seata' "
                               "AND table_name='lock_table' AND column_name IN ('row_key','pk') "
                               "ORDER BY column_name")
                lock_columns = cursor.fetchall()
        if tables != EXPECTED_TABLES or not REQUIRED_LOCK_SEEDS.issubset(seeds):
            raise RuntimeError('Seata system schema mismatch')
        if lock_columns != (('pk', 512, 'ascii', 'ascii_bin'),
                            ('row_key', 1024, 'ascii', 'ascii_bin')):
            raise RuntimeError(f'Seata lock-key schema mismatch: {lock_columns}')
        denied = []
        for user, password, target in [
            ('roamly_seata', seata['SEATA_DB_PASSWORD'], 'roamly_identity'),
            ('roamly_identity', cloud['IDENTITY_DB_PASSWORD'], 'roamly_seata'),
        ]:
            try:
                pymysql.connect(host='127.0.0.1', port=port, user=user,
                                password=password, database=target).close()
            except pymysql.err.OperationalError as error:
                if error.args[0] != 1044:
                    raise
                denied.append(f'{user}->{target}')
            else:
                raise RuntimeError(f'Cross-database access unexpectedly allowed: {user}->{target}')
    return {'tables': tables, 'distributedLockRows': len(seeds),
            'globalRowsBeforeBusinessProbe': global_rows,
            'lockKeyColumns': {'pk': 512, 'rowKey': 1024, 'characterSet': 'ascii'},
            'denied': denied}


def main():
    cloud = read_env(ROOT / '.runtime/cloud.env')
    seata = read_env(ROOT / '.runtime/seata.env')
    with connect() as ssh:
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + '/nacos/client.env') as stream:
                nacos = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if line)
            with sftp.open(REMOTE_ROOT + '/seata-verified.json') as stream:
                deployment = json.loads(stream.read())
        name = 'roamly-cloud-seata-server-1'
        container = inspect(ssh, name)
        if container['State']['Health']['Status'] != 'healthy':
            raise RuntimeError('Seata is not healthy')
        if container['HostConfig']['PortBindings'] or container['Config']['User'] != '10001:10001':
            raise RuntimeError('Seata runtime boundary mismatch')
        if not container['HostConfig']['ReadonlyRootfs']:
            raise RuntimeError('Seata root filesystem is writable')
        _, output, _ = ssh.exec_command(f'docker exec {name} java -version 2>&1')
        java_version = output.read().decode()
        if output.channel.recv_exit_status() or not re.search(r'version "21[.]', java_version):
            raise RuntimeError('Seata is not running on Java 21')
        before = database_boundary(ssh, cloud, seata)
        first_registration = nacos_registration(ssh, nacos)
        _, output, _ = ssh.exec_command('docker ps --format "{{json .}}"')
        containers = [json.loads(line) for line in output.read().decode().splitlines() if line]
        expected = {'mysql', 'redis', 'nacos', 'gateway', 'identity', 'platform',
                    'rocketmq-nameserver', 'rocketmq-broker', 'seata-server'}
        def service_name(item):
            name = item['Names']
            if not name.startswith('roamly-cloud-') or not name.endswith('-1'):
                return None
            return name[len('roamly-cloud-'):-2]
        running = {service_name(item) for item in containers if item.get('HealthStatus') == 'healthy'}
        if not expected.issubset(running):
            raise RuntimeError('Expected nine healthy services')
        published = {service_name(item): item.get('Ports', '') for item in containers if '->' in item.get('Ports', '')}
        if set(published) != {'gateway'} or '18080->8080' not in published['gateway']:
            raise RuntimeError('Only Gateway may publish the test port')
        try:
            urllib.request.urlopen('http://192.168.126.129:18080/actuator/health/readiness', timeout=10)
            raise RuntimeError('Gateway actuator must not be exposed on the public listener')
        except urllib.error.HTTPError as error:
            if error.code != 404:
                raise
        _, output, _ = ssh.exec_command("date -u +%Y-%m-%dT%H:%M:%SZ")
        restart_since = output.read().decode().strip()
        if output.channel.recv_exit_status() or not re.fullmatch(
                r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z", restart_since):
            raise RuntimeError('Cannot bind the Seata restart log window')
        _, output, _ = ssh.exec_command(f'docker restart {name}')
        if output.channel.recv_exit_status():
            raise RuntimeError('Seata restart failed')
        wait_healthy(ssh, name)
        second_registration = nacos_registration(ssh, nacos)
        after = database_boundary(ssh, cloud, seata)
        if before != after:
            raise RuntimeError('Seata system database changed across restart')
        _, output, _ = ssh.exec_command(
            f"docker logs --since {shlex.quote(restart_since)} {name} 2>&1 "
            "| grep -E '(^|[[:space:]])(ERROR|Exception)([[:space:]:]|$)' | wc -l")
        if int(output.read().decode().strip()) != 0:
            raise RuntimeError('Recent Seata logs contain errors')
        evidence = deployment | {
            'verifiedAt': datetime.now(timezone.utc).isoformat(),
            'javaRuntimeVerified': 21,
            'nacosRegistration': first_registration,
            'databaseBoundary': before,
            'restartVerified': True,
            'registrationAfterRestart': second_registration,
            'nineHealthyServices': True,
            'onlyGatewayPublished': True,
            'gatewayReadinessVerified': True,
            'recentRestrictedLogsClean': True,
            'clientTransactionProbeVerified': False,
        }
        (ROOT / 'docs/verification/seata-runtime.json').write_text(
            json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
    print('PASS: Seata Java21 runtime, Nacos registration, DB isolation, restart recovery, and nine-service health verified.')


if __name__ == '__main__':
    main()

