"""Start isolated golden-baseline dependencies inside the VM without publishing ports."""
from pathlib import Path
import secrets
from remote import connect, REMOTE_ROOT, execute

root = Path(__file__).resolve().parents[1]
state = root / '.runtime'
state.mkdir(exist_ok=True)
env = state / 'baseline.env'
if not env.exists():
    env.write_text('MYSQL_ROOT_PASSWORD='+secrets.token_hex(24)+'\nMYSQL_DATABASE=roamly_baseline\n', encoding='utf-8')
compose = '''name: roamly-baseline
services:
  mysql:
    image: mysql:8.4.11@sha256:0f51e63e537a1f176423fa03ef559aabe6fa4372a53160a44bc7e75da7d15364
    environment:
      MYSQL_ROOT_PASSWORD: ${MYSQL_ROOT_PASSWORD:?}
      MYSQL_DATABASE: ${MYSQL_DATABASE:?}
    mem_limit: 768m
    command: ["--innodb-buffer-pool-size=128M", "--max-connections=60", "--performance-schema=OFF"]
    volumes: ["mysql-data:/var/lib/mysql"]
    healthcheck:
      test: ["CMD-SHELL", "mysqladmin ping -h 127.0.0.1 --silent"]
      interval: 5s
      timeout: 3s
      retries: 40
  redis:
    image: redis:7.4@sha256:44960b3100c48159a66d28c18b0588c193492e25f7551d60e51dd464fc3eca5b
    mem_limit: 128m
    command: ["redis-server", "--maxmemory", "80mb", "--maxmemory-policy", "noeviction"]
    healthcheck:
      test: ["CMD", "redis-cli", "ping"]
      interval: 5s
      retries: 10
volumes:
  mysql-data:
'''
with connect() as client:
    sftp = client.open_sftp()
    remote = REMOTE_ROOT + '/baseline'
    try: sftp.mkdir(remote, mode=0o700)
    except IOError: pass
    with sftp.open(remote+'/compose.yaml', 'w') as f: f.write(compose)
    try: sftp.stat(remote+'/.env')
    except IOError:
        sftp.put(str(env), remote+'/.env')
        sftp.chmod(remote+'/.env', 0o600)
    with sftp.open(remote+'/.env') as f:
        if f.read().decode().splitlines() != env.read_text().splitlines():
            raise RuntimeError('Existing remote baseline environment differs; refusing replacement')
    sftp.close()
    code = execute(client, f'cd {remote} && docker compose config --quiet && docker compose up --quiet-pull -d --wait --wait-timeout 180 && docker compose ps')
    raise SystemExit(code)
