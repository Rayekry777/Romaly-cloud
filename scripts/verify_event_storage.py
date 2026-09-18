"""Exercise event durability and command deduplication on the isolated platform database."""
import os
from pathlib import Path
import subprocess
from remote import connect
from vm_tunnel import container_ip,forward
ROOT=Path(__file__).resolve().parents[1]
values=dict(line.split('=',1) for line in (ROOT/'.runtime/cloud.env').read_text().splitlines())
with connect() as ssh,forward(ssh,container_ip(ssh,'roamly-cloud-mysql-1'),3306) as port:
    env=dict(os.environ,RUN_EVENT_STORAGE_INTEGRATION='true',PLATFORM_DB_PASSWORD=values['PLATFORM_DB_PASSWORD'],VERIFY_DB_PORT=str(port))
    result=subprocess.run(['mvn.cmd','-B','-pl','roamly-infrastructure','-am','test'],cwd=ROOT,env=env)
    raise SystemExit(result.returncode)
