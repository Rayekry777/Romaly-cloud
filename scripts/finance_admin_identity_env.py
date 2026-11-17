"""Provision finance's least-privilege administrator verification identity."""
import hashlib
import json

from finance_refund_env import ensure_finance_refund_env
from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_finance_admin_identity_env(client):
    existing = ensure_finance_refund_env(client)
    directory = REMOTE_ROOT + '/finance-admin-identity'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing finance administrator identity differs')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Finance administrator identity files require mode 600')

        credentials_path = directory + '/credentials-v1.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate(
                'roamly-finance', 'finance-identity-admin-v1',
                ['identity.admin.verify'])
            credentials = {'privateKey': private, 'trustedKeys': json.loads(trust)}
            immutable(credentials_path, json.dumps(credentials, separators=(',', ':')))
        key = credentials.get('trustedKeys', {}).get('finance-identity-admin-v1', {})
        if key.get('caller') != 'roamly-finance' \
                or key.get('scopes') != ['identity.admin.verify']:
            raise RuntimeError('Finance administrator identity scope differs')

        with sftp.open(existing['identityReceiver']) as stream:
            trusted = json.loads(stream.read().decode().split('=', 1)[1])
        if trusted.keys() & credentials['trustedKeys'].keys():
            raise RuntimeError('Finance administrator key ID conflicts with existing trust')
        trusted.update(credentials['trustedKeys'])
        receiver_content = 'INTERNAL_TRUSTED_KEYS_JSON=' + json.dumps(
            trusted, separators=(',', ':'), sort_keys=True) + '\n'
        receiver = directory + '/identity-' + hashlib.sha256(
            receiver_content.encode()).hexdigest()[:16] + '.env'
        immutable(receiver, receiver_content)

        caller = directory + '/finance-admin-v1.env'
        immutable(caller,
            'RAY_INTERNAL_IDENTITY_ADMIN_CALLER=roamly-finance\n'
            'RAY_INTERNAL_IDENTITY_ADMIN_KEY_ID=finance-identity-admin-v1\n'
            'RAY_INTERNAL_IDENTITY_ADMIN_PRIVATE_KEY=' + credentials['privateKey'] + '\n')
    return {
        **existing,
        'identityReceiver': receiver,
        'financeAdminCaller': caller,
        'adminCredentials': credentials_path,
    }
