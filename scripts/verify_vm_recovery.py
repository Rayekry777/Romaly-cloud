"""Read-only post-reboot checks against authoritative VM release manifests."""
from datetime import datetime, timezone
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import time
import urllib.error
import urllib.request

from remote import connect, HOST, REMOTE_ROOT
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
SERVICES = ('gateway', 'identity', 'merchant', 'platform', 'content',
            'product', 'trade', 'finance', 'support')
INFRA = ('mysql', 'redis', 'nacos', 'rocketmq-broker', 'rocketmq-nameserver',
         'seata-server', 'seaweedfs', 'xxl-job-admin', 'prometheus', 'grafana',
         'alertmanager', 'loki', 'alloy', 'tempo')
METHODS = {'get', 'post', 'put', 'patch', 'delete', 'head', 'options', 'trace'}


def capture(ssh, command):
    """Capture fixed diagnostic commands without printing remote error bodies."""
    _, out, err = ssh.exec_command(command, timeout=30)
    value = out.read().decode('utf-8')
    err.read()
    if out.channel.recv_exit_status():
        raise RuntimeError('Remote recovery diagnostic command failed')
    return value


def snapshot(ssh):
    """Emit only allowlisted inspect fields; never export environment variables."""
    template = ('{"name":{{json .Name}},"imageId":{{json .Image}},'
                '"running":{{json .State.Running}},"oomKilled":{{json .State.OOMKilled}},'
                '"restartCount":{{json .RestartCount}},'
                '"health":{{if .State.Health}}{{json .State.Health.Status}}{{else}}null{{end}},'
                '"readOnlyRoot":{{json .HostConfig.ReadonlyRootfs}},'
                '"ports":{{json .NetworkSettings.Ports}}}')
    names = capture(ssh, "docker ps -aq --filter label=com.docker.compose.project=roamly-cloud").split()
    if not names or any(not value.isalnum() for value in names):
        raise RuntimeError('No valid project containers found')
    command = "docker inspect --format '" + template + "' " + ' '.join(names)
    return {item['name'].removeprefix('/roamly-cloud-').removesuffix('-1'): item
            for item in (json.loads(line) for line in capture(ssh, command).splitlines())}


def validate_snapshot(containers, manifests):
    """Fail closed on missing services, wrong images, unsafe ports or failed health."""
    errors = []
    for name in (*SERVICES, *INFRA):
        state = containers.get(name)
        if not state:
            errors.append(name + ': missing container')
            continue
        if not state['running'] or state['health'] not in (None, 'healthy'):
            errors.append(name + ': not ready')
        if name in SERVICES and state['health'] != 'healthy':
            errors.append(name + ': application health check required')
        if state['oomKilled']:
            errors.append(name + ': OOM reported')
        if name in SERVICES:
            if state['imageId'] != manifests[name]['imageId']:
                errors.append(name + ': differs from authoritative release image')
            if not state['readOnlyRoot']:
                errors.append(name + ': writable application root')
    published = []
    for name, state in containers.items():
        for port, bindings in (state['ports'] or {}).items():
            for binding in bindings or []:
                published.append((name, port, binding['HostPort']))
    if not published or any(value != ('gateway', '8080/tcp', '18080') for value in published):
        errors.append('Published ports differ from Gateway-only 18080 contract')
    return errors


def operations(document):
    return {(method, path, operation.get('operationId'))
            for path, item in document['paths'].items()
            for method, operation in item.items() if method in METHODS}


def http_get(url, expected=200):
    request = urllib.request.Request(url, headers={'Accept': 'application/json'})
    # A host HTTP proxy must not change results for the private VM/SSH tunnel.
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    try:
        with opener.open(request, timeout=25) as response:
            status, body = response.status, response.read()
    except urllib.error.HTTPError as error:
        status, body = error.code, error.read()
    if status != expected:
        raise AssertionError('HTTP status mismatch: expected ' + str(expected) + ', got ' + str(status))
    return body


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--refresh-identity-contract', action='store_true',
        help='Refresh the stale export only for the two reviewed identity internal GET additions')
    options = parser.parse_args()
    evidence = {'verifiedAt': datetime.now(timezone.utc).isoformat(),
        'sourceBaseGitSha': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT,
                                                text=True).strip(),
        'toolingSha256': hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
        'readOnlyRemoteChecks': True, 'allPassed': False,
        'checks': [], 'notVerified': ['financial invariants and full business parity',
            'power-loss durability', 'cross-version rollback', 'multi-instance recovery']}
    destination = ROOT / 'docs/verification/vm-reboot-recovery.json'
    try:
        with connect() as ssh:
            manifests = {}
            with ssh.open_sftp() as sftp:
                for name in SERVICES:
                    with sftp.open(REMOTE_ROOT + '/' + name + '-verified.json') as stream:
                        current = json.loads(stream.read())
                    manifests[name] = {'imageId': current['imageId'], 'gitSha': current['gitSha']}
            evidence['releases'] = manifests
            deadline = time.monotonic() + 240
            while True:
                states = snapshot(ssh)
                errors = validate_snapshot(states, manifests)
                if not errors or time.monotonic() >= deadline:
                    break
                print('Waiting for recovery: ' + '; '.join(errors), flush=True)
                time.sleep(5)
            evidence['containers'] = states
            if errors:
                raise AssertionError('; '.join(errors))
            evidence['checks'].append('23 required containers ready; nine application images match authoritative VM manifests')
            evidence['checks'].append('application roots read-only; no OOM; only Gateway 18080 published')
            evidence['openApiOperations'] = {}
            for name in SERVICES:
                if name == 'gateway':
                    continue
                with forward(ssh, container_ip(ssh, 'roamly-cloud-' + name + '-1'), 8080) as port:
                    actual = json.loads(http_get('http://127.0.0.1:' + str(port) + '/v3/api-docs'))
                baseline_path = ROOT / ('docs/openapi/' + name + '-deployed.json')
                baseline = json.loads(baseline_path.read_text(encoding='utf-8'))
                if name == 'identity' and options.refresh_identity_contract:
                    allowed = {
                        ('get', '/internal/v1/admins/{adminId}/authority', 'InternalAdminController_authority'),
                        ('get', '/internal/v1/consumers/{userId}/content-profile', 'InternalConsumerController_contentProfile')}
                    added = operations(actual) - operations(baseline)
                    removed = operations(baseline) - operations(actual)
                    if removed or added != allowed:
                        raise AssertionError('Identity refresh differs from reviewed internal additions')
                    baseline_path.write_text(json.dumps(actual, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
                    baseline = actual
                    evidence['refreshedIdentityOperations'] = sorted(allowed)
                if operations(actual) != operations(baseline):
                    raise AssertionError(name + ': OpenAPI operation surface changed')
                evidence['openApiOperations'][name] = len(operations(actual))
            evidence['checks'].append('eight actual service OpenAPI method/path/operationId sets match deployed contracts')
            base = 'http://' + HOST + ':18080'
            for path, status in (('/api/v1/cities', 200), ('/api/v1/sections', 200),
                    ('/internal/v1/admins/session', 404), ('/api/internal/v1/admins/session', 404),
                    ('/actuator/health', 404), ('/actuator/prometheus', 404)):
                http_get(base + path, status)
            evidence['checks'].append('Gateway city/section routes available; internal and actuator paths hidden')
            final = snapshot(ssh)
            errors = validate_snapshot(final, manifests)
            if errors or any(final[name]['restartCount'] != states[name]['restartCount'] for name in states):
                raise AssertionError('Container restarted or became unsafe during recovery verification')
            evidence['checks'].append('no container restarts during HTTP and OpenAPI verification')
            evidence['allPassed'] = True
    except Exception as error:
        # Do not put tokens, arbitrary response bodies or transport credentials in evidence.
        evidence['failureType'] = type(error).__name__
        raise
    finally:
        destination.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({'allPassed': True, 'checks': len(evidence['checks']),
                      'openApiOperations': evidence['openApiOperations']}, indent=2))


if __name__ == '__main__':
    main()
