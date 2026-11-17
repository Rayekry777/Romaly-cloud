"""Provision content's immutable consumer-session identity and merged receiver trust."""
import hashlib
import json

from platform_consumer_identity_env import ensure_platform_consumer_identity_env
from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_content_identity_env(client):
    previous, _, _ = ensure_platform_consumer_identity_env(client)
    directory = REMOTE_ROOT + '/content-identity'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing content identity configuration differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Content identity files require mode 600')

        legacy_credentials_path = directory + '/credentials.json'
        previous_credentials_path = directory + '/credentials-v2.json'
        credentials_path = directory + '/credentials-v3.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate('roamly-content', 'content-identity-consumer-v3',
                                      ['identity.consumer.verify', 'identity.consumer.summary',
                                       'identity.consumer.content-profile'])
            credentials = dict(privateKey=private, trustedKeys=json.loads(trust))
            immutable(credentials_path, json.dumps(credentials, separators=(',', ':')))
        key = credentials.get('trustedKeys', {}).get('content-identity-consumer-v3', {})
        if key.get('caller') != 'roamly-content' or key.get('scopes') != [
                'identity.consumer.verify', 'identity.consumer.summary',
                'identity.consumer.content-profile']:
            raise RuntimeError('Content consumer identity scope differs')

        with sftp.open(previous) as stream:
            trusted = json.loads(stream.read().decode().split('=', 1)[1])
        addition = dict(credentials['trustedKeys'])
        try:
            with sftp.open(previous_credentials_path) as stream:
                previous_credentials = json.loads(stream.read())
            previous_key = previous_credentials.get('trustedKeys', {}).get(
                'content-identity-consumer-v2', {})
            if previous_key.get('caller') != 'roamly-content' or previous_key.get('scopes') != [
                    'identity.consumer.verify', 'identity.consumer.summary']:
                raise RuntimeError('Previous content consumer identity scope differs')
            addition.update(previous_credentials['trustedKeys'])
        except FileNotFoundError:
            pass
        try:
            with sftp.open(legacy_credentials_path) as stream:
                legacy = json.loads(stream.read())
            legacy_key = legacy.get('trustedKeys', {}).get('content-identity-consumer-v1', {})
            if legacy_key.get('caller') != 'roamly-content' \
                    or legacy_key.get('scopes') != ['identity.consumer.verify']:
                raise RuntimeError('Legacy content consumer identity scope differs')
            addition.update(legacy['trustedKeys'])
        except FileNotFoundError:
            pass
        if trusted.keys() & addition.keys():
            raise RuntimeError('Content identity key ID conflicts with existing trust')
        trusted.update(addition)
        receiver_content = 'INTERNAL_TRUSTED_KEYS_JSON=' + json.dumps(
            trusted, separators=(',', ':'), sort_keys=True) + '\n'
        receiver = directory + '/identity-' + hashlib.sha256(receiver_content.encode()).hexdigest()[:16] + '.env'
        immutable(receiver, receiver_content)
        caller = directory + '/content-consumer-v3.env'
        immutable(caller,
            'RAY_INTERNAL_CONSUMER_IDENTITY_PRIVATE_KEY=' + credentials['privateKey'] + '\n'
            'RAY_INTERNAL_CONSUMER_IDENTITY_CALLER=roamly-content\n'
            'RAY_INTERNAL_CONSUMER_IDENTITY_KEY_ID=content-identity-consumer-v3\n'
            'RAY_INTERNAL_PRIVATE_KEY=' + credentials['privateKey'] + '\n'
            'RAY_INTERNAL_CALLER=roamly-content\n'
            'RAY_INTERNAL_KEY_ID=content-identity-consumer-v3\n')
    return receiver, caller, credentials_path
