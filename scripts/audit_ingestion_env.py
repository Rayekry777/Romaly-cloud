"""Create isolated audit probe credentials and immutable receiver trust; never overwrite existing env."""
import hashlib
import json
from remote import REMOTE_ROOT
from service_identity_keys import generate
from identity_audit_env import ensure_identity_audit_env
from merchant_platform_audit_env import ensure_merchant_platform_audit_env
from support_platform_audit_env import ensure_support_platform_audit_env


def ensure_audit_receiver_env(ssh):
    _,production_trust=ensure_identity_audit_env(ssh)
    _,merchant_trust,_=ensure_merchant_platform_audit_env(ssh)
    _,support_trust,_=ensure_support_platform_audit_env(ssh)
    directory=REMOTE_ROOT+'/audit-ingestion'
    with ssh.open_sftp() as sftp:
        try: sftp.mkdir(directory,mode=0o700)
        except IOError: sftp.stat(directory)
        def immutable(path,value):
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode()!=value: raise RuntimeError('Existing audit configuration differs; refusing overwrite')
            except FileNotFoundError:
                with sftp.open(path,'wx') as stream:
                    sftp.chmod(path,0o600);stream.write(value)
            assert sftp.stat(path).st_mode & 0o077 == 0
        try:
            with sftp.open(directory+'/credentials.json') as stream: credentials=json.loads(stream.read())
        except FileNotFoundError:
            credentials={}
            for name,scopes in [('allowed',['platform.audit.identity']),('denied',[])]:
                private,trust=generate('roamly-audit-verification','audit-'+name+'-v1',scopes)
                credentials[name]=dict(privateKey=private,trustedKeys=json.loads(trust))
            immutable(directory+'/credentials.json',json.dumps(credentials))
        assert sftp.stat(directory+'/credentials.json').st_mode & 0o077 == 0
        trust={**credentials['allowed']['trustedKeys'],**credentials['denied']['trustedKeys'],
               **production_trust,**merchant_trust,**support_trust}
        content='AUDIT_TRUSTED_KEYS_JSON='+json.dumps(trust,separators=(',',':'),sort_keys=True)+'\n'
        receiver=directory+'/receiver-'+hashlib.sha256(content.encode()).hexdigest()[:16]+'.env'
        immutable(receiver,content)
        caller=directory+'/probe.env'
        immutable(caller,'INTERNAL_PRIVATE_KEY='+credentials['allowed']['privateKey']+'\nRAY_INTERNAL_CALLER=roamly-audit-verification\nRAY_INTERNAL_KEY_ID=audit-allowed-v1\n')
    return receiver,caller
