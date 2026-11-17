"""Provision support's least-privilege private-media identity and merge platform trust."""
import hashlib
import json

from product_media_write_env import ensure_product_media_write_env
from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_support_media_env(client):
    previous, _, _, _ = ensure_product_media_write_env(client)
    directory = REMOTE_ROOT + '/support-media'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing support media identity differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Support media identity files require mode 600')

        credentials_path = directory + '/credentials-v1.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate(
                'roamly-support', 'support-media-v1', ['platform.media.support'])
            credentials = dict(privateKey=private, trustedKeys=json.loads(trust))
            immutable(credentials_path, json.dumps(credentials, separators=(',', ':')))
        key = credentials.get('trustedKeys', {}).get('support-media-v1', {})
        if (key.get('caller') != 'roamly-support'
                or key.get('scopes') != ['platform.media.support']):
            raise RuntimeError('Support media identity scope differs')

        with sftp.open(previous) as stream:
            trusted = json.loads(stream.read().decode().split('=', 1)[1])
        addition = credentials['trustedKeys']
        if trusted.keys() & addition.keys():
            raise RuntimeError('Support media key ID conflicts with existing trust')
        trusted.update(addition)
        receiver_content = 'MEDIA_TRUSTED_KEYS_JSON=' + json.dumps(
            trusted, separators=(',', ':'), sort_keys=True) + '\n'
        receiver = directory + '/platform-' + hashlib.sha256(
            receiver_content.encode()).hexdigest()[:16] + '.env'
        immutable(receiver, receiver_content)
        caller = directory + '/support-media-v1.env'
        immutable(caller,
            'RAY_INTERNAL_SUPPORT_MEDIA_PRIVATE_KEY=' + credentials['privateKey'] + '\n'
            'RAY_INTERNAL_SUPPORT_MEDIA_CALLER=roamly-support\n'
            'RAY_INTERNAL_SUPPORT_MEDIA_KEY_ID=support-media-v1\n')
    return receiver, caller, credentials_path
