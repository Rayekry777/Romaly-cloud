"""Create immutable VM-only S3 credentials for SeaweedFS and the platform service."""
import json
import secrets

from remote import REMOTE_ROOT


DIRECTORY = REMOTE_ROOT + '/seaweedfs'
CREDENTIALS = DIRECTORY + '/credentials.json'
S3_CONFIG = DIRECTORY + '/s3.json'
PLATFORM_ENV = DIRECTORY + '/platform.env'


def _write_exclusive(sftp, path, content):
    with sftp.open(path, 'wx') as stream:
        stream.write(content)
    sftp.chmod(path, 0o600)


def ensure_seaweedfs_env(client):
    """Return immutable server config and platform env paths without exposing credential values."""
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(DIRECTORY, mode=0o700)
        except IOError:
            sftp.stat(DIRECTORY)
        try:
            with sftp.open(CREDENTIALS) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            credentials = {
                'accessKey': secrets.token_hex(10),
                'secretKey': secrets.token_hex(20)
            }
            _write_exclusive(sftp, CREDENTIALS, json.dumps(credentials, separators=(',', ':')) + '\n')
        access_key = credentials.get('accessKey', '')
        secret_key = credentials.get('secretKey', '')
        if not (len(access_key) == 20 and len(secret_key) == 40
                and access_key.isalnum() and secret_key.isalnum()):
            raise RuntimeError('Invalid immutable SeaweedFS credentials')
        config = json.dumps({'identities': [{
            'name': 'roamly-platform',
            'credentials': [{'accessKey': access_key, 'secretKey': secret_key}],
            'actions': ['Read', 'List', 'Write']
        }]}, separators=(',', ':'), sort_keys=True) + '\n'
        environment = '\n'.join([
            'S3_ENDPOINT=http://seaweedfs:8333',
            'S3_REGION=us-east-1',
            'S3_BUCKET=roamly-business',
            'S3_ACCESS_KEY=' + access_key,
            'S3_SECRET_KEY=' + secret_key,
            ''
        ])
        for path, content in ((S3_CONFIG, config), (PLATFORM_ENV, environment)):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('SeaweedFS configuration differs; refusing overwrite')
            except FileNotFoundError:
                _write_exclusive(sftp, path, content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('SeaweedFS secret files require mode 600')
    return S3_CONFIG, PLATFORM_ENV
