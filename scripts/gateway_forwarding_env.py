"""Provision the dedicated gateway address key once, never overwrite existing secrets."""
import re
import secrets
from remote import REMOTE_ROOT


def ensure_gateway_forwarding_env(client):
    directory = REMOTE_ROOT + '/gateway-identity'
    path = directory + '/.env'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)
        try:
            with sftp.open(path) as stream:
                content = stream.read().decode('ascii')
        except FileNotFoundError:
            content = 'GATEWAY_FORWARDING_KEY=' + secrets.token_hex(32) + '\n'
            # Exclusive creation prevents replacing a key another deploy has provisioned.
            with sftp.open(path, 'wx') as stream:
                sftp.chmod(path, 0o600)
                stream.write(content)
        if not re.fullmatch(r'GATEWAY_FORWARDING_KEY=[a-f0-9]{64}\n', content):
            raise RuntimeError('Invalid existing gateway key configuration; refusing to replace')
        if sftp.stat(path).st_mode & 0o077:
            raise RuntimeError('Gateway key file must only be accessible by deployment owner')
    return path
