"""Create an immutable merchant receiver trust file for the existing platform service identity."""
import hashlib
import json
from platform_service_env import ensure_platform_service_env
from remote import REMOTE_ROOT


def ensure_merchant_service_env(client):
    _, caller = ensure_platform_service_env(client)
    directory = REMOTE_ROOT + '/merchant-identity'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)
        with sftp.open(REMOTE_ROOT + '/platform-identity/credentials.json') as stream:
            credentials = json.loads(stream.read())
        source = credentials['trustedKeys']['platform-v1']
        trust = {'platform-v1': {
            'caller': source['caller'],
            'publicKey': source['publicKey'],
            'scopes': ['merchant.session.verify']
        }}
        content = 'INTERNAL_TRUSTED_KEYS_JSON=' + json.dumps(trust, separators=(',', ':'), sort_keys=True) + '\n'
        path = directory + '/merchant-' + hashlib.sha256(content.encode()).hexdigest()[:16] + '.env'
        try:
            with sftp.open(path) as stream:
                if stream.read().decode() != content:
                    raise RuntimeError('Merchant trust configuration differs; refusing overwrite')
        except FileNotFoundError:
            with sftp.open(path, 'wx') as stream:
                sftp.chmod(path, 0o600)
                stream.write(content)
        if sftp.stat(path).st_mode & 0o077:
            raise RuntimeError('Merchant trust configuration requires mode 600')
    return path, caller
