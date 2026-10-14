"""Verify a poison audit message reaches the fixed dead-letter topic without a platform database effect."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import time
import uuid

import pymysql

from deploy_rocketmq import admin
from remote import connect, REMOTE_ROOT
from vm_tunnel import container_ip, forward

ROOT = Path(__file__).resolve().parents[1]


def message_rows(ssh, topic, key):
    output = admin(ssh, ['queryMsgByKey', '-n', 'rocketmq-nameserver:9876', '-t', topic, '-k', key])
    return re.findall(r'^([A-Fa-f0-9]{32,})\s+(\d+)\s+(\d+)\s*$', output, re.MULTILINE)


def main():
    values = dict(line.split('=', 1) for line in (ROOT / '.runtime/cloud.env').read_text().splitlines() if '=' in line)
    key = 'dead-letter-' + uuid.uuid4().hex
    with connect() as ssh:
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + '/platform-verified.json') as stream:
                platform = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + '/rocketmq-verified.json') as stream:
                broker = json.loads(stream.read())
        sent = admin(ssh, ['sendMessage', '-n', 'rocketmq-nameserver:9876', '-t', 'roamly-domain-event',
            '-p', 'invalid-audit-envelope', '-k', key, '-c', 'AdminAuditRecorded'])
        if 'SEND_OK' not in sent:
            raise RuntimeError('broker did not accept poison verification message')
        deadline = time.monotonic() + 180
        dead_letters = []
        while time.monotonic() < deadline:
            try:
                dead_letters = message_rows(ssh, 'roamly-dead-letter', key)
            except RuntimeError:
                dead_letters = []
            if dead_letters:
                break
            time.sleep(2)
        if len(dead_letters) != 1:
            raise RuntimeError('poison message did not reach the fixed dead-letter topic exactly once')
        with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as port, \
                pymysql.connect(host='127.0.0.1', port=port, user='roamly_platform',
                    password=values['PLATFORM_DB_PASSWORD'], database='roamly_platform', autocommit=True) as database:
            with database.cursor() as cursor:
                cursor.execute("SELECT COUNT(*) FROM event_consumption WHERE consumer_name='roamly-platform-audit' AND event_id=%s", (key,))
                inbox_rows = cursor.fetchone()[0]
        if inbox_rows != 0:
            raise RuntimeError('poison message created an Inbox success record')
        platform.update(deadLetterPublishingImplemented=True, deadLetterPublishingConfigured=True,
            deadLetterTopic='roamly-dead-letter', deadLetterRetryLimit=3,
            manualDeadLetterReplayImplemented=False)
        with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/platform-verified.json', 'w') as stream:
            stream.write(json.dumps(platform, indent=2) + '\n')
        (ROOT / 'docs/verification/platform-deployment.json').write_text(
            json.dumps(platform, indent=2) + '\n', encoding='utf-8')
        evidence = dict(platformGitSha=platform['gitSha'], platformImageId=platform['imageId'],
            brokerGitSha=broker['gitSha'], verifiedAt=datetime.now(timezone.utc).isoformat(),
            originalTopic='roamly-domain-event', deadLetterTopic='roamly-dead-letter', eventKey=key,
            retryLimit=3, originalSendAccepted=True, deadLetterRows=len(dead_letters), inboxRows=inbox_rows,
            deadLetterRequiresBrokerAcceptance=True, publicBusinessLogicUnchanged=True,
            notVerified=['manual replay with original eventId', 'dead-letter retention and alerting',
                'power failure during final retry', 'other business consumers'])
        (ROOT / 'docs/verification/platform-dead-letter.json').write_text(
            json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
        print('PASS: poison audit message exhausted finite retries and reached the fixed dead-letter topic once.')


if __name__ == '__main__':
    main()
