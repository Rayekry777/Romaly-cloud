"""Provision support's least-privilege merchant-session service identity."""
import hashlib
import json

import yaml

from remote import REMOTE_ROOT
from service_identity_keys import generate


KEY_ID = 'support-merchant-session-v1'


def ensure_support_merchant_env(client):
    """Return immutable merchant receiver and support caller environment files."""
    directory = REMOTE_ROOT + '/support-merchant'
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
                            'Existing support merchant identity differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Support merchant identity files require mode 600')

        credentials_path = directory + '/credentials-v1.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate(
                'roamly-support', KEY_ID, ['merchant.session.verify'])
            credentials = {'privateKey': private, 'trustedKeys': json.loads(trust)}
            immutable(credentials_path,
                      json.dumps(credentials, separators=(',', ':')))

        expected = credentials.get('trustedKeys', {}).get(KEY_ID, {})
        if expected.get('caller') != 'roamly-support' \
                or expected.get('scopes') != ['merchant.session.verify']:
            raise RuntimeError('Support merchant identity scope differs')

        with sftp.open(REMOTE_ROOT + '/merchant-verified.json') as stream:
            evidence = json.loads(stream.read())
        with sftp.open(evidence['release'] + '/compose.yaml') as stream:
            compose = yaml.safe_load(stream.read())
        env_files = compose['services']['merchant'].get('env_file', [])
        env_files = [env_files] if isinstance(env_files, str) else list(env_files)
        trusted = None
        for path in reversed(env_files):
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
            raise RuntimeError('Current merchant trust configuration was not found')
        if KEY_ID in trusted:
            if trusted[KEY_ID] != expected:
                raise RuntimeError('Support merchant key ID conflicts with current trust')
        else:
            trusted[KEY_ID] = expected

        receiver_content = 'INTERNAL_TRUSTED_KEYS_JSON=' + json.dumps(
            trusted, separators=(',', ':'), sort_keys=True) + '\n'
        receiver = directory + '/merchant-' + hashlib.sha256(
            receiver_content.encode()).hexdigest()[:16] + '.env'
        immutable(receiver, receiver_content)

        caller_content = (
            'RAY_INTERNAL_MERCHANT_SESSION_CALLER=roamly-support\n'
            f'RAY_INTERNAL_MERCHANT_SESSION_KEY_ID={KEY_ID}\n'
            'RAY_INTERNAL_MERCHANT_SESSION_PRIVATE_KEY='
            + credentials['privateKey'] + '\n')
        caller = directory + '/support-v1.env'
        immutable(caller, caller_content)

    return {
        'merchantReceiver': receiver,
        'supportCaller': caller,
        'credentials': credentials_path
    }
