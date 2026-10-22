"""Provision product's versioned read/write platform media identity without replacing v1."""
import hashlib
import json

from product_media_env import ensure_product_media_env
from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_product_media_write_env(client):
    previous, _, legacy_credentials, _ = ensure_product_media_env(client)
    directory = REMOTE_ROOT + '/product-media'
    with client.open_sftp() as sftp:
        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing product media write identity differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Product media write identity files require mode 600')

        credentials_path = directory + '/credentials-v2.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate('roamly-product', 'product-media-v2',
                                      ['platform.media.product-read', 'platform.media.product-write'])
            credentials = dict(privateKey=private, trustedKeys=json.loads(trust))
            immutable(credentials_path, json.dumps(credentials, separators=(',', ':')))
        key = credentials.get('trustedKeys', {}).get('product-media-v2', {})
        if (key.get('caller') != 'roamly-product'
                or key.get('scopes') != ['platform.media.product-read', 'platform.media.product-write']):
            raise RuntimeError('Product media write identity scope differs')

        with sftp.open(previous) as stream:
            trusted = json.loads(stream.read().decode().split('=', 1)[1])
        addition = credentials['trustedKeys']
        if trusted.keys() & addition.keys():
            raise RuntimeError('Product media write key ID conflicts with existing trust')
        trusted.update(addition)
        receiver_content = 'MEDIA_TRUSTED_KEYS_JSON=' + json.dumps(
            trusted, separators=(',', ':'), sort_keys=True) + '\n'
        receiver = directory + '/platform-' + hashlib.sha256(
            receiver_content.encode()).hexdigest()[:16] + '.env'
        immutable(receiver, receiver_content)
        caller = directory + '/product-media-v2.env'
        immutable(caller,
            'RAY_INTERNAL_PRODUCT_MEDIA_PRIVATE_KEY=' + credentials['privateKey'] + '\n'
            'RAY_INTERNAL_PRODUCT_MEDIA_CALLER=roamly-product\n'
            'RAY_INTERNAL_PRODUCT_MEDIA_KEY_ID=product-media-v2\n')
    return receiver, caller, credentials_path, legacy_credentials
