"""Provision a verification caller's key once; receivers get only its public key and scopes."""
import json
from remote import REMOTE_ROOT
from service_identity_keys import generate


def ensure_internal_service_env(client):
    directory=REMOTE_ROOT+'/internal-identity'
    with client.open_sftp() as sftp:
        try: sftp.mkdir(directory,mode=0o700)
        except IOError: sftp.stat(directory)
        try:
            with sftp.open(directory+'/credentials.json') as stream: credentials=json.loads(stream.read())
        except FileNotFoundError:
            private,trust=generate()
            credentials=dict(privateKey=private,trustedKeys=json.loads(trust))
            with sftp.open(directory+'/credentials.json','wx') as stream:
                sftp.chmod(directory+'/credentials.json',0o600);stream.write(json.dumps(credentials))
        if sftp.stat(directory+'/credentials.json').st_mode & 0o077: raise RuntimeError('Internal credential permissions must be 600')
        files={'identity.env':'INTERNAL_TRUSTED_KEYS_JSON='+json.dumps(credentials['trustedKeys'],separators=(',',':'))+'\n',
               'verification.env':'INTERNAL_PRIVATE_KEY='+credentials['privateKey']+'\n'}
        for name,content in files.items():
            path=directory+'/'+name
            try:
                with sftp.open(path) as stream: existing=stream.read().decode()
                if content!=existing: raise RuntimeError('Internal credentials differ; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path,'wx') as stream:
                    sftp.chmod(path,0o600);stream.write(content)
            if sftp.stat(path).st_mode & 0o077: raise RuntimeError('Internal environment permissions must be 600')
    return directory+'/identity.env'
