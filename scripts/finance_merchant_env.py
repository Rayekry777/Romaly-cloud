"""Provision finance's least-privilege merchant-session identity on the test VM."""
import hashlib
import json

from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_finance_merchant_env(client, merchant_service):
    directory = REMOTE_ROOT + '/finance-merchant'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing finance merchant identity differs')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Finance merchant identity files require mode 600')

        credentials_path = directory + '/credentials-v1.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate('roamly-finance',
                                      'finance-merchant-session-v1',
                                      ['merchant.session.verify'])
            credentials = {'privateKey': private, 'trustedKeys': json.loads(trust)}
            immutable(credentials_path, json.dumps(credentials, separators=(',', ':')))
        trusted = credentials.get('trustedKeys', {}).get(
                'finance-merchant-session-v1', {})
        if trusted.get('caller') != 'roamly-finance' \
                or trusted.get('scopes') != ['merchant.session.verify']:
            raise RuntimeError('Finance merchant-session scope differs')

        env_files = merchant_service.get('env_file', [])
        if isinstance(env_files, str):
            env_files = [env_files]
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
            raise RuntimeError('Merchant effective trust configuration was not found')
        existing = effective.get('finance-merchant-session-v1')
        if existing is not None and existing != trusted:
            raise RuntimeError('Finance merchant key ID conflicts with existing trust')
        effective['finance-merchant-session-v1'] = trusted
        receiver_content = 'INTERNAL_TRUSTED_KEYS_JSON=' + json.dumps(
            effective, separators=(',', ':'), sort_keys=True) + '\n'
        receiver = directory + '/merchant-' + hashlib.sha256(
            receiver_content.encode()).hexdigest()[:16] + '.env'
        immutable(receiver, receiver_content)

        caller_content = (
            'RAY_INTERNAL_MERCHANT_SESSION_PRIVATE_KEY=' + credentials['privateKey'] + '\n'
            'RAY_INTERNAL_MERCHANT_SESSION_CALLER=roamly-finance\n'
            'RAY_INTERNAL_MERCHANT_SESSION_KEY_ID=finance-merchant-session-v1\n')
        caller = directory + '/finance-merchant-session-v1.env'
        immutable(caller, caller_content)
    return receiver, caller, receiver_files, credentials_path
