"""Create-once external credentials for broker ACL 2.0; never print or overwrite secrets."""
import json
import secrets
from remote import REMOTE_ROOT

SECURITY = REMOTE_ROOT + '/rocketmq-security'


def ensure_security(ssh):
    with ssh.open_sftp() as sftp:
        try:
            sftp.mkdir(SECURITY, mode=0o700)
        except IOError:
            if sftp.stat(SECURITY).st_mode & 0o077:
                raise RuntimeError('RocketMQ security directory must be private')
        master = SECURITY + '/credentials.json'
        try:
            with sftp.open(master) as stream:
                credentials = json.loads(stream.read())
            if sftp.stat(master).st_mode & 0o077:
                raise RuntimeError('RocketMQ master credentials must be 0600')
        except FileNotFoundError:
            credentials = {role: secrets.token_hex(32) for role in ['admin', 'internal', 'producer', 'consumer']}
            with sftp.open(master, 'wx') as stream:
                sftp.chmod(master, 0o600)
                stream.write(json.dumps(credentials) + '\n')
        contents = {
            'broker-auth.properties': 'initAuthenticationUser=' + json.dumps(dict(username='roamly-mq-admin', password=credentials['admin']))
                + '\ninnerClientAuthenticationCredentials=' + json.dumps(dict(accessKey='roamly-mq-internal', secretKey=credentials['internal'])) + '\n',
            'tools.yml': 'accessKey: roamly-mq-admin\nsecretKey: ' + credentials['admin'] + '\n',
            'bootstrap.json': json.dumps(dict(username='roamly-mq-admin', password=credentials['admin'],
                producerPassword=credentials['producer'], consumerPassword=credentials['consumer'])) + '\n',
            'producer.json': json.dumps(dict(username='roamly-verification-producer', password=credentials['producer'])) + '\n',
            'consumer.json': json.dumps(dict(username='roamly-verification-consumer', password=credentials['consumer'])) + '\n',
        }
        for name, value in contents.items():
            path = SECURITY + '/' + name
            try:
                with sftp.open(path) as stream:
                    if stream.read().decode() != value:
                        raise RuntimeError('Existing RocketMQ credential file differs; refusing to overwrite')
                if sftp.stat(path).st_mode & 0o777 != 0o444:
                    raise RuntimeError('Mounted RocketMQ credential file must be 0444 under private directory')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o444)
                    stream.write(value)
        # Parent 0700 protects host access; mounted files are readable by container UID 3000 only where mounted.
        return credentials
