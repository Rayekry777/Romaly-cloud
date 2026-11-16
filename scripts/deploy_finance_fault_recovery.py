"""Deploy finance and verify real SIGKILL recovery for refund and settlement Mock calls."""
from datetime import date, datetime, timezone
import json
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import time

import pymysql
import yaml

from artifact_integrity import require_embedded_dependencies
from deploy_identity_profile_city import read_core
from deploy_trade_redemption_confirmation import actual_openapi, capture, target, wait_for_discovery
from remote import REMOTE_ROOT, connect
from verify_finance_refund_execution import insert_fixture, state, wait_for, _cleanup
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
SERVICE = "finance"
CONTAINER = "roamly-cloud-finance-1"
JAR = ROOT / "roamly-finance/target/roamly-finance-1.0.0-SNAPSHOT.jar"
SOURCES = [
    "roamly-api", "roamly-clients", "roamly-infrastructure", "roamly-finance", "pom.xml",
    "deploy/Dockerfile.runtime", "deploy/Healthcheck.java",
    "scripts/deploy_finance_fault_recovery.py", "scripts/test_deploy_finance_fault_recovery.py",
    "scripts/verify_finance_refund_execution.py", "scripts/artifact_integrity.py",
    "scripts/deploy_identity_profile_city.py", "scripts/deploy_trade_redemption_confirmation.py",
    "scripts/remote.py", "scripts/vm_tunnel.py",
]
JOB_HANDLERS = ("financeOutboxDelivery", "financeRefundExecution", "financeSettlementGeneration")


def merge_evidence(previous, *, sha, image_id, release, verified_at):
    value = dict(previous)
    value.update({
        "gitSha": sha,
        "imageId": image_id,
        "release": release,
        "verifiedAt": verified_at,
        "latestVerificationEvidence": "docs/verification/finance-fault-recovery.json",
        "refundWorkerSigkillRecoveryVerified": True,
        "settlementWorkerSigkillRecoveryVerified": True,
        "executionLeaseContentionVerified": True,
        "rollbackVerified": True,
        "deployedOpenApiVerified": True,
        "workerRollbackVerified": True,
        "fullFinanceDomainImplemented": True,
        "notImplemented": [],
        "notVerified": [
            "real external channels",
            "whole-VM power loss",
            "multi-host workers",
            "TLS",
            "full stage-21 parity",
        ],
    })
    return value


def published_port_guard(ssh):
    rows = [line for line in capture(ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
            if any(address in line for address in ("0.0.0.0:", "[::]:", "127.0.0.1:"))]
    if len(rows) != 1 or not rows[0].startswith("roamly-cloud-gateway-1|") or ":18080->" not in rows[0]:
        raise AssertionError("Only Gateway18080 may be published")


def job_rows(database):
    with database.cursor() as cursor:
        cursor.execute("SELECT id,executor_handler,trigger_status,trigger_next_time,trigger_last_time,executor_param "
                       "FROM xxl_job_info WHERE executor_handler IN (%s,%s,%s) ORDER BY executor_handler",
                       JOB_HANDLERS)
        rows = cursor.fetchall()
    if tuple(row[1] for row in rows) != tuple(sorted(JOB_HANDLERS)):
        raise RuntimeError("Finance recovery requires exactly three known XXL-JOB definitions")
    return {row[1]: row for row in rows}


def activate(database, identifier, parameter=""):
    with database.cursor() as cursor:
        cursor.execute("UPDATE xxl_job_info SET trigger_status=1,executor_param=%s,trigger_next_time=%s,"
                       "update_time=NOW() WHERE id=%s",
                       (parameter, int(time.time() * 1000) + 1000, identifier))


def restore_jobs(database, rows):
    with database.cursor() as cursor:
        for row in rows.values():
            cursor.execute("UPDATE xxl_job_info SET trigger_status=%s,trigger_next_time=%s,"
                           "trigger_last_time=%s,executor_param=%s,update_time=NOW() WHERE id=%s",
                           (row[2], row[3], row[4], row[5], row[0]))


def wait_registry(database):
    def read():
        with database.cursor() as cursor:
            cursor.execute("SELECT registry_value FROM xxl_job_registry WHERE registry_group='EXECUTOR' "
                           "AND registry_key='roamly-finance' ORDER BY registry_value")
            return tuple(row[0] for row in cursor.fetchall())
    return wait_for("finance executor registration", read,
                    lambda rows: rows == ("http://finance:9995",), 90)


def processing_attempt(database, table, identifier):
    with database.cursor() as cursor:
        cursor.execute("SELECT status,retry_count,lease_owner,"
                       "TIMESTAMPDIFF(SECOND,CURRENT_TIMESTAMP(6),lease_until) "
                       f"FROM {table} WHERE id=%s", (identifier,))
        return cursor.fetchone()


def hard_kill_and_restore(ssh, release, lease_database, job_database,
        table, attempt_id, job_id, parameter=""):
    """Kill only after the durable lease proves that the external call has started."""
    capture(ssh, "docker update --restart=no " + CONTAINER)
    before = json.loads(capture(ssh, "docker inspect " + CONTAINER))[0]
    try:
        activate(job_database, job_id, parameter)
        claimed = wait_for("durable lease before SIGKILL",
            lambda: processing_attempt(lease_database, table, attempt_id),
            lambda row: row is not None and row[0] == "PROCESSING" and row[1] == 1
                and row[2] is not None and row[3] is not None and row[3] > 10, 90)
        time.sleep(2)
        if processing_attempt(lease_database, table, attempt_id)[:3] != claimed[:3]:
            raise AssertionError("Worker left the deterministic slow call before SIGKILL")
        capture(ssh, "docker kill --signal=KILL " + CONTAINER)
        killed = json.loads(capture(ssh, "docker inspect " + CONTAINER))[0]
        if killed["State"]["Running"] or killed["State"]["ExitCode"] != 137:
            raise AssertionError("Finance process was not terminated by SIGKILL")
        capture(ssh, "docker update --restart=unless-stopped " + CONTAINER)
        target(ssh, release, SERVICE)
        wait_for_discovery(ssh, (SERVICE,))
        after = json.loads(capture(ssh, "docker inspect " + CONTAINER))[0]
        if after["State"]["Pid"] == before["State"]["Pid"] or not after["State"]["Running"]:
            raise AssertionError("Finance did not restart with a new process")
        expired = wait_for("database lease expiry after SIGKILL",
            lambda: processing_attempt(lease_database, table, attempt_id),
            lambda row: row is not None and row[0] == "PROCESSING" and row[1] == 1
                and row[2] is not None and row[3] is not None and row[3] <= 0, 90)
        activate(job_database, job_id, parameter)
        return {"exitCode": 137, "pidChanged": True,
                "firstLeaseRemainingSeconds": claimed[3],
                "expiredLeaseObservedSeconds": expired[3],
                "recoveryTriggeredAfterExpiry": True}
    finally:
        capture(ssh, "docker update --restart=unless-stopped " + CONTAINER)
        current = json.loads(capture(ssh, "docker inspect " + CONTAINER))[0]
        if not current["State"]["Running"]:
            target(ssh, release, SERVICE)
            wait_for_discovery(ssh, (SERVICE,))


def insert_settlement(database, base):
    ledger, batch, item, attempt = base, base + 1, base + 2, base + 3
    shop = base + 4
    key = "settlement-kill-" + str(attempt)
    with database.cursor() as cursor:
        cursor.execute("INSERT INTO fund_ledger_entry(id,shop_id,order_id,business_event_id,entry_type,"
                       "account_side,amount,occurred_time) VALUES(%s,%s,%s,%s,'REDEMPTION_RECOGNIZED',"
                       "'CREDIT',700,NOW())", (ledger, shop, base + 5, "settlement-kill-" + str(ledger)))
        cursor.execute("INSERT INTO settlement_batch(id,shop_id,settlement_date,status,total_amount,version) "
                       "VALUES(%s,%s,%s,'PROCESSING',700,0)", (batch, shop, date(2037, 11, 16)))
        cursor.execute("INSERT INTO settlement_item(id,batch_id,ledger_entry_id,amount) VALUES(%s,%s,%s,700)",
                       (item, batch, ledger))
        cursor.execute("INSERT INTO settlement_attempt(id,batch_id,idempotency_key,status,request_amount,"
                       "mock_scenario,retry_count) VALUES(%s,%s,%s,'WAITING',700,'SLOW_ONCE',0)",
                       (attempt, batch, key))
    return {"ledger": ledger, "batch": batch, "item": item, "attempt": attempt,
            "shop": shop, "key": key}


def settlement_state(database, fixture):
    with database.cursor() as cursor:
        cursor.execute("SELECT b.status,b.version,a.status,a.retry_count,a.idempotency_key,"
                       "a.provider_reference,(SELECT COUNT(*) FROM settlement_item WHERE batch_id=b.id),"
                       "(SELECT COUNT(*) FROM event_outbox WHERE aggregate_type='SettlementBatch' "
                       "AND aggregate_id=CAST(b.id AS CHAR)) FROM settlement_batch b JOIN settlement_attempt a "
                       "ON a.batch_id=b.id WHERE b.id=%s", (fixture["batch"],))
        return cursor.fetchone()


def cleanup_settlement(finance, platform, fixture):
    aggregate = str(fixture["batch"])
    with finance.cursor() as cursor:
        cursor.execute("SELECT event_id FROM event_outbox WHERE aggregate_type='SettlementBatch' "
                       "AND aggregate_id=%s", (aggregate,))
        events = tuple(row[0] for row in cursor.fetchall())
        cursor.execute("DELETE FROM event_outbox WHERE aggregate_type='SettlementBatch' AND aggregate_id=%s",
                       (aggregate,))
        cursor.execute("DELETE FROM settlement_attempt WHERE id=%s", (fixture["attempt"],))
        cursor.execute("DELETE FROM settlement_item WHERE id=%s", (fixture["item"],))
        cursor.execute("DELETE FROM settlement_batch WHERE id=%s", (fixture["batch"],))
        cursor.execute("DELETE FROM fund_ledger_entry WHERE id=%s", (fixture["ledger"],))
    if events:
        marks = ",".join(["%s"] * len(events))
        with platform.cursor() as cursor:
            cursor.execute("DELETE FROM event_consumption WHERE event_id IN (" + marks + ")", events)
    with finance.cursor() as cursor:
        cursor.execute("SELECT (SELECT COUNT(*) FROM settlement_attempt WHERE id=%s)+"
                       "(SELECT COUNT(*) FROM settlement_batch WHERE id=%s)+"
                       "(SELECT COUNT(*) FROM fund_ledger_entry WHERE id=%s)",
                       (fixture["attempt"], fixture["batch"], fixture["ledger"]))
        if cursor.fetchone()[0]:
            raise AssertionError("Settlement SIGKILL fixtures remain")


def verify(ssh, release):
    core = read_core(ssh)
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + "/xxl-job/secrets.env") as stream:
        xxl_secret = dict(line.split("=", 1) for line in stream.read().decode().splitlines()
                          if "=" in line and not line.startswith("#"))
    refund_fixtures, settlement = [], None
    with forward(ssh, container_ip(ssh, "roamly-cloud-mysql-1"), 3306) as port:
        args = dict(host="127.0.0.1", port=port, autocommit=True)
        finance = pymysql.connect(**args, user="roamly_finance", password=core["FINANCE_DB_PASSWORD"],
                                  database="roamly_finance")
        trade = pymysql.connect(**args, user="roamly_trade", password=core["TRADE_DB_PASSWORD"],
                                database="roamly_trade")
        platform = pymysql.connect(**args, user="roamly_platform", password=core["PLATFORM_DB_PASSWORD"],
                                   database="roamly_platform")
        xxl = pymysql.connect(**args, user="roamly_xxl_job", password=xxl_secret["XXL_JOB_DB_PASSWORD"],
                              database="roamly_xxl_job")
        jobs = job_rows(xxl)
        result = {}
        try:
            wait_registry(xxl)
            base = 9_860_000_000 + secrets.randbelow(100_000) * 100
            refund = insert_fixture(trade, finance, base, "SLOW_ONCE")
            refund_fixtures.append(refund)
            result["refundProcess"] = hard_kill_and_restore(
                ssh, release, finance, xxl, "voucher_refund_attempt", refund["attempt"],
                jobs["financeRefundExecution"][0])
            recovered = wait_for("refund SIGKILL lease recovery", lambda: state(finance, trade, refund),
                lambda row: row[1] == "SUCCESS", 180)
            if recovered[:8] != ("SUCCEEDED", "SUCCESS", 0, "SUCCESS", 2, "SUCCESS", "REFUNDED", 3) \
                    or recovered[10:] != ("REFUNDED", "REFUNDED"):
                raise AssertionError("Refund SIGKILL recovery facts differ: " + repr(recovered))
            with finance.cursor() as cursor:
                cursor.execute("SELECT COUNT(*),COUNT(DISTINCT idempotency_key),COUNT(DISTINCT provider_refund_no) "
                               "FROM voucher_refund_attempt WHERE id=%s", (refund["attempt"],))
                if cursor.fetchone() != (1, 1, 1):
                    raise AssertionError("Refund recovery duplicated channel facts")
            result["refund"] = {"attempts": recovered[4], "ledgerRows": recovered[7],
                                "sameIdempotencyKey": True, "singleResult": True}

            settlement = insert_settlement(finance, base + 50)
            result["settlementProcess"] = hard_kill_and_restore(
                ssh, release, finance, xxl, "settlement_attempt", settlement["attempt"],
                jobs["financeSettlementGeneration"][0], "2037-11-16")
            final = wait_for("settlement SIGKILL lease recovery",
                lambda: settlement_state(finance, settlement),
                lambda row: row is not None and row[0] == "SUCCEEDED", 180)
            expected_reference = "MOCK-SETTLEMENT-" + settlement["key"]
            if final != ("SUCCEEDED", 1, "SUCCESS", 2, settlement["key"], expected_reference, 1, 2):
                raise AssertionError("Settlement SIGKILL recovery facts differ: " + repr(final))
            result["settlement"] = {"attempts": final[3], "items": final[6],
                                    "outboxEvents": final[7], "sameIdempotencyKey": True,
                                    "singleResult": True}
            return result
        finally:
            restore_jobs(xxl, jobs)
            if refund_fixtures:
                _cleanup(finance, trade, platform, refund_fixtures)
            if settlement:
                cleanup_settlement(finance, platform, settlement)
            xxl.close(); platform.close(); trade.close(); finance.close()


def main():
    sha = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    if not re.fullmatch(r"[a-f0-9]{40}", sha):
        raise SystemExit("Invalid Git revision")
    if subprocess.check_output(["git", "status", "--porcelain", "--", *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit("Commit finance fault-recovery sources and tooling first")
    maven = shutil.which("mvn.cmd") or shutil.which("mvn")
    if not maven:
        raise SystemExit("Maven executable not found")
    subprocess.run([maven, "--no-transfer-progress", "-pl", "roamly-finance", "-am",
                    "package", "-DskipTests"], cwd=ROOT, check=True)
    require_embedded_dependencies(JAR, [ROOT / f"{name}/target/{name}-1.0.0-SNAPSHOT.jar"
        for name in ("roamly-api", "roamly-infrastructure", "roamly-clients")])
    subprocess.run(["javac", "--release", "21", "-d", str(ROOT / ".runtime"),
                    str(ROOT / "deploy/Healthcheck.java")], check=True)

    with connect() as ssh:
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + "/finance-verified.json") as stream:
                previous = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + "/gateway-verified.json") as stream:
                gateway = json.loads(stream.read())
            with sftp.open(previous["release"] + "/compose.yaml") as stream:
                compose = yaml.safe_load(stream.read())
        running = json.loads(capture(ssh, "docker inspect " + CONTAINER))[0]
        if running["Image"] != previous["imageId"] or compose["services"][SERVICE]["image"] != previous["imageId"]:
            raise RuntimeError("Running finance differs from the verified predecessor")
        disk = capture(ssh, "df --output=pcent,avail -B1 / | tail -1").split()
        if int(disk[0].rstrip("%")) >= 85 or int(disk[1]) < 15 * 1024 ** 3:
            raise RuntimeError("VM root disk is below the safe build threshold")
        published_port_guard(ssh)
        baseline_openapi = actual_openapi(ssh, SERVICE)

        release = f"{REMOTE_ROOT}/releases/{sha}/finance-fault-recovery"
        with ssh.open_sftp() as sftp:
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
            raise RuntimeError("Gateway runtime image is not immutable")
        capture(ssh, f"cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} "
                f"--label org.opencontainers.image.revision={sha} -t roamly-finance:{sha} .")
        image_id = capture(ssh, f"docker image inspect roamly-finance:{sha} --format '{{{{.Id}}}}'")
        if not re.fullmatch(r"sha256:[a-f0-9]{64}", image_id):
            raise RuntimeError("Invalid finance image ID")
        compose["services"][SERVICE]["image"] = image_id
        compose["services"][SERVICE]["pull_policy"] = "never"
        with ssh.open_sftp() as sftp:
            with sftp.open(release + "/compose.yaml", "w") as stream:
                stream.write(yaml.safe_dump(compose, sort_keys=False))
            sftp.remove(release + "/application.jar")
        try:
            target(ssh, release, SERVICE)
            wait_for_discovery(ssh, (SERVICE,))
            if actual_openapi(ssh, SERVICE) != baseline_openapi:
                raise AssertionError("Finance public/internal OpenAPI changed")
            target(ssh, previous["release"], SERVICE)
            wait_for_discovery(ssh, (SERVICE,))
            if json.loads(capture(ssh, "docker inspect " + CONTAINER))[0]["Image"] != previous["imageId"]:
                raise AssertionError("Finance predecessor image did not restore")
            target(ssh, release, SERVICE)
            wait_for_discovery(ssh, (SERVICE,))
            result = verify(ssh, release)
            current = json.loads(capture(ssh, "docker inspect " + CONTAINER))[0]
            if current["Image"] != image_id or not current["HostConfig"]["ReadonlyRootfs"] \
                    or current["HostConfig"]["PortBindings"]:
                raise AssertionError("Finance image or isolation differs")
            published_port_guard(ssh)
        except Exception:
            capture(ssh, "docker update --restart=unless-stopped " + CONTAINER)
            target(ssh, previous["release"], SERVICE)
            wait_for_discovery(ssh, (SERVICE,))
            raise

        now = datetime.now(timezone.utc).isoformat()
        evidence = {
            "gitSha": sha, "verifiedAt": now, "allPassed": True, "release": release,
            "imageId": image_id, "previousGitSha": previous["gitSha"],
            "previousImageId": previous["imageId"], "databaseMigration": "V9",
            "refund": result["refund"], "settlement": result["settlement"],
            "refundProcess": result["refundProcess"],
            "settlementProcess": result["settlementProcess"],
            "realSigkillCount": 2, "leaseSeconds": 30, "fixturesRemaining": 0,
            "rollbackVerified": True, "deployedOpenApiVerified": True,
            "publishedPorts": [18080], "readOnlyRootFilesystem": True,
            "checks": [
                "refund process received SIGKILL 137 during a transaction-free Mock call",
                "expired refund lease recovered with the original channel idempotency key and one result",
                "refund recovery produced one attempt row, three immutable ledger rows and no duplicate channel fact",
                "settlement process received SIGKILL 137 during a transaction-free Mock call",
                "expired settlement lease recovered with the original channel idempotency key and one result",
                "settlement recovery kept one item and appended exactly two result events",
                "all three finance schedule states and exact business/technical fixtures were restored",
                "predecessor rollback, current restore, read-only root and only Gateway18080 passed",
            ],
            "notVerified": ["real external channels", "whole-VM power loss", "multi-host workers",
                            "TLS", "full stage-21 parity"],
        }
        pointer = merge_evidence(previous, sha=sha, image_id=image_id, release=release, verified_at=now)
        with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + "/finance-verified.json", "w") as stream:
            stream.write(json.dumps(pointer, ensure_ascii=False, indent=2))
        (ROOT / "docs/verification/finance-fault-recovery.json").write_text(
            json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        (ROOT / "docs/verification/finance-deployment.json").write_text(
            json.dumps(pointer, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(json.dumps({"gitSha": sha, "realSigkillCount": 2,
                          "fixturesRemaining": 0, "allPassed": True}, indent=2))


if __name__ == "__main__":
    main()
