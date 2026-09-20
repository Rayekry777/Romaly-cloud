"""Provision a dedicated platform caller and immutable merged identity trust file."""
import hashlib
import json
from internal_admin_env import ensure_admin_service_env
from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_platform_service_env(client):
    previous = ensure_admin_service_env(client)
    directory = REMOTE_ROOT + '/platform-identity'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing platform identity configuration differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            assert sftp.stat(path).st_mode & 0o077 == 0

        try:
            with sftp.open(directory + '/credentials.json') as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate('roamly-platform', 'platform-v1', ['identity.admin.verify'])
            credentials = dict(privateKey=private, trustedKeys=json.loads(trust))
            immutable(directory + '/credentials.json', json.dumps(credentials))
        assert sftp.stat(directory + '/credentials.json').st_mode & 0o077 == 0
        with sftp.open(previous) as stream:
            trust = json.loads(stream.read().decode().split('=', 1)[1])
        assert not trust.keys() & credentials['trustedKeys'].keys()
        trust.update(credentials['trustedKeys'])
        content = 'INTERNAL_TRUSTED_KEYS_JSON=' + json.dumps(trust, separators=(',', ':'), sort_keys=True) + '\n'
        receiver = directory + '/identity-' + hashlib.sha256(content.encode()).hexdigest()[:16] + '.env'
        immutable(receiver, content)
        caller = directory + '/caller.env'
        immutable(caller, 'INTERNAL_PRIVATE_KEY=' + credentials['privateKey'] + '\n')
    return receiver, caller
