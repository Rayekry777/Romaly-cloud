"""Provision the immutable least-privilege merchant-to-trade service identity."""
import json

from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_merchant_trade_env(client):
    directory = REMOTE_ROOT + '/merchant-trade'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing merchant-to-trade identity differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Merchant-to-trade identity files must use mode 600')

        credentials_path = directory + '/credentials.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private_key, trust = generate(
                'roamly-merchant', 'merchant-trade-review-v1',
                ['trade.consumption-eligibility.read'])
            credentials = dict(privateKey=private_key, trustedKeys=json.loads(trust))
            immutable(credentials_path, json.dumps(credentials, separators=(',', ':')))
        trusted = credentials.get('trustedKeys', {})
        key = trusted.get('merchant-trade-review-v1', {})
        if (key.get('caller') != 'roamly-merchant'
                or key.get('scopes') != ['trade.consumption-eligibility.read']):
            raise RuntimeError('Merchant-to-trade identity scope differs')
        receiver = directory + '/trade.env'
        caller = directory + '/merchant.env'
        immutable(receiver, 'INTERNAL_TRUSTED_KEYS_JSON=' + json.dumps(
            trusted, separators=(',', ':'), sort_keys=True) + '\n')
        immutable(caller,
            'RAY_INTERNAL_TRADE_PRIVATE_KEY=' + credentials['privateKey'] + '\n'
            'RAY_INTERNAL_TRADE_CALLER=roamly-merchant\n'
            'RAY_INTERNAL_TRADE_KEY_ID=merchant-trade-review-v1\n')
    return receiver, caller, credentials_path
