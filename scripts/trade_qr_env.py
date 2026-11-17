"""Provision trade's fixed-QR HMAC secret without exposing it to Compose or logs."""
import secrets

from remote import REMOTE_ROOT


def ensure_trade_qr_env(client):
    directory = REMOTE_ROOT + '/trade-qr'
    path = directory + '/hmac-v1.env'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)
        try:
            with sftp.open(path) as stream:
                content = stream.read().decode()
        except FileNotFoundError:
            secret = secrets.token_urlsafe(48)
            content = 'RAY_QR_HMAC_SECRET=' + secret + '\n'
            with sftp.open(path, 'wx') as stream:
                stream.write(content)
            sftp.chmod(path, 0o600)
        if sftp.stat(path).st_mode & 0o077:
            raise RuntimeError('QR HMAC environment must use mode 600')
    lines = [line for line in content.splitlines() if line.startswith('RAY_QR_HMAC_SECRET=')]
    if len(lines) != 1 or len(lines[0].split('=', 1)[1]) < 32:
        raise RuntimeError('QR HMAC environment is invalid')
    return path, lines[0].split('=', 1)[1]
