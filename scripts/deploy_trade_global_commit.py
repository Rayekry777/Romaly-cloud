"""Deploy Trade V6 and verify durable Product global-commit callback recovery."""
from __future__ import annotations

from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import time
import urllib.error
import urllib.request

import pymysql
import yaml

from artifact_integrity import require_embedded_dependencies
from deploy_discovery_product_events import preflight_runtime
from remote import REMOTE_ROOT, connect, execute
from trade_xxl_job import ensure_trade_xxl_job
from vm_tunnel import forward


ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / "roamly-trade/target/roamly-trade-1.0.0-SNAPSHOT.jar"
REPLICA = "roamly-cloud-trade-global-commit-verify"
MIGRATION_PREFIX = "roamly-trade-v6-migration-"
SOURCES = ["roamly-api", "roamly-clients", "roamly-infrastructure", "roamly-trade",
    "pom.xml", "deploy/Dockerfile.runtime", "deploy/Healthcheck.java",
    "scripts/deploy_trade_global_commit.py", "scripts/trade_xxl_job.py",
    "scripts/artifact_integrity.py"]


def capture(ssh, command: str, timeout: int = 300) -> str:
    _, out, err = ssh.exec_command(command, timeout=timeout)
    value = out.read().decode().strip()
    error = err.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(error[-1800:] or "Trade V6 remote command failed")
    return value


def container_ip(ssh, name: str) -> str:
    if name not in {"roamly-cloud-mysql-1", "roamly-cloud-trade-1",
                    REPLICA, "roamly-cloud-product-1"}:
        raise ValueError("Unreviewed container identity")
    value = capture(ssh, "docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' " + name)
    import ipaddress
    ipaddress.ip_address(value)
    return value


def wait_healthy(ssh, name: str, seconds: int = 180) -> None:
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        state = capture(ssh, "docker inspect --format '{{if .State.Health}}{{.State.Health.Status}}{{end}}' " + name)
        if state == "healthy":
            return
        time.sleep(2)
    raise RuntimeError(name + " did not become healthy")


def validate_release(value: dict) -> None:
    sha = value.get("gitSha")
    image = value.get("imageId")
    release = value.get("release")
    if not isinstance(sha, str) or not re.fullmatch(r"[a-f0-9]{40}", sha):
        raise RuntimeError("Trade evidence SHA is invalid")
    if not isinstance(image, str) or not re.fullmatch(r"sha256:[a-f0-9]{64}", image):
        raise RuntimeError("Trade evidence image ID is invalid")
    if not isinstance(release, str) or not re.fullmatch(
            re.escape(REMOTE_ROOT + "/releases/" + sha + "/") + r"[a-z0-9-]+", release):
        raise RuntimeError("Trade evidence release is not bound to its SHA")


def target(ssh, value: dict) -> None:
    validate_release(value)
    with ssh.open_sftp() as sftp:
        sftp.stat(value["release"] + "/compose.yaml")
    command = (f"cd {value['release']} && docker compose --env-file {REMOTE_ROOT}/core/.env ")
    if execute(ssh, command + "config --quiet") or execute(
            ssh, command + "up -d --no-deps --wait --wait-timeout 240 trade"):
        raise RuntimeError("Trade target did not become healthy")
    revision = capture(ssh, "docker inspect roamly-cloud-trade-1 --format "
        "'{{index .Config.Labels \"org.opencontainers.image.revision\"}}|{{.Image}}'")
    if revision != value["gitSha"] + "|" + value["imageId"]:
        raise RuntimeError("Trade container differs from the immutable target")


def read_env(sftp, path: str) -> dict[str, str]:
    with sftp.open(path) as stream:
        return dict(line.split("=", 1) for line in stream.read().decode().splitlines()
                    if "=" in line and not line.startswith("#"))


def mysql_connections(ssh, stack: ExitStack):
    with ssh.open_sftp() as sftp:
        values = read_env(sftp, REMOTE_ROOT + "/core/.env")
        xxl_values = read_env(sftp, REMOTE_ROOT + "/xxl-job/secrets.env")
    port = stack.enter_context(forward(ssh, container_ip(ssh, "roamly-cloud-mysql-1"), 3306))
    common = {"host": "127.0.0.1", "port": port, "charset": "utf8mb4",
              "autocommit": True}
    root = pymysql.connect(**common, user="root", password=values["MYSQL_ROOT_PASSWORD"])
    trade = pymysql.connect(**common, user="roamly_trade",
                            password=values["TRADE_DB_PASSWORD"], database="roamly_trade")
    xxl = pymysql.connect(**common, user="roamly_xxl_job",
                          password=xxl_values["XXL_JOB_DB_PASSWORD"], database="roamly_xxl_job")
    for connection in (root, trade, xxl):
        stack.callback(connection.close)
    return root, trade, xxl


def query_one(database, sql: str, args=()):
    with database.cursor() as cursor:
        cursor.execute(sql, args)
        return cursor.fetchone()


def wait_query(database, sql: str, args, predicate, description: str, seconds: int = 30):
    deadline = time.monotonic() + seconds
    value = None
    while time.monotonic() < deadline:
        value = query_one(database, sql, args)
        if predicate(value):
            return value
        time.sleep(0.25)
    raise AssertionError(description)


def verify_schema(trade) -> dict:
    versions = query_one(trade,
        "SELECT GROUP_CONCAT(version ORDER BY installed_rank) FROM flyway_schema_history WHERE success=1")[0]
    if versions != "1,2,3,4,5,6":
        raise AssertionError("Trade formal migration history is not V1 through V6")
    columns = query_one(trade, "SELECT COUNT(*) FROM information_schema.columns "
        "WHERE table_schema='roamly_trade' AND table_name='product_global_commit_delivery'")[0]
    indexes = query_one(trade, "SELECT COUNT(DISTINCT index_name) FROM information_schema.statistics "
        "WHERE table_schema='roamly_trade' AND table_name='product_global_commit_delivery'")[0]
    if columns != 11 or indexes < 3:
        raise AssertionError("Trade V6 callback delivery table shape differs")
    return {"versions": versions.split(","), "columns": columns, "indexes": indexes}


def empty_migration(ssh, root, image: str, release: str, suffix: str) -> dict:
    if not re.fullmatch(r"[a-f0-9]{12}", suffix):
        raise RuntimeError("Unsafe disposable migration suffix")
    database = "roamly_trade_check_" + suffix
    user = "trade_check_" + suffix
    container = MIGRATION_PREFIX + suffix
    env_path = release + "/trade-v6-empty.env"
    password = secrets.token_urlsafe(32)
    created_database = created_user = False
    primary = None
    try:
        with root.cursor() as cursor:
            cursor.execute(f"CREATE DATABASE `{database}` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci")
            created_database = True
            cursor.execute("CREATE USER %s@%s IDENTIFIED BY %s", (user, "%", password))
            created_user = True
            cursor.execute(f"GRANT ALL PRIVILEGES ON `{database}`.* TO %s@%s", (user, "%"))
        raw = capture(ssh, "docker inspect roamly-cloud-trade-1 --format '{{range .Config.Env}}{{println .}}{{end}}'")
        environment = dict(line.split("=", 1) for line in raw.splitlines() if "=" in line)
        environment.update({
            "SPRING_DATASOURCE_URL": f"jdbc:mysql://mysql:3306/{database}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=UTF-8",
            "SPRING_DATASOURCE_USERNAME": user,
            "SPRING_DATASOURCE_PASSWORD": password,
            "TRADE_DB_PASSWORD": password,
            "SPRING_CLOUD_NACOS_DISCOVERY_ENABLED": "false",
            "SEATA_ENABLED": "false", "XXL_JOB_ENABLED": "false",
            "RAY_TRADE_AUDIT_TRANSPORT": "disabled",
            "RAY_ROCKETMQ_ORDER_DELAY_ENABLED": "false",
        })
        with ssh.open_sftp() as sftp, sftp.open(env_path, "w") as stream:
            stream.write("".join(f"{key}={value}\n" for key, value in environment.items()))
            sftp.chmod(env_path, 0o600)
        capture(ssh, f"docker run -d --name {container} --network roamly-cloud_default --read-only "
            f"--cap-drop ALL --security-opt no-new-privileges:true --memory 768m "
            f"--tmpfs /tmp:rw,noexec,nosuid,size=128m --env-file {env_path} {image}")
        deadline = time.monotonic() + 150
        versions = None
        while time.monotonic() < deadline:
            try:
                with root.cursor() as cursor:
                    cursor.execute(f"SELECT GROUP_CONCAT(version ORDER BY installed_rank) FROM `{database}`.flyway_schema_history WHERE success=1")
                    versions = cursor.fetchone()[0]
            except pymysql.err.ProgrammingError as error:
                if not error.args or error.args[0] != 1146:
                    raise
            if versions == "1,2,3,4,5,6":
                break
            time.sleep(2)
        if versions != "1,2,3,4,5,6":
            raise AssertionError("Disposable Trade schema did not migrate V1 through V6")
        formal = query_one(root, "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='roamly_trade'")[0]
        temporary = query_one(root, "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=%s", (database,))[0]
        if temporary != formal:
            raise AssertionError("Disposable and upgraded Trade table counts differ")
        return {"versions": versions.split(","), "tables": temporary,
                "disposableDatabaseDropped": True, "disposableAccountDropped": True,
                "disposableContainerRemoved": True}
    except BaseException as error:
        primary = error
        raise
    finally:
        failures = []
        for command in (f"docker stop {container}", f"docker rm {container}"):
            try:
                capture(ssh, command, 90)
            except Exception as error:
                failures.append(error)
        try:
            with ssh.open_sftp() as sftp:
                sftp.remove(env_path)
        except Exception as error:
            failures.append(error)
        for owned, sql, args in ((created_database, f"DROP DATABASE `{database}`", None),
                                 (created_user, "DROP USER %s@%s", (user, "%"))):
            if not owned:
                continue
            try:
                with root.cursor() as cursor:
                    cursor.execute(sql, args)
            except Exception as error:
                failures.append(error)
        if failures and primary is None:
            raise RuntimeError("Disposable Trade migration cleanup failed") from failures[0]


def xxl_call(port: int, access_token: str, path: str, payload: dict) -> dict:
    body = json.dumps(payload).encode()
    call = urllib.request.Request(f"http://127.0.0.1:{port}/{path}", data=body,
        headers={"Content-Type": "application/json", "XXL-JOB-ACCESS-TOKEN": access_token},
        method="POST")
    try:
        with urllib.request.urlopen(call, timeout=90) as response:
            value = json.loads(response.read())
            status = response.status
    except urllib.error.HTTPError as error:
        raw = error.read().decode("utf-8", errors="replace")
        try:
            value = json.loads(raw)
        except json.JSONDecodeError:
            value = {"msg": raw}
        status = error.code
    value["_httpStatus"] = status
    return value


def wait_xxl_ready(port: int, access_token: str, seconds: int = 45) -> None:
    deadline = time.monotonic() + seconds
    last = None
    while time.monotonic() < deadline:
        try:
            last = xxl_call(port, access_token, "beat", {})
            if last.get("_httpStatus") == 200 and last.get("code") == 200:
                return
        except (OSError, ValueError):
            pass
        time.sleep(1)
    code = None if last is None else last.get("code")
    raise RuntimeError(f"XXL executor did not become ready (code={code})")


def xxl_run(port: int, access_token: str, log_id: int) -> dict:
    payload = {"jobId": log_id, "executorHandler": "tradeProductGlobalCommitDelivery",
        "executorParams": "", "executorBlockStrategy": "SERIAL_EXECUTION",
        "executorTimeout": 60, "logId": log_id,
        "logDateTime": int(time.time() * 1000), "glueType": "BEAN",
        "glueSource": "", "glueUpdatetime": 0,
        "broadcastIndex": 0, "broadcastTotal": 1}
    value = None
    for _ in range(20):
        value = xxl_call(port, access_token, "run", payload)
        if value.get("_httpStatus") == 200 and value.get("code") == 200:
            return value
        message = str(value.get("msg", "")).lower()
        if "handler" not in message or not any(word in message for word in ("not found", "not exist")):
            break
        time.sleep(1)
    code = None if value is None else value.get("code")
    message = "" if value is None else str(value.get("msg", ""))
    message = message.replace(access_token, "<redacted>")[:240]
    raise RuntimeError(f"XXL executor rejected callback verification (code={code}, msg={message})")


def verify_competing_workers(ssh, trade, xxl, compose_command: str, access_token: str) -> dict:
    xid = "verify-product-global-commit-" + secrets.token_hex(12)
    source_event = secrets.token_hex(32)
    product_stopped = False
    replica_started = False
    old_status = query_one(xxl, "SELECT trigger_status FROM xxl_job_info "
        "WHERE executor_handler='tradeProductGlobalCommitDelivery'")
    if old_status is None:
        raise RuntimeError("Trade global-commit job definition is missing")
    with xxl.cursor() as cursor:
        cursor.execute("UPDATE xxl_job_info SET trigger_status=0 "
            "WHERE executor_handler='tradeProductGlobalCommitDelivery'")
    try:
        capture(ssh, f"docker rm -f {REPLICA} >/dev/null 2>&1 || true")
        replica_id = capture(ssh, compose_command + f" run -d --no-deps --name {REPLICA} trade")
        if not re.fullmatch(r"[a-f0-9]{64}", replica_id):
            raise RuntimeError("Temporary Trade worker did not start")
        replica_started = True
        wait_healthy(ssh, REPLICA)
        # Reconcile any legitimate historical committed callbacks before the
        # single invocation-owned contention row is introduced.
        with forward(ssh, container_ip(ssh, "roamly-cloud-trade-1"), 9996) as primary_port:
            wait_xxl_ready(primary_port, access_token)
            for index in range(50):
                xxl_run(primary_port, access_token, 959000 + index)
                pending = query_one(trade, "SELECT COUNT(*) FROM product_global_commit_delivery "
                    "WHERE delivery_state<>'CONFIRMED'")[0]
                if pending == 0:
                    break
            else:
                raise AssertionError("Historical Product callback backlog did not reconcile")
        with trade.cursor() as cursor:
            cursor.execute("INSERT INTO product_global_commit_delivery(global_xid,source_event_id,delivery_state,available_at) "
                "VALUES(%s,%s,'PENDING',CURRENT_TIMESTAMP(6))", (xid, source_event))
        capture(ssh, "docker stop -t 10 roamly-cloud-product-1")
        product_stopped = True
        with ExitStack() as stack:
            primary_port = stack.enter_context(forward(ssh, container_ip(ssh, "roamly-cloud-trade-1"), 9996))
            replica_port = stack.enter_context(forward(ssh, container_ip(ssh, REPLICA), 9996))
            wait_xxl_ready(primary_port, access_token)
            wait_xxl_ready(replica_port, access_token)
            with ThreadPoolExecutor(max_workers=2) as pool:
                results = list(pool.map(lambda item: xxl_run(item[0], access_token, item[1]),
                    ((primary_port, 960001), (replica_port, 960002))))
        state = wait_query(trade, "SELECT delivery_state,attempts,lease_token,lease_until,last_failure_type "
            "FROM product_global_commit_delivery WHERE global_xid=%s", (xid,),
            lambda value: value is not None and value[1] >= 1 and value[2] is None,
            "Competing workers did not finish the failed callback attempt")
        if state is None or state[0] != "PENDING" or state[1] != 1 \
                or state[2] is not None or state[3] is not None or not state[4]:
            raise AssertionError("Competing workers did not produce one fenced failed attempt")
        capture(ssh, "docker start roamly-cloud-product-1")
        product_stopped = False
        wait_healthy(ssh, "roamly-cloud-product-1")
        time.sleep(6)
        with forward(ssh, container_ip(ssh, "roamly-cloud-trade-1"), 9996) as port:
            xxl_run(port, access_token, 960003)
        recovered = wait_query(trade, "SELECT delivery_state,attempts,confirmed_at,lease_token "
            "FROM product_global_commit_delivery WHERE global_xid=%s", (xid,),
            lambda value: value is not None and value[0] == "CONFIRMED",
            "Product callback did not finish recovery with the original XID")
        if recovered is None or recovered[0] != "CONFIRMED" or recovered[1] != 2 \
                or recovered[2] is None or recovered[3] is not None:
            raise AssertionError("Product callback did not recover with the original XID")
        return {"historicalBacklogReconciled": True, "concurrentExecutors": 2,
                "failedAttempts": 1, "confirmedAttempts": 2,
                "leaseFencingVerified": True, "sameXidRecovered": True}
    finally:
        if product_stopped:
            capture(ssh, "docker start roamly-cloud-product-1")
            wait_healthy(ssh, "roamly-cloud-product-1")
        if replica_started:
            capture(ssh, f"docker rm -f {REPLICA}")
        with trade.cursor() as cursor:
            cursor.execute("DELETE FROM product_global_commit_delivery WHERE global_xid=%s", (xid,))
        with xxl.cursor() as cursor:
            cursor.execute("UPDATE xxl_job_info SET trigger_status=%s WHERE executor_handler="
                "'tradeProductGlobalCommitDelivery'", (old_status[0],))


def enable_and_verify_schedule(trade, xxl) -> tuple[dict, tuple]:
    job = query_one(xxl, "SELECT id,trigger_status,trigger_next_time,trigger_last_time "
        "FROM xxl_job_info WHERE executor_handler='tradeProductGlobalCommitDelivery'")
    if job is None:
        raise RuntimeError("Trade global-commit schedule is missing")
    previous = (job[1], job[2], job[3])
    last_log = query_one(xxl, "SELECT COALESCE(MAX(id),0) FROM xxl_job_log WHERE job_id=%s",
                         (job[0],))[0]
    with xxl.cursor() as cursor:
        cursor.execute("UPDATE xxl_job_info SET trigger_status=1,trigger_next_time=%s,update_time=NOW() "
            "WHERE id=%s AND executor_handler='tradeProductGlobalCommitDelivery'",
            (int(time.time() * 1000) + 1000, job[0]))
    try:
        deadline = time.monotonic() + 45
        observed = None
        while time.monotonic() < deadline:
            observed = query_one(xxl, "SELECT id,trigger_code,handle_code FROM xxl_job_log "
                "WHERE job_id=%s AND id>%s ORDER BY id DESC LIMIT 1", (job[0], last_log))
            pending = query_one(trade, "SELECT COUNT(*) FROM product_global_commit_delivery "
                "WHERE delivery_state<>'CONFIRMED'")[0]
            if observed is not None and observed[1] == 200 and observed[2] == 200 and pending == 0:
                return {"enabled": True, "triggerCode": 200, "handleCode": 200,
                        "pendingCallbacks": 0}, previous
            time.sleep(1)
        raise AssertionError("Enabled Product global-commit schedule did not execute successfully")
    except BaseException:
        restore_schedule(xxl, previous)
        raise


def restore_schedule(xxl, state: tuple) -> None:
    with xxl.cursor() as cursor:
        cursor.execute("UPDATE xxl_job_info SET trigger_status=%s,trigger_next_time=%s,"
            "trigger_last_time=%s,update_time=NOW() "
            "WHERE executor_handler='tradeProductGlobalCommitDelivery'", state)


def main() -> None:
    sha = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    if subprocess.check_output(["git", "status", "--porcelain", "--", *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit("Commit Trade V6 sources and deployment tooling first")
    maven = shutil.which("mvn.cmd") or shutil.which("mvn")
    if not maven:
        raise SystemExit("Maven executable not found")
    subprocess.run([maven, "--no-transfer-progress", "-pl", "roamly-trade", "-am",
                    "clean", "package", "-DskipTests"], cwd=ROOT, check=True)
    require_embedded_dependencies(JAR, [
        ROOT / "roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar",
        ROOT / "roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar",
        ROOT / "roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar"])
    subprocess.run(["javac", "--release", "21", "-d", str(ROOT / ".runtime"),
                    str(ROOT / "deploy/Healthcheck.java")], check=True)

    with connect() as ssh:
        preflight = preflight_runtime(ssh)
        executor_env, _, _ = ensure_trade_xxl_job(ssh)
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + "/trade-verified.json") as stream:
                previous = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + "/gateway-verified.json") as stream:
                gateway = json.loads(stream.read())
            validate_release(previous)
            with sftp.open(previous["release"] + "/compose.yaml") as stream:
                compose = yaml.safe_load(stream.read())
            release = f"{REMOTE_ROOT}/releases/{sha}/trade-global-commit"
            for directory in (f"{REMOTE_ROOT}/releases/{sha}", release):
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            sftp.put(str(JAR), release + "/application.jar")
            sftp.put(str(ROOT / "deploy/Dockerfile.runtime"), release + "/Dockerfile")
            sftp.put(str(ROOT / ".runtime/Healthcheck.class"), release + "/Healthcheck.class")
        base = gateway["baseImage"]
        if not re.fullmatch(r"[a-z0-9./:_-]+@sha256:[a-f0-9]{64}", base):
            raise RuntimeError("Invalid immutable Java runtime image")
        if execute(ssh, f"cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} "
                   f"--label org.opencontainers.image.revision={sha} -t roamly-trade:{sha} ."):
            raise RuntimeError("Trade V6 image build failed")
        image = capture(ssh, f"docker image inspect roamly-trade:{sha} --format '{{{{.Id}}}}'")
        if not re.fullmatch(r"sha256:[a-f0-9]{64}", image):
            raise RuntimeError("Invalid Trade V6 image ID")
        with ssh.open_sftp() as sftp:
            sftp.remove(release + "/application.jar")
        service = compose["services"]["trade"]
        service["image"] = image
        service["pull_policy"] = "never"
        service["expose"] = ["9996"]
        env_files = service.setdefault("env_file", [])
        if executor_env not in env_files:
            env_files.append(executor_env)
        service.setdefault("environment", {})["SEATA_ENABLED"] = "true"
        with ssh.open_sftp() as sftp, sftp.open(release + "/compose.yaml", "w") as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))
        current = {"gitSha": sha, "imageId": image, "release": release}
        command = f"cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env"
        evidence = None
        schedule_restore = None
        try:
            if execute(ssh, command + " config --quiet") or execute(
                    ssh, command + " up -d --no-deps --wait --wait-timeout 240 trade"):
                raise RuntimeError("Trade V6 failed readiness")
            with ExitStack() as stack:
                root, trade, xxl = mysql_connections(ssh, stack)
                schema = verify_schema(trade)
                empty = empty_migration(ssh, root, image, release, secrets.token_hex(6))
                with ssh.open_sftp() as sftp:
                    xxl_values = read_env(sftp, REMOTE_ROOT + "/xxl-job/trade-executor.env")
                workers = verify_competing_workers(
                    ssh, trade, xxl, command, xxl_values["XXL_JOB_ACCESS_TOKEN"])
            target(ssh, previous)
            previous_schema = capture(ssh, "docker inspect roamly-cloud-trade-1 --format '{{.State.Health.Status}}'")
            if previous_schema != "healthy":
                raise AssertionError("Previous Trade application did not run on V6 schema")
            target(ssh, current)
            host = json.loads(capture(ssh,
                "docker inspect roamly-cloud-trade-1 --format '{{json .HostConfig}}'"))
            if not host["ReadonlyRootfs"] or host["PortBindings"]:
                raise AssertionError("Trade runtime isolation differs")
            ports = [line for line in capture(ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                     if "0.0.0.0:" in line or "[::]:" in line]
            if len(ports) != 1 or not ports[0].startswith("roamly-cloud-gateway-1|") \
                    or "18080" not in ports[0]:
                raise AssertionError("Only Gateway 18080 may be published")
            with ExitStack() as stack:
                _, final_trade, final_xxl = mysql_connections(ssh, stack)
                schedule, schedule_restore = enable_and_verify_schedule(final_trade, final_xxl)
            verified_at = datetime.now(timezone.utc).isoformat()
            evidence = {"gitSha": sha, "imageId": image, "release": release,
                "verifiedAt": verified_at, "allPassed": True, "preflight": preflight,
                "databaseMigration": "V6", "schema": schema, "emptyMigration": empty,
                "workerRecovery": workers, "previousGitSha": previous["gitSha"],
                "scheduledRecovery": schedule,
                "previousAppOnV6SchemaVerified": True, "currentRestored": True,
                "readOnlyRootFilesystem": True, "publishedPorts": [18080],
                "productGlobalCommitDeliveryImplemented": True,
                "productGlobalCommitDeliveryVerified": True,
                "notVerified": ["power loss", "multi-host execution", "TLS/mTLS"]}
        except Exception:
            if schedule_restore is not None:
                try:
                    with ExitStack() as stack:
                        _, _, failed_xxl = mysql_connections(ssh, stack)
                        restore_schedule(failed_xxl, schedule_restore)
                except Exception:
                    pass
            try:
                target(ssh, previous)
            except Exception:
                pass
            raise
        current_pointer = dict(previous)
        current_pointer.update({"gitSha": sha, "imageId": image, "release": release,
            "verifiedAt": evidence["verifiedAt"], "databaseMigration": "V6",
            "flywayVersions": ["1", "2", "3", "4", "5", "6"],
            "productGlobalCommitDeliveryImplemented": True,
            "productGlobalCommitDeliveryVerified": True,
            "latestVerificationEvidence": "docs/verification/trade-global-commit.json"})
        with ssh.open_sftp() as sftp, sftp.open(
                REMOTE_ROOT + "/trade-verified.json", "w") as stream:
            stream.write(json.dumps(current_pointer, ensure_ascii=False, indent=2))
        (ROOT / "docs/verification/trade-global-commit.json").write_text(
            json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        (ROOT / "docs/verification/trade-deployment.json").write_text(
            json.dumps(current_pointer, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print("PASS: Trade V6 migration, competing workers, recovery and rollback completed.")


if __name__ == "__main__":
    main()
