"""Provision a review-only merchant caller and merged platform media receiver trust."""
import hashlib
import json

from merchant_platform_media_env import ensure_merchant_platform_media_env
from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_merchant_review_media_env(client):
    previous, _, _ = ensure_merchant_platform_media_env(client)
    directory = REMOTE_ROOT + '/merchant-review-media'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing merchant review media identity differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Merchant review media identity files require mode 600')

        credentials_path = directory + '/credentials.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate('roamly-merchant', 'merchant-review-media-v1',
                                      ['platform.media.review'])
            credentials = dict(privateKey=private, trustedKeys=json.loads(trust))
            immutable(credentials_path, json.dumps(credentials, separators=(',', ':')))
        trusted_key = credentials.get('trustedKeys', {}).get('merchant-review-media-v1', {})
        if (trusted_key.get('caller') != 'roamly-merchant'
                or trusted_key.get('scopes') != ['platform.media.review']):
            raise RuntimeError('Merchant review media identity scope differs')
        if sftp.stat(credentials_path).st_mode & 0o077:
            raise RuntimeError('Merchant review media credential permissions must be 600')

        with sftp.open(previous) as stream:
            trusted = json.loads(stream.read().decode().split('=', 1)[1])
        addition = credentials['trustedKeys']
        if trusted.keys() & addition.keys():
            raise RuntimeError('Merchant review media key ID conflicts with existing trust')
        trusted.update(addition)
        receiver_content = 'MEDIA_TRUSTED_KEYS_JSON=' + json.dumps(
            trusted, separators=(',', ':'), sort_keys=True) + '\n'
        receiver = directory + '/platform-' + hashlib.sha256(
            receiver_content.encode()).hexdigest()[:16] + '.env'
        immutable(receiver, receiver_content)
        caller = directory + '/merchant-review-media-v2.env'
        immutable(caller,
            'RAY_INTERNAL_REVIEW_MEDIA_PRIVATE_KEY=' + credentials['privateKey'] + '\n'
            'RAY_INTERNAL_REVIEW_MEDIA_CALLER=roamly-merchant\n'
            'RAY_INTERNAL_REVIEW_MEDIA_KEY_ID=merchant-review-media-v1\n')
    return receiver, caller, credentials_path
