"""Provision isolated finance identities for consumer authentication and trade refund commands."""
import hashlib
import json

from product_trade_env import ensure_product_trade_env
from remote import REMOTE_ROOT
from service_identity_keys import generate
from trade_order_confirmation_env import ensure_trade_order_confirmation_env
from trade_product_env import ensure_trade_product_env


def ensure_finance_refund_env(client):
    order_env = ensure_trade_order_confirmation_env(client)
    product_receiver, product_caller, trade_product_credentials = ensure_trade_product_env(client)
    if product_receiver != order_env['productReceiver'] \
            or product_caller != order_env['productCaller']:
        raise RuntimeError('Trade product identity chain differs')
    trade_receiver, _, _, _ = ensure_product_trade_env(client)
    directory = REMOTE_ROOT + '/finance-refund'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing finance refund identity differs')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Finance refund identity files require mode 600')

        credentials_path = directory + '/credentials-v1.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            identity_private, identity_trust = generate(
                'roamly-finance', 'finance-identity-consumer-v1',
                ['identity.consumer.verify'])
            trade_private, trade_trust = generate(
                'roamly-finance', 'finance-trade-refund-v1', ['trade.refund.write'])
            credentials = {
                'identityPrivateKey': identity_private,
                'identityTrustedKeys': json.loads(identity_trust),
                'tradePrivateKey': trade_private,
                'tradeTrustedKeys': json.loads(trade_trust)
            }
            immutable(credentials_path, json.dumps(credentials, separators=(',', ':')))

        identity_key = credentials.get('identityTrustedKeys', {}).get(
            'finance-identity-consumer-v1', {})
        trade_key = credentials.get('tradeTrustedKeys', {}).get(
            'finance-trade-refund-v1', {})
        if identity_key.get('caller') != 'roamly-finance' \
                or identity_key.get('scopes') != ['identity.consumer.verify']:
            raise RuntimeError('Finance identity scope differs')
        if trade_key.get('caller') != 'roamly-finance' \
                or trade_key.get('scopes') != ['trade.refund.write']:
            raise RuntimeError('Finance trade refund scope differs')

        def merged(previous, additions, target):
            with sftp.open(previous) as stream:
                trusted = json.loads(stream.read().decode().split('=', 1)[1])
            if trusted.keys() & additions.keys():
                raise RuntimeError('Finance refund key ID conflicts with existing trust')
            trusted.update(additions)
            content = 'INTERNAL_TRUSTED_KEYS_JSON=' + json.dumps(
                trusted, separators=(',', ':'), sort_keys=True) + '\n'
            path = directory + '/' + target + '-' + hashlib.sha256(
                content.encode()).hexdigest()[:16] + '.env'
            immutable(path, content)
            return path

        identity_receiver = merged(order_env['identityReceiver'],
                                   credentials['identityTrustedKeys'], 'identity')
        trade_receiver = merged(trade_receiver, credentials['tradeTrustedKeys'], 'trade')
        caller = directory + '/finance-refund-v1.env'
        immutable(caller,
            'RAY_INTERNAL_CALLER=roamly-finance\n'
            'RAY_INTERNAL_KEY_ID=finance-identity-consumer-v1\n'
            'RAY_INTERNAL_PRIVATE_KEY=' + credentials['identityPrivateKey'] + '\n'
            'RAY_INTERNAL_TRADE_REFUND_CALLER=roamly-finance\n'
            'RAY_INTERNAL_TRADE_REFUND_KEY_ID=finance-trade-refund-v1\n'
            'RAY_INTERNAL_TRADE_REFUND_PRIVATE_KEY=' + credentials['tradePrivateKey'] + '\n')
    return {
        'identityReceiver': identity_receiver,
        'tradeReceiver': trade_receiver,
        'financeCaller': caller,
        'credentials': credentials_path,
        'tradeProductCredentials': trade_product_credentials
    }
