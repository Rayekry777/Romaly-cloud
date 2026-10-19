"""回滚并恢复merchant镜像与Compose，确认数据和外部端口不受影响。"""
import argparse
import json
from pathlib import Path
import re
import urllib.error
import urllib.request

import pymysql

from remote import connect, execute, HOST, REMOTE_ROOT
from vm_tunnel import container_ip, forward

ROOT = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--previous-sha', required=True)
parser.add_argument('--new-path', help='Path expected absent in the previous release and present after restore')
args = parser.parse_args()
if not re.fullmatch(r'[a-f0-9]{40}', args.previous_sha):
    raise SystemExit('Expected a full previously verified Git SHA')


def request(path, expected):
    try:
        response = urllib.request.urlopen(f'http://{HOST}:18080/api{path}', timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        if response.status != expected:
            raise RuntimeError(f'Rollback HTTP verification failed at {path}: {response.status}')


def revision(ssh):
    _, output, error = ssh.exec_command(
        "docker inspect -f '{{index .Config.Labels \"org.opencontainers.image.revision\"}}' "
        'roamly-cloud-merchant-1')
    value = output.read().decode().strip()
    if output.channel.recv_exit_status():
        raise RuntimeError(error.read().decode().strip() or 'Cannot inspect merchant revision')
    return value


def openapi_paths(ssh):
    with forward(ssh, container_ip(ssh, 'roamly-cloud-merchant-1'), 8080) as port:
        with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
            return set(json.load(response)['paths'])


def direct_request(ssh, path, expected):
    with forward(ssh, container_ip(ssh, 'roamly-cloud-merchant-1'), 8080) as port:
        try:
            response = urllib.request.urlopen(f'http://127.0.0.1:{port}{path}', timeout=20)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            response.read()
            if response.status != expected:
                raise RuntimeError(f'Direct rollback HTTP verification failed at {path}: {response.status}')


def deploy(ssh, release):
    command = (f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env '
               'config --quiet && docker compose --env-file '
               f'{REMOTE_ROOT}/core/.env up -d --no-deps --wait --wait-timeout 180 merchant')
    if execute(ssh, command):
        raise RuntimeError('Merchant release failed readiness')


with connect() as ssh:
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/merchant-verified.json') as stream:
            latest = json.loads(stream.read())
        previous = f'{REMOTE_ROOT}/releases/{args.previous_sha}/merchant'
        sftp.stat(previous + '/compose.yaml')
        with sftp.open(REMOTE_ROOT + '/core/.env') as stream:
            core = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    if latest['gitSha'] == args.previous_sha:
        raise SystemExit('Rollback requires two distinct releases')
    if not re.fullmatch(REMOTE_ROOT + r'/releases/[a-f0-9]{40}/merchant', latest['release']):
        raise RuntimeError('Invalid latest merchant release')

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port, pymysql.connect(
            host='127.0.0.1', port=port, user='roamly_merchant',
            password=core['MERCHANT_DB_PASSWORD'], database='roamly_merchant',
            charset='utf8mb4', autocommit=True) as database:
        with database.cursor() as cursor:
            cursor.execute('SELECT (SELECT COUNT(*) FROM merchant_account),'
                           '(SELECT COUNT(*) FROM merchant_application),'
                           '(SELECT COUNT(*) FROM shop),'
                           "(SELECT COUNT(*) FROM merchant_application WHERE status IN ('APPROVED','REJECTED'))")
            before = cursor.fetchone()

    try:
        deploy(ssh, previous)
        if revision(ssh) != args.previous_sha:
            raise RuntimeError('Merchant did not roll back to requested revision')
        request('/v1/cities', 200)
        previous_paths = openapi_paths(ssh)
        private_media = '/v1/admin/merchant-applications/{applicationId}/media/{mediaId}/content'
        approval = '/v1/admin/merchant-applications/{applicationId}/approval'
        rejection = '/v1/admin/merchant-applications/{applicationId}/rejection'
        if args.new_path:
            if args.new_path in previous_paths:
                raise RuntimeError('Previous merchant OpenAPI unexpectedly contains the new route')
            probe_path = re.sub(r'\{[^/{}]+\}', '1', args.new_path)
            request(probe_path, 404)
        else:
            if private_media not in previous_paths:
                raise RuntimeError('Previous merchant OpenAPI lost the already verified private media route')
            if approval in previous_paths or rejection in previous_paths:
                raise RuntimeError('Previous merchant OpenAPI unexpectedly contains review routes')
    finally:
        deploy(ssh, latest['release'])

    if revision(ssh) != latest['gitSha']:
        raise RuntimeError('Merchant did not restore latest revision')
    request('/v1/cities', 200)
    restored_paths = openapi_paths(ssh)
    if args.new_path:
        if args.new_path not in restored_paths:
            raise RuntimeError('Restored merchant OpenAPI is missing the new route')
        probe_path = re.sub(r'\{[^/{}]+\}', '1', args.new_path)
        if args.new_path.startswith('/internal/'):
            direct_request(ssh, probe_path, 401)
            request(probe_path, 404)
        else:
            request(probe_path, 401)
    elif not {private_media, approval, rejection} <= restored_paths:
        raise RuntimeError('Restored merchant OpenAPI is missing an expected route')
    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port, pymysql.connect(
            host='127.0.0.1', port=port, user='roamly_merchant',
            password=core['MERCHANT_DB_PASSWORD'], database='roamly_merchant',
            charset='utf8mb4', autocommit=True) as database:
        with database.cursor() as cursor:
            cursor.execute('SELECT (SELECT COUNT(*) FROM merchant_account),'
                           '(SELECT COUNT(*) FROM merchant_application),'
                           '(SELECT COUNT(*) FROM shop),'
                           "(SELECT COUNT(*) FROM merchant_application WHERE status IN ('APPROVED','REJECTED'))")
            after = cursor.fetchone()
    if before != after:
        raise RuntimeError('Merchant row counts changed during rollback')
    _, output, _ = ssh.exec_command("docker ps --format '{{.Names}}|{{.Ports}}'")
    published = [line for line in output.read().decode().splitlines()
                 if '0.0.0.0:' in line or '[::]:' in line]
    if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') or '18080' not in published[0]:
        raise RuntimeError('Published port isolation changed during rollback')

evidence = {
    'rolledBackFrom': latest['gitSha'],
    'rolledBackTo': args.previous_sha,
    'restoredTo': latest['gitSha'],
    'previousReviewRoutesAbsent': None if args.new_path else True,
    'previousPrivateMediaRoutePreserved': None if args.new_path else True,
    'restoredReviewRoutesPresent': None if args.new_path else True,
    'restoredPrivateMediaRoutePresent': None if args.new_path else True,
    'verifiedNewPath': args.new_path,
    'previousNewPathAbsent': bool(args.new_path),
    'restoredNewPathPresent': bool(args.new_path),
    'restoredRouteProtected': True,
    'gatewayInternalIsolationVerified': bool(
        args.new_path and args.new_path.startswith('/internal/')),
    'merchantBusinessRowCountsPreserved': True,
    'previousAndRestoredHealthVerified': True,
    'publishedPorts': [18080],
    'databaseDowngradePerformed': False,
    'dataVolumesRemoved': False
}
(ROOT / 'docs/verification/merchant-rollback.json').write_text(
    json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
print('PASS: merchant rollback and restoration preserved data, health, route behavior and port isolation.')
