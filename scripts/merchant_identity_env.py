"""Provision merchant's least-privilege identity caller and immutable merged receiver trust."""
import hashlib
import json

from platform_service_env import ensure_platform_service_env
from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_merchant_identity_env(client):
    previous, _ = ensure_platform_service_env(client)
    directory = REMOTE_ROOT + '/merchant-identity'
    with client.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)

        def immutable(path, content):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != content:
                        raise RuntimeError('Existing merchant identity configuration differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o600)
                    stream.write(content)
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Merchant identity configuration requires mode 600')

        # 管理端入驻详情既要实时校验当前管理员权限，也要展示历史审核人摘要。
        # 保留旧的只读摘要凭据文件，使用新 keyId 原子升级，避免改写远程密钥。
        credentials_path = directory + '/review-credentials.json'
        try:
            with sftp.open(credentials_path) as stream:
                credentials = json.loads(stream.read())
        except FileNotFoundError:
            private, trust = generate(
                'roamly-merchant', 'merchant-identity-review-v1',
                ['identity.admin.verify', 'identity.admin.summary'])
            credentials = dict(privateKey=private, trustedKeys=json.loads(trust))
            immutable(credentials_path, json.dumps(credentials))
        if sftp.stat(credentials_path).st_mode & 0o077:
            raise RuntimeError('Merchant identity credential permissions must be 600')

        with sftp.open(previous) as stream:
            trusted = json.loads(stream.read().decode().split('=', 1)[1])
        if trusted.keys() & credentials['trustedKeys'].keys():
            raise RuntimeError('Merchant identity key ID conflicts with existing trust')
        trusted.update(credentials['trustedKeys'])
        content = 'INTERNAL_TRUSTED_KEYS_JSON=' + json.dumps(
            trusted, separators=(',', ':'), sort_keys=True) + '\n'
        receiver = directory + '/identity-' + hashlib.sha256(content.encode()).hexdigest()[:16] + '.env'
        immutable(receiver, content)
        caller = directory + '/merchant-identity-review.env'
        immutable(caller,
            'RAY_INTERNAL_IDENTITY_PRIVATE_KEY=' + credentials['privateKey'] + '\n'
            'RAY_INTERNAL_IDENTITY_CALLER=roamly-merchant\n'
            'RAY_INTERNAL_IDENTITY_KEY_ID=merchant-identity-review-v1\n')
    return receiver, caller
