"""Provision the immutable HMAC key used only by platform Redis fan-out peers."""
import secrets

from remote import REMOTE_ROOT

DIRECTORY = REMOTE_ROOT + '/platform-session-fanout'
ENV_FILE = DIRECTORY + '/fanout.env'


def ensure_platform_session_fanout_env(client):
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(DIRECTORY, mode=0o700)
        except IOError:
            sftp.stat(DIRECTORY)
        if sftp.stat(DIRECTORY).st_mode & 0o077:
            raise RuntimeError('Platform session fanout directory permissions are too broad')
        try:
            with sftp.open(ENV_FILE) as source:
                content = source.read().decode()
        except FileNotFoundError:
            content = 'RAY_REALTIME_REDIS_FANOUT_SECRET=' + secrets.token_urlsafe(32) + '\n'
            with sftp.open(ENV_FILE, 'wx') as target:
                sftp.chmod(ENV_FILE, 0o600)
                target.write(content)
        if sftp.stat(ENV_FILE).st_mode & 0o077:
            raise RuntimeError('Platform session fanout credentials must be private')
        values = dict(line.split('=', 1) for line in content.splitlines() if '=' in line)
        if len(values.get('RAY_REALTIME_REDIS_FANOUT_SECRET', '')) < 32:
            raise RuntimeError('Platform session fanout secret is invalid')
    return ENV_FILE
