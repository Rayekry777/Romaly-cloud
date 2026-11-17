"""Provision trade's least-privilege product transaction identity without printing secrets."""
import hashlib
import json

from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_trade_product_env(client):
    directory = REMOTE_ROOT + '/trade-product'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing trade-to-product identity differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Trade-to-product identity files require mode 600')

        credentials_path = directory + '/credentials-v1.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate('roamly-trade', 'trade-product-v1',
                                      ['product.trade.read', 'product.trade.write'])
            credentials = dict(privateKey=private, trustedKeys=json.loads(trust))
            immutable(credentials_path, json.dumps(credentials, separators=(',', ':')))
        key = credentials.get('trustedKeys', {}).get('trade-product-v1', {})
        if key.get('caller') != 'roamly-trade' \
                or key.get('scopes') != ['product.trade.read', 'product.trade.write']:
            raise RuntimeError('Trade-to-product identity scope differs')

        receiver_content = 'RAY_INTERNAL_PRODUCT_TRADE_TRUSTED_KEYS=' + json.dumps(
            credentials['trustedKeys'], separators=(',', ':'), sort_keys=True) + '\n'
        receiver = directory + '/product-' + hashlib.sha256(
            receiver_content.encode()).hexdigest()[:16] + '.env'
        immutable(receiver, receiver_content)
        caller = directory + '/trade-product-v1.env'
        immutable(caller,
            'RAY_INTERNAL_PRODUCT_TRADE_PRIVATE_KEY=' + credentials['privateKey'] + '\n'
            'RAY_INTERNAL_PRODUCT_TRADE_CALLER=roamly-trade\n'
            'RAY_INTERNAL_PRODUCT_TRADE_KEY_ID=trade-product-v1\n')
    return receiver, caller, credentials_path
