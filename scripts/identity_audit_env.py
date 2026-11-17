"""Independent identity audit signing credentials; immutable env and no secret output."""
import json
from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_identity_audit_env(ssh):
    directory=REMOTE_ROOT+'/identity-audit'
    with ssh.open_sftp() as sftp:
        try: sftp.mkdir(directory,mode=0o700)
        except IOError: sftp.stat(directory)
        def immutable(path,value):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode()!=value: raise RuntimeError('Identity audit configuration differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path,'wx') as stream:
                    sftp.chmod(path,0o600);stream.write(value)
            assert sftp.stat(path).st_mode & 0o077 == 0
        try:
            with sftp.open(directory+'/credentials.json') as stream: credentials=json.loads(stream.read())
        except FileNotFoundError:
            private,trust=generate('roamly-identity','identity-audit-v1',['platform.audit.identity'])
            credentials=dict(privateKey=private,trustedKeys=json.loads(trust))
            immutable(directory+'/credentials.json',json.dumps(credentials))
        assert sftp.stat(directory+'/credentials.json').st_mode & 0o077 == 0
        caller=directory+'/caller.env'
        immutable(caller,'INTERNAL_PRIVATE_KEY='+credentials['privateKey']+'\n')
    return caller,credentials['trustedKeys']
