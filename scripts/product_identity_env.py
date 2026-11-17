"""Provision product's least-privilege administrator verification identity."""
import hashlib
import json

from content_identity_env import ensure_content_identity_env
from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_product_identity_env(client):
    previous, _, _ = ensure_content_identity_env(client)
    directory = REMOTE_ROOT + '/product-identity'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing product identity configuration differs')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Product identity files require mode 600')

        credentials_path = directory + '/admin-summary-credentials-v2.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate(
                'roamly-product', 'product-identity-admin-v2',
                ['identity.admin.summary', 'identity.admin.verify'])
            credentials = {'privateKey': private, 'trustedKeys': json.loads(trust)}
            immutable(credentials_path, json.dumps(credentials, separators=(',', ':')))
        key = credentials.get('trustedKeys', {}).get('product-identity-admin-v2', {})
        if key.get('caller') != 'roamly-product' \
                or key.get('scopes') != ['identity.admin.summary', 'identity.admin.verify']:
            raise RuntimeError('Product administrator identity scope differs')

        with sftp.open(previous) as stream:
            trusted = json.loads(stream.read().decode().split('=', 1)[1])
        if trusted.keys() & credentials['trustedKeys'].keys():
            raise RuntimeError('Product identity key ID conflicts with existing trust')
        trusted.update(credentials['trustedKeys'])
        receiver_content = 'INTERNAL_TRUSTED_KEYS_JSON=' + json.dumps(
            trusted, separators=(',', ':'), sort_keys=True) + '\n'
        receiver = directory + '/identity-' + hashlib.sha256(
            receiver_content.encode()).hexdigest()[:16] + '.env'
        immutable(receiver, receiver_content)
        caller = directory + '/product-admin-v2.env'
        immutable(caller,
            'RAY_INTERNAL_IDENTITY_PRIVATE_KEY=' + credentials['privateKey'] + '\n'
            'RAY_INTERNAL_IDENTITY_CALLER=roamly-product\n'
            'RAY_INTERNAL_IDENTITY_KEY_ID=product-identity-admin-v2\n')
    return receiver, caller
