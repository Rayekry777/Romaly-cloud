"""Run identity's real HTTP contract tests with isolated VM MySQL and Redis."""
import os
import secrets
from pathlib import Path
import subprocess
from remote import connect
from vm_tunnel import container_ip,forward
from service_identity_keys import generate
ROOT=Path(__file__).resolve().parents[1]
values=dict(line.split('=',1) for line in (ROOT/'.runtime/cloud.env').read_text().splitlines())
with connect() as ssh,forward(ssh,container_ip(ssh,'roamly-cloud-mysql-1'),3306) as dbport,forward(ssh,container_ip(ssh,'roamly-cloud-redis-1'),6379) as redisport:
    private,_=generate()
    env=dict(os.environ,INTERNAL_PRIVATE_KEY=private,RAY_AUDIT_DELIVERY_ENABLED="false",IDENTITY_DB_PASSWORD=values['IDENTITY_DB_PASSWORD'],REDIS_PASSWORD=values['REDIS_PASSWORD'],
        DB_HOST='127.0.0.1',DB_PORT=str(dbport),REDIS_HOST='127.0.0.1',REDIS_PORT=str(redisport),
        RUN_IDENTITY_INTEGRATION='true',GATEWAY_FORWARDING_KEY=secrets.token_hex(32),INTERNAL_TRUSTED_KEYS_JSON=generate()[1])
    result=subprocess.run(['mvn.cmd','-B','-pl','roamly-identity','-am','test','-Dtest=Identity*RuntimeTest,IdentityAuditPublisherTest,ConsumerAuthServiceImplTest,AdminAuthServiceImplTest,UserAccountSecurityServiceImplTest,GatewayAddressFilterTest,InternalServiceFilterTest','-Dsurefire.failIfNoSpecifiedTests=false'],cwd=ROOT,env=env)
    raise SystemExit(result.returncode)
