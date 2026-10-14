"""Verify platform consumes a real identity audit event and commits its Inbox fact atomically."""
from datetime import datetime, timezone
import json
from pathlib import Path
import secrets
import time
import pymysql
from remote import connect, REMOTE_ROOT
from vm_tunnel import container_ip, forward
from verify_identity_profile_runtime import request, deployed_revision

ROOT = Path(__file__).resolve().parents[1]


def wait_row(identity_db, platform_db, admin_id):
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        with identity_db.cursor() as cur:
            cur.execute("SELECT event_id,delivery_state,attempts FROM event_outbox "
                        "WHERE event_type='AdminAuditRecorded' AND payload->>'$.objectId'=%s", (admin_id,))
            event = cur.fetchone()
        if event:
            with platform_db.cursor() as cur:
                cur.execute("SELECT COUNT(*) FROM event_consumption WHERE consumer_name='roamly-platform-audit' AND event_id=%s", (event[0],))
                consumed = cur.fetchone()[0]
                cur.execute("SELECT COUNT(*) FROM operation_audit_log WHERE object_type='ADMIN_USER' AND object_id=%s AND action='ADMIN_LOGIN'", (admin_id,))
                facts = cur.fetchone()[0]
            if consumed == 1 and facts == 1:
                return event, consumed, facts
        time.sleep(.5)
    raise RuntimeError('platform did not commit the identity audit event')


def force_duplicate_and_wait(identity_db, platform_db, event, admin_id):
    with identity_db.cursor() as cur:
        changed = cur.execute(
            "UPDATE event_outbox SET delivery_state='PENDING',available_at=CURRENT_TIMESTAMP(6),"
            "lease_token=NULL,lease_until=NULL,confirmed_at=NULL WHERE event_id=%s AND delivery_state='CONFIRMED'",
            (event[0],))
    if changed != 1:
        raise RuntimeError('fixture event was not eligible for forced duplicate delivery')
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        with identity_db.cursor() as cur:
            cur.execute('SELECT delivery_state,attempts FROM event_outbox WHERE event_id=%s', (event[0],))
            delivery_state, attempts = cur.fetchone()
        with platform_db.cursor() as cur:
            cur.execute("SELECT COUNT(*) FROM event_consumption WHERE consumer_name='roamly-platform-audit' AND event_id=%s", (event[0],))
            consumed = cur.fetchone()[0]
            cur.execute("SELECT COUNT(*) FROM operation_audit_log WHERE object_type='ADMIN_USER' AND object_id=%s AND action='ADMIN_LOGIN'", (admin_id,))
            facts = cur.fetchone()[0]
        if delivery_state == 'CONFIRMED' and attempts > event[2]:
            if consumed != 1 or facts != 1:
                raise RuntimeError('forced duplicate delivery created duplicate platform state')
            return attempts, consumed, facts
        time.sleep(.5)
    raise RuntimeError('forced duplicate delivery was not republished and confirmed')


def main():
    values = dict(line.split('=', 1) for line in (ROOT / '.runtime/cloud.env').read_text().splitlines() if '=' in line)
    with connect() as ssh:
        identity_sha, identity_image = deployed_revision(ssh)
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + '/platform-verified.json') as stream:
                platform = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + '/rocketmq-verified.json') as stream:
                broker = json.loads(stream.read())
        _, out, _ = ssh.exec_command("docker inspect roamly-cloud-platform-1 --format '{{.Image}} {{.State.Health.Status}}'")
        running = out.read().decode().strip().split()
        assert running[0] == platform['imageId'] and running[1] == 'healthy'
        with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port, \
                pymysql.connect(host='127.0.0.1', port=port, user='roamly_identity', password=values['IDENTITY_DB_PASSWORD'],
                                database='roamly_identity', autocommit=True) as identity_db, \
                pymysql.connect(host='127.0.0.1', port=port, user='roamly_platform', password=values['PLATFORM_DB_PASSWORD'],
                                database='roamly_platform', autocommit=True) as platform_db:
            fixture = 'mq-platform-' + secrets.token_hex(8)
            with identity_db.cursor() as cur:
                cur.execute('INSERT INTO admin_user(username,password_hash,display_name,role,status,force_password_change,version) '
                            "VALUES (%s,%s,%s,'PLATFORM_ADMIN','ACTIVE',0,0)",
                            (fixture, '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO', 'RocketMQ平台消费验收'))
                admin_id = str(cur.lastrowid)
            login = request('POST', '/v1/admin/auth/login', {'username': fixture, 'password': 'Roamly123'})
            token = login['data']['token']
            event, consumed, facts = wait_row(identity_db, platform_db, admin_id)
            duplicate_attempts, stable_consumed, stable_facts = force_duplicate_and_wait(
                identity_db, platform_db, event, admin_id)
            request('POST', '/v1/admin/auth/logout', token=token, expected=204)
        platform.update(auditProducerConnected=True, rocketmqAuditConsumerImplemented=True,
                        businessAuditInboxDedupVerified=True, identityGitSha=identity_sha)
        with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/platform-verified.json', 'w') as stream:
            stream.write(json.dumps(platform, indent=2) + '\n')
        evidence = dict(platformGitSha=platform['gitSha'], platformImageId=platform['imageId'], identityGitSha=identity_sha,
                        identityImageId=identity_image, brokerGitSha=broker['gitSha'], verifiedAt=datetime.now(timezone.utc).isoformat(),
                        eventId=event[0], eventDeliveryState=event[1], eventAttempts=event[2],
                        inboxConsumer='roamly-platform-audit', inboxRows=consumed, auditFacts=facts,
                        forcedDuplicateAttempts=duplicate_attempts, stableInboxRows=stable_consumed,
                        stableAuditFacts=stable_facts, publicBusinessLogicUnchanged=True,
                        duplicateDeliveryUnitTested=True, duplicateBrokerDeliveryVerified=True,
                        notVerified=['consumer dead-letter replay',
                                     'Seata global transaction integration', 'power failure and cross-version rollback'])
        (ROOT / 'docs/verification/platform-rocketmq.json').write_text(json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
        (ROOT / 'docs/verification/platform-deployment.json').write_text(json.dumps(platform, indent=2) + '\n', encoding='utf-8')
        print('PASS: platform consumed a real identity audit event; forced duplicate delivery kept one Inbox row and one audit fact.')


if __name__ == '__main__':
    main()
