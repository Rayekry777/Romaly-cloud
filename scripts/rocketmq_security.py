"""Create-once external credentials for broker ACL 2.0; never print or overwrite secrets."""
import json
import re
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
        audit_path = SECURITY + '/identity-audit-producer.secret'
        try:
            with sftp.open(audit_path) as stream:
                audit_password = stream.read().decode().strip()
            if not re.fullmatch(r'[0-9a-f]{64}', audit_password):
                raise RuntimeError('Invalid identity audit producer secret')
        except FileNotFoundError:
            audit_password = secrets.token_hex(32)
            with sftp.open(audit_path, 'wx') as stream:
                sftp.chmod(audit_path, 0o600)
                stream.write(audit_password + '\n')
        platform_path = SECURITY + '/platform-audit-consumer.secret'
        try:
            with sftp.open(platform_path) as stream:
                platform_password = stream.read().decode().strip()
            if not re.fullmatch(r'[0-9a-f]{64}', platform_password):
                raise RuntimeError('Invalid platform audit consumer secret')
        except FileNotFoundError:
            platform_password = secrets.token_hex(32)
            with sftp.open(platform_path, 'wx') as stream:
                sftp.chmod(platform_path, 0o600)
                stream.write(platform_password + '\n')
        realtime_path = SECURITY + '/platform-realtime-consumer.secret'
        try:
            with sftp.open(realtime_path) as stream:
                realtime_password = stream.read().decode().strip()
            if not re.fullmatch(r'[0-9a-f]{64}', realtime_password):
                raise RuntimeError('Invalid platform realtime consumer secret')
        except FileNotFoundError:
            realtime_password = secrets.token_hex(32)
            with sftp.open(realtime_path, 'wx') as stream:
                sftp.chmod(realtime_path, 0o600)
                stream.write(realtime_password + '\n')
        merchant_realtime_path = SECURITY + '/merchant-realtime-producer.secret'
        try:
            with sftp.open(merchant_realtime_path) as stream:
                merchant_realtime_password = stream.read().decode().strip()
            if not re.fullmatch(r'[0-9a-f]{64}', merchant_realtime_password):
                raise RuntimeError('Invalid merchant realtime producer secret')
        except FileNotFoundError:
            merchant_realtime_password = secrets.token_hex(32)
            with sftp.open(merchant_realtime_path, 'wx') as stream:
                sftp.chmod(merchant_realtime_path, 0o600)
                stream.write(merchant_realtime_password + '\n')
        product_audit_path = SECURITY + '/product-audit-producer.secret'
        try:
            with sftp.open(product_audit_path) as stream:
                product_audit_password = stream.read().decode().strip()
            if not re.fullmatch(r'[0-9a-f]{64}', product_audit_password):
                raise RuntimeError('Invalid product audit producer secret')
        except FileNotFoundError:
            product_audit_password = secrets.token_hex(32)
            with sftp.open(product_audit_path, 'wx') as stream:
                sftp.chmod(product_audit_path, 0o600)
                stream.write(product_audit_password + '\n')
        trade_audit_path = SECURITY + '/trade-audit-producer.secret'
        try:
            with sftp.open(trade_audit_path) as stream:
                trade_audit_password = stream.read().decode().strip()
            if not re.fullmatch(r'[0-9a-f]{64}', trade_audit_password):
                raise RuntimeError('Invalid trade audit producer secret')
        except FileNotFoundError:
            trade_audit_password = secrets.token_hex(32)
            with sftp.open(trade_audit_path, 'wx') as stream:
                sftp.chmod(trade_audit_path, 0o600)
                stream.write(trade_audit_password + '\n')
        delay_producer_path = SECURITY + '/trade-order-delay-producer.secret'
        try:
            with sftp.open(delay_producer_path) as stream:
                delay_producer_password = stream.read().decode().strip()
            if not re.fullmatch(r'[0-9a-f]{64}', delay_producer_password):
                raise RuntimeError('Invalid trade order-delay producer secret')
        except FileNotFoundError:
            delay_producer_password = secrets.token_hex(32)
            with sftp.open(delay_producer_path, 'wx') as stream:
                sftp.chmod(delay_producer_path, 0o600)
                stream.write(delay_producer_password + '\n')
        delay_consumer_path = SECURITY + '/trade-order-delay-consumer.secret'
        try:
            with sftp.open(delay_consumer_path) as stream:
                delay_consumer_password = stream.read().decode().strip()
            if not re.fullmatch(r'[0-9a-f]{64}', delay_consumer_password):
                raise RuntimeError('Invalid trade order-delay consumer secret')
        except FileNotFoundError:
            delay_consumer_password = secrets.token_hex(32)
            with sftp.open(delay_consumer_path, 'wx') as stream:
                sftp.chmod(delay_consumer_path, 0o600)
                stream.write(delay_consumer_password + '\n')
        dead_letter_path = SECURITY + '/platform-dead-letter-producer.secret'
        try:
            with sftp.open(dead_letter_path) as stream:
                dead_letter_password = stream.read().decode().strip()
            if not re.fullmatch(r'[0-9a-f]{64}', dead_letter_password):
                raise RuntimeError('Invalid platform dead-letter producer secret')
        except FileNotFoundError:
            dead_letter_password = secrets.token_hex(32)
            with sftp.open(dead_letter_path, 'wx') as stream:
                sftp.chmod(dead_letter_path, 0o600)
                stream.write(dead_letter_password + '\n')
        replay_path = SECURITY + '/dead-letter-replayer.secret'
        try:
            with sftp.open(replay_path) as stream:
                replay_password = stream.read().decode().strip()
            if not re.fullmatch(r'[0-9a-f]{64}', replay_password):
                raise RuntimeError('Invalid dead-letter replayer secret')
        except FileNotFoundError:
            replay_password = secrets.token_hex(32)
            with sftp.open(replay_path, 'wx') as stream:
                sftp.chmod(replay_path, 0o600)
                stream.write(replay_password + '\n')
        finance_secrets = {}
        for role in ('event-producer', 'refund-consumer', 'dead-letter-producer'):
            secret_path = SECURITY + '/finance-' + role + '.secret'
            try:
                with sftp.open(secret_path) as stream:
                    password = stream.read().decode().strip()
                if not re.fullmatch(r'[0-9a-f]{64}', password):
                    raise RuntimeError('Invalid finance RocketMQ secret')
            except FileNotFoundError:
                password = secrets.token_hex(32)
                with sftp.open(secret_path, 'wx') as stream:
                    sftp.chmod(secret_path, 0o600)
                    stream.write(password + '\n')
            finance_secrets[role] = password
        contents = {
            'broker-auth.properties': 'initAuthenticationUser=' + json.dumps(dict(username='roamly-mq-admin', password=credentials['admin']))
                + '\ninnerClientAuthenticationCredentials=' + json.dumps(dict(accessKey='roamly-mq-internal', secretKey=credentials['internal'])) + '\n',
            'tools.yml': 'accessKey: roamly-mq-admin\nsecretKey: ' + credentials['admin'] + '\n',
            'bootstrap.json': json.dumps(dict(username='roamly-mq-admin', password=credentials['admin'],
                producerPassword=credentials['producer'], consumerPassword=credentials['consumer'],
                auditProducerPassword=audit_password, platformAuditPassword=platform_password,
                platformRealtimePassword=realtime_password,
                merchantRealtimePassword=merchant_realtime_password,
                productAuditPassword=product_audit_password,
                tradeAuditPassword=trade_audit_password,
                tradeOrderDelayProducerPassword=delay_producer_password,
                tradeOrderDelayConsumerPassword=delay_consumer_password,
                platformDeadLetterPassword=dead_letter_password, deadLetterReplayPassword=replay_password,
                financeEventProducerPassword=finance_secrets['event-producer'],
                financeRefundConsumerPassword=finance_secrets['refund-consumer'],
                financeDeadLetterProducerPassword=finance_secrets['dead-letter-producer'])) + '\n',
            'producer.json': json.dumps(dict(username='roamly-verification-producer', password=credentials['producer'])) + '\n',
            'consumer.json': json.dumps(dict(username='roamly-verification-consumer', password=credentials['consumer'])) + '\n',
            'identity-audit.json': json.dumps(dict(username='roamly-identity-audit', password=audit_password)) + '\n',
            'identity-audit.env': 'RAY_AUDIT_TRANSPORT=rocketmq\nRAY_ROCKETMQ_NAMESRV_ADDR=rocketmq-nameserver:9876\n'
                'RAY_ROCKETMQ_ACCESS_KEY=roamly-identity-audit\nRAY_ROCKETMQ_SECRET_KEY=' + audit_password + '\n',
            'platform-audit.json': json.dumps(dict(username='roamly-platform-audit', password=platform_password)) + '\n',
            'platform-audit.env': 'RAY_ROCKETMQ_AUDIT_CONSUMER_ENABLED=true\nRAY_ROCKETMQ_NAMESRV_ADDR=rocketmq-nameserver:9876\n'
                'RAY_ROCKETMQ_ACCESS_KEY=roamly-platform-audit\nRAY_ROCKETMQ_SECRET_KEY=' + platform_password + '\n',
            'platform-realtime.json': json.dumps(dict(username='roamly-platform-realtime', password=realtime_password)) + '\n',
            'platform-realtime.env': 'RAY_ROCKETMQ_REALTIME_CONSUMER_ENABLED=true\n'
                'RAY_ROCKETMQ_REALTIME_ACCESS_KEY=roamly-platform-realtime\n'
                'RAY_ROCKETMQ_REALTIME_SECRET_KEY=' + realtime_password + '\n',
            'merchant-realtime.json': json.dumps(dict(username='roamly-merchant-realtime',
                password=merchant_realtime_password)) + '\n',
            'merchant-realtime.env': 'RAY_REALTIME_TRANSPORT=rocketmq\n'
                'RAY_ROCKETMQ_NAMESRV_ADDR=rocketmq-nameserver:9876\n'
                'RAY_ROCKETMQ_REALTIME_ACCESS_KEY=roamly-merchant-realtime\n'
                'RAY_ROCKETMQ_REALTIME_SECRET_KEY=' + merchant_realtime_password + '\n',
            'product-audit.json': json.dumps(dict(username='roamly-product-audit',
                password=product_audit_password)) + '\n',
            'product-audit.env': 'RAY_AUDIT_TRANSPORT=rocketmq\n'
                'RAY_ROCKETMQ_NAMESRV_ADDR=rocketmq-nameserver:9876\n'
                'RAY_ROCKETMQ_AUDIT_ACCESS_KEY=roamly-product-audit\n'
                'RAY_ROCKETMQ_AUDIT_SECRET_KEY=' + product_audit_password + '\n',
            'trade-audit.json': json.dumps(dict(username='roamly-trade-audit',
                password=trade_audit_password)) + '\n',
            'trade-audit.env': 'RAY_TRADE_AUDIT_TRANSPORT=rocketmq\n'
                'RAY_ROCKETMQ_NAMESRV_ADDR=rocketmq-nameserver:9876\n'
                'RAY_TRADE_AUDIT_ACCESS_KEY=roamly-trade-audit\n'
                'RAY_TRADE_AUDIT_SECRET_KEY=' + trade_audit_password + '\n',
            'trade-order-delay-producer.json': json.dumps(dict(
                username='roamly-trade-order-delay-producer', password=delay_producer_password)) + '\n',
            'trade-order-delay-consumer.json': json.dumps(dict(
                username='roamly-trade-order-delay-consumer', password=delay_consumer_password)) + '\n',
            'trade-order-delay.env': 'RAY_ROCKETMQ_ORDER_DELAY_ENABLED=true\n'
                'RAY_ROCKETMQ_NAMESRV_ADDR=rocketmq-nameserver:9876\n'
                'RAY_ROCKETMQ_ORDER_DELAY_PRODUCER_ACCESS_KEY=roamly-trade-order-delay-producer\n'
                'RAY_ROCKETMQ_ORDER_DELAY_PRODUCER_SECRET_KEY=' + delay_producer_password + '\n'
                'RAY_ROCKETMQ_ORDER_DELAY_CONSUMER_ACCESS_KEY=roamly-trade-order-delay-consumer\n'
                'RAY_ROCKETMQ_ORDER_DELAY_CONSUMER_SECRET_KEY=' + delay_consumer_password + '\n',
            'platform-dead-letter.json': json.dumps(dict(username='roamly-platform-dead-letter', password=dead_letter_password)) + '\n',
            'platform-dead-letter.env': 'RAY_ROCKETMQ_DEAD_LETTER_ACCESS_KEY=roamly-platform-dead-letter\n'
                'RAY_ROCKETMQ_DEAD_LETTER_SECRET_KEY=' + dead_letter_password + '\n',
            'dead-letter-replayer.json': json.dumps(dict(username='roamly-dead-letter-replayer', password=replay_password)) + '\n',
            'finance-event-producer.json': json.dumps(dict(
                username='roamly-finance-event-producer',
                password=finance_secrets['event-producer'])) + '\n',
            'finance-refund-consumer.json': json.dumps(dict(
                username='roamly-finance-refund-consumer',
                password=finance_secrets['refund-consumer'])) + '\n',
            'finance-dead-letter-producer.json': json.dumps(dict(
                username='roamly-finance-dead-letter-producer',
                password=finance_secrets['dead-letter-producer'])) + '\n',
            'finance-refund-execution.env':
                'RAY_ROCKETMQ_NAMESRV_ADDR=rocketmq-nameserver:9876\n'
                'RAY_ROCKETMQ_FINANCE_PRODUCER_ENABLED=true\n'
                'RAY_ROCKETMQ_FINANCE_PRODUCER_ACCESS_KEY=roamly-finance-event-producer\n'
                'RAY_ROCKETMQ_FINANCE_PRODUCER_SECRET_KEY=' + finance_secrets['event-producer'] + '\n'
                'RAY_ROCKETMQ_REFUND_CONSUMER_ENABLED=true\n'
                'RAY_ROCKETMQ_REFUND_CONSUMER_ACCESS_KEY=roamly-finance-refund-consumer\n'
                'RAY_ROCKETMQ_REFUND_CONSUMER_SECRET_KEY=' + finance_secrets['refund-consumer'] + '\n'
                'RAY_ROCKETMQ_DEAD_LETTER_ACCESS_KEY=roamly-finance-dead-letter-producer\n'
                'RAY_ROCKETMQ_DEAD_LETTER_SECRET_KEY=' + finance_secrets['dead-letter-producer'] + '\n',
        }
        for name, value in contents.items():
            path = SECURITY + '/' + name
            try:
                with sftp.open(path) as stream:
                    existing = stream.read().decode()
                    if name == 'bootstrap.json':
                        current = json.loads(existing)
                        desired = json.loads(value)
                        # One-time additive migration: preserve every existing secret, add only missing roles.
                        if any(current.get(key) != val for key, val in desired.items() if key in current):
                            raise RuntimeError('Existing RocketMQ bootstrap credentials differ; refusing overwrite')
                        missing = [key for key in ('auditProducerPassword', 'platformAuditPassword',
                            'platformRealtimePassword', 'merchantRealtimePassword', 'platformDeadLetterPassword',
                            'deadLetterReplayPassword', 'productAuditPassword',
                            'tradeAuditPassword',
                            'tradeOrderDelayProducerPassword', 'tradeOrderDelayConsumerPassword',
                            'financeEventProducerPassword', 'financeRefundConsumerPassword',
                            'financeDeadLetterProducerPassword')
                            if current.get(key) is None]
                        if missing:
                            for key in missing:
                                current[key] = desired[key]
                            value = json.dumps(current) + '\n'
                            temporary = path + '.migration'
                            try:
                                sftp.remove(temporary)
                            except IOError:
                                pass
                            with sftp.open(temporary, 'wx') as target:
                                sftp.chmod(temporary, 0o444)
                                target.write(value)
                            sftp.remove(path)
                            sftp.rename(temporary, path)
                        elif current != desired:
                            raise RuntimeError('Existing RocketMQ bootstrap credentials differ; refusing overwrite')
                    elif existing != value:
                        raise RuntimeError('Existing RocketMQ credential file differs; refusing to overwrite')
                if sftp.stat(path).st_mode & 0o777 != 0o444:
                    raise RuntimeError('Mounted RocketMQ credential file must be 0444 under private directory')
            except FileNotFoundError:
                with sftp.open(path, 'wx') as stream:
                    sftp.chmod(path, 0o444)
                    stream.write(value)
        # Parent 0700 protects host access; mounted files are readable by container UID 3000 only where mounted.
        return dict(credentials, identityAudit=audit_password, platformAudit=platform_password,
                    platformRealtime=realtime_password, merchantRealtime=merchant_realtime_password,
                    productAudit=product_audit_password,
                    tradeAudit=trade_audit_password,
                    tradeOrderDelayProducer=delay_producer_password,
                    tradeOrderDelayConsumer=delay_consumer_password,
                    platformDeadLetter=dead_letter_password,
                    deadLetterReplay=replay_password,
                    financeEventProducer=finance_secrets['event-producer'],
                    financeRefundConsumer=finance_secrets['refund-consumer'],
                    financeDeadLetterProducer=finance_secrets['dead-letter-producer'])
