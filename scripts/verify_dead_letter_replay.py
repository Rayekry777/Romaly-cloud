"""Verify restricted dead-letter replay preserves eventId and remains idempotent when repeated."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import secrets
import time
import uuid

import pymysql

from deploy_rocketmq import admin
from remote import connect, REMOTE_ROOT
from rocketmq_security import ensure_security, SECURITY
from vm_tunnel import container_ip, forward

ROOT = Path(__file__).resolve().parents[1]


def run_probe(ssh, image, credentials_file, mode, event_id, object_id=None):
    suffix = f' {object_id}' if object_id is not None else ''
    command = (f'docker run --rm --network roamly-cloud_default --memory 384m --read-only '
        f'--cap-drop ALL --security-opt no-new-privileges:true --tmpfs /tmp:rw,noexec,nosuid,size=32m '
        f'--mount type=bind,source={SECURITY}/{credentials_file},target=/run/roamly/credentials.json,readonly '
        f'{image} {mode} {event_id}{suffix}')
    _, out, err = ssh.exec_command(command, timeout=180)
    output = out.read().decode(); errors = err.read().decode()
    code = out.channel.recv_exit_status()
    if code:
        failure = re.search(r'检查失败，mode=([^\r\n]+)', output + errors)
        raise RuntimeError(f'{mode} failed: ' + (failure.group(1) if failure else 'sanitized diagnostic unavailable'))
    matches = re.findall(r'ROAMLY_PROBE_RESULT (\{[^\r\n]+\})', output)
    if len(matches) != 1:
        raise RuntimeError(f'{mode} did not emit exactly one result')
    return json.loads(matches[0])


def wait_platform(database, event_id, admin_id):
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        with database.cursor() as cursor:
            cursor.execute("SELECT COUNT(*) FROM event_consumption WHERE consumer_name='roamly-platform-audit' AND event_id=%s", (event_id,))
            inbox = cursor.fetchone()[0]
            cursor.execute("SELECT COUNT(*) FROM operation_audit_log WHERE action='ADMIN_LOGIN' AND object_type='ADMIN_USER' AND object_id=%s", (admin_id,))
            facts = cursor.fetchone()[0]
        if inbox == 1 and facts == 1:
            return inbox, facts
        time.sleep(.5)
    raise RuntimeError('replayed event did not commit platform Inbox and audit fact')


def main():
    values = dict(line.split('=', 1) for line in (ROOT / '.runtime/cloud.env').read_text().splitlines() if '=' in line)
    acl = json.loads((ROOT / 'docs/verification/rocketmq-acl.json').read_text(encoding='utf-8'))
    event_id = str(uuid.uuid4())
    with connect() as ssh:
        ensure_security(ssh)
        with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/platform-verified.json') as stream:
            platform_deployment = json.loads(stream.read())
        with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port, \
                pymysql.connect(host='127.0.0.1', port=port, user='roamly_identity',
                    password=values['IDENTITY_DB_PASSWORD'], database='roamly_identity', autocommit=True) as identity, \
                pymysql.connect(host='127.0.0.1', port=port, user='roamly_platform',
                    password=values['PLATFORM_DB_PASSWORD'], database='roamly_platform', autocommit=True) as platform:
            fixture = 'mq-replay-' + secrets.token_hex(8)
            with identity.cursor() as cursor:
                cursor.execute('INSERT INTO admin_user(username,password_hash,display_name,role,status,force_password_change,version) '
                    "VALUES (%s,%s,%s,'PLATFORM_ADMIN','ACTIVE',0,0)",
                    (fixture, '$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO', '死信重放验收'))
                admin_id = str(cursor.lastrowid)
            seeded = run_probe(ssh, acl['probeImageId'], 'platform-dead-letter.json',
                'seed-dead-letter', event_id, admin_id)
            first = run_probe(ssh, acl['probeImageId'], 'dead-letter-replayer.json',
                'replay-dead-letter', event_id)
            inbox, facts = wait_platform(platform, event_id, admin_id)
            second = run_probe(ssh, acl['probeImageId'], 'dead-letter-replayer.json',
                'replay-dead-letter', event_id)
            time.sleep(2)
            stable_inbox, stable_facts = wait_platform(platform, event_id, admin_id)
        domain_query = admin(ssh, ['queryMsgByKey', '-n', 'rocketmq-nameserver:9876',
            '-t', 'roamly-domain-event', '-k', event_id])
        domain_rows = re.findall(r'^([A-Fa-f0-9]{32,})\s+(\d+)\s+(\d+)\s*$', domain_query, re.MULTILINE)
        if len(domain_rows) != 2:
            raise RuntimeError('two explicit replays were not queryable under the original eventId')
        platform_deployment.update(manualDeadLetterReplayImplemented=True,
            manualDeadLetterReplayPreservesEventId=True, manualDeadLetterReplayDedupVerified=True)
        with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/platform-verified.json', 'w') as stream:
            stream.write(json.dumps(platform_deployment, indent=2) + '\n')
        (ROOT / 'docs/verification/platform-deployment.json').write_text(
            json.dumps(platform_deployment, indent=2) + '\n', encoding='utf-8')
        evidence = dict(probeGitSha=acl['probeGitSha'], probeImageId=acl['probeImageId'],
            verifiedAt=datetime.now(timezone.utc).isoformat(), eventId=event_id,
            deadLetterSeedChecks=seeded['checks'], firstReplayChecks=first['checks'],
            secondReplayChecks=second['checks'], replayedBrokerMessages=len(domain_rows),
            inboxRows=inbox, auditFacts=facts, stableInboxRows=stable_inbox,
            stableAuditFacts=stable_facts, originalEventIdPreserved=True,
            repeatReplayDeduplicated=True, noDatabaseCredentialsInReplayer=True,
            notVerified=['replay approval workflow', 'dead-letter retention and alerting',
                'replay of other event types', 'power failure during replay'])
        (ROOT / 'docs/verification/dead-letter-replay.json').write_text(
            json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
        print('PASS: restricted replay preserved eventId; repeating replay kept one Inbox row and one audit fact.')


if __name__ == '__main__':
    main()
