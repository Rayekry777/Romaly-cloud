"""Provision least-privilege support identities for trade and finance context reads."""
import hashlib
import json

import yaml

from remote import REMOTE_ROOT
from service_identity_keys import generate


TRADE_KEY_ID = 'support-trade-context-v1'
FINANCE_KEY_ID = 'support-finance-context-v1'


def ensure_support_related_context_env(client):
    """Return immutable receiver and caller environment files without exposing keys."""
    directory = REMOTE_ROOT + '/support-related-context'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError(
                            'Existing support related-context identity differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Support related-context files require mode 600')

        credentials_path = directory + '/credentials-v1.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            trade_private, trade_trust = generate(
                'roamly-support', TRADE_KEY_ID, ['trade.support-context.read'])
            finance_private, finance_trust = generate(
                'roamly-support', FINANCE_KEY_ID, ['finance.support-context.read'])
            credentials = {
                'tradePrivateKey': trade_private,
                'tradeTrustedKeys': json.loads(trade_trust),
                'financePrivateKey': finance_private,
                'financeTrustedKeys': json.loads(finance_trust)
            }
            immutable(credentials_path, json.dumps(credentials, separators=(',', ':')))

        trade_trust = credentials.get('tradeTrustedKeys', {}).get(TRADE_KEY_ID, {})
        finance_trust = credentials.get('financeTrustedKeys', {}).get(FINANCE_KEY_ID, {})
        if trade_trust.get('caller') != 'roamly-support' \
                or trade_trust.get('scopes') != ['trade.support-context.read']:
            raise RuntimeError('Support trade context identity scope differs')
        if finance_trust.get('caller') != 'roamly-support' \
                or finance_trust.get('scopes') != ['finance.support-context.read']:
            raise RuntimeError('Support finance context identity scope differs')

        with sftp.open(REMOTE_ROOT + '/support-verified.json') as stream:
            evidence = json.loads(stream.read())
        with sftp.open(evidence['release'] + '/compose.yaml') as stream:
            compose = yaml.safe_load(stream.read())

        current_trade_trust = None
        trade_env_files = compose['services']['trade'].get('env_file', [])
        trade_env_files = [trade_env_files] if isinstance(trade_env_files, str) \
            else list(trade_env_files)
        for path in reversed(trade_env_files):
            try:
                with sftp.open(path) as stream:
                    content = stream.read().decode()
            except FileNotFoundError:
                continue
            line = next((item for item in content.splitlines()
                         if item.startswith('INTERNAL_TRUSTED_KEYS_JSON=')), None)
            if line:
                current_trade_trust = json.loads(line.split('=', 1)[1])
                break
        if current_trade_trust is None:
            raise RuntimeError('Current trade trust configuration was not found')
        if TRADE_KEY_ID in current_trade_trust:
            if current_trade_trust[TRADE_KEY_ID] != trade_trust:
                raise RuntimeError('Support trade key ID conflicts with current trust')
        else:
            current_trade_trust[TRADE_KEY_ID] = trade_trust

        trade_content = 'INTERNAL_TRUSTED_KEYS_JSON=' + json.dumps(
            current_trade_trust, separators=(',', ':'), sort_keys=True) + '\n'
        trade_receiver = directory + '/trade-' + hashlib.sha256(
            trade_content.encode()).hexdigest()[:16] + '.env'
        immutable(trade_receiver, trade_content)

        finance_content = 'RAY_INTERNAL_SUPPORT_TRUSTED_KEYS=' + json.dumps(
            {FINANCE_KEY_ID: finance_trust}, separators=(',', ':'), sort_keys=True) + '\n'
        finance_receiver = directory + '/finance-' + hashlib.sha256(
            finance_content.encode()).hexdigest()[:16] + '.env'
        immutable(finance_receiver, finance_content)

        support_content = (
            'RAY_INTERNAL_SUPPORT_TRADE_CONTEXT_CALLER=roamly-support\n'
            f'RAY_INTERNAL_SUPPORT_TRADE_CONTEXT_KEY_ID={TRADE_KEY_ID}\n'
            'RAY_INTERNAL_SUPPORT_TRADE_CONTEXT_PRIVATE_KEY='
            + credentials['tradePrivateKey'] + '\n'
            'RAY_INTERNAL_SUPPORT_REFUND_CONTEXT_CALLER=roamly-support\n'
            f'RAY_INTERNAL_SUPPORT_REFUND_CONTEXT_KEY_ID={FINANCE_KEY_ID}\n'
            'RAY_INTERNAL_SUPPORT_REFUND_CONTEXT_PRIVATE_KEY='
            + credentials['financePrivateKey'] + '\n')
        support_caller = directory + '/support-v1.env'
        immutable(support_caller, support_content)

    return {
        'tradeReceiver': trade_receiver,
        'financeReceiver': finance_receiver,
        'supportCaller': support_caller,
        'credentials': credentials_path
    }
