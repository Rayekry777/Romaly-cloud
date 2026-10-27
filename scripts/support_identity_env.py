"""Provision support's least-privilege consumer-session service identity."""
import hashlib
import json

import yaml

from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_support_identity_env(client):
    """Return immutable identity receiver and support caller environment files."""
    directory = REMOTE_ROOT + '/support-identity'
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
                            'Existing support consumer identity differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Support identity files require mode 600')

        credentials_path = directory + '/credentials-v1.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate(
                'roamly-support', 'support-identity-consumer-v1',
                ['identity.consumer.verify'])
            credentials = {'privateKey': private, 'trustedKeys': json.loads(trust)}
            immutable(credentials_path,
                      json.dumps(credentials, separators=(',', ':')))
        expected = credentials.get('trustedKeys', {}).get(
            'support-identity-consumer-v1', {})
        if expected.get('caller') != 'roamly-support' \
                or expected.get('scopes') != ['identity.consumer.verify']:
            raise RuntimeError('Support consumer identity scope differs')

        with sftp.open(REMOTE_ROOT + '/support-verified.json') as stream:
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
        key_id = 'support-identity-consumer-v1'
        if key_id in trusted:
            if trusted[key_id] != expected:
                raise RuntimeError('Support identity key ID conflicts with current trust')
        else:
            trusted[key_id] = expected
        receiver_content = 'INTERNAL_TRUSTED_KEYS_JSON=' + json.dumps(
            trusted, separators=(',', ':'), sort_keys=True) + '\n'
        receiver = directory + '/identity-' + hashlib.sha256(
            receiver_content.encode()).hexdigest()[:16] + '.env'
        immutable(receiver, receiver_content)

        caller = directory + '/support-consumer-v1.env'
        immutable(caller,
            'RAY_INTERNAL_CONSUMER_IDENTITY_CALLER=roamly-support\n'
            'RAY_INTERNAL_CONSUMER_IDENTITY_KEY_ID=support-identity-consumer-v1\n'
            'RAY_INTERNAL_CONSUMER_IDENTITY_PRIVATE_KEY=' + credentials['privateKey'] + '\n'
            'RAY_INTERNAL_CALLER=roamly-support\n'
            'RAY_INTERNAL_KEY_ID=support-identity-consumer-v1\n'
            'RAY_INTERNAL_PRIVATE_KEY=' + credentials['privateKey'] + '\n')
    return {
        'identityReceiver': receiver,
        'supportCaller': caller,
        'credentials': credentials_path
    }
