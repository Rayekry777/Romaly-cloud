"""Compare VM Gateway profile behavior to the captured isolated monolith.

The source revision comes from the deployed image, not the working tree HEAD.
"""
from datetime import datetime, timezone
import json
from pathlib import Path
import urllib.error
import urllib.request

from identity_profile_scenarios import exercise
from remote import connect, HOST, REMOTE_ROOT
from vm_tunnel import container_ip, forward

ROOT = Path(__file__).resolve().parents[1]


def request(method, path, body=None, token=None, expected=200):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    req = urllib.request.Request(f'http://{HOST}:18080/api{path}',
        data=None if body is None else json.dumps(body).encode(), headers=headers, method=method)
    try:
        response = urllib.request.urlopen(req, timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        value = json.loads(raw) if raw else None
        if expected is None:
            return response.status, value
        if response.status != expected:
            raise AssertionError(f'{method} {path}: expected {expected}, got {response.status}')
        return value


def deployed_revision(ssh):
    _, out, _ = ssh.exec_command("docker inspect roamly-cloud-identity-1 --format '{{.Image}}'")
    image_id = out.read().decode().strip()
    if out.channel.recv_exit_status() != 0:
        raise RuntimeError('Cannot inspect the running identity image')
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/identity-verified.json') as source:
        deployed = json.loads(source.read())
    if deployed['imageId'] != image_id:
        raise RuntimeError('Running identity differs from the verified deployment')
    return deployed['gitSha'], image_id


def verify_deployed_document(ssh):
    """Reach documentation through SSH only; no extra host port is published."""
    with forward(ssh, container_ip(ssh, 'roamly-cloud-identity-1'), 8080) as port:
        base = f'http://127.0.0.1:{port}'
        with urllib.request.urlopen(base + '/v3/api-docs', timeout=20) as response:
            document = json.load(response)
        for path, expected in [('/doc.html', 200), ('/v3/api-docs/swagger-config', 200),
                               ('/swagger-ui.html', 404), ('/swagger-ui/index.html', 404)]:
            try:
                response = urllib.request.urlopen(base + path, timeout=20)
            except urllib.error.HTTPError as error:
                response = error
            with response:
                assert response.status == expected, path
    local = json.loads((ROOT / 'docs/openapi/identity.json').read_text(encoding='utf-8'))
    assert set(document['paths']) == set(local['paths'])
    ids = set()
    for path, item in document['paths'].items():
        for method, operation in item.items():
            if method not in {'get', 'post', 'put', 'patch', 'delete'}:
                continue
            expected = local['paths'][path][method]
            assert operation['operationId'] == expected['operationId']
            assert operation['operationId'] not in ids
            ids.add(operation['operationId'])
            assert operation.get('security') == expected.get('security'), path
            assert set(operation['responses']) == set(expected['responses']), path

    def refs(node):
        if isinstance(node, dict):
            if '$ref' in node:
                assert node['$ref'].startswith('#/')
                target = document
                for key in node['$ref'][2:].split('/'):
                    target = target[key.replace('~1', '/').replace('~0', '~')]
            for value in node.values():
                refs(value)
        elif isinstance(node, list):
            for value in node:
                refs(value)

    refs(document)
    login = document['paths']['/v1/admin/auth/login']['post']
    assert login.get('security') == []
    assert login['responses']['401']['content']['application/json']['schema']['$ref'].endswith('/ErrorResult')
    for path, method in [('/v1/users/me/profile', 'get'), ('/v1/users/me/profile', 'put'),
                         ('/v1/users/me/nickname', 'put')]:
        assert document['paths'][path][method]['security'] == [{'BearerAuth': []}]
    assert document['info']['version'] == '1.0.0' and document['servers'] == [{'url': '/api'}]
    return document


if __name__ == '__main__':
    baseline = json.loads((ROOT / 'docs/baseline/identity-profile-samples.json').read_text(encoding='utf-8'))
    with connect() as ssh:
        revision = deployed_revision(ssh)
        document = verify_deployed_document(ssh)
        cases = exercise(request)
        if cases != baseline['cases']:
            raise AssertionError('Private-profile behavior differs from the captured monolith')
        if deployed_revision(ssh) != revision:
            raise RuntimeError('Identity was redeployed during verification')
    evidence = dict(gitSha=revision[0], imageId=revision[1], baselineCommit=baseline['sourceCommit'],
        verifiedAt=datetime.now(timezone.utc).isoformat(), transport='VM_GATEWAY_HTTP',
        gateway=f'http://{HOST}:18080/api/v1', cases=cases, allMatched=True,
        sensitiveDataStored=False, fullIdentityDomainImplemented=False)
    evidence['openApiVerified'] = ['deployed /v3/api-docs', 'Knife4j /doc.html', 'swagger-config',
        'alternate UI blocked', 'unique operation IDs', 'all local refs', 'Bearer security',
        'public administrator login and 401 ErrorResult', 'response status sets', 'metadata']
    (ROOT / 'docs/openapi/identity-deployed.json').write_text(
        json.dumps(document, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/identity-profile.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(f'PASS: {len(cases)} private-profile cases match the monolith through VM Gateway.')
