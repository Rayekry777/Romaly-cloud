"""Provision trade's least-privilege administrator verification identity."""
import hashlib
import json

import yaml

from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_trade_admin_identity_env(client):
    directory = REMOTE_ROOT + '/trade-admin-identity'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing trade administrator identity differs')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Trade administrator identity files require mode 600')

        credentials_path = directory + '/credentials-v1.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate(
                'roamly-trade', 'trade-identity-admin-v1',
                ['identity.admin.verify'])
            credentials = {'privateKey': private, 'trustedKeys': json.loads(trust)}
            immutable(credentials_path, json.dumps(credentials, separators=(',', ':')))
        key = credentials.get('trustedKeys', {}).get('trade-identity-admin-v1', {})
        if key.get('caller') != 'roamly-trade' \
                or key.get('scopes') != ['identity.admin.verify']:
            raise RuntimeError('Trade administrator identity scope differs')

        with sftp.open(REMOTE_ROOT + '/identity-verified.json') as stream:
            evidence = json.loads(stream.read())
        with sftp.open(evidence['release'] + '/compose.yaml') as stream:
            compose = yaml.safe_load(stream.read())
        trusted = None
        for path in reversed(compose['services']['identity'].get('env_file', [])):
            try:
                with sftp.open(path) as stream:
                    content = stream.read().decode()
            except FileNotFoundError:
                continue
            line = next((item for item in content.splitlines()
                         if item.startswith('INTERNAL_TRUSTED_KEYS_JSON=')), None)
            if line:
                trusted = json.loads(line.split('=', 1)[1])
                break
        if trusted is None:
            raise RuntimeError('Current identity trust configuration was not found')
        if trusted.keys() & credentials['trustedKeys'].keys():
            existing = trusted['trade-identity-admin-v1']
            if existing != credentials['trustedKeys']['trade-identity-admin-v1']:
                raise RuntimeError('Trade administrator key ID conflicts with current trust')
        else:
            trusted.update(credentials['trustedKeys'])
        receiver_content = 'INTERNAL_TRUSTED_KEYS_JSON=' + json.dumps(
            trusted, separators=(',', ':'), sort_keys=True) + '\n'
        receiver = directory + '/identity-' + hashlib.sha256(
            receiver_content.encode()).hexdigest()[:16] + '.env'
        immutable(receiver, receiver_content)

        caller = directory + '/trade-admin-v1.env'
        immutable(caller,
            'RAY_INTERNAL_IDENTITY_CALLER=roamly-trade\n'
            'RAY_INTERNAL_IDENTITY_KEY_ID=trade-identity-admin-v1\n'
            'RAY_INTERNAL_IDENTITY_PRIVATE_KEY=' + credentials['privateKey'] + '\n')
    return {'identityReceiver': receiver, 'tradeCaller': caller,
            'credentials': credentials_path}
