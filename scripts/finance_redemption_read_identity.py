"""Provision a dedicated read-only identity in a new atomic directory; preserve existing env files."""
import base64
import json
import secrets
import stat
from cryptography.hazmat.primitives import serialization
from service_identity_keys import generate
from remote import REMOTE_ROOT

DIRECTORY = REMOTE_ROOT+'/finance-redemption-read'
KEY_ID = 'trade-finance-redemption-read-v1'
SCOPE = 'finance.redemption.read'


def credentials(ssh):
    """Read existing restricted credentials and verify that the public/private pair is consistent."""
    with ssh.open_sftp() as sftp:
        if stat.S_IMODE(sftp.stat(DIRECTORY).st_mode)!=0o700: raise RuntimeError('Read identity directory must be private')
        result={}
        for name in ('finance','trade'):
            path=DIRECTORY+'/'+name+'.env'
            if stat.S_IMODE(sftp.stat(path).st_mode)!=0o600: raise RuntimeError('Read identity files must be private')
            with sftp.open(path) as stream:
                result[name]=dict(line.split('=',1) for line in stream.read().decode().splitlines() if '=' in line)
        private=serialization.load_der_private_key(base64.b64decode(result['trade']['RAY_INTERNAL_FINANCE_REDEMPTION_READ_PRIVATE_KEY']),password=None)
        public=base64.b64encode(private.public_key().public_bytes(serialization.Encoding.DER,serialization.PublicFormat.SubjectPublicKeyInfo)).decode()
        expected={KEY_ID:{'caller':'roamly-trade','publicKey':public,'scopes':[SCOPE]}}
        if json.loads(result['finance']['RAY_INTERNAL_REDEMPTION_READ_TRUSTED_KEYS'])!=expected \
                or result['trade']['RAY_INTERNAL_FINANCE_REDEMPTION_READ_KEY_ID']!=KEY_ID \
                or result['trade']['RAY_INTERNAL_FINANCE_REDEMPTION_READ_CALLER']!='roamly-trade':
            raise RuntimeError('Read identity pair or minimal scope differs')
        return private


def configure(ssh,compose,previous):
    """Publish both new env files by directory rename; mount only public trust into finance."""
    with ssh.open_sftp() as sftp:
        try: sftp.stat(DIRECTORY)
        except FileNotFoundError:
            pending=DIRECTORY+'-pending-'+secrets.token_hex(6)
            sftp.mkdir(pending,mode=0o700)
            private,trust=generate(caller='roamly-trade',key_id=KEY_ID,scopes=[SCOPE])
            values={'finance':'RAY_INTERNAL_REDEMPTION_READ_TRUSTED_KEYS='+trust+'\n',
                'trade':'RAY_INTERNAL_FINANCE_REDEMPTION_READ_CALLER=roamly-trade\n'
                    +'RAY_INTERNAL_FINANCE_REDEMPTION_READ_KEY_ID='+KEY_ID+'\n'
                    +'RAY_INTERNAL_FINANCE_REDEMPTION_READ_PRIVATE_KEY='+private+'\n'}
            for name,value in values.items():
                path=pending+'/'+name+'.env'
                with sftp.open(path,'wx') as stream: stream.write(value)
                sftp.chmod(path,0o600)
            sftp.rename(pending,DIRECTORY)
    credentials(ssh)
    service=compose['services']['finance']
    if 'RAY_INTERNAL_REDEMPTION_READ_TRUSTED_KEYS' in service.get('environment',{}):
        raise RuntimeError('Inline read trust must not override restricted env file')
    files=service.get('env_file',[])
    if isinstance(files,str): files=[files]
    if DIRECTORY+'/finance.env' not in files: files.append(DIRECTORY+'/finance.env')
    service['env_file']=files
