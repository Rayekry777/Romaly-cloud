"""Verify real ACL 2.0 and production transport through separate least-privilege VM probes."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import subprocess
import uuid
from remote import connect, REMOTE_ROOT
from deploy_rocketmq import capture, compose_command, wait_registered, SERVICES
from rocketmq_security import ensure_security, SECURITY
from verify_rocketmq import wait_message

ROOT = Path(__file__).resolve().parents[1]


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    pending = subprocess.check_output(['git', 'status', '--porcelain', '--',
        'roamly-infrastructure', 'verification/rocketmq-probe', 'deploy/Dockerfile.rocketmq-probe',
        'scripts/verify_rocketmq_acl.py', 'scripts/rocketmq_security.py'], cwd=ROOT, text=True)
    if pending.strip():
        raise RuntimeError('Commit probe sources before verification')
    jar = ROOT / 'verification/rocketmq-probe/target/rocketmq-probe-1.0.0-SNAPSHOT.jar'
    if not jar.exists():
        raise RuntimeError('Package the probe before VM verification')
    with connect() as ssh:
        secrets = ensure_security(ssh)
        with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/rocketmq-verified.json') as stream:
            deployment = json.loads(stream.read())
        if not deployment.get('acl2Configured'):
            raise RuntimeError('Deploy the ACL-enabled broker first')
        peers = ['mysql', 'redis', 'nacos', 'gateway', 'identity', 'platform']
        names = ['roamly-cloud-' + s + '-1' for s in peers + SERVICES]
        before = json.loads(capture(ssh, 'docker inspect ' + ' '.join(names)))
        if any(c['Image'] != deployment['imageId'] for c in before[-2:]):
            raise RuntimeError('Broker image differs from verified deployment')
        historical = json.loads((ROOT / 'docs/verification/rocketmq-runtime.json').read_text(encoding='utf-8'))
        old_rows = wait_message(ssh, historical['testMessageKey'])
        assert list(old_rows[0]) == historical['queriedMessage']
        release = REMOTE_ROOT + '/releases/' + sha + '/rocketmq-probe'
        with ssh.open_sftp() as sftp:
            for directory in [REMOTE_ROOT + '/releases/' + sha, release]:
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            sftp.put(str(jar), release + '/application.jar')
            sftp.put(str(ROOT / 'deploy/Dockerfile.rocketmq-probe'), release + '/Dockerfile')
        capture(ssh, f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={deployment["baseImage"]} '
            f'--label org.opencontainers.image.revision={sha} -t roamly-rocketmq-probe:{sha} .')
        image = json.loads(capture(ssh, f'docker image inspect roamly-rocketmq-probe:{sha}'))[0]['Id']
        assert re.fullmatch(r'sha256:[a-f0-9]{64}', image)

        def probe(mode, event_id):
            role = {'bootstrap': 'bootstrap', 'send': 'producer', 'consume': 'consumer',
                    'merchant-realtime': 'merchant-realtime', 'product-audit': 'product-audit',
                    'trade-audit': 'trade-audit',
                    'order-delay-producer-acl': 'trade-order-delay-producer',
                    'order-delay-consumer-acl': 'trade-order-delay-consumer'}[mode]
            command = (f'docker run --rm --network roamly-cloud_default --memory 384m --read-only '
                f'--cap-drop ALL --security-opt no-new-privileges:true --tmpfs /tmp:rw,noexec,nosuid,size=32m '
                f'--mount type=bind,source={SECURITY}/{role}.json,target=/run/roamly/credentials.json,readonly '
                f'{image} {mode} {event_id}')
            # Don't surface SDK exception output; it can include signed request headers.
            _, out, err = ssh.exec_command(command, timeout=180)
            output = out.read().decode(); errors = err.read().decode()
            if any(value in output + errors for value in secrets.values()):
                raise RuntimeError('Probe emitted credential material; raw output withheld')
            code = out.channel.recv_exit_status()
            failure = re.search(r'检查失败，mode=([^\r\n]+)', output + errors)
            if code:
                safe = failure.group(1) if failure else 'no sanitized diagnostic'
                raise RuntimeError(f'ACL probe {mode} exited {code}: {safe}')
            matches = re.findall(r'ROAMLY_PROBE_RESULT (\{[^\r\n]+\})', output)
            if len(matches) != 1:
                raise RuntimeError('ACL probe did not emit exactly one result')
            result = json.loads(matches[0])
            print('PASS: ' + mode + ': ' + ', '.join(result['checks']), flush=True)
            return result

        event_id = str(uuid.uuid4())
        results = [probe('bootstrap', event_id), probe('send', event_id), probe('consume', event_id),
                   probe('merchant-realtime', str(uuid.uuid4())),
                   probe('product-audit', str(uuid.uuid4())),
                   probe('trade-audit', str(uuid.uuid4())),
                   probe('order-delay-producer-acl', str(uuid.uuid4())),
                   probe('order-delay-consumer-acl', str(uuid.uuid4()))]
        command = compose_command(deployment['release'])
        try:
            capture(ssh, command + ' up -d --force-recreate --wait --wait-timeout 180 ' + ' '.join(SERVICES))
            wait_registered(ssh)
            # No re-bootstrap: the original accounts, policies and message must persist in the volume.
            results.append(probe('consume', event_id))
            results.append(probe('send', str(uuid.uuid4())))
            results.append(probe('merchant-realtime', str(uuid.uuid4())))
            results.append(probe('product-audit', str(uuid.uuid4())))
            results.append(probe('trade-audit', str(uuid.uuid4())))
            results.append(probe('order-delay-producer-acl', str(uuid.uuid4())))
            results.append(probe('order-delay-consumer-acl', str(uuid.uuid4())))
            assert wait_message(ssh, historical['testMessageKey']) == old_rows
        finally:
            capture(ssh, command + ' up -d --wait --wait-timeout 180 ' + ' '.join(SERVICES))
        after = json.loads(capture(ssh, 'docker inspect ' + ' '.join(names)))
        assert [c['Id'] for c in before[:6]] == [c['Id'] for c in after[:6]]
        for old, current in zip(before[-2:], after[-2:]):
            assert old['Id'] != current['Id']
            assert sorted(old['Mounts'], key=lambda m: m['Destination']) == sorted(current['Mounts'], key=lambda m: m['Destination'])
        for container in after:
            assert container['State']['Health']['Status'] == 'healthy'
            ports = container['HostConfig']['PortBindings'] or {}
            if container['Name'] == '/roamly-cloud-gateway-1':
                assert set(ports) == {'8080/tcp'} and all(p['HostPort'] == '18080' for p in ports['8080/tcp'])
            else:
                assert not ports
        # Restrict log access and report only booleans, never secret-bearing source output.
        logs = capture(ssh, 'docker exec roamly-cloud-rocketmq-broker-1 sh -c '
            "'tail -n 200 /home/rocketmq/logs/rocketmqlogs/broker.log /home/rocketmq/logs/rocketmqlogs/auth_audit.log'")
        assert not any(secret in logs for secret in secrets.values()), 'Credential found in restricted broker logs'
        evidence = dict(probeGitSha=sha, probeImageId=image, brokerGitSha=deployment['gitSha'],
            verifiedAt=datetime.now(timezone.utc).isoformat(), aclVersion=2, results=results,
            scopedCredentialsOnly=True, noBusinessDatabaseAccess=True, originalMessagePreserved=True,
            credentialsAndPoliciesSurviveRecreation=True, applicationContainersUnchanged=True,
            healthyServices=peers + SERVICES, publishedPorts={'gateway': [18080]},
            credentialsAbsentFromProbeAndRestrictedBrokerLogs=True,
            orderDelayTopicType='DELAY', orderDelayAclVerified=True,
            tradeAuditAclVerified=True,
            notVerified=['order-delay business Outbox/Inbox integration', 'order-delay delivery timing', 'DLQ',
                'NameServer client authentication', 'TLS', 'cross-version broker rollback', 'power failure'])
        (ROOT / 'docs/verification/rocketmq-acl.json').write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        deployment.update(aclImplemented=True, authorizationVerified=True, persistenceRecoveryVerified=True)
        with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/rocketmq-verified.json', 'w') as stream:
            stream.write(json.dumps(deployment, indent=2) + '\n')
        (ROOT / 'docs/verification/rocketmq-deployment.json').write_text(json.dumps(deployment, indent=2) + '\n', encoding='utf-8')


if __name__ == '__main__':
    main()
