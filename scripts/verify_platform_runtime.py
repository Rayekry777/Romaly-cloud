"""Run platform real MySQL/HTTP integration tests over SSH, no middleware host ports."""
import os
from pathlib import Path
import subprocess
from remote import connect
from vm_tunnel import container_ip, forward

ROOT = Path(__file__).resolve().parents[1]
values = dict(line.split('=',1) for line in (ROOT/'.runtime/cloud.env').read_text().splitlines() if '=' in line)
with connect() as ssh, \
        forward(ssh, container_ip(ssh,'roamly-cloud-mysql-1'),3306) as port, \
        forward(ssh, container_ip(ssh,'roamly-cloud-redis-1'),6379) as redis_port:
    env = dict(os.environ, DB_HOST='127.0.0.1',DB_PORT=str(port),PLATFORM_DB_PASSWORD=values['PLATFORM_DB_PASSWORD'],
               REDIS_HOST='127.0.0.1',REDIS_PORT=str(redis_port),REDIS_PASSWORD=values['REDIS_PASSWORD'],
               RUN_PLATFORM_INTEGRATION='true')
    result = subprocess.run(['mvn.cmd','-B','-pl','roamly-platform','-am','test',
        '-Dtest=Platform*RuntimeTest','-Dsurefire.failIfNoSpecifiedTests=false',
        '-DargLine=-Duser.language=en -Duser.country=US'],cwd=ROOT,env=env)
    raise SystemExit(result.returncode)
