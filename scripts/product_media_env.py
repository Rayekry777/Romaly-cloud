"""Provision product's least-privilege platform media reader without rewriting secrets."""
import hashlib
import json

from content_post_media_env import ensure_content_post_media_env
from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_product_media_env(client):
    previous, _, unscoped_credentials = ensure_content_post_media_env(client)
    directory = REMOTE_ROOT + '/product-media'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing product media identity differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Product media identity files require mode 600')

        credentials_path = directory + '/credentials-v1.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate(
                'roamly-product', 'product-media-v1', ['platform.media.product-read'])
            credentials = dict(privateKey=private, trustedKeys=json.loads(trust))
            immutable(credentials_path, json.dumps(credentials, separators=(',', ':')))
        key = credentials.get('trustedKeys', {}).get('product-media-v1', {})
        if key.get('caller') != 'roamly-product' \
                or key.get('scopes') != ['platform.media.product-read']:
            raise RuntimeError('Product media identity scope differs')

        with sftp.open(previous) as stream:
            trusted = json.loads(stream.read().decode().split('=', 1)[1])
        additions = credentials['trustedKeys']
        if trusted.keys() & additions.keys():
            raise RuntimeError('Product media key ID conflicts with existing trust')
        trusted.update(additions)
        receiver_content = 'MEDIA_TRUSTED_KEYS_JSON=' + json.dumps(
            trusted, separators=(',', ':'), sort_keys=True) + '\n'
        receiver = directory + '/platform-' + hashlib.sha256(
            receiver_content.encode()).hexdigest()[:16] + '.env'
        immutable(receiver, receiver_content)

        caller = directory + '/product-media-v1.env'
        immutable(caller,
            'RAY_INTERNAL_PRODUCT_MEDIA_PRIVATE_KEY=' + credentials['privateKey'] + '\n'
            'RAY_INTERNAL_PRODUCT_MEDIA_CALLER=roamly-product\n'
            'RAY_INTERNAL_PRODUCT_MEDIA_KEY_ID=product-media-v1\n')
    return receiver, caller, credentials_path, unscoped_credentials
