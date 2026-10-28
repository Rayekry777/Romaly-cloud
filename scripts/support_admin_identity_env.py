"""Provision support's least-privilege administrator verification identity."""
import hashlib
import json

from remote import REMOTE_ROOT
from service_identity_keys import generate
from support_identity_env import ensure_support_identity_env


def ensure_support_admin_identity_env(client):
    """Return combined identity trust and support's dedicated admin caller env."""
    existing = ensure_support_identity_env(client)
    directory = REMOTE_ROOT + '/support-admin-identity'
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
                            'Existing support administrator identity differs')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError(
                    'Support administrator identity files require mode 600')

        credentials_path = directory + '/credentials-v1.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate(
                'roamly-support', 'support-identity-admin-v1',
                ['identity.admin.verify'])
            credentials = {'privateKey': private, 'trustedKeys': json.loads(trust)}
            immutable(credentials_path,
                      json.dumps(credentials, separators=(',', ':')))
        expected = credentials.get('trustedKeys', {}).get(
            'support-identity-admin-v1', {})
        if expected.get('caller') != 'roamly-support' \
                or expected.get('scopes') != ['identity.admin.verify']:
            raise RuntimeError('Support administrator identity scope differs')

        with sftp.open(existing['identityReceiver']) as stream:
            trusted = json.loads(stream.read().decode().split('=', 1)[1])
        key_id = 'support-identity-admin-v1'
        if key_id in trusted and trusted[key_id] != expected:
            raise RuntimeError('Support administrator key ID conflicts with current trust')
        trusted[key_id] = expected
        receiver_content = 'INTERNAL_TRUSTED_KEYS_JSON=' + json.dumps(
            trusted, separators=(',', ':'), sort_keys=True) + '\n'
        receiver = directory + '/identity-' + hashlib.sha256(
            receiver_content.encode()).hexdigest()[:16] + '.env'
        immutable(receiver, receiver_content)

        caller = directory + '/support-admin-v1.env'
        immutable(caller,
            'RAY_INTERNAL_ADMIN_IDENTITY_CALLER=roamly-support\n'
            'RAY_INTERNAL_ADMIN_IDENTITY_KEY_ID=support-identity-admin-v1\n'
            'RAY_INTERNAL_ADMIN_IDENTITY_PRIVATE_KEY=' + credentials['privateKey'] + '\n')
    return {
        **existing,
        'identityReceiver': receiver,
        'supportAdminCaller': caller,
        'adminCredentials': credentials_path,
    }
