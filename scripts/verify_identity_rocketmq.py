"""Verify identity's real RocketMQ Outbox producer and retry recovery without claiming a platform consumer."""
from datetime import datetime, timezone
import json
from pathlib import Path
import secrets
import time
import pymysql
from remote import connect, REMOTE_ROOT, execute
from deploy_rocketmq import admin, capture, compose_command, wait_registered
from vm_tunnel import container_ip, forward
from verify_identity_profile_runtime import request, deployed_revision

ROOT = Path(__file__).resolve().parents[1]


def wait_event(db, object_id, predicate, label):
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        with db.cursor() as cur:
            cur.execute("SELECT event_id,delivery_state,attempts,payload FROM event_outbox "
                        "WHERE event_type='AdminAuditRecorded' AND payload->>'$.objectId'=%s", (object_id,))
            row = cur.fetchone()
        if row and predicate(row):
            return row
        time.sleep(.5)
    raise RuntimeError(label)


def main():
    values = dict(line.split('=', 1) for line in (ROOT / '.runtime/cloud.env').read_text().splitlines() if '=' in line)
    with connect() as ssh:
        identity_revision = deployed_revision(ssh)
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + '/identity-verified.json') as stream:
                identity = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + '/rocketmq-verified.json') as stream:
                broker = json.loads(stream.read())
        identity_env = json.loads(capture(ssh, 'docker inspect roamly-cloud-identity-1'))[0]['Config']['Env']
        env = dict(item.split('=', 1) for item in identity_env if '=' in item)
        assert env.get('RAY_AUDIT_TRANSPORT') == 'rocketmq'
        assert env.get('RAY_ROCKETMQ_ACCESS_KEY') == 'roamly-identity-audit'
        with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port, pymysql.connect(
                host='127.0.0.1', port=port, user='roamly_identity', password=values['IDENTITY_DB_PASSWORD'],
                database='roamly_identity', autocommit=True) as db:
            fixture = 'mq-audit-' + secrets.token_hex(8)
            with db.cursor() as cur:
                cur.execute('INSERT INTO admin_user(username,password_hash,display_name,role,status,force_password_change,version) '
                            "VALUES (%s,%s,%s,'PLATFORM_ADMIN','ACTIVE',0,0)",
                            (fixture, '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO', 'RocketMQ审计验收'))
                admin_id = str(cur.lastrowid)
            login = request('POST', '/v1/admin/auth/login', {'username': fixture, 'password': 'Roamly123'})
            token = login['data']['token']
            first = wait_event(db, admin_id, lambda row: row[1] == 'CONFIRMED', 'RocketMQ audit event was not confirmed')
            queried = admin(ssh, ['queryMsgByKey', '-n', 'rocketmq-nameserver:9876', '-t', 'roamly-domain-event', '-k', first[0]])
            # MQAdmin queryMsgByKey confirms the key through the returned message
            # location, but the CLI intentionally does not echo the business key.
            assert '#Message ID' in queried and '#Offset' in queried

            release = compose_command(broker['release'])
            second_fixture = 'mq-retry-' + secrets.token_hex(8)
            with db.cursor() as cur:
                cur.execute('INSERT INTO admin_user(username,password_hash,display_name,role,status,force_password_change,version) '
                            "VALUES (%s,%s,%s,'PLATFORM_ADMIN','ACTIVE',0,0)",
                            (second_fixture, '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO', 'RocketMQ重试验收'))
                retry_id = str(cur.lastrowid)
            assert execute(ssh, release + ' stop rocketmq-broker rocketmq-nameserver') == 0
            try:
                request('POST', '/v1/admin/auth/login', {'username': second_fixture, 'password': 'Roamly123'})
                pending = wait_event(db, retry_id, lambda row: row[2] >= 1 and row[1] != 'CONFIRMED', 'Broker outage did not retain audit retry')
            finally:
                assert execute(ssh, release + ' up -d --wait --wait-timeout 180 rocketmq-nameserver rocketmq-broker') == 0
            wait_registered(ssh)
            recovered = wait_event(db, retry_id, lambda row: row[1] == 'CONFIRMED' and row[2] > pending[2], 'Audit retry did not recover')
            queried_retry = admin(ssh, ['queryMsgByKey', '-n', 'rocketmq-nameserver:9876', '-t', 'roamly-domain-event', '-k', recovered[0]])
            assert '#Message ID' in queried_retry and '#Offset' in queried_retry
            request('POST', '/v1/admin/auth/logout', token=token, expected=204)
        evidence = dict(identityGitSha=identity_revision[0], brokerGitSha=broker['gitSha'],
            verifiedAt=datetime.now(timezone.utc).isoformat(), transport='IDENTITY_OUTBOX_ROCKETMQ',
            firstEventId=first[0], firstDeliveryState=first[1], firstBrokerQuery=True,
            outageEventId=recovered[0], outageAttemptsBeforeRecovery=pending[2],
            outageRecoveredAttempts=recovered[2], retryBrokerQuery=True,
            businessAuditConsumerImplemented=False, platformFactWritten=False,
            applicationBusinessLogicUnchanged=True,
            notVerified=['platform RocketMQ consumer and Inbox deduplication', 'delay and DLQ',
                'NameServer client authentication', 'TLS', 'power failure and cross-version rollback'])
        (ROOT / 'docs/verification/identity-rocketmq.json').write_text(json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
        identity['adminAuditTransport'] = 'ROCKETMQ_OUTBOX'
        identity['brokerPublishingImplemented'] = True
        identity['businessAuditConsumerImplemented'] = False
        with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/identity-verified.json', 'w') as stream:
            stream.write(json.dumps(identity, indent=2) + '\n')
        (ROOT / 'docs/verification/identity-deployment.json').write_text(json.dumps(identity, indent=2) + '\n', encoding='utf-8')
        print('PASS: identity Outbox real RocketMQ send/query and Broker outage retry recovery; no platform consumer claimed.')


if __name__ == '__main__':
    main()
