"""Provision product's least-privilege merchant-session identity without rewriting secrets."""
import hashlib
import json

from product_shop_env import ensure_product_shop_env
from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_product_merchant_env(client):
    previous, shop_caller, _ = ensure_product_shop_env(client)
    directory = REMOTE_ROOT + '/product-merchant'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing product merchant identity differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Product merchant identity files require mode 600')

        credentials_path = directory + '/credentials-v1.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate(
                'roamly-product', 'product-merchant-session-v1', ['merchant.session.verify'])
            credentials = dict(privateKey=private, trustedKeys=json.loads(trust))
            immutable(credentials_path, json.dumps(credentials, separators=(',', ':')))
        key = credentials.get('trustedKeys', {}).get('product-merchant-session-v1', {})
        if key.get('caller') != 'roamly-product' \
                or key.get('scopes') != ['merchant.session.verify']:
            raise RuntimeError('Product merchant identity scope differs')

        with sftp.open(previous) as stream:
            trusted = json.loads(stream.read().decode().split('=', 1)[1])
        additions = credentials['trustedKeys']
        if trusted.keys() & additions.keys():
            raise RuntimeError('Product merchant key ID conflicts with existing trust')
        trusted.update(additions)
        receiver_content = 'INTERNAL_TRUSTED_KEYS_JSON=' + json.dumps(
            trusted, separators=(',', ':'), sort_keys=True) + '\n'
        receiver = directory + '/merchant-' + hashlib.sha256(
            receiver_content.encode()).hexdigest()[:16] + '.env'
        immutable(receiver, receiver_content)

        caller = directory + '/product-merchant-session-v1.env'
        immutable(caller,
            'RAY_INTERNAL_MERCHANT_PRIVATE_KEY=' + credentials['privateKey'] + '\n'
            'RAY_INTERNAL_MERCHANT_CALLER=roamly-product\n'
            'RAY_INTERNAL_MERCHANT_KEY_ID=product-merchant-session-v1\n')
    return receiver, caller, shop_caller, credentials_path
