"""Provision a dedicated trade-to-finance redemption identity without printing secrets."""
import hashlib
import json

from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_trade_finance_redemption_env(client):
    directory = REMOTE_ROOT + '/trade-finance-redemption'
    payment_credentials = REMOTE_ROOT + '/trade-finance/credentials-v1.json'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing redemption identity differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    stream.write(content)
                sftp.chmod(path, 0o600)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Redemption identity files require mode 600')

        with sftp.open(payment_credentials) as stream:
            payment = json.loads(stream.read())
        credentials_path = directory + '/credentials-v1.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate('roamly-trade', 'trade-finance-redemption-v1',
                                      ['finance.redemption.write'])
            credentials = {'privateKey': private, 'trustedKeys': json.loads(trust)}
            immutable(credentials_path, json.dumps(credentials, separators=(',', ':')))
        key = credentials.get('trustedKeys', {}).get('trade-finance-redemption-v1', {})
        if key.get('caller') != 'roamly-trade' \
                or key.get('scopes') != ['finance.redemption.write']:
            raise RuntimeError('Redemption identity scope differs')
        trusted = dict(payment.get('trustedKeys', {}))
        if set(trusted).intersection(credentials['trustedKeys']):
            raise RuntimeError('Payment and redemption key IDs overlap')
        trusted.update(credentials['trustedKeys'])
        receiver_content = 'RAY_INTERNAL_PAYMENT_TRUSTED_KEYS=' + json.dumps(
            trusted, separators=(',', ':'), sort_keys=True) + '\n'
        receiver = directory + '/finance-' + hashlib.sha256(
            receiver_content.encode()).hexdigest()[:16] + '.env'
        immutable(receiver, receiver_content)
        caller = directory + '/trade-finance-redemption-v1.env'
        immutable(caller,
            'RAY_INTERNAL_FINANCE_REDEMPTION_PRIVATE_KEY=' + credentials['privateKey'] + '\n'
            'RAY_INTERNAL_FINANCE_REDEMPTION_CALLER=roamly-trade\n'
            'RAY_INTERNAL_FINANCE_REDEMPTION_KEY_ID=trade-finance-redemption-v1\n')
    return receiver, caller, credentials_path
