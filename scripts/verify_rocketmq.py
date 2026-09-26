"""Real internal send/query and container-recreation persistence checks; no business messages."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import time
import uuid
import urllib.error
import urllib.request
from remote import connect, REMOTE_ROOT, HOST
from deploy_rocketmq import admin, capture, compose_command, SERVICES, wait_registered

ROOT = Path(__file__).resolve().parents[1]


def message_rows(ssh, key):
    output = admin(ssh, ['queryMsgByKey', '-n', 'rocketmq-nameserver:9876',
        '-t', 'roamly-verification', '-k', key])
    return re.findall(r'^([A-Fa-f0-9]{32,})\s+(\d+)\s+(\d+)\s*$', output, re.MULTILINE)


def wait_message(ssh, key):
    for _ in range(12):
        try:
            rows = message_rows(ssh, key)
            if rows:
                return rows
        except RuntimeError:
            pass
        time.sleep(1)
    raise RuntimeError('New test message was not queryable')


def main():
    key = 'verification-' + uuid.uuid4().hex
    with connect() as ssh:
        with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/rocketmq-verified.json') as stream:
            deployment = json.loads(stream.read())
        original = json.loads(capture(ssh, 'docker inspect ' + ' '.join('roamly-cloud-' + s + '-1' for s in SERVICES)))
        assert all(c['Image'] == deployment['imageId'] for c in original)
        # Keep established application and data containers unchanged throughout the drill.
        peers = ['mysql', 'redis', 'nacos', 'gateway', 'identity', 'platform']
        before = json.loads(capture(ssh, 'docker inspect ' + ' '.join('roamly-cloud-' + s + '-1' for s in peers)))
        sent = admin(ssh, ['sendMessage', '-n', 'rocketmq-nameserver:9876', '-t', 'roamly-verification',
            '-p', key, '-k', key, '-c', 'InfrastructureVerification'])
        assert 'SEND_OK' in sent, 'Broker did not confirm successful send'
        rows = wait_message(ssh, key)
        assert len(rows) == 1
        command = compose_command(deployment['release'])
        try:
            capture(ssh, command + ' up -d --force-recreate --wait --wait-timeout 180 ' + ' '.join(SERVICES))
            wait_registered(ssh)
            assert wait_message(ssh, key) == rows, 'Stored message identity or offset changed'
            route = admin(ssh, ['topicRoute', '-n', 'rocketmq-nameserver:9876', '-t', 'roamly-verification'])
            assert 'roamly-broker' in route
        finally:
            capture(ssh, command + ' up -d --wait --wait-timeout 180 ' + ' '.join(SERVICES))
        after = json.loads(capture(ssh, 'docker inspect ' + ' '.join('roamly-cloud-' + s + '-1' for s in peers + SERVICES)))
        assert [c['Id'] for c in before] == [c['Id'] for c in after[:len(peers)]]
        for item in after:
            assert item['State']['Health']['Status'] == 'healthy', item['Name']
            ports = item['HostConfig']['PortBindings'] or {}
            if item['Name'] == '/roamly-cloud-gateway-1':
                assert set(ports) == {'8080/tcp'} and all(p['HostPort'] == '18080' for p in ports['8080/tcp'])
            else:
                assert not ports, item['Name']
        for old, current in zip(original, after[-2:]):
            assert old['Id'] != current['Id'] and current['Image'] == deployment['imageId']
            assert sorted(old['Mounts'], key=lambda m: m['Destination']) == sorted(current['Mounts'], key=lambda m: m['Destination'])
        gateway_checks = {}
        for path, expected in [('/actuator/health/readiness', 200),
                               ('/api/v1/users/me', 401),
                               ('/api/v1/admin/audit-logs', 401),
                               ('/internal/v1/admins/session', 404)]:
            try:
                response = urllib.request.urlopen(f'http://{HOST}:18080{path}', timeout=15)
            except urllib.error.HTTPError as error:
                response = error
            with response:
                assert response.status == expected, (path, response.status)
                gateway_checks[path] = response.status
        evidence = dict(gitSha=deployment['gitSha'], imageId=deployment['imageId'],
            verifiedAt=datetime.now(timezone.utc).isoformat(), sendStatus='SEND_OK',
            topic='roamly-verification', testMessageKey=key, queriedMessage=rows[0],
            recreatedBothContainers=True, sameStoredMessageAfterRecreation=True,
            applicationContainersUnchanged=True, healthyServices=peers + SERVICES,
            gatewayChecks=gateway_checks,
            publishedPorts={'gateway': [18080]}, businessOutboxConsumed=False,
            notVerified=['ACL', 'business consumer deduplication', 'delay', 'DLQ', 'cross-version rollback'])
        (ROOT / 'docs/verification/rocketmq-runtime.json').write_text(json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
        print('PASS: real send/query, stored message survives both container recreations; only Gateway publishes 18080.')


if __name__ == '__main__':
    main()
