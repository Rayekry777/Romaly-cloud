"""Add a separate admin verification key without replacing any existing environment."""
import hashlib
import json
from internal_service_env import ensure_internal_service_env
from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_admin_service_env(client):
    consumer_env = ensure_internal_service_env(client)
    directory = REMOTE_ROOT + '/internal-admin'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing admin identity configuration differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Admin identity configuration requires mode 600')

        path = directory + '/credentials.json'
        try:
            with sftp.open(path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate('roamly-admin-verification', 'admin-verification-v1', ['identity.admin.verify'])
            credentials = dict(privateKey=private, trustedKeys=json.loads(trust))
            immutable(path, json.dumps(credentials))
        if sftp.stat(path).st_mode & 0o077:
            raise RuntimeError('Admin credential permissions must be 600')
        with sftp.open(consumer_env) as stream:
            existing = json.loads(stream.read().decode().split('=', 1)[1])
        if existing.keys() & credentials['trustedKeys'].keys():
            raise RuntimeError('Admin key ID conflicts with an existing service identity')
        combined = dict(existing, **credentials['trustedKeys'])
        content = 'INTERNAL_TRUSTED_KEYS_JSON=' + json.dumps(combined, separators=(',', ':'), sort_keys=True) + '\n'
        receiver_env = directory + '/identity-' + hashlib.sha256(content.encode()).hexdigest()[:16] + '.env'
        immutable(receiver_env, content)
        immutable(directory + '/verification.env',
            'INTERNAL_PRIVATE_KEY=' + credentials['privateKey'] + '\n'
            'RAY_INTERNAL_CALLER=roamly-admin-verification\n'
            'RAY_INTERNAL_KEY_ID=admin-verification-v1\n')
    return receiver_env
