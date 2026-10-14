"""Verify merchant rejects forged proofs and rate-limits one TCP client despite spoofed headers."""
from datetime import datetime, timezone
import json
from pathlib import Path
import time
import urllib.error
import urllib.request

from remote import connect, HOST, REMOTE_ROOT
from vm_tunnel import container_ip, forward

ROOT = Path(__file__).resolve().parents[1]


def request(url, body=None, headers=None, expected=200):
    values = {'Content-Type': 'application/json', **(headers or {})}
    call = urllib.request.Request(url,
        data=None if body is None else json.dumps(body).encode(), headers=values,
        method='GET' if body is None else 'POST')
    try:
        response = urllib.request.urlopen(call, timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        value = json.loads(raw) if raw else None
        assert response.status == expected, (response.status, value.get('code') if value else None)
        return value


with connect() as ssh:
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/merchant-verified.json') as stream:
        deployment = json.loads(stream.read())
    image = ssh.exec_command("docker inspect roamly-cloud-merchant-1 --format '{{.Image}}'")[1]
    image_id = image.read().decode().strip()
    assert image_id == deployment['imageId']

    with forward(ssh, container_ip(ssh, 'roamly-cloud-merchant-1'), 8080) as port:
        forged = request(f'http://127.0.0.1:{port}/v1/cities', headers={
            'X-Roamly-Internal-Client-Address': '203.0.113.8',
            'X-Roamly-Internal-Client-Proof': 'invalid',
            'X-Roamly-Request-Id': 'forged-proof-check'
        }, expected=401)
        assert forged['code'] == 'INVALID_GATEWAY_PROOF'

    phone = '134' + str(time.time_ns())[-8:]
    statuses = []
    codes = []
    for attempt in range(1, 6):
        expected = 429 if attempt == 5 else 401
        value = request(f'http://{HOST}:18080/api/v1/merchant/auth/password-sessions',
            body={'phone': phone, 'password': 'WrongPass9'},
            headers={
                'X-Forwarded-For': f'203.0.113.{attempt}',
                'Forwarded': f'for=198.51.100.{attempt}',
                'X-Real-IP': f'192.0.2.{attempt}',
                'X-Roamly-Internal-Client-Address': f'203.0.113.{attempt}',
                'X-Roamly-Internal-Client-Proof': 'invalid',
                'X-Roamly-Request-Id': f'forged-external-{attempt}'
            }, expected=expected)
        statuses.append(expected)
        codes.append(value['code'])
    assert codes == ['AUTHENTICATION_FAILED'] * 4 + ['PASSWORD_LOGIN_LIMITED']

evidence = {
    'gitSha': deployment['gitSha'],
    'imageId': deployment['imageId'],
    'verifiedAt': datetime.now(timezone.utc).isoformat(),
    'directForgedProof': {'status': 401, 'code': 'INVALID_GATEWAY_PROOF'},
    'spoofedExternalHeaders': {
        'attemptStatuses': statuses,
        'attemptCodes': codes,
        'singleTrustedAddressBucket': True
    },
    'phoneOrCredentialsPersisted': False
}
(ROOT / 'docs/verification/merchant-gateway-address.json').write_text(
    json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
print('PASS: forged proof rejected; spoofed address headers cannot evade merchant password limits.')
