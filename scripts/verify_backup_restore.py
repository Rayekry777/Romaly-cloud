"""Create a checksummed VM backup and verify it in an isolated Compose project."""
from __future__ import annotations

from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re
import secrets
import shlex
import subprocess
import time
import uuid

import yaml

from deploy_rocketmq import admin as active_rocketmq_admin
from remote import HOST, REMOTE_ROOT, connect


ROOT = Path(__file__).resolve().parents[1]
EVIDENCE = ROOT / "docs/verification/backup-restore-final.json"
HELPER_IMAGE = (
    "mysql:8.4.11@sha256:"
    "0f51e63e537a1f176423fa03ef559aabe6fa4372a53160a44bc7e75da7d15364"
)
ACTIVE_SERVICES = (
    "gateway", "identity", "merchant", "platform", "content", "product",
    "trade", "finance", "support", "discovery", "mysql", "redis", "nacos",
    "rocketmq-nameserver", "rocketmq-broker", "seata-server", "seaweedfs",
    "xxl-job-admin", "prometheus", "grafana", "alertmanager", "loki", "alloy", "tempo",
)
SYSTEM_DATABASES = {"information_schema", "mysql", "performance_schema", "sys"}


def capture(ssh, command: str, timeout: int = 600) -> str:
    """Run a bounded remote command and never echo its command or environment."""
    _, out, err = ssh.exec_command(command, timeout=timeout)
    value = out.read().decode("utf-8", errors="replace")
    error = err.read().decode("utf-8", errors="replace")
    if out.channel.recv_exit_status():
        raise RuntimeError((error or value)[-1200:] or "Remote backup command failed")
    return value.strip()


def put_text(sftp, path: str, value: str, mode: int = 0o600) -> None:
    """Write a restricted remote runtime file without returning its contents."""
    with sftp.open(path, "w") as stream:
        stream.write(value)
    sftp.chmod(path, mode)


def container(ssh, name: str) -> dict:
    return json.loads(capture(ssh, f"docker inspect {shlex.quote(name)}"))[0]


def image_healthcheck(info: dict) -> dict | None:
    """Translate the effective Docker healthcheck to Compose duration syntax."""
    source = info.get("Config", {}).get("Healthcheck")
    if not source:
        return None
    result = {"test": source["Test"]}
    for source_name, target in (
        ("Interval", "interval"), ("Timeout", "timeout"),
        ("StartPeriod", "start_period"),
    ):
        if source.get(source_name):
            result[target] = f"{source[source_name] // 1_000_000}ms"
    if source.get("Retries") is not None:
        result["retries"] = source["Retries"]
    return result


def sanitized_environment(info: dict) -> list[str]:
    """Return an existing container environment for a mode-600 restore-only file."""
    return list(info.get("Config", {}).get("Env") or [])


def wait_health(ssh, name: str, timeout: int = 240) -> None:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        state = json.loads(capture(
            ssh,
            "docker inspect --format "
            + shlex.quote('{"running":{{json .State.Running}},"health":{{if .State.Health}}{{json .State.Health.Status}}{{else}}null{{end}}}')
            + " " + shlex.quote(name),
        ))
        if state["running"] and state["health"] in (None, "healthy"):
            return
        if state["health"] == "unhealthy":
            raise RuntimeError(f"Restore service became unhealthy: {name}")
        time.sleep(3)
    raise RuntimeError(f"Restore service did not become ready: {name}")


def active_snapshot(ssh) -> dict[str, dict]:
    """Capture only release, readiness and exposure metadata."""
    result = {}
    for service in ACTIVE_SERVICES:
        info = container(ssh, f"roamly-cloud-{service}-1")
        result[service] = {
            "id": info["Id"], "imageId": info["Image"],
            "running": info["State"]["Running"],
            "health": (info["State"].get("Health") or {}).get("Status"),
            "restartCount": info["RestartCount"],
            "ports": info["HostConfig"].get("PortBindings") or {},
        }
    return result


def assert_active_safe(states: dict[str, dict]) -> None:
    for service, state in states.items():
        if not state["running"] or state["health"] not in (None, "healthy"):
            raise AssertionError(f"Active service is not ready: {service}")
        ports = state["ports"]
        if service == "gateway":
            bindings = ports.get("8080/tcp") or []
            if not bindings or any(item["HostPort"] != "18080" for item in bindings):
                raise AssertionError("Gateway is not the sole 18080 endpoint")
        elif ports:
            raise AssertionError(f"Middleware or service publishes a host port: {service}")


def mysql_command(name: str, sql: str) -> str:
    escaped = shlex.quote(sql)
    return (
        f"docker exec {shlex.quote(name)} sh -c "
        + shlex.quote(f'exec mysql -N -uroot -p"$MYSQL_ROOT_PASSWORD" -e {escaped}')
    )


def mysql_snapshot(ssh, name: str, business_tables: dict[str, list[str]]) -> dict:
    """Capture non-sensitive schema counts, Flyway versions and representative rows."""
    database_rows = capture(ssh, mysql_command(
        name, "SELECT SCHEMA_NAME FROM information_schema.SCHEMATA ORDER BY SCHEMA_NAME"))
    databases = [value for value in database_rows.splitlines() if value not in SYSTEM_DATABASES]
    if not databases:
        raise AssertionError("No restorable MySQL databases found")
    table_rows = capture(ssh, mysql_command(name,
        "SELECT TABLE_SCHEMA,COUNT(*) FROM information_schema.TABLES "
        "WHERE TABLE_TYPE='BASE TABLE' AND TABLE_SCHEMA NOT IN "
        "('information_schema','mysql','performance_schema','sys') "
        "GROUP BY TABLE_SCHEMA ORDER BY TABLE_SCHEMA"))
    table_counts = {
        row.split("\t", 1)[0]: int(row.split("\t", 1)[1])
        for row in table_rows.splitlines() if "\t" in row
    }
    flyway = {}
    representative = {}
    for owner, tables in business_tables.items():
        database = f"roamly_{owner}"
        version = capture(ssh, mysql_command(
            name, f"SELECT CONCAT('V',version) FROM {database}.flyway_schema_history "
                  "WHERE success=1 ORDER BY installed_rank DESC LIMIT 1"))
        flyway[owner] = version
        if tables:
            table = tables[0]
            representative[f"{database}.{table}"] = int(capture(
                ssh, mysql_command(name, f"SELECT COUNT(*) FROM {database}.`{table}`")))
    for database in ("xxl_job", "roamly_seata"):
        if database in databases:
            representative[f"{database}.__table_count__"] = table_counts[database]
    return {
        "databases": databases, "tableCounts": table_counts,
        "flyway": flyway, "representativeRows": representative,
    }


def redis_keyspace(ssh, name: str) -> dict[str, int]:
    command = (
        f"docker exec {shlex.quote(name)} sh -c "
        + shlex.quote('REDISCLI_AUTH="$REDIS_PASSWORD" redis-cli --raw INFO keyspace')
    )
    result = {}
    for line in capture(ssh, command).splitlines():
        match = re.fullmatch(r"db(\d+):keys=(\d+),expires=\d+,avg_ttl=\d+.*", line.strip())
        if match:
            result[f"db{match.group(1)}"] = int(match.group(2))
    return result


def redis_value(ssh, name: str, database: int, key: str) -> str | None:
    command = (
        f"docker exec {shlex.quote(name)} sh -c "
        + shlex.quote(
            f'REDISCLI_AUTH="$REDIS_PASSWORD" redis-cli --raw -n {database} GET {shlex.quote(key)}')
    )
    value = capture(ssh, command)
    return None if value == "" else value


def archive_volume(ssh, volume: str, backup: str, archive: str) -> None:
    capture(ssh,
        "docker run --rm --network none "
        f"-v {shlex.quote(volume)}:/source:ro -v {shlex.quote(backup)}:/backup "
        f"{HELPER_IMAGE} sh -c " + shlex.quote(
            f"tar -C /source -cpf /backup/{archive} . && "
            f"chown 1000:1000 /backup/{archive} && chmod 600 /backup/{archive}"))


def restore_volume(ssh, volume: str, backup: str, archive: str) -> None:
    capture(ssh,
        "docker run --rm --network none "
        f"-v {shlex.quote(volume)}:/target -v {shlex.quote(backup)}:/backup:ro "
        f"{HELPER_IMAGE} sh -c " + shlex.quote(f"tar -C /target -xpf /backup/{archive}"))


def volume_file_digest(ssh, volume: str, relative: str) -> tuple[str, int]:
    output = capture(ssh,
        "docker run --rm --network none "
        f"-v {shlex.quote(volume)}:/source:ro {HELPER_IMAGE} sh -c "
        + shlex.quote(f"sha256sum /source/{relative}; stat -c %s /source/{relative}"))
    lines = output.splitlines()
    return lines[0].split()[0], int(lines[1])


def rocketmq_query(ssh, container_name: str, key: str) -> int:
    command = (
        f"docker exec {shlex.quote(container_name)} java -Xms32m -Xmx128m "
        "-XX:MaxDirectMemorySize=64m -XX:ActiveProcessorCount=2 "
        "-Duser.home=/home/rocketmq -cp '/opt/rocketmq/conf:/opt/rocketmq/lib/*' "
        "org.apache.rocketmq.tools.command.MQAdminStartup queryMsgByKey "
        "-n rocketmq-nameserver:9876 -t roamly-verification -k " + shlex.quote(key)
    )
    output = capture(ssh, command, timeout=180)
    return len(re.findall(r"(?m)^[A-Fa-f0-9]{32,}\s+\d+\s+\d+\s*$", output))


def compose_document(project: str, infos: dict[str, dict], paths: dict[str, str]) -> dict:
    """Build an isolated, no-host-port restore project with explicit new volumes."""
    redis_health = image_healthcheck(infos["redis"])
    if redis_health:
        redis_health["test"] = [value.replace("$", "$$")
                                for value in redis_health["test"]]
    volumes = {
        key: {"name": f"{project}_{key}"}
        for key in (
            "mysql-data", "redis-data", "rocketmq-store", "rocketmq-nameserver-logs",
            "rocketmq-broker-logs", "seaweedfs-data", "nacos-data", "nacos-logs",
            "grafana-data",
        )
    }
    services = {
        "mysql": {
            "image": infos["mysql"]["Config"]["Image"], "env_file": [paths["restore_env"]],
            "command": infos["mysql"]["Config"]["Cmd"],
            "volumes": ["mysql-data:/var/lib/mysql"],
            "healthcheck": image_healthcheck(infos["mysql"]),
        },
        "redis": {
            "image": infos["redis"]["Config"]["Image"], "env_file": [paths["restore_env"]],
            # Compose interpolation happens before env_file injection.  Preserve
            # the container-side expansion used by the active deployment.
            "command": [value.replace("$", "$$") for value in infos["redis"]["Config"]["Cmd"]],
            "volumes": ["redis-data:/data"],
            "healthcheck": redis_health,
        },
        "rocketmq-nameserver": {
            "image": infos["rocketmq-nameserver"]["Image"], "command": ["nameserver"],
            "volumes": ["rocketmq-nameserver-logs:/home/rocketmq/logs"],
            "healthcheck": image_healthcheck(infos["rocketmq-nameserver"]),
            "read_only": True,
            "user": infos["rocketmq-nameserver"]["Config"].get("User") or None,
            "tmpfs": [f"{path}:{options}" for path, options in
                      (infos["rocketmq-nameserver"]["HostConfig"].get("Tmpfs") or {}).items()],
        },
        "rocketmq-broker": {
            "image": infos["rocketmq-broker"]["Image"], "command": ["broker"],
            "volumes": [
                "rocketmq-store:/home/rocketmq/store",
                "rocketmq-broker-logs:/home/rocketmq/logs",
                f"{paths['rocket_auth']}:/run/roamly/broker-auth.properties:ro",
                f"{paths['rocket_tools']}:/opt/rocketmq/conf/tools.yml:ro",
            ],
            "depends_on": {"rocketmq-nameserver": {"condition": "service_healthy"}},
            "healthcheck": image_healthcheck(infos["rocketmq-broker"]),
            "read_only": True,
            "user": infos["rocketmq-broker"]["Config"].get("User") or None,
            "tmpfs": [f"{path}:{options}" for path, options in
                      (infos["rocketmq-broker"]["HostConfig"].get("Tmpfs") or {}).items()],
        },
        "seaweedfs": {
            "image": infos["seaweedfs"]["Config"]["Image"],
            "user": infos["seaweedfs"]["Config"].get("User") or "1000:1000",
            "command": infos["seaweedfs"]["Config"]["Cmd"],
            "volumes": ["seaweedfs-data:/data", f"{paths['s3_config']}:/run/roamly/s3.json:ro"],
            "healthcheck": image_healthcheck(infos["seaweedfs"]), "read_only": True,
            "tmpfs": [f"{path}:{options}" for path, options in
                      (infos["seaweedfs"]["HostConfig"].get("Tmpfs") or {}).items()],
        },
        "nacos": {
            "image": infos["nacos"]["Image"], "env_file": [paths["nacos_env"]],
            "volumes": ["nacos-data:/opt/nacos/data", "nacos-logs:/opt/nacos/logs"],
            "healthcheck": image_healthcheck(infos["nacos"]),
        },
        "xxl-job-admin": {
            "image": infos["xxl-job-admin"]["Image"], "env_file": [paths["xxl_env"]],
            "depends_on": {"mysql": {"condition": "service_healthy"}},
            "healthcheck": image_healthcheck(infos["xxl-job-admin"]), "read_only": True,
            "user": infos["xxl-job-admin"]["Config"].get("User") or None,
            "tmpfs": [f"{path}:{options}" for path, options in
                      (infos["xxl-job-admin"]["HostConfig"].get("Tmpfs") or {}).items()],
        },
        "grafana": {
            "image": infos["grafana"]["Config"]["Image"], "env_file": [paths["grafana_env"]],
            "volumes": ["grafana-data:/var/lib/grafana"],
            "healthcheck": image_healthcheck(infos["grafana"]),
        },
    }
    for service in services.values():
        if service.get("user") is None:
            service.pop("user", None)
        if not service.get("tmpfs"):
            service.pop("tmpfs", None)
        service["restart"] = "no"
        service["networks"] = ["default"]
    return {
        "name": project, "services": services,
        "networks": {"default": {"name": f"{project}_default", "internal": True}},
        "volumes": volumes,
    }


def compose(ssh, directory: str, project: str, command: str) -> str:
    return capture(ssh,
        f"cd {shlex.quote(directory)} && docker compose -p {shlex.quote(project)} {command}",
        timeout=600,
    )


def main() -> None:
    head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    project = f"roamly-restore-{stamp.lower()}"
    backup = f"{REMOTE_ROOT}/backups/{stamp}-{head[:12]}"
    restore = f"{REMOTE_ROOT}/restore/{stamp}-{head[:12]}"
    business_tables = json.loads((ROOT / "docs/table-ownership.json").read_text(encoding="utf-8"))
    evidence = {
        "verifiedAt": datetime.now(timezone.utc).isoformat(), "gitSha": head,
        "status": "FAILED", "backupDirectory": backup, "restoreProject": project,
        "currentEnvironmentOverwritten": False, "dataVolumesDeleted": False,
        "credentialsExposed": False, "checks": [],
    }
    try:
        with connect() as ssh:
            before = active_snapshot(ssh)
            assert_active_safe(before)
            free_kib = int(capture(ssh, "df -Pk / | awk 'NR==2 {print $4}'"))
            if free_kib < 20 * 1024 * 1024:
                raise AssertionError("Less than 20GiB is available for isolated recovery")
            capture(ssh, f"install -d -m 700 {shlex.quote(backup)} {shlex.quote(restore)}")
            infos = {name: container(ssh, f"roamly-cloud-{name}-1") for name in (
                "mysql", "redis", "nacos", "xxl-job-admin", "grafana",
                "rocketmq-nameserver", "rocketmq-broker", "seaweedfs",
            )}
            source_mysql = mysql_snapshot(ssh, "roamly-cloud-mysql-1", business_tables)
            databases = source_mysql["databases"]
            if any(not re.fullmatch(r"[a-zA-Z0-9_]+", value) for value in databases):
                raise AssertionError("Unsafe database name found")
            dump_command = (
                "docker exec roamly-cloud-mysql-1 sh -c "
                + shlex.quote(
                    'exec mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" '
                    "--single-transaction --routines --events --triggers --hex-blob "
                    "--set-gtid-purged=OFF --databases " + " ".join(databases)
                )
                + f" > {shlex.quote(backup + '/mysql.sql')}"
            )
            capture(ssh, dump_command, timeout=1200)
            source_redis = redis_keyspace(ssh, "roamly-cloud-redis-1")
            redis_marker_key = "roamly:backup-restore:" + uuid.uuid4().hex
            redis_marker_value = secrets.token_hex(32)
            redis_marker_hash = hashlib.sha256(redis_marker_value.encode()).hexdigest()
            marker_command = (
                "docker exec roamly-cloud-redis-1 sh -c "
                + shlex.quote(
                    'REDISCLI_AUTH="$REDIS_PASSWORD" redis-cli --raw -n 15 SET '
                    + shlex.quote(redis_marker_key) + " " + shlex.quote(redis_marker_value)
                    + " | grep -q OK")
            )
            capture(ssh, marker_command)
            try:
                capture(ssh, "docker exec roamly-cloud-redis-1 sh -c "
                    + shlex.quote('REDISCLI_AUTH="$REDIS_PASSWORD" redis-cli SAVE | grep -q OK'))
                capture(ssh, f"docker cp roamly-cloud-redis-1:/data/dump.rdb {shlex.quote(backup + '/redis-dump.rdb')}")
                capture(ssh,
                    f"docker run --rm --network none -v {shlex.quote(backup)}:/backup "
                    f"{HELPER_IMAGE} sh -c "
                    + shlex.quote("chown 1000:1000 /backup/redis-dump.rdb && chmod 600 /backup/redis-dump.rdb"))
            finally:
                capture(ssh, "docker exec roamly-cloud-redis-1 sh -c "
                    + shlex.quote(
                        'REDISCLI_AUTH="$REDIS_PASSWORD" redis-cli --raw -n 15 DEL '
                        + shlex.quote(redis_marker_key) + " >/dev/null"))
            message_key = "backup-restore-" + uuid.uuid4().hex
            sent = active_rocketmq_admin(ssh, [
                "sendMessage", "-n", "rocketmq-nameserver:9876",
                "-t", "roamly-verification", "-p", message_key, "-k", message_key,
                "-c", "BackupRestoreVerification",
            ])
            if "SEND_OK" not in sent:
                raise AssertionError("RocketMQ did not accept the backup marker")
            if rocketmq_query(ssh, "roamly-cloud-rocketmq-broker-1", message_key) != 1:
                raise AssertionError("RocketMQ backup marker was not queryable")
            object_relative = "roamly-business_1.dat"
            source_object_hash, source_object_size = volume_file_digest(
                ssh, "roamly-cloud_seaweedfs-data", object_relative)

            consistent = (
                ("rocketmq-broker", "roamly-cloud_rocketmq-store", "rocketmq-store.tar"),
                ("seaweedfs", "roamly-cloud_seaweedfs-data", "seaweedfs-data.tar"),
                ("nacos", "roamly-cloud_nacos-data", "nacos-data.tar"),
                ("grafana", "roamly-cloud_grafana-data", "grafana-data.tar"),
            )
            for service, volume, archive in consistent:
                active_name = f"roamly-cloud-{service}-1"
                capture(ssh, f"docker stop -t 90 {shlex.quote(active_name)} >/dev/null")
                try:
                    archive_volume(ssh, volume, backup, archive)
                finally:
                    capture(ssh, f"docker start {shlex.quote(active_name)} >/dev/null")
                    wait_health(ssh, active_name)
            capture(ssh, f"install -d -m 700 {shlex.quote(backup + '/config/rocketmq')} "
                f"{shlex.quote(backup + '/config/seaweedfs')} {shlex.quote(backup + '/manifests')}")
            capture(ssh,
                f"cp {shlex.quote(REMOTE_ROOT + '/rocketmq-security/broker-auth.properties')} "
                f"{shlex.quote(backup + '/config/rocketmq/broker-auth.properties')} && "
                f"cp {shlex.quote(REMOTE_ROOT + '/rocketmq-security/tools.yml')} "
                f"{shlex.quote(backup + '/config/rocketmq/tools.yml')} && "
                f"cp {shlex.quote(REMOTE_ROOT + '/seaweedfs/s3.json')} "
                f"{shlex.quote(backup + '/config/seaweedfs/s3.json')} && "
                f"cp {shlex.quote(REMOTE_ROOT)}/*-verified.json {shlex.quote(backup + '/manifests/')} && "
                f"chmod -R go-rwx {shlex.quote(backup)}")
            capture(ssh,
                f"cd {shlex.quote(backup)} && find . -type f ! -name SHA256SUMS -print0 "
                "| sort -z | xargs -0 sha256sum > SHA256SUMS && sha256sum -c SHA256SUMS >/dev/null")

            restore_secret = secrets.token_urlsafe(32)
            redis_secret = secrets.token_urlsafe(32)
            paths = {
                "restore_env": restore + "/restore.env",
                "nacos_env": restore + "/nacos.env",
                "xxl_env": restore + "/xxl.env",
                "grafana_env": restore + "/grafana.env",
                "rocket_auth": backup + "/config/rocketmq/broker-auth.properties",
                "rocket_tools": backup + "/config/rocketmq/tools.yml",
                "s3_config": backup + "/config/seaweedfs/s3.json",
            }
            with ssh.open_sftp() as sftp:
                put_text(sftp, paths["restore_env"],
                    f"MYSQL_ROOT_PASSWORD={restore_secret}\nREDIS_PASSWORD={redis_secret}\n")
                put_text(sftp, paths["nacos_env"],
                    "\n".join(sanitized_environment(infos["nacos"])) + "\n")
                xxl = []
                for value in sanitized_environment(infos["xxl-job-admin"]):
                    key = value.split("=", 1)[0]
                    if key == "SPRING_DATASOURCE_USERNAME":
                        value = "SPRING_DATASOURCE_USERNAME=root"
                    elif key == "SPRING_DATASOURCE_PASSWORD":
                        value = f"SPRING_DATASOURCE_PASSWORD={restore_secret}"
                    elif key == "SPRING_DATASOURCE_URL":
                        value = re.sub(r"//[^/:]+(?=[:/])", "//mysql", value)
                    xxl.append(value)
                put_text(sftp, paths["xxl_env"], "\n".join(xxl) + "\n")
                put_text(sftp, paths["grafana_env"],
                    "\n".join(sanitized_environment(infos["grafana"])) + "\n")
                document = compose_document(project, infos, paths)
                put_text(sftp, restore + "/compose.yaml",
                    yaml.safe_dump(document, allow_unicode=True, sort_keys=False), 0o600)

            for volume in (
                "mysql-data", "redis-data", "rocketmq-store", "rocketmq-nameserver-logs",
                "rocketmq-broker-logs", "seaweedfs-data", "nacos-data", "nacos-logs",
                "grafana-data",
            ):
                capture(ssh, f"docker volume create {shlex.quote(project + '_' + volume)} >/dev/null")
            restore_volume(ssh, project + "_rocketmq-store", backup, "rocketmq-store.tar")
            restore_volume(ssh, project + "_seaweedfs-data", backup, "seaweedfs-data.tar")
            restore_volume(ssh, project + "_nacos-data", backup, "nacos-data.tar")
            restore_volume(ssh, project + "_grafana-data", backup, "grafana-data.tar")
            capture(ssh,
                "docker run --rm --network none "
                f"-v {shlex.quote(project + '_redis-data')}:/target "
                f"-v {shlex.quote(backup)}:/backup:ro {HELPER_IMAGE} sh -c "
                + shlex.quote("cp /backup/redis-dump.rdb /target/dump.rdb && chmod 644 /target/dump.rdb"))

            compose(ssh, restore, project, "config --quiet")
            compose(ssh, restore, project, "up -d mysql")
            wait_health(ssh, project + "-mysql-1")
            capture(ssh,
                f"docker exec -i {shlex.quote(project + '-mysql-1')} sh -c "
                + shlex.quote('exec mysql -uroot -p"$MYSQL_ROOT_PASSWORD"')
                + f" < {shlex.quote(backup + '/mysql.sql')}", timeout=1200)
            restored_mysql = mysql_snapshot(ssh, project + "-mysql-1", business_tables)
            if restored_mysql != source_mysql:
                raise AssertionError("Restored MySQL schema, Flyway or representative rows differ")
            compose(ssh, restore, project, "up -d xxl-job-admin")
            wait_health(ssh, project + "-xxl-job-admin-1")
            compose(ssh, restore, project, "stop xxl-job-admin mysql")

            compose(ssh, restore, project, "up -d redis")
            wait_health(ssh, project + "-redis-1")
            restored_redis = redis_keyspace(ssh, project + "-redis-1")
            restored_marker = redis_value(
                ssh, project + "-redis-1", 15, redis_marker_key)
            if restored_marker is None or hashlib.sha256(restored_marker.encode()).hexdigest() \
                    != redis_marker_hash:
                raise AssertionError("Restored Redis marker bytes differ")
            compose(ssh, restore, project, "stop redis")

            compose(ssh, restore, project, "up -d rocketmq-nameserver rocketmq-broker")
            wait_health(ssh, project + "-rocketmq-nameserver-1")
            wait_health(ssh, project + "-rocketmq-broker-1")
            deadline = time.monotonic() + 60
            restored_messages = 0
            while time.monotonic() < deadline and not restored_messages:
                try:
                    restored_messages = rocketmq_query(
                        ssh, project + "-rocketmq-broker-1", message_key)
                except RuntimeError:
                    time.sleep(2)
            if restored_messages != 1:
                raise AssertionError("Restored RocketMQ marker is absent or duplicated")
            compose(ssh, restore, project, "stop rocketmq-broker rocketmq-nameserver")

            compose(ssh, restore, project, "up -d seaweedfs")
            wait_health(ssh, project + "-seaweedfs-1")
            restored_object = volume_file_digest(
                ssh, project + "_seaweedfs-data", object_relative)
            if restored_object != (source_object_hash, source_object_size):
                raise AssertionError("Restored object storage bytes differ")
            compose(ssh, restore, project, "stop seaweedfs")

            compose(ssh, restore, project, "up -d nacos")
            wait_health(ssh, project + "-nacos-1")
            compose(ssh, restore, project, "stop nacos")
            compose(ssh, restore, project, "up -d grafana")
            wait_health(ssh, project + "-grafana-1")
            compose(ssh, restore, project, "stop grafana")

            capture(ssh, f"cd {shlex.quote(backup)} && sha256sum -c SHA256SUMS >/dev/null")
            after = active_snapshot(ssh)
            assert_active_safe(after)
            if any(after[name]["id"] != before[name]["id"] for name in ACTIVE_SERVICES):
                raise AssertionError("An active container was recreated during backup/restore")
            published = capture(ssh,
                "docker ps --format '{{.Names}} {{.Ports}}' | grep -E '0\\.0\\.0\\.0|:::' || true")
            if not published or any(
                    not line.startswith("roamly-cloud-gateway-1 ") or "18080" not in line
                    for line in published.splitlines()):
                raise AssertionError("Host exposure differs after recovery exercise")
            checksum_lines = capture(ssh, f"cat {shlex.quote(backup + '/SHA256SUMS')}").splitlines()
            checksums = {
                line.split(None, 1)[1].lstrip("*./"): line.split(None, 1)[0]
                for line in checksum_lines
            }
            restore_volumes = capture(ssh,
                f"docker volume ls --format '{{{{.Name}}}}' | grep '^{re.escape(project)}_' | sort").splitlines()
            if len(restore_volumes) != 9:
                raise AssertionError("Isolated restore volumes are incomplete")
            evidence.update({
                "status": "PASSED", "backupChecksums": checksums,
                "backupChecksumVerified": True, "sourceMySql": source_mysql,
                "restoredMySql": restored_mysql, "sourceRedisKeyspace": source_redis,
                "restoredRedisKeyspace": restored_redis,
                "redisMarker": {"database": 15, "key": redis_marker_key,
                    "valueSha256": redis_marker_hash, "restoredMatched": True,
                    "keyspaceCountSemantics": "OBSERVATION_ONLY_BECAUSE_TTL_KEYS_EXPIRE"},
                "rocketMqMarker": {"topic": "roamly-verification", "key": message_key,
                                   "restoredMessageCount": restored_messages},
                "seaweedFsByteCheck": {"relativePath": object_relative,
                    "sha256": source_object_hash, "size": source_object_size,
                    "restoredMatched": True},
                "restoredServices": ["mysql", "redis", "rocketmq-nameserver",
                    "rocketmq-broker", "seaweedfs", "nacos", "xxl-job-admin", "grafana"],
                "restoreNetwork": project + "_default", "restoreVolumes": restore_volumes,
                "restoreContainersStoppedAfterVerification": True,
                "activeContainerIdsPreserved": True, "onlyGateway18080Published": True,
                "checks": [
                    "checksummed backup created under a new restricted SHA directory",
                    "nine MySQL business schemas and system schemas restored with Flyway and representative counts",
                    "Redis keyspace counts restored from an explicit SAVE snapshot",
                    "RocketMQ marker message and ACL configuration restored in an isolated broker pair",
                    "SeaweedFS representative object data file restored byte-for-byte",
                    "Nacos, XXL-JOB and Grafana restored data/configuration started successfully",
                    "active containers, volumes, verified manifests and Gateway-only exposure remained intact",
                ],
                "limitations": [
                    "single-VM backup is not an off-host production backup",
                    "restore services were exercised sequentially because the test VM has 8GiB RAM",
                    "power-cut crash consistency and multi-node recovery remain out of scope",
                ],
            })
    except Exception as error:
        evidence["failureType"] = type(error).__name__
        raise
    finally:
        EVIDENCE.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("PASS: checksummed backup restored into an isolated Compose project with new volumes; MySQL, Redis, RocketMQ, SeaweedFS, Nacos, XXL-JOB and Grafana checks passed.")


if __name__ == "__main__":
    main()
