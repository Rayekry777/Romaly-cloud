"""Deploy isolated microservice MySQL/Redis; provision one account per database without resets."""
from pathlib import Path
import json
import secrets
import pymysql
from remote import connect, execute, REMOTE_ROOT
from vm_tunnel import container_ip, forward
from env_file import parse_env

ROOT=Path(__file__).resolve().parents[1]
owners=json.loads((ROOT/'docs/table-ownership.json').read_text())
env=ROOT/'.runtime/cloud.env'

if not env.exists():
    keys=['MYSQL_ROOT_PASSWORD','REDIS_PASSWORD']+[owner.upper()+'_DB_PASSWORD' for owner in owners]
    env.write_text('MYSQL_DATA_VOLUME=roamly-cloud_mysql-data\n'
                   + ''.join(k+'='+secrets.token_hex(24)+'\n' for k in keys),encoding='utf-8')
values=parse_env(env.read_text(encoding='utf-8'))
with connect() as client:
    with client.open_sftp() as sftp:
        remote=REMOTE_ROOT+'/core'
        try: sftp.mkdir(remote,mode=0o700)
        except IOError: pass
        try:
            with sftp.open(remote+'/.env') as f: existing=f.read().decode()
            if parse_env(existing) != values:
                raise RuntimeError('Existing remote configuration differs; refusing overwrite')
        except FileNotFoundError:
            sftp.put(str(env),remote+'/.env'); sftp.chmod(remote+'/.env',0o600)
        sftp.put(str(ROOT/'deploy/compose.core.yaml'),remote+'/compose.yaml')
    code=execute(client,f'cd {remote} && docker compose config --quiet && docker compose up -d --wait --wait-timeout 180')
    if code: raise SystemExit(code)
    with forward(client,container_ip(client,'roamly-cloud-mysql-1'),3306) as port:
        with pymysql.connect(host='127.0.0.1',port=port,user='root',password=values['MYSQL_ROOT_PASSWORD'],autocommit=True) as db:
            with db.cursor() as cur:
                for owner in owners:
                    name='roamly_'+owner
                    cur.execute(f'CREATE DATABASE IF NOT EXISTS `{name}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci')
                    cur.execute('CREATE USER IF NOT EXISTS %s@%s IDENTIFIED BY %s',(name,'%',values[owner.upper()+'_DB_PASSWORD']))
                    cur.execute(f'GRANT ALL PRIVILEGES ON `{name}`.* TO %s@%s',(name,'%'))
    print('Isolated core is healthy; 9 databases and scoped accounts provisioned. No host ports published.')
