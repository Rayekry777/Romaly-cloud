"""Provision the three isolated caller identities used by trade order confirmation."""
import hashlib
import json

from product_identity_env import ensure_product_identity_env
from product_merchant_env import ensure_product_merchant_env
from remote import REMOTE_ROOT
from service_identity_keys import generate
from trade_product_env import ensure_trade_product_env


def ensure_trade_order_confirmation_env(client):
    identity_previous, _ = ensure_product_identity_env(client)
    merchant_previous, _, _, _ = ensure_product_merchant_env(client)
    product_receiver, product_caller, _ = ensure_trade_product_env(client)
    directory = REMOTE_ROOT + '/trade-order-confirmation'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing trade order confirmation identity differs')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Trade order confirmation identity files require mode 600')

        def credentials(name, key_id, scopes):
            path = directory + '/' + name + '-credentials-v1.json'
            try:
                with sftp.open(path) as stream:
                    value = json.loads(stream.read())
            except FileNotFoundError:
                private, trust = generate('roamly-trade', key_id, scopes)
                value = {'privateKey': private, 'trustedKeys': json.loads(trust)}
                immutable(path, json.dumps(value, separators=(',', ':')))
            key = value.get('trustedKeys', {}).get(key_id, {})
            if key.get('caller') != 'roamly-trade' or key.get('scopes') != scopes:
                raise RuntimeError('Trade order confirmation identity scope differs')
            return path, value

        identity_credentials, identity = credentials(
            'identity', 'trade-identity-consumer-v1', ['identity.consumer.verify'])
        merchant_credentials, merchant = credentials(
            'merchant', 'trade-shop-v1', ['merchant.shop.trade-read'])

        def merged(previous, additions, target):
            with sftp.open(previous) as stream:
                trusted = json.loads(stream.read().decode().split('=', 1)[1])
            if trusted.keys() & additions.keys():
                raise RuntimeError('Trade order confirmation key ID conflicts with existing trust')
            trusted.update(additions)
            content = 'INTERNAL_TRUSTED_KEYS_JSON=' + json.dumps(
                trusted, separators=(',', ':'), sort_keys=True) + '\n'
            path = directory + '/' + target + '-' + hashlib.sha256(
                content.encode()).hexdigest()[:16] + '.env'
            immutable(path, content)
            return path

        identity_receiver = merged(identity_previous, identity['trustedKeys'], 'identity')
        merchant_receiver = merged(merchant_previous, merchant['trustedKeys'], 'merchant')
        identity_caller = directory + '/trade-identity-consumer-v1.env'
        immutable(identity_caller,
            'RAY_INTERNAL_CONSUMER_IDENTITY_PRIVATE_KEY=' + identity['privateKey'] + '\n'
            'RAY_INTERNAL_CONSUMER_IDENTITY_CALLER=roamly-trade\n'
            'RAY_INTERNAL_CONSUMER_IDENTITY_KEY_ID=trade-identity-consumer-v1\n'
            'RAY_INTERNAL_PRIVATE_KEY=' + identity['privateKey'] + '\n'
            'RAY_INTERNAL_CALLER=roamly-trade\n'
            'RAY_INTERNAL_KEY_ID=trade-identity-consumer-v1\n')
        merchant_caller = directory + '/trade-shop-v1.env'
        immutable(merchant_caller,
            'RAY_INTERNAL_SHOP_TRADE_PRIVATE_KEY=' + merchant['privateKey'] + '\n'
            'RAY_INTERNAL_SHOP_TRADE_CALLER=roamly-trade\n'
            'RAY_INTERNAL_SHOP_TRADE_KEY_ID=trade-shop-v1\n')
    return {
        'identityReceiver': identity_receiver,
        'merchantReceiver': merchant_receiver,
        'productReceiver': product_receiver,
        'identityCaller': identity_caller,
        'merchantCaller': merchant_caller,
        'productCaller': product_caller,
        'credentialPaths': [identity_credentials, merchant_credentials]
    }
