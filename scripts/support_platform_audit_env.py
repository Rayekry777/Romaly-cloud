"""Provision support's isolated platform-audit identity without overwriting secrets."""
import json

from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_support_platform_audit_env(client):
    directory = REMOTE_ROOT + '/support-platform-audit'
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
                            'Existing support audit identity differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Support audit identity files require mode 600')

        credentials_path = directory + '/credentials-v1.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate('roamly-support', 'support-audit-v1',
                                      ['platform.audit.support'])
            credentials = {'privateKey': private, 'trustedKeys': json.loads(trust)}
            immutable(credentials_path,
                      json.dumps(credentials, separators=(',', ':')))
        expected = credentials.get('trustedKeys', {}).get('support-audit-v1', {})
        if expected.get('caller') != 'roamly-support' \
                or expected.get('scopes') != ['platform.audit.support']:
            raise RuntimeError('Support audit identity scope differs')
        caller = directory + '/support-audit-v1.env'
        immutable(caller,
            'RAY_AUDIT_TRANSPORT=http-outbox\n'
            'RAY_INTERNAL_AUDIT_CALLER=roamly-support\n'
            'RAY_INTERNAL_AUDIT_KEY_ID=support-audit-v1\n'
            'RAY_INTERNAL_AUDIT_PRIVATE_KEY=' + credentials['privateKey'] + '\n')
    return caller, credentials['trustedKeys'], credentials_path
