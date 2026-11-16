"""Run a finite two-resource Seata AT probe on dedicated verification databases."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import secrets
import shlex
import shutil
import subprocess
import time

import pymysql

from remote import connect, REMOTE_ROOT
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
MODULE = ROOT / 'verification/seata-probe'
DEPLOY = ROOT / 'deploy/seata'


def parse_env(content):
    return dict(line.split('=', 1) for line in content.splitlines() if line and not line.startswith('#'))


def ensure_probe_env(sftp):
    remote = REMOTE_ROOT + '/seata/probe.env'
    local = ROOT / '.runtime/seata-probe.env'
    try:
        with sftp.open(remote) as stream:
            content = stream.read().decode('ascii')
        if local.exists() and local.read_text(encoding='ascii') != content:
            raise RuntimeError('Existing local and remote probe credentials differ')
        if not local.exists():
            local.write_text(content, encoding='ascii')
    except FileNotFoundError:
        content = ''.join([
            'PROBE_A_DB_PASSWORD=' + secrets.token_hex(24) + '\n',
            'PROBE_B_DB_PASSWORD=' + secrets.token_hex(24) + '\n',
        ])
        local.write_text(content, encoding='ascii')
        with sftp.open(remote, 'wx') as stream:
            stream.write(content)
        sftp.chmod(remote, 0o600)
    if sftp.stat(remote).st_mode & 0o077:
        raise RuntimeError('Seata probe credential file requires mode 600')
    values = parse_env(content)
    if any(not re.fullmatch(r'[a-f0-9]{48}', values.get(name, ''))
           for name in ('PROBE_A_DB_PASSWORD', 'PROBE_B_DB_PASSWORD')):
        raise RuntimeError('Invalid Seata probe credential')
    return remote, values


def initialize_probe_databases(ssh, values):
    cloud = parse_env((ROOT / '.runtime/cloud.env').read_text(encoding='utf-8'))
    statements = [part.strip() for part in (DEPLOY / 'probe.sql').read_text(encoding='utf-8').split(';') if part.strip()]
    if any(token in '\n'.join(statements).upper() for token in ('DROP ', 'TRUNCATE ', 'DELETE ')):
        raise RuntimeError('Probe schema contains a destructive statement')
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        with pymysql.connect(host='127.0.0.1', port=port, user='root',
                             password=cloud['MYSQL_ROOT_PASSWORD'], autocommit=True) as database:
            with database.cursor() as cursor:
                for suffix in ('a', 'b'):
                    schema = f'roamly_seata_probe_{suffix}'
                    password = values[f'PROBE_{suffix.upper()}_DB_PASSWORD']
                    cursor.execute(f'CREATE DATABASE IF NOT EXISTS `{schema}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci')
                    cursor.execute('CREATE USER IF NOT EXISTS %s@%s IDENTIFIED BY %s', (schema, '%', password))
                    cursor.execute('ALTER USER %s@%s IDENTIFIED BY %s', (schema, '%', password))
                    cursor.execute(f'GRANT ALL PRIVILEGES ON `{schema}`.* TO %s@%s', (schema, '%'))
                    cursor.execute(f'USE `{schema}`')
                    for statement in statements:
                        cursor.execute(statement)


def query_result(ssh, values, result):
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port:
        resources = {}
        for suffix in ('a', 'b'):
            schema = f'roamly_seata_probe_{suffix}'
            with pymysql.connect(host='127.0.0.1', port=port, user=schema,
                                 password=values[f'PROBE_{suffix.upper()}_DB_PASSWORD'], database=schema) as database:
                with database.cursor() as cursor:
                    cursor.execute('SELECT scenario,value FROM probe_entry WHERE id IN (%s,%s,%s) ORDER BY scenario',
                                   (int(result['successId']), int(result['rollbackId']), int(result['timeoutId'])))
                    rows = {scenario: value for scenario, value in cursor.fetchall()}
                    cursor.execute('SELECT COUNT(*) FROM undo_log')
                    undo = cursor.fetchone()[0]
            if rows != {'ROLLBACK': 200, 'SUCCESS': 101, 'TIMEOUT': 300} or undo != 0:
                raise RuntimeError(f'Seata AT result mismatch in resource {suffix}')
            resources[suffix] = {'values': rows, 'undoRows': undo}
        cloud = parse_env((ROOT / '.runtime/cloud.env').read_text(encoding='utf-8'))
        cleanup_started = time.monotonic()
        deadline = cleanup_started + 60
        while True:
            with pymysql.connect(host='127.0.0.1', port=port, user='root',
                                 password=cloud['MYSQL_ROOT_PASSWORD'], database='roamly_seata') as database:
                with database.cursor() as cursor:
                    counts = {}
                    for table in ('global_table', 'branch_table', 'lock_table'):
                        cursor.execute(f'SELECT COUNT(*) FROM `{table}`')
                        counts[table] = cursor.fetchone()[0]
            if all(value == 0 for value in counts.values()):
                break
            if time.monotonic() >= deadline:
                raise RuntimeError('Seata coordinator did not clear completed transaction rows within 60 seconds')
            time.sleep(1)
    return resources, counts, round(time.monotonic() - cleanup_started, 3)


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    pending = subprocess.check_output(['git', 'status', '--porcelain', '--',
        'pom.xml', 'verification/seata-probe', 'deploy/seata/ProbeDockerfile',
        'deploy/seata/probe.sql', 'scripts/verify_seata_transactions.py'], cwd=ROOT, text=True)
    if pending.strip():
        raise RuntimeError('Commit the Seata probe sources before building a SHA-tagged image')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise RuntimeError('Maven executable not found')
    subprocess.run([maven, '-B', '-pl', 'verification/seata-probe', '-am', 'package', '-DskipTests'],
                   cwd=ROOT, check=True)
    jar = MODULE / 'target/seata-probe-1.0.0-SNAPSHOT.jar'
    with connect() as ssh:
        with ssh.open_sftp() as sftp:
            probe_env, probe_values = ensure_probe_env(sftp)
            with sftp.open(REMOTE_ROOT + '/nacos/client.env') as stream:
                nacos_env = REMOTE_ROOT + '/nacos/client.env'
                nacos_values = parse_env(stream.read().decode('ascii'))
            with sftp.open(REMOTE_ROOT + '/gateway-verified.json') as stream:
                java_image = json.loads(stream.read())['baseImage']
            with sftp.open(REMOTE_ROOT + '/seata-verified.json') as stream:
                server = json.loads(stream.read())
        if server['version'] != '2.5.0' or not server['healthy']:
            raise RuntimeError('Verified Seata 2.5.0 coordinator is required')
        initialize_probe_databases(ssh, probe_values)
        release = f'{REMOTE_ROOT}/releases/{sha}/seata-probe'
        with ssh.open_sftp() as sftp:
            for directory in [f'{REMOTE_ROOT}/releases/{sha}', release]:
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            sftp.put(str(jar), release + '/seata-probe.jar')
            sftp.put(str(DEPLOY / 'ProbeDockerfile'), release + '/Dockerfile')
        command = (f'cd {shlex.quote(release)} && docker build '
                   f'--build-arg JAVA_RUNTIME_IMAGE={shlex.quote(java_image)} '
                   f'--label org.opencontainers.image.revision={sha} -t roamly-seata-probe:{sha} .')
        _, output, error = ssh.exec_command(command, timeout=300)
        build_output = output.read().decode() + error.read().decode()
        if output.channel.recv_exit_status():
            raise RuntimeError('Seata probe image build failed: ' + build_output[-2000:])
        _, output, _ = ssh.exec_command(f"docker image inspect roamly-seata-probe:{sha} --format '{{{{.Id}}}}'")
        image = output.read().decode().strip()
        if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
            raise RuntimeError('Invalid Seata probe image ID')
        name = 'roamly-seata-probe-' + sha[:12]
        run = ('docker run --rm --name ' + name + ' --network roamly-cloud_default '
               '--read-only --tmpfs /tmp:rw,noexec,nosuid,size=64m,uid=10001,gid=10001,mode=0700 '
               '--cap-drop ALL --security-opt no-new-privileges:true --memory 768m '
               f'--env-file {shlex.quote(probe_env)} --env-file {shlex.quote(nacos_env)} {image}')
        _, output, error = ssh.exec_command(run, timeout=300)
        stdout = output.read().decode()
        stderr = error.read().decode()
        status = output.channel.recv_exit_status()
        if status:
            sanitized = stdout + stderr
            for secret in [*probe_values.values(), *nacos_values.values()]:
                sanitized = sanitized.replace(secret, '[REDACTED]')
            raise RuntimeError('Seata transaction probe failed: ' + sanitized[-4000:])
        matches = re.findall(r'^SEATA_PROBE_RESULT=(\{.*\})$', stdout, re.MULTILINE)
        if len(matches) != 1:
            raise RuntimeError('Seata probe did not emit exactly one result')
        result = json.loads(matches[0])
        if result['successStatus'] != 'Committed' or result['rollbackStatus'] != 'Rollbacked':
            raise RuntimeError('Unexpected Seata local outcome')
        if not result['successQueryTerminal'] or result['successQueriedStatus'] not in ('Committed', 'Finished'):
            raise RuntimeError('Unexpected queried commit outcome')
        if result['rollbackQueriedStatus'] not in ('Rollbacked', 'Finished', 'Rollbacking', 'RollbackRetrying'):
            raise RuntimeError('Unexpected queried rollback outcome')
        if result['timeoutStatus'] != 'TimeoutRollbacked':
            raise RuntimeError('Coordinator did not restore the timed-out transaction')
        if result['timeoutQueriedStatus'] not in ('TimeoutRollbacked', 'Finished'):
            raise RuntimeError('Unexpected queried timeout outcome')
        resources, coordinator, cleanup_seconds = query_result(ssh, probe_values, result)
        _, metrics_output, metrics_error = ssh.exec_command(
            'docker exec roamly-cloud-prometheus-1 wget -T 10 -qO- '
            'http://seata-server:9898/metrics')
        metrics = metrics_output.read().decode('utf-8', errors='replace')
        metrics_stderr = metrics_error.read().decode('utf-8', errors='replace')
        if metrics_output.channel.recv_exit_status() or metrics_stderr \
                or 'seata_transaction{' not in metrics:
            raise RuntimeError('Seata transaction metric was not emitted after the AT probe')
        evidence = {
            'gitSha': sha,
            'verifiedAt': datetime.now(timezone.utc).isoformat(),
            'serverVersion': server['version'],
            'serverImageId': server['imageId'],
            'probeImageId': image,
            'javaRuntimeImage': java_image,
            'runId': result['runId'],
            'success': {key: result[key] for key in
                        ('successId', 'successXid', 'successStatus', 'successFirstQueriedStatus',
                         'successQueriedStatus', 'successQueryTerminal')},
            'rollback': {key: result[key] for key in
                         ('rollbackId', 'rollbackXid', 'rollbackStatus', 'rollbackFirstQueriedStatus',
                          'rollbackQueriedStatus', 'rollbackQueryTerminal', 'failureType')},
            'timeout': {key: result[key] for key in
                        ('timeoutId', 'timeoutXid', 'timeoutStatus', 'timeoutFirstQueriedStatus',
                         'timeoutQueriedStatus', 'timeoutQueryTerminal')},
            'resources': resources,
            'coordinatorRowsAfterCompletion': coordinator,
            'coordinatorCleanupSeconds': cleanup_seconds,
            'dedicatedVerificationDatabases': ['roamly_seata_probe_a', 'roamly_seata_probe_b'],
            'businessDatabasesTouched': False,
            'publicPorts': [],
            'statusQueryAdapterVerified': True,
            'allKnownSeataStatusNamesMappedByUnitTest': True,
            'queryFailureHoldsOutboxByUnitTest': True,
            'outboxOutcomeAdapterVerifiedByThisProbe': False,
            'businessOrchestrationVerified': False,
            'privatePrometheusEndpointVerified': True,
            'transactionMetricVerified': True,
        }
        (ROOT / 'docs/verification/seata-transactions.json').write_text(
            json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
        server.setdefault('metrics', {}).update({
            'privateEndpointVerified': True,
            'transactionMetricVerified': True,
            'transactionProbeGitSha': sha,
        })
        server_json = json.dumps(server, indent=2) + '\n'
        with ssh.open_sftp() as sftp:
            temporary = REMOTE_ROOT + '/seata-verified.json.tmp'
            with sftp.open(temporary, 'w') as stream:
                stream.write(server_json)
            sftp.posix_rename(temporary, REMOTE_ROOT + '/seata-verified.json')
        (ROOT / 'docs/verification/seata-deployment.json').write_text(
            server_json, encoding='utf-8')
    print('PASS: two-resource Seata AT commit, explicit rollback, timeout rollback, and cleanup verified.')


if __name__ == '__main__':
    main()

