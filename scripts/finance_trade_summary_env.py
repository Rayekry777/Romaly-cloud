"""Provision finance's least-privilege trade daily-summary identity on the test VM."""
import hashlib
import json

from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_finance_trade_summary_env(client, trade_service):
    directory = REMOTE_ROOT + '/finance-trade-summary'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing finance trade-summary identity differs')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Finance trade-summary identity files require mode 600')

        credentials_path = directory + '/credentials-v1.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate('roamly-finance',
                                      'finance-trade-summary-v1',
                                      ['trade.finance-summary.read'])
            credentials = {'privateKey': private, 'trustedKeys': json.loads(trust)}
            immutable(credentials_path, json.dumps(credentials, separators=(',', ':')))
        trusted = credentials.get('trustedKeys', {}).get(
                'finance-trade-summary-v1', {})
        if trusted.get('caller') != 'roamly-finance' \
                or trusted.get('scopes') != ['trade.finance-summary.read']:
            raise RuntimeError('Finance trade-summary scope differs')

        env_files = trade_service.get('env_file', [])
        env_files = [env_files] if isinstance(env_files, str) else list(env_files)
        receiver_files = []
        effective = None
        for item in env_files:
            path = item if isinstance(item, str) else item.get('path')
            if not path:
                continue
            try:
                with sftp.open(path) as stream:
                    lines = stream.read().decode().splitlines()
            except FileNotFoundError:
                continue
            for line in lines:
                if line.startswith('INTERNAL_TRUSTED_KEYS_JSON='):
                    receiver_files.append(path)
                    effective = json.loads(line.split('=', 1)[1])
        if effective is None:
            raise RuntimeError('Trade effective trust configuration was not found')
        existing = effective.get('finance-trade-summary-v1')
        if existing is not None and existing != trusted:
            raise RuntimeError('Finance trade-summary key ID conflicts with existing trust')
        effective['finance-trade-summary-v1'] = trusted
        receiver_content = 'INTERNAL_TRUSTED_KEYS_JSON=' + json.dumps(
            effective, separators=(',', ':'), sort_keys=True) + '\n'
        receiver = directory + '/trade-' + hashlib.sha256(
            receiver_content.encode()).hexdigest()[:16] + '.env'
        immutable(receiver, receiver_content)

        caller_content = (
            'RAY_INTERNAL_TRADE_FINANCE_PRIVATE_KEY=' + credentials['privateKey'] + '\n'
            'RAY_INTERNAL_TRADE_FINANCE_CALLER=roamly-finance\n'
            'RAY_INTERNAL_TRADE_FINANCE_KEY_ID=finance-trade-summary-v1\n')
        caller = directory + '/finance-trade-summary-v1.env'
        immutable(caller, caller_content)
    return receiver, caller, receiver_files, credentials_path
