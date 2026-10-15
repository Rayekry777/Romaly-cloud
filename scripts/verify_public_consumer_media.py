"""Verify the monolith-compatible consumer media path through the deployed Gateway."""
from datetime import datetime, timezone
import json
from pathlib import Path
import uuid

from business_media_scenarios import _png
from remote import connect, HOST, REMOTE_ROOT
from verify_platform_review_media import _register, _request, _upload


ROOT = Path(__file__).resolve().parents[1]
GATEWAY_ROOT = f'http://{HOST}:18080'
GATEWAY_API = GATEWAY_ROOT + '/api'


token, owner_id = _register(GATEWAY_API)
content = _png(2, 1)
try:
    uploaded = _upload(GATEWAY_API, token, content=content)['data']
    path = uploaded['path']
    if not path.startswith(f'/media/user/review/{owner_id}/'):
        raise AssertionError('Uploaded consumer media path changed')

    actual, headers = _request('GET', GATEWAY_ROOT + path, 200)
    if actual != content:
        raise AssertionError('Gateway public consumer media bytes changed')
    if headers.get('content-type') != 'image/png':
        raise AssertionError('Gateway public consumer media MIME type changed')
    if headers.get('content-length') != str(len(content)):
        raise AssertionError('Gateway public consumer media length changed')
    if ('public' not in headers.get('cache-control', '')
            or 'max-age=604800' not in headers.get('cache-control', '')):
        raise AssertionError('Gateway public consumer media cache policy changed')
    if headers.get('x-content-type-options') != 'nosniff':
        raise AssertionError('Gateway public consumer media sniffing protection changed')

    _request('GET', GATEWAY_ROOT + '/api' + path, 404)
    _request('GET', GATEWAY_ROOT + path + '/extra', 404)
    _request('POST', GATEWAY_ROOT + path, 404)

    _request('DELETE', GATEWAY_API + '/v1/media/images/' + uploaded['id'], 204,
             headers={'Authorization': 'Bearer ' + token})
    _request('GET', GATEWAY_ROOT + path, 404)
    unknown = f'/media/user/review/{owner_id}/2099/12/{uuid.uuid4()}.png'
    _request('GET', GATEWAY_ROOT + unknown, 404)
finally:
    _request('DELETE', GATEWAY_API + '/v1/auth/session', 204,
             headers={'Authorization': 'Bearer ' + token})

with connect() as ssh:
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/platform-verified.json') as stream:
            platform = json.loads(stream.read())
        with sftp.open(REMOTE_ROOT + '/gateway-verified.json') as stream:
            gateway = json.loads(stream.read())
    _, output, _ = ssh.exec_command("docker ps --format '{{.Names}}|{{.Ports}}'")
    published = [line for line in output.read().decode().splitlines()
                 if '0.0.0.0:' in line or '[::]:' in line]
    if (len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|')
            or '18080' not in published[0]):
        raise AssertionError('Published port isolation changed')

    verified_at = datetime.now(timezone.utc).isoformat()
    platform.update(gatewayGitSha=gateway['gitSha'],
                    reviewMediaPublicContentImplemented=True,
                    reviewMediaPublicContentGatewayVerified=True,
                    reviewMediaPublicContentVerifiedAt=verified_at)
    gateway.update(publicConsumerMediaRouteVerified=True,
                   publicConsumerMediaRouteVerifiedAt=verified_at)
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/platform-verified.json', 'w') as stream:
            stream.write(json.dumps(platform, ensure_ascii=False, indent=2))
        with sftp.open(REMOTE_ROOT + '/gateway-verified.json', 'w') as stream:
            stream.write(json.dumps(gateway, ensure_ascii=False, indent=2))

(ROOT / 'docs/verification/platform-deployment.json').write_text(
    json.dumps(platform, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
(ROOT / 'docs/verification/gateway-deployment.json').write_text(
    json.dumps(gateway, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
evidence = {
    'platformGitSha': platform['gitSha'],
    'gatewayGitSha': gateway['gitSha'],
    'verifiedAt': verified_at,
    'transport': 'VM_GATEWAY_NACOS_PLATFORM_SEAWEEDFS_S3',
    'checks': [
        'uploaded path keeps the monolith /media/user/review shape',
        'anonymous root-path GET returns the exact uploaded bytes',
        'MIME type and content length match the stored asset',
        'public seven-day cache and nosniff headers are present',
        '/api-prefixed, extra-segment and POST variants are rejected',
        'deleted and unknown media return 404',
        'only Gateway publishes host port 18080'
    ],
    'temporaryMediaReadable': True,
    'deletedMediaHidden': True,
    'openApiOperationAdded': False,
    'secretsStored': False
}
(ROOT / 'docs/verification/platform-public-consumer-media.json').write_text(
    json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
print('PASS: public consumer media matches the monolith path through Gateway.')
