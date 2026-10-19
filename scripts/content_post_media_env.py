"""Provision content's post-media reader and merge its public key into platform trust."""
import hashlib
import json

from merchant_review_media_env import ensure_merchant_review_media_env
from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_content_post_media_env(client):
    previous, _, _ = ensure_merchant_review_media_env(client)
    directory = REMOTE_ROOT + '/content-post-media'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing content post-media identity differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Content post-media identity files require mode 600')

        credentials_path = directory + '/credentials.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate('roamly-content', 'content-post-media-v1',
                                      ['platform.media.post-read'])
            credentials = dict(privateKey=private, trustedKeys=json.loads(trust))
            immutable(credentials_path, json.dumps(credentials, separators=(',', ':')))
        key = credentials.get('trustedKeys', {}).get('content-post-media-v1', {})
        if (key.get('caller') != 'roamly-content'
                or key.get('scopes') != ['platform.media.post-read']):
            raise RuntimeError('Content post-media identity scope differs')

        with sftp.open(previous) as stream:
            trusted = json.loads(stream.read().decode().split('=', 1)[1])
        if trusted.keys() & credentials['trustedKeys'].keys():
            raise RuntimeError('Content post-media key ID conflicts with existing trust')
        trusted.update(credentials['trustedKeys'])
        receiver_content = 'MEDIA_TRUSTED_KEYS_JSON=' + json.dumps(
            trusted, separators=(',', ':'), sort_keys=True) + '\n'
        receiver = directory + '/platform-' + hashlib.sha256(
            receiver_content.encode()).hexdigest()[:16] + '.env'
        immutable(receiver, receiver_content)
        caller = directory + '/content-post-media-v1.env'
        immutable(caller,
            'RAY_INTERNAL_POST_MEDIA_PRIVATE_KEY=' + credentials['privateKey'] + '\n'
            'RAY_INTERNAL_POST_MEDIA_CALLER=roamly-content\n'
            'RAY_INTERNAL_POST_MEDIA_KEY_ID=content-post-media-v1\n')
    return receiver, caller, credentials_path
