"""Remove and restore the first trade deployment without touching databases or volumes."""
import json
from pathlib import Path
import time
import urllib.parse

import pymysql

from remote import connect, execute, REMOTE_ROOT
from verify_nacos import call as nacos_call
from verify_trade_consumption_eligibility import verify
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]


def registration_count(ssh, nacos):
    with forward(ssh, container_ip(ssh, 'roamly-cloud-nacos-1'), 8848) as port:
        base = f'http://127.0.0.1:{port}/nacos'
        _, login = nacos_call(base, 'POST', '/v3/auth/user/login',
            {'username': nacos['NACOS_USERNAME'], 'password': nacos['NACOS_PASSWORD']})
        query = urllib.parse.urlencode({'serviceName': 'roamly-trade', 'groupName': 'ROAMLY',
                                        'namespaceId': 'roamly-dev', 'healthyOnly': 'true'})
        _, value = nacos_call(base, 'GET', '/v1/ns/instance/list?' + query,
                              token=login['accessToken'])
        return len(value['hosts'])


with connect() as ssh:
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/trade-verified.json') as stream:
            trade = json.loads(stream.read())
        with sftp.open(REMOTE_ROOT + '/merchant-trade/credentials.json') as stream:
            credentials = REMOTE_ROOT + '/merchant-trade/credentials.json'
            json.loads(stream.read())
        with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
            core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
        with sftp.open(REMOTE_ROOT + '/nacos/client.env') as stream:
            nacos = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    release = trade['release']
    command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port, pymysql.connect(
            host='127.0.0.1', port=port, user='roamly_trade', password=core['TRADE_DB_PASSWORD'],
            database='roamly_trade', charset='utf8mb4', autocommit=True) as database:
        with database.cursor() as cursor:
            cursor.execute('SELECT COUNT(*) FROM user_voucher')
            before = cursor.fetchone()[0]
    if execute(ssh, command + ' stop trade && ' + command + ' rm -f trade'):
        raise RuntimeError('Cannot remove the first trade application container')
    for _ in range(15):
        if registration_count(ssh, nacos) == 0:
            break
        time.sleep(2)
    else:
        raise RuntimeError('Trade registration remained after first-deployment rollback')
    if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 180 trade'):
        raise RuntimeError('Cannot restore the first trade application deployment')
    result = verify(ssh, credentials)
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port, pymysql.connect(
            host='127.0.0.1', port=port, user='roamly_trade', password=core['TRADE_DB_PASSWORD'],
            database='roamly_trade', charset='utf8mb4', autocommit=True) as database:
        with database.cursor() as cursor:
            cursor.execute('SELECT COUNT(*) FROM user_voucher')
            after = cursor.fetchone()[0]
    if after != before + result['fixtureRows']:
        raise RuntimeError('Trade data changed outside the explicit post-restore verification fixtures')
evidence = {
    'gitSha': trade['gitSha'], 'rollbackType': 'FIRST_DEPLOYMENT_CONTAINER_REMOVAL',
    'serviceAbsentFromNacosDuringRollback': True, 'restoredHealthy': True,
    'postRestoreChecks': len(result['checks']), 'databaseDowngradePerformed': False,
    'dataVolumesRemoved': False, 'businessRowsPreserved': True,
    'publishedPorts': [18080]
}
(ROOT / 'docs/verification/trade-rollback.json').write_text(
    json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
print('PASS: first trade deployment was removed and restored without database downgrade or volume removal.')
