"""Provision versioned merchant media identities without overwriting deployed credentials."""
import json

from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_merchant_platform_media_env(client):
    directory = REMOTE_ROOT + '/merchant-platform-media'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing merchant media identity differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Merchant media identity files must use mode 600')

        legacy_credentials_path = directory + '/credentials.json'
        try:
            with sftp.open(legacy_credentials_path) as stream:
                legacy_credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate('roamly-merchant', 'merchant-media-v1',
                                      ['platform.media.application'])
            legacy_credentials = dict(privateKey=private, trustedKeys=json.loads(trust))
            immutable(legacy_credentials_path, json.dumps(legacy_credentials, separators=(',', ':')))
        legacy_trusted = legacy_credentials.get('trustedKeys', {})
        key = legacy_trusted.get('merchant-media-v1', {})
        if (key.get('caller') != 'roamly-merchant'
                or key.get('scopes') != ['platform.media.application']):
            raise RuntimeError('Merchant media identity scope differs')

        credentials_path = directory + '/credentials-v2.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate('roamly-merchant', 'merchant-media-v2',
                                      ['platform.media.application', 'platform.media.merchant-avatar'])
            credentials = dict(privateKey=private, trustedKeys=json.loads(trust))
            immutable(credentials_path, json.dumps(credentials, separators=(',', ':')))
        trusted = credentials.get('trustedKeys', {})
        key = trusted.get('merchant-media-v2', {})
        if (key.get('caller') != 'roamly-merchant'
                or key.get('scopes') != ['platform.media.application', 'platform.media.merchant-avatar']):
            raise RuntimeError('Merchant media v2 identity scope differs')
        merged = dict(legacy_trusted)
        merged.update(trusted)
        receiver = directory + '/platform-v2.env'
        caller = directory + '/merchant-media-v2.env'
        immutable(receiver, 'MEDIA_TRUSTED_KEYS_JSON=' + json.dumps(
            merged, separators=(',', ':'), sort_keys=True) + '\n')
        immutable(caller, 'RAY_INTERNAL_MEDIA_PRIVATE_KEY=' + credentials['privateKey']
                  + '\nRAY_INTERNAL_MEDIA_CALLER=roamly-merchant\nRAY_INTERNAL_MEDIA_KEY_ID=merchant-media-v2\n')
    return receiver, caller, credentials_path
