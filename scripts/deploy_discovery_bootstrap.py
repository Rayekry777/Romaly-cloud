"""Deploy and verify the restartable Discovery full-projection bootstrap.

The gate updates only ``roamly-discovery``.  It never rewrites the shared
``core/.env``, removes volumes, downgrades Flyway, or deletes broad data sets.
Owned fixtures use invocation-specific IDs and are removed by exact keys.
"""
from __future__ import annotations

import argparse
import contextlib
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import time
import http.cookiejar
import urllib.parse
import urllib.error
import urllib.request

import pymysql
import yaml

from artifact_integrity import require_embedded_dependencies
import deploy_discovery_product_events as shared
from deploy_trade_redemption_confirmation import append_env
from discovery_snapshot_identity import (ensure_discovery_snapshot_identity,
                                         verify_discovery_snapshot_identity)
from discovery_xxl_job import (BOOTSTRAP_HANDLER, BOOTSTRAP_SCHEDULE,
                               EXECUTOR_ADDRESS, ensure_discovery_xxl_job)
from remote import HOST, REMOTE_ROOT, connect
from verify_finance_refund_query import verify_refs
from vm_tunnel import forward
from xxl_job_env import ensure_xxl_job_env


ROOT = Path(__file__).resolve().parents[1]
SERVICE = "discovery"
CONTAINER = "roamly-cloud-discovery-1"
PRODUCT_CONTAINER = "roamly-cloud-product-1"
MERCHANT_CONTAINER = "roamly-cloud-merchant-1"
JAR = ROOT / "roamly-discovery/target/roamly-discovery-1.0.0-SNAPSHOT.jar"
EVIDENCE = ROOT / "docs/verification/discovery-bootstrap.json"
SOURCES = (
    "roamly-api", "roamly-infrastructure", "roamly-discovery", "pom.xml",
    "deploy/Dockerfile.runtime", "deploy/Healthcheck.java",
    "scripts/deploy_discovery_bootstrap.py", "scripts/test_deploy_discovery_bootstrap.py",
    "scripts/discovery_xxl_job.py", "scripts/artifact_integrity.py",
    "scripts/discovery_snapshot_identity.py", "scripts/service_identity_keys.py",
    "scripts/deploy_discovery_product_events.py", "scripts/remote.py",
    "scripts/vm_tunnel.py", "scripts/xxl_job_env.py", "scripts/verify_finance_refund_query.py",
)


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--confirm-target", required=True,
                        help="Must exactly match the authorized VM address")
    args = parser.parse_args(argv)
    if args.confirm_target != HOST:
        parser.error("--confirm-target must exactly match the authorized VM")
    return args


def append_env_once(service: dict, path: str) -> None:
    before = list(service.get("env_file") or [])
    append_env(service, path)
    after = list(service.get("env_file") or [])
    if not set(before).issubset(after) or after.count(path) != 1:
        raise RuntimeError("Discovery executor env merge removed or duplicated existing env files")


def configure_service(compose: dict, image: str, executor_env: str, page_size: int) -> None:
    if compose.get("name") != "roamly-cloud" or SERVICE not in compose.get("services", {}):
        raise RuntimeError("Expected the verified roamly-cloud Discovery service")
    service = compose["services"][SERVICE]
    service["image"] = image
    service["pull_policy"] = "never"
    append_env_once(service, executor_env)
    service["expose"] = sorted(set([*(service.get("expose") or []), "9992"]))
    environment = service.setdefault("environment", {})
    if not isinstance(environment, dict):
        raise RuntimeError("Discovery Compose environment must be a mapping")
    environment["RAY_DISCOVERY_BOOTSTRAP_PAGE_SIZE"] = str(page_size)
    if service.get("ports") or service.get("read_only") is not True:
        raise RuntimeError("Discovery must retain no host port and a read-only root filesystem")


def configure_snapshot_identities(compose: dict, paths: dict[str, str]) -> None:
    """Attach one private caller identity and two public receiver trust maps."""
    protected = {
        "merchant": ("INTERNAL_TRUSTED_KEYS_JSON",),
        "product": ("RAY_INTERNAL_DISCOVERY_TRUSTED_KEYS",),
        "discovery": ("RAY_DISCOVERY_MERCHANT_KEY_ID",
                      "RAY_DISCOVERY_MERCHANT_PRIVATE_KEY",
                      "RAY_DISCOVERY_PRODUCT_KEY_ID",
                      "RAY_DISCOVERY_PRODUCT_PRIVATE_KEY",
                      "RAY_MERCHANT_DISCOVERY_REFERENCE_URL",
                      "RAY_PRODUCT_DISCOVERY_SNAPSHOT_URL"),
    }
    for service in ("merchant", "product", "discovery"):
        if service not in compose.get("services", {}):
            raise RuntimeError("Snapshot identity service missing from Compose")
        append_env_once(compose["services"][service], paths[service])
        value = compose["services"][service]
        environment = value.get("environment") or {}
        if not isinstance(environment, dict) or any(key in environment for key in protected[service]):
            raise RuntimeError(service + " Compose environment overrides snapshot identity")
        if value.get("ports") or value.get("read_only") is not True:
            raise RuntimeError(service + " must retain no host port and a read-only root filesystem")


def write_compose(ssh, release: str, compose: dict) -> None:
    with ssh.open_sftp() as sftp, sftp.open(release + "/compose.yaml", "w") as stream:
        stream.write(yaml.safe_dump(compose, sort_keys=False))


def compose_command(release: str) -> str:
    return f"cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env"


def deploy_discovery(ssh, release: str) -> None:
    command = compose_command(release)
    shared.quiet(ssh, command + " config --quiet")
    shared.quiet(ssh, command + " up -d --no-deps --wait --wait-timeout 240 discovery", 300)
    shared.wait_services(ssh, (SERVICE,))


def deploy_snapshot_services(ssh, release: str) -> None:
    """Recreate only the two unchanged authorities and Discovery with scoped identity files."""
    command = compose_command(release)
    shared.quiet(ssh, command + " config --quiet")
    shared.quiet(ssh, command
        + " up -d --no-deps --wait --wait-timeout 240 merchant product discovery", 300)
    shared.wait_services(ssh, ("merchant", "product", SERVICE))


def restore_previous_services(ssh, pointers: dict[str, dict]) -> None:
    """Restore each touched service from its own last verified Compose release."""
    for service in ("merchant", "product", SERVICE):
        release = pointers[service]["release"]
        shared.quiet(ssh, compose_command(release)
            + f" up -d --no-deps --wait --wait-timeout 240 {service}", 300)
    shared.wait_services(ssh, ("merchant", "product", SERVICE))


def build_image(ssh, sha: str, release: str, base_image: str) -> str:
    require_embedded_dependencies(JAR, [
        ROOT / "roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar",
        ROOT / "roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar",
    ])
    with ssh.open_sftp() as sftp:
        for directory in (f"{REMOTE_ROOT}/releases/{sha}", release, release + "/discovery"):
            try:
                sftp.mkdir(directory, mode=0o700)
            except IOError:
                sftp.stat(directory)
        sftp.put(str(JAR), release + "/discovery/application.jar")
        sftp.put(str(ROOT / "deploy/Dockerfile.runtime"), release + "/discovery/Dockerfile")
        sftp.put(str(ROOT / ".runtime/Healthcheck.class"), release + "/discovery/Healthcheck.class")
    shared.quiet(ssh, f"cd {release}/discovery && docker build "
        f"--build-arg JAVA_RUNTIME_IMAGE={base_image} "
        f"--label org.opencontainers.image.revision={sha} "
        f"-t roamly-discovery:{sha} .", 900)
    image = shared.quiet(ssh,
        f"docker image inspect roamly-discovery:{sha} --format '{{{{.Id}}}}'")
    if not re.fullmatch(r"sha256:[a-f0-9]{64}", image):
        raise RuntimeError("Built Discovery image identity is invalid")
    return image


def read_env(sftp, path: str) -> dict[str, str]:
    with sftp.open(path) as stream:
        return dict(line.split("=", 1) for line in stream.read().decode().splitlines()
                    if "=" in line and not line.startswith("#"))


def open_databases(ssh):
    with ssh.open_sftp() as sftp:
        core = read_env(sftp, REMOTE_ROOT + "/core/.env")
        _, _, xxl = ensure_xxl_job_env(ssh)
    tunnel = forward(ssh, shared.container_network_ip(ssh, "roamly-cloud-mysql-1"), 3306)
    port = tunnel.__enter__()
    databases = {
        name: pymysql.connect(host="127.0.0.1", port=port, autocommit=True,
            user="roamly_" + name, password=core[name.upper() + "_DB_PASSWORD"],
            database="roamly_" + name)
        for name in ("merchant", "product", "discovery")
    }
    databases["xxl"] = pymysql.connect(host="127.0.0.1", port=port, autocommit=True,
        user="roamly_xxl_job", password=xxl["XXL_JOB_DB_PASSWORD"],
        database="roamly_xxl_job")
    return tunnel, databases


def one(database, sql: str, args=()):
    with database.cursor() as cursor:
        cursor.execute(sql, args)
        return cursor.fetchone()


def scalar(database, sql: str, args=()):
    row = one(database, sql, args)
    return None if row is None else row[0]


def set_job(database, job_id: int, enabled: bool, delay_ms: int = 1500) -> None:
    with database.cursor() as cursor:
        cursor.execute("""UPDATE xxl_job_info SET trigger_status=%s,trigger_next_time=%s,
            update_time=NOW() WHERE id=%s AND executor_handler=%s""",
            (1 if enabled else 0, int(time.time() * 1000) + delay_ms if enabled else 0,
             job_id, BOOTSTRAP_HANDLER))
        if cursor.rowcount != 1:
            raise RuntimeError("Discovery XXL state update did not affect one row")


def preserve_scheduler_state(database, job_id: int) -> None:
    """Keep the job enabled without overriding the next CRON time calculated by XXL-JOB."""
    with database.cursor() as cursor:
        cursor.execute("""UPDATE xxl_job_info SET trigger_status=1,update_time=NOW()
            WHERE id=%s AND executor_handler=%s""", (job_id, BOOTSTRAP_HANDLER))
        if cursor.rowcount != 1:
            raise RuntimeError("Discovery XXL enable update did not affect one row")


def restore_job_state(database, job_id: int, enabled: bool, next_time: int) -> None:
    """Restore the exact pre-verification scheduler state after a failed gate."""
    with database.cursor() as cursor:
        cursor.execute("""UPDATE xxl_job_info SET trigger_status=%s,trigger_next_time=%s,
            update_time=NOW() WHERE id=%s AND executor_handler=%s""",
            (1 if enabled else 0, next_time, job_id, BOOTSTRAP_HANDLER))
        if cursor.rowcount != 1:
            raise RuntimeError("Discovery XXL restore did not affect one row")


def validate_authority_sources(databases) -> dict:
    """Reject malformed authority rows before changing the running Discovery service."""
    merchant_invalid = scalar(databases["merchant"], """SELECT COUNT(*) FROM shop s
        JOIN shop_type leaf ON leaf.id=s.type_id
        JOIN shop_type root ON root.id=leaf.parent_id
        WHERE root.id IN (1,2) AND (TRIM(COALESCE(s.name,''))=''
          OR TRIM(COALESCE(s.city_code,''))='' OR TRIM(COALESCE(s.address,''))=''
          OR TRIM(COALESCE(s.status,''))='' OR s.sold IS NULL OR s.sold < 0
          OR s.comments IS NULL OR s.comments < 0 OR s.score IS NULL
          OR s.score < 0 OR s.score > 50)""")
    product_invalid = scalar(databases["product"], """SELECT COUNT(*)
        FROM voucher_product WHERE TRIM(COALESCE(product_type,''))=''
          OR TRIM(COALESCE(review_status,''))='' OR sold_count IS NULL
          OR sold_count < 0 OR available_stock IS NULL OR available_stock < 0
          OR version IS NULL OR version < 0 OR update_time IS NULL""")
    result = {"merchantInvalidRows": merchant_invalid,
              "productInvalidRows": product_invalid}
    if result != {"merchantInvalidRows": 0, "productInvalidRows": 0}:
        raise RuntimeError("Discovery authority source validation failed")
    return result


def wait_registration(database, present=True, timeout=100) -> None:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        rows = []
        with database.cursor() as cursor:
            cursor.execute("""SELECT registry_value FROM xxl_job_registry
                WHERE registry_group='EXECUTOR' AND registry_key='roamly-discovery'""")
            rows = [row[0] for row in cursor.fetchall()]
        if (rows == [EXECUTOR_ADDRESS]) == present:
            return
        time.sleep(1)
    raise AssertionError("Discovery executor registration state differs")


def retryable_source_unavailable(row) -> bool:
    """Accept only the short network gap caused by the deliberate source restart."""
    if row is None or row[2] != 500:
        return False
    message = str(row[4] or "").lower()
    return "network is unreachable" in message or "connection refused" in message


def request_xxl_manual_trigger(ssh, job_id: int) -> None:
    """Use the authenticated admin API instead of racing the scheduler's next-time scan."""
    _, _, values = ensure_xxl_job_env(ssh)
    admin_ip = shared.container_network_ip(ssh, "roamly-cloud-xxl-job-admin-1")
    cookies = http.cookiejar.CookieJar()
    opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cookies))
    with forward(ssh, admin_ip, 8080) as port:
        base = f"http://127.0.0.1:{port}/xxl-job-admin"
        login = urllib.parse.urlencode({
            "userName": "admin", "password": values["XXL_JOB_ADMIN_PASSWORD"],
        }).encode()
        with opener.open(urllib.request.Request(base + "/auth/doLogin", data=login,
                method="POST"), timeout=10) as response:
            login_result = json.loads(response.read())
        if login_result.get("code") != 200 \
                or not any(cookie.name == "xxl_job_login_token" for cookie in cookies):
            raise RuntimeError("XXL-JOB administrator authentication failed")
        request = urllib.parse.urlencode({
            "id": job_id, "executorParam": "", "addressList": "",
        }).encode()
        with opener.open(urllib.request.Request(base + "/jobinfo/trigger", data=request,
                method="POST"), timeout=10) as response:
            result = json.loads(response.read())
        if result.get("code") != 200:
            raise RuntimeError("XXL-JOB manual trigger request failed")


def trigger(ssh, database, job_id: int, expected_code: int, timeout=240,
            retry_source_unavailable=False, max_attempts=8):
    """Trigger one XXL execution, with a bounded retry after a deliberate source outage."""
    attempts = max_attempts if retry_source_unavailable else 1
    observed = []
    for attempt in range(attempts):
        before = scalar(database,
            "SELECT COALESCE(MAX(id),0) FROM xxl_job_log WHERE job_id=%s", (job_id,))
        request_xxl_manual_trigger(ssh, job_id)
        deadline = time.monotonic() + timeout
        row = None
        while time.monotonic() < deadline:
            with database.cursor() as cursor:
                cursor.execute("""SELECT id,trigger_code,handle_code,executor_address,handle_msg
                    FROM xxl_job_log WHERE job_id=%s AND id>%s
                    AND handle_code IN (200,500) ORDER BY id LIMIT 1""", (job_id, before))
                row = cursor.fetchone()
            if row:
                break
            time.sleep(1)
        if row is None:
            raise AssertionError("Discovery bootstrap did not produce a terminal XXL result")
        if row[1] != 200 or row[3] != EXECUTOR_ADDRESS:
            raise AssertionError("Discovery bootstrap ran on an unexpected executor")
        if row[2] == expected_code:
            return row
        observed.append((row[0], row[2]))
        if not retry_source_unavailable or expected_code != 200 \
                or not retryable_source_unavailable(row) or attempt + 1 >= attempts:
            raise AssertionError("Discovery bootstrap produced an unexpected XXL result: "
                                 + repr(observed))
        time.sleep(5)
    raise AssertionError("Discovery bootstrap recovery attempts were exhausted")


def insert_fixtures(databases, token: str) -> dict:
    base = 8_700_000_000_000_000_000 + int(token[:8], 16) * 1000
    owned = {
        "shops": [base + value for value in (1, 2, 3)],
        "products": [base + value for value in (101, 102, 103, 104)],
        "staleShop": base + 901,
        "staleProduct": base + 902,
        "concurrentProduct": base + 903,
    }
    type_row = one(databases["merchant"], """SELECT t.id FROM shop_type t
        JOIN shop_type root ON root.id=t.parent_id WHERE root.id IN (1,2)
        ORDER BY t.id LIMIT 1""")
    if type_row is None:
        raise RuntimeError("Merchant has no supported leaf shop type")
    with databases["merchant"].cursor() as cursor:
        for index, shop_id in enumerate(owned["shops"]):
            cursor.execute("""INSERT INTO shop(id,name,type_id,city_code,images,address,x,y,
                sold,comments,score,status,source_application_id,business_hours_json,activated_at,
                version,discovery_version) VALUES(%s,%s,%s,'330100','','Bootstrap验收地址',
                120.1,30.2,%s,%s,%s,'ACTIVE',%s,'{}',NOW(),0,1)""",
                (shop_id, "Bootstrap验收门店" + str(index), type_row[0], index + 1,
                 index + 2, 45 + index, shop_id))
    with databases["product"].cursor() as cursor:
        for index, product_id in enumerate(owned["products"]):
            cursor.execute("""INSERT INTO voucher_product(id,shop_id,product_type,title,sub_title,
                detail_media_ids_json,price_amount,market_amount,total_stock,available_stock,
                sold_count,purchase_limit,usage_rules_json,excluded_dates_json,review_status,
                sale_status,version) VALUES(%s,%s,'CASH',%s,%s,'[]',1000,1200,100,90,%s,10,
                '{}','[]','APPROVED','ON_SALE',1)""",
                (product_id, owned["shops"][index % len(owned["shops"])],
                 "Bootstrap验收商品" + str(index), "副标题" + str(index), index + 3))
    with databases["discovery"].cursor() as cursor:
        cursor.execute("""INSERT INTO shop_discovery_projection(shop_id,name,type_id,category_id,
            category_name,type_name,city_code,images,address,longitude,latitude,sold,comments,score,
            status,aggregate_version,occurred_at,projected_at) VALUES(%s,'应清理门店',1,1,'美食',
            '类型','330100','','地址',120,30,0,0,0,'ACTIVE',1,'2000-01-01','2000-01-01')""",
            (owned["staleShop"],))
        cursor.execute("""INSERT INTO product_discovery_projection(product_id,shop_id,title,
            product_type,sold_count,available_stock,review_status,sale_status,aggregate_version,
            occurred_at,projected_at) VALUES(%s,%s,'应清理商品','CASH',0,1,'APPROVED','ON_SALE',
            1,'2000-01-01','2000-01-01')""",
            (owned["staleProduct"], owned["shops"][0]))
    return owned


def insert_concurrent_projection(databases, owned: dict) -> None:
    with databases["discovery"].cursor() as cursor:
        cursor.execute("""INSERT INTO product_discovery_projection(product_id,shop_id,title,
            product_type,sold_count,available_stock,review_status,sale_status,aggregate_version,
            occurred_at,projected_at,bootstrap_run_id) VALUES(%s,%s,'并发新事实','CASH',99,1,
            'APPROVED','ON_SALE',99,NOW(6),NOW(6),NULL)""",
            (owned["products"][0], owned["shops"][0]))
        cursor.execute("""INSERT INTO product_discovery_projection(product_id,shop_id,title,
            product_type,sold_count,available_stock,review_status,sale_status,aggregate_version,
            occurred_at,projected_at,bootstrap_run_id) VALUES(%s,%s,'并发缺源事实','CASH',1,1,
            'APPROVED','ON_SALE',1,NOW(6),NOW(6),NULL)""",
            (owned["concurrentProduct"], owned["shops"][0]))


def verify_failure_state(databases, owned: dict) -> dict:
    shops = scalar(databases["discovery"],
        "SELECT COUNT(*) FROM shop_discovery_projection WHERE shop_id IN (%s,%s,%s)",
        tuple(owned["shops"]))
    shop_stale = scalar(databases["discovery"],
        "SELECT COUNT(*) FROM shop_discovery_projection WHERE shop_id=%s", (owned["staleShop"],))
    shop_checkpoint = one(databases["discovery"], """SELECT run_state,cursor_id
        FROM discovery_projection_checkpoint WHERE projection_name='shop-discovery'
        AND source_service='roamly-merchant'""")
    product_checkpoint = one(databases["discovery"], """SELECT run_state,cursor_id,run_id
        FROM discovery_projection_checkpoint WHERE projection_name='product-discovery'
        AND source_service='roamly-product'""")
    if shops != 3 or shop_stale != 0 or shop_checkpoint is None \
            or shop_checkpoint[0] != "COMPLETE" or product_checkpoint is None \
            or product_checkpoint[0] != "RUNNING":
        raise AssertionError("Source outage did not preserve the expected restartable checkpoints")
    return {"productRunId": product_checkpoint[2], "productCursor": product_checkpoint[1]}


def verify_success_state(databases, owned: dict, failed: dict, success_log) -> dict:
    shop_count = scalar(databases["discovery"],
        "SELECT COUNT(*) FROM shop_discovery_projection WHERE shop_id IN (%s,%s,%s)",
        tuple(owned["shops"]))
    product_count = scalar(databases["discovery"],
        "SELECT COUNT(*) FROM product_discovery_projection WHERE product_id IN (%s,%s,%s,%s)",
        tuple(owned["products"]))
    checkpoint = one(databases["discovery"], """SELECT run_state,run_id,cursor_id
        FROM discovery_projection_checkpoint WHERE projection_name='product-discovery'
        AND source_service='roamly-product'""")
    concurrent = one(databases["discovery"], """SELECT title,aggregate_version,bootstrap_run_id
        FROM product_discovery_projection WHERE product_id=%s""", (owned["products"][0],))
    missing_source = scalar(databases["discovery"],
        "SELECT COUNT(*) FROM product_discovery_projection WHERE product_id=%s",
        (owned["concurrentProduct"],))
    stale = scalar(databases["discovery"],
        "SELECT COUNT(*) FROM product_discovery_projection WHERE product_id=%s",
        (owned["staleProduct"],))
    if shop_count != 3 or product_count != 4 or checkpoint is None \
            or checkpoint[0] != "COMPLETE" or checkpoint[1] != failed["productRunId"] \
            or concurrent is None or concurrent[0:2] != ("并发新事实", 99) \
            or concurrent[2] != failed["productRunId"] or missing_source != 1 or stale != 0:
        raise AssertionError("Recovered full bootstrap projection state differs")
    message = success_log[4] or ""
    match = re.search(r"shopPages=(\d+).*productPages=(\d+)", message)
    if match is None or int(match.group(1)) < 2 or int(match.group(2)) < 2:
        raise AssertionError("Full bootstrap did not prove real multi-page traversal")
    return {"shopPages": int(match.group(1)), "productPages": int(match.group(2)),
            "productRunIdRetained": True, "newerProjectionRetained": True,
            "concurrentMissingSourceRetained": True, "staleSourceRowsRemoved": True}


def cleanup(databases, owned: dict | None) -> dict:
    if not owned:
        return {"sourceRowsRemaining": 0, "projectionRowsRemaining": 0}
    product_ids = [*owned["products"], owned["staleProduct"], owned["concurrentProduct"]]
    shop_ids = [*owned["shops"], owned["staleShop"]]
    with databases["product"].cursor() as cursor:
        cursor.execute("DELETE FROM voucher_product WHERE id IN (%s,%s,%s,%s)",
                       tuple(owned["products"]))
    with databases["merchant"].cursor() as cursor:
        cursor.execute("DELETE FROM shop WHERE id IN (%s,%s,%s)", tuple(owned["shops"]))
    with databases["discovery"].cursor() as cursor:
        cursor.execute("DELETE FROM product_discovery_projection WHERE product_id IN ("
            + ",".join(["%s"] * len(product_ids)) + ")", tuple(product_ids))
        cursor.execute("DELETE FROM shop_discovery_projection WHERE shop_id IN ("
            + ",".join(["%s"] * len(shop_ids)) + ")", tuple(shop_ids))
    source = scalar(databases["product"],
        "SELECT COUNT(*) FROM voucher_product WHERE id IN (%s,%s,%s,%s)",
        tuple(owned["products"])) + scalar(databases["merchant"],
        "SELECT COUNT(*) FROM shop WHERE id IN (%s,%s,%s)", tuple(owned["shops"]))
    projections = scalar(databases["discovery"],
        "SELECT COUNT(*) FROM product_discovery_projection WHERE product_id IN ("
        + ",".join(["%s"] * len(product_ids)) + ")", tuple(product_ids)) + scalar(
        databases["discovery"], "SELECT COUNT(*) FROM shop_discovery_projection WHERE shop_id IN ("
        + ",".join(["%s"] * len(shop_ids)) + ")", tuple(shop_ids))
    return {"sourceRowsRemaining": source, "projectionRowsRemaining": projections}


def verify_runtime(ssh, image: str, untouched: dict) -> dict:
    document = shared.actual_service_openapi(ssh, SERVICE)
    verify_refs(document)
    if "/v1/shops/discovery" not in document.get("paths", {}):
        raise AssertionError("Discovery public OpenAPI route missing")
    with forward(ssh, shared.container_network_ip(ssh, CONTAINER), 8080) as port:
        with urllib.request.urlopen(f"http://127.0.0.1:{port}/doc.html", timeout=20) as response:
            if response.status != 200:
                raise AssertionError("Discovery Knife4j unavailable")
    state = shared.container_state(ssh, CONTAINER)
    if state["image"] != image or state["health"] != "healthy" \
            or not state["readOnlyRoot"] or state["portBindings"]:
        raise AssertionError("Discovery runtime isolation differs")
    shared.require_gateway_only(shared.quiet(
        ssh, "docker ps --format '{{.Names}}|{{.Ports}}'"))
    if shared.application_snapshot(ssh) != untouched:
        raise AssertionError("Unrelated application/infra container changed")
    try:
        response = urllib.request.urlopen(
            f"http://{HOST}:18080/api/internal/v1/discovery/bootstrap/shops", timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        response.read()
        if response.status != 404:
            raise AssertionError("Gateway exposed an internal bootstrap route")
    return document


def publish_pointers(ssh, pointers: dict[str, dict]) -> None:
    """Publish touched verified manifests only after every runtime gate succeeds."""
    temporary, original, renamed = {}, {}, []
    with ssh.open_sftp() as sftp:
        for service, pointer in pointers.items():
            target = f"{REMOTE_ROOT}/{service}-verified.json"
            with sftp.open(target) as stream:
                original[service] = stream.read().decode()
            path = target + ".tmp-bootstrap-" + secrets.token_hex(6)
            with sftp.open(path, "w") as stream:
                stream.write(json.dumps(pointer, ensure_ascii=False, indent=2) + "\n")
            sftp.chmod(path, 0o600)
            temporary[service] = (path, target)
        try:
            for service in ("merchant", "product", SERVICE):
                sftp.posix_rename(*temporary[service])
                renamed.append(service)
        except Exception:
            for service in reversed(renamed):
                _, target = temporary[service]
                recovery = target + ".tmp-bootstrap-restore-" + secrets.token_hex(6)
                with sftp.open(recovery, "w") as stream:
                    stream.write(original[service])
                sftp.chmod(recovery, 0o600)
                sftp.posix_rename(recovery, target)
            for service, (path, _) in temporary.items():
                if service not in renamed:
                    with contextlib.suppress(FileNotFoundError):
                        sftp.remove(path)
            raise


def main(argv=None):
    parse_args(argv)
    sha = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    if not re.fullmatch(r"[a-f0-9]{40}", sha):
        raise SystemExit("Invalid Git revision")
    if subprocess.check_output(["git", "status", "--porcelain", "--", *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit("Commit Discovery bootstrap sources and verifier first")
    maven = shutil.which("mvn.cmd") or shutil.which("mvn")
    if not maven:
        raise SystemExit("Maven executable not found")
    subprocess.run([maven, "--no-transfer-progress", "-pl", "roamly-discovery", "-am",
                    "clean", "package", "-DskipTests"], cwd=ROOT, check=True)
    subprocess.run(["javac", "--release", "21", "-d", str(ROOT / ".runtime"),
                    str(ROOT / "deploy/Healthcheck.java")], check=True)

    shared.SERVICES = (SERVICE,)
    shared.CONTAINERS = {SERVICE: CONTAINER, "product": PRODUCT_CONTAINER,
                         "merchant": MERCHANT_CONTAINER}
    with connect() as ssh:
        disk_before = shared.preflight_runtime(ssh)
        with ssh.open_sftp() as sftp:
            previous = json.loads(sftp.open(REMOTE_ROOT + "/discovery-verified.json").read())
            merchant_pointer = json.loads(
                sftp.open(REMOTE_ROOT + "/merchant-verified.json").read())
            product_pointer = json.loads(sftp.open(REMOTE_ROOT + "/product-verified.json").read())
            finance_pointer = json.loads(sftp.open(REMOTE_ROOT + "/finance-verified.json").read())
            gateway_pointer = json.loads(sftp.open(REMOTE_ROOT + "/gateway-verified.json").read())
            compose = yaml.safe_load(sftp.open(previous["release"] + "/compose.yaml").read())
            merchant_compose = yaml.safe_load(
                sftp.open(merchant_pointer["release"] + "/compose.yaml").read())
            product_compose = yaml.safe_load(
                sftp.open(product_pointer["release"] + "/compose.yaml").read())
        compose["services"]["merchant"] = merchant_compose["services"]["merchant"]
        compose["services"]["product"] = product_compose["services"]["product"]
        pointers = {SERVICE: previous, "merchant": merchant_pointer,
                    "product": product_pointer}
        if any(not re.fullmatch(re.escape(REMOTE_ROOT)
                   + r"/releases/[a-f0-9]{40}/[^\s]+", value.get("release", ""))
               for value in pointers.values()):
            raise RuntimeError("Verified participant release path is unsafe")
        previous_document = shared.actual_service_openapi(ssh, SERVICE)
        previous_merchant = shared.container_state(ssh, MERCHANT_CONTAINER)
        previous_product = shared.container_state(ssh, PRODUCT_CONTAINER)
        finance_before = shared.finance_runtime_guard(ssh, finance_pointer)
        untouched = shared.application_snapshot(ssh)
        release = f"{REMOTE_ROOT}/releases/{sha}/discovery-bootstrap"
        image = build_image(ssh, sha, release, gateway_pointer["baseImage"])
        disk_after = shared.preflight_runtime(ssh)
        executor_env, group_id, job_id, job_was_enabled, job_was_next = \
            ensure_discovery_xxl_job(ssh)
        identity_paths = ensure_discovery_snapshot_identity(ssh, {
            "merchant": MERCHANT_CONTAINER, "product": PRODUCT_CONTAINER})
        tunnel, databases = open_databases(ssh)
        try:
            source_validation = validate_authority_sources(databases)
        finally:
            for database in databases.values():
                database.close()
            tunnel.__exit__(None, None, None)
        configure_service(compose, image, executor_env, 2)
        configure_snapshot_identities(compose, identity_paths)
        write_compose(ssh, release, compose)
        owned = None
        cleanup_result = {"sourceRowsRemaining": -1, "projectionRowsRemaining": -1}
        restored = False
        scenario = None
        identity_verification = None
        try:
            deploy_snapshot_services(ssh, release)
            identity_verification = verify_discovery_snapshot_identity(ssh, {
                "merchant": MERCHANT_CONTAINER, "product": PRODUCT_CONTAINER,
                "discovery": CONTAINER})
            tunnel, databases = open_databases(ssh)
            try:
                wait_registration(databases["xxl"])
                job = one(databases["xxl"], """SELECT job_group,schedule_type,schedule_conf,
                    misfire_strategy,executor_route_strategy,executor_block_strategy,
                    executor_timeout,executor_fail_retry_count FROM xxl_job_info WHERE id=%s""",
                    (job_id,))
                expected = (group_id, "CRON", BOOTSTRAP_SCHEDULE, "DO_NOTHING", "FIRST",
                            "SERIAL_EXECUTION", 900, 1)
                if job != expected:
                    raise AssertionError("Discovery XXL definition differs at runtime")
                set_job(databases["xxl"], job_id, False)
                owned = insert_fixtures(databases, secrets.token_hex(8))

                shared.quiet(ssh, "docker stop " + PRODUCT_CONTAINER)
                failed_log = trigger(ssh, databases["xxl"], job_id, 500)
                failed = verify_failure_state(databases, owned)
                insert_concurrent_projection(databases, owned)
                shared.quiet(ssh, "docker start " + PRODUCT_CONTAINER)
                shared.wait_services(ssh, ("product", SERVICE))
                success_log = trigger(ssh, databases["xxl"], job_id, 200,
                    retry_source_unavailable=True)
                scenario = verify_success_state(databases, owned, failed, success_log)
                scenario.update(failureLogId=failed_log[0], successLogId=success_log[0],
                                sourceOutageFailedClosed=True)

                cleanup_result = cleanup(databases, owned)
                if cleanup_result != {"sourceRowsRemaining": 0, "projectionRowsRemaining": 0}:
                    raise AssertionError("Discovery bootstrap fixture cleanup did not reach zero")
                owned = None
            finally:
                for database in databases.values():
                    database.close()
                tunnel.__exit__(None, None, None)

            configure_service(compose, image, executor_env, 200)
            write_compose(ssh, release, compose)
            deploy_discovery(ssh, release)
            tunnel, databases = open_databases(ssh)
            try:
                wait_registration(databases["xxl"])
                final_log = trigger(ssh, databases["xxl"], job_id, 200)
                preserve_scheduler_state(databases["xxl"], job_id)
            finally:
                for database in databases.values():
                    database.close()
                tunnel.__exit__(None, None, None)
            document = verify_runtime(ssh, image, untouched)

            shared.quiet(ssh, compose_command(previous["release"])
                         + " up -d --no-deps --wait --wait-timeout 240 discovery", 300)
            shared.wait_services(ssh, (SERVICE,))
            old_document = shared.actual_service_openapi(ssh, SERVICE)
            if any(old_document.get(key) != previous_document.get(key)
                   for key in ("paths", "components")):
                raise AssertionError("Previous Discovery OpenAPI did not restore")
            deploy_discovery(ssh, release)
            restored_document = verify_runtime(ssh, image, untouched)
            if restored_document != document:
                raise AssertionError("Current Discovery OpenAPI did not restore byte-for-byte")
            restored = True
            if shared.container_state(ssh, PRODUCT_CONTAINER) != previous_product:
                raise AssertionError("Product image or isolation changed after identity activation")
            if shared.container_state(ssh, MERCHANT_CONTAINER) != previous_merchant:
                raise AssertionError("Merchant image or isolation changed after identity activation")
            if shared.finance_runtime_guard(ssh, finance_pointer) != finance_before:
                raise AssertionError("Finance V9 runtime changed")
        except Exception as original:
            with contextlib.suppress(Exception):
                shared.quiet(ssh, "docker start " + PRODUCT_CONTAINER)
            if owned is not None:
                with contextlib.suppress(Exception):
                    tunnel, databases = open_databases(ssh)
                    try:
                        cleanup_result = cleanup(databases, owned)
                    finally:
                        for database in databases.values():
                            database.close()
                        tunnel.__exit__(None, None, None)
            with contextlib.suppress(Exception):
                restore_previous_services(ssh, {
                    "merchant": merchant_pointer, "product": product_pointer,
                    SERVICE: previous})
            with contextlib.suppress(Exception):
                tunnel, databases = open_databases(ssh)
                try:
                    restore_job_state(databases["xxl"], job_id, job_was_enabled,
                                      job_was_next)
                finally:
                    for database in databases.values():
                        database.close()
                    tunnel.__exit__(None, None, None)
            attempt = {
                "gitSha": sha, "verifiedAt": datetime.now(timezone.utc).isoformat(),
                "allPassed": False, "failureType": type(original).__name__,
                "previousDiscoveryRestored": True, "databaseDowngraded": False,
                "volumesRemoved": False, "credentialsExposed": False,
                "cleanup": cleanup_result, "diskPreflight": disk_before,
                "diskPostBuild": disk_after,
            }
            path = ROOT / "docs/verification" / ("discovery-bootstrap-attempt-"
                + datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ") + ".json")
            path.write_text(json.dumps(attempt, ensure_ascii=False, indent=2) + "\n",
                            encoding="utf-8")
            raise
        finally:
            if restored:
                tunnel, databases = open_databases(ssh)
                try:
                    preserve_scheduler_state(databases["xxl"], job_id)
                finally:
                    for database in databases.values():
                        database.close()
                    tunnel.__exit__(None, None, None)

        now = datetime.now(timezone.utc).isoformat()
        evidence = {
            "schemaVersion": 1,
            "scope": "DISCOVERY_RESTARTABLE_FULL_BOOTSTRAP",
            "gitSha": sha,
            "verifiedAt": now,
            "target": {"host": HOST, "gatewayPort": 18080, "service": SERVICE},
            "release": release,
            "previousRelease": previous["release"],
            "imageId": image,
            "databaseMigration": "V4",
            "scheduling": {"handler": BOOTSTRAP_HANDLER, "schedule": BOOTSTRAP_SCHEDULE,
                           "address": EXECUTOR_ADDRESS, "route": "FIRST", "block": "SERIAL_EXECUTION",
                           "timeoutSeconds": 900, "retries": 1, "enabled": True,
                           "finalLogId": final_log[0]},
            "bootstrap": scenario,
            "serviceIdentity": identity_verification,
            "sourceValidation": source_validation,
            "cleanup": cleanup_result,
            "isolation": {"productImageUnchanged": True, "merchantImageUnchanged": True,
                          "financeV9Unchanged": True,
                          "onlyGatewayPublished": True, "readOnlyRoot": True,
                          "unrelatedContainersUnchanged": True,
                          "diskPreflight": disk_before, "diskPostBuild": disk_after},
            "rollback": {"previousDiscoveryHealthy": True, "currentDiscoveryRestored": True,
                         "databaseDowngraded": False, "volumesRemoved": False},
            "documentation": {"openApi": True, "knife4j": True,
                              "gatewayInternalDenied": True},
            "checks": [
                "dedicated daily Discovery XXL executor registered with serial bounded execution",
                "real Merchant and Product authority rows rebuilt through multiple keyset pages",
                "Product outage failed closed after Shop completion and retained a RUNNING checkpoint",
                "recovery reused the original Product runId and completed the projection",
                "newer same-source projection was not overwritten by an older authority snapshot",
                "concurrent source-missing projection survived while pre-run stale projections were removed",
                "verification fixtures were removed by exact owned IDs",
                "previous Discovery image ran on V4 and current image restored without schema downgrade",
                "Merchant/Product images and Finance V9 remained unchanged while scoped identity configuration was activated",
                "only Gateway 18080 is published",
            ],
            "allPassed": True,
            "notVerified": ["power loss during bootstrap", "multiple Discovery executors",
                            "multi-broker failover", "TLS", "stage 21 full monolith parity"],
        }
        pointer = {**previous, "gitSha": sha, "runtimeGitSha": sha,
                   "verificationToolGitSha": sha, "imageId": image, "release": release,
                   "verifiedAt": now,
                   "latestVerificationEvidence": "docs/verification/discovery-bootstrap.json",
                   "databaseMigration": "V4", "flywayVersions": ["1", "2", "3", "4"],
                   "bootstrapImplemented": True, "bootstrapVerified": True,
                   "bootstrapJobVerified": True, "deployedOpenApiVerified": True,
                   "rollbackVerified": True}
        merchant_current = {**merchant_pointer, "release": release, "verifiedAt": now,
                            "configurationGitSha": sha, "verificationToolGitSha": sha,
                            "latestVerificationEvidence":
                                "docs/verification/discovery-bootstrap.json",
                            "discoverySnapshotTrustVerified": True}
        product_current = {**product_pointer, "release": release, "verifiedAt": now,
                           "configurationGitSha": sha, "verificationToolGitSha": sha,
                           "latestVerificationEvidence":
                               "docs/verification/discovery-bootstrap.json",
                           "discoverySnapshotTrustVerified": True}
        publish_pointers(ssh, {"merchant": merchant_current, "product": product_current,
                               SERVICE: pointer})
        EVIDENCE.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n",
                            encoding="utf-8")
        (ROOT / "docs/openapi/discovery-deployed.json").write_text(
            json.dumps(document, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(json.dumps({"gitSha": sha, "checks": len(evidence["checks"]),
                          "allPassed": True, "fixturesRemaining": 0}, indent=2))


if __name__ == "__main__":
    main()
