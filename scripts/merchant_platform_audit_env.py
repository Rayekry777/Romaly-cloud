"""Provision an isolated merchant audit key and return public trust separately."""
import json

from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_merchant_platform_audit_env(client):
    directory = REMOTE_ROOT + '/merchant-platform-audit'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing merchant audit identity differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Merchant audit identity files must use mode 600')

        credentials_path = directory + '/credentials.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate(
                'roamly-merchant', 'merchant-audit-v1', ['platform.audit.merchant'])
            credentials = dict(privateKey=private, trustedKeys=json.loads(trust))
            immutable(credentials_path, json.dumps(credentials, separators=(',', ':')))
        trusted = credentials.get('trustedKeys', {})
        key = trusted.get('merchant-audit-v1', {})
        if (key.get('caller') != 'roamly-merchant'
                or key.get('scopes') != ['platform.audit.merchant']):
            raise RuntimeError('Merchant audit identity scope differs')
        caller = directory + '/merchant-audit.env'
        immutable(caller,
            'RAY_INTERNAL_AUDIT_PRIVATE_KEY=' + credentials['privateKey'] + '\n'
            'RAY_INTERNAL_AUDIT_CALLER=roamly-merchant\n'
            'RAY_INTERNAL_AUDIT_KEY_ID=merchant-audit-v1\n')
    return caller, trusted, credentials_path
