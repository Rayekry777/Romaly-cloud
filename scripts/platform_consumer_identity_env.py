"""Provision platform's least-privilege consumer-session identity without replacing keys."""
import hashlib
import json

from merchant_identity_env import ensure_merchant_identity_env
from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_platform_consumer_identity_env(client):
    previous, _ = ensure_merchant_identity_env(client)
    directory = REMOTE_ROOT + '/platform-consumer-identity'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing platform consumer identity differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Platform consumer identity files require mode 600')

        credentials_path = directory + '/credentials.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate('roamly-platform', 'platform-identity-consumer-v1',
                                      ['identity.consumer.verify'])
            credentials = dict(privateKey=private, trustedKeys=json.loads(trust))
            immutable(credentials_path, json.dumps(credentials, separators=(',', ':')))
        trusted_key = credentials.get('trustedKeys', {}).get('platform-identity-consumer-v1', {})
        if (trusted_key.get('caller') != 'roamly-platform'
                or trusted_key.get('scopes') != ['identity.consumer.verify']):
            raise RuntimeError('Platform consumer identity scope differs')
        if sftp.stat(credentials_path).st_mode & 0o077:
            raise RuntimeError('Platform consumer credential permissions must be 600')

        with sftp.open(previous) as stream:
            trusted = json.loads(stream.read().decode().split('=', 1)[1])
        addition = credentials['trustedKeys']
        if trusted.keys() & addition.keys():
            raise RuntimeError('Platform consumer identity key ID conflicts with existing trust')
        trusted.update(addition)
        receiver_content = 'INTERNAL_TRUSTED_KEYS_JSON=' + json.dumps(
            trusted, separators=(',', ':'), sort_keys=True) + '\n'
        receiver = directory + '/identity-' + hashlib.sha256(
            receiver_content.encode()).hexdigest()[:16] + '.env'
        immutable(receiver, receiver_content)

        caller = directory + '/platform-consumer.env'
        immutable(caller,
            'RAY_INTERNAL_CONSUMER_IDENTITY_PRIVATE_KEY=' + credentials['privateKey'] + '\n'
            'RAY_INTERNAL_CONSUMER_IDENTITY_CALLER=roamly-platform\n'
            'RAY_INTERNAL_CONSUMER_IDENTITY_KEY_ID=platform-identity-consumer-v1\n')
    return receiver, caller, credentials_path
