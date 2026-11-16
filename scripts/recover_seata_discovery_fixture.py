"""Audit or recover one calibrated failed Discovery verification transaction.

The default mode is read-only.  Repair is allowed only when every coordinator,
undo-log and business-row invariant proves that an invocation-owned Discovery
fixture was already removed and only its failed Seata metadata remains.
"""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys

import pymysql

from remote import HOST, connect
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
EVIDENCE = ROOT / "docs/verification/seata-failed-transaction-recovery.json"
CONFIRMATION = "discovery-fixture-rollback-failed"
EXPECTED_LOCK_TABLES = {"command_deduplication", "event_outbox", "voucher_product"}
SERVICE_DATABASES = (
    "roamly_identity", "roamly_merchant", "roamly_platform", "roamly_content",
    "roamly_product", "roamly_trade", "roamly_finance", "roamly_support",
    "roamly_discovery",
)


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--confirm-target", required=True)
    parser.add_argument("--confirm-repair")
    options = parser.parse_args(argv)
    if options.confirm_target != HOST:
        parser.error("--confirm-target must be the authorized test VM")
    if options.confirm_repair not in {None, CONFIRMATION}:
        parser.error("--confirm-repair value is invalid")
    return options


def parse_env(path):
    return dict(line.split("=", 1) for line in path.read_text(encoding="utf-8").splitlines()
                if "=" in line and not line.startswith("#"))


def unwrap(value):
    if isinstance(value, list) and len(value) == 2 \
            and isinstance(value[0], str) and value[0].startswith("java."):
        return value[1]
    return value


def image_fields(image):
    rows = image.get("rows", [None, []])[1]
    if len(rows) != 1:
        raise RuntimeError("Expected exactly one undo image row")
    fields = rows[0].get("fields", [None, []])[1]
    return {field["name"]: unwrap(field.get("value")) for field in fields}


def fetch_all(cursor, sql, args=()):
    cursor.execute(sql, args)
    return cursor.fetchall()


def audit(cursor):
    globals_ = fetch_all(cursor, """SELECT xid,status,application_id,
        transaction_service_group,transaction_name,timeout,
        TIMESTAMPDIFF(SECOND,gmt_modified,NOW())
        FROM roamly_seata.global_table WHERE status=12 FOR UPDATE""")
    if len(globals_) != 1:
        raise RuntimeError("Expected exactly one failed global transaction")
    xid, status, application, group, name, timeout_ms, stale_seconds = globals_[0]
    if (status, application, group, name, timeout_ms) != (
            12, "roamly-trade", "roamly_trade_tx_group",
            "roamly-create-voucher-order", 10000):
        raise RuntimeError("Failed global transaction does not match the calibrated scope")
    if stale_seconds is None or stale_seconds < 300:
        raise RuntimeError("Failed transaction is not old enough for manual calibration")

    branches = fetch_all(cursor, """SELECT branch_id,branch_type,status,resource_id
        FROM roamly_seata.branch_table WHERE xid=%s FOR UPDATE""", (xid,))
    if len(branches) != 1:
        raise RuntimeError("Expected exactly one failed Product branch")
    branch_id, branch_type, branch_status, resource_id = branches[0]
    if branch_type != "AT" or branch_status != 1 \
            or not re.search(r"/roamly_product(?:\?|$)", resource_id or ""):
        raise RuntimeError("Failed branch does not match the Product AT scope")

    locks = fetch_all(cursor, """SELECT table_name,pk FROM roamly_seata.lock_table
        WHERE xid=%s FOR UPDATE""", (xid,))
    if len(locks) != 3 or {row[0] for row in locks} != EXPECTED_LOCK_TABLES:
        raise RuntimeError("Failed branch lock set differs from the expected fixture")
    lock_pk = {table: pk for table, pk in locks}

    cursor.execute("""SELECT rollback_info,context,log_status FROM roamly_product.undo_log
        WHERE xid=%s AND branch_id=%s FOR UPDATE""", (xid, branch_id))
    undo_row = cursor.fetchone()
    if undo_row is None:
        raise RuntimeError("Expected Product undo log is missing")
    rollback_info, context, log_status = undo_row
    if context != "serializer=jackson&compressorType=NONE&map=67108864" or log_status != 0:
        raise RuntimeError("Product undo log format or state is unexpected")
    raw_undo = bytes(rollback_info)
    payload = json.loads(raw_undo.decode("utf-8"))
    if payload.get("xid") != xid or payload.get("branchId") != branch_id:
        raise RuntimeError("Undo log identity differs from the coordinator branch")
    sql_logs = payload.get("sqlUndoLogs", [None, []])[1]
    signature = [(item.get("sqlType"), item.get("tableName")) for item in sql_logs]
    if signature != [("INSERT", "command_deduplication"),
                     ("UPDATE", "voucher_product"),
                     ("INSERT", "event_outbox"),
                     ("UPDATE", "command_deduplication")]:
        raise RuntimeError("Undo log operations differ from the expected reserve command")
    images = {item["tableName"]: image_fields(item["afterImage"]) for item in sql_logs}
    product_id = int(images["voucher_product"]["id"][1]
        if isinstance(images["voucher_product"]["id"], list)
        else images["voucher_product"]["id"])
    event_id = images["event_outbox"]["event_id"]
    command = images["command_deduplication"]
    command_pk = "_".join((command["command_type"], command["idempotency_key"],
                            command["caller_service"]))
    if str(product_id) != lock_pk["voucher_product"] \
            or event_id != lock_pk["event_outbox"] \
            or command_pk != lock_pk["command_deduplication"]:
        raise RuntimeError("Undo images do not match the held global locks")
    if command["caller_service"] != "roamly-trade" \
            or command["command_type"] != "PRODUCT_STOCK_RESERVE" \
            or not re.fullmatch(r"order-reserve:[a-f0-9]{64}", command["idempotency_key"]):
        raise RuntimeError("Undo command is not a bounded Trade stock reservation")

    cursor.execute("SELECT COUNT(*) FROM roamly_product.voucher_product WHERE id=%s",
                   (product_id,))
    product_rows = cursor.fetchone()[0]
    cursor.execute("SELECT COUNT(*) FROM roamly_product.event_outbox WHERE event_id=%s",
                   (event_id,))
    outbox_rows = cursor.fetchone()[0]
    cursor.execute("""SELECT COUNT(*) FROM roamly_product.command_deduplication
        WHERE caller_service=%s AND command_type=%s AND idempotency_key=%s""",
        (command["caller_service"], command["command_type"], command["idempotency_key"]))
    command_rows = cursor.fetchone()[0]
    cursor.execute("SELECT COUNT(*) FROM roamly_trade.voucher_order WHERE product_id=%s",
                   (product_id,))
    order_rows = cursor.fetchone()[0]
    cursor.execute("""SELECT COUNT(*) FROM roamly_discovery.product_discovery_projection
        WHERE product_id=%s""", (product_id,))
    projection_rows = cursor.fetchone()[0]
    if any((product_rows, outbox_rows, command_rows, order_rows, projection_rows)):
        raise RuntimeError("Fixture business facts still exist; automatic repair is forbidden")

    undo_counts = {}
    for database in SERVICE_DATABASES:
        cursor.execute("SELECT COUNT(*) FROM information_schema.tables "
                       "WHERE table_schema=%s AND table_name='undo_log'", (database,))
        if cursor.fetchone()[0]:
            cursor.execute(f"SELECT COUNT(*) FROM `{database}`.undo_log WHERE xid=%s", (xid,))
            undo_counts[database] = cursor.fetchone()[0]
    if undo_counts.get("roamly_product") != 1 \
            or sum(undo_counts.values()) != 1:
        raise RuntimeError("Unexpected cross-service undo rows remain")

    return {
        "xid": xid,
        "branchId": branch_id,
        "xidSha256": hashlib.sha256(xid.encode()).hexdigest(),
        "undoSha256": hashlib.sha256(raw_undo).hexdigest(),
        "staleSeconds": stale_seconds,
        "businessRowsRemaining": 0,
        "globalRows": 1,
        "branchRows": 1,
        "lockRows": 3,
        "undoRows": 1,
    }


def repair(cursor, finding):
    xid, branch_id = finding["xid"], finding["branchId"]
    cursor.execute("DELETE FROM roamly_product.undo_log WHERE xid=%s AND branch_id=%s",
                   (xid, branch_id))
    if cursor.rowcount != 1:
        raise RuntimeError("Product undo cleanup count changed")
    cursor.execute("DELETE FROM roamly_seata.lock_table WHERE xid=%s", (xid,))
    if cursor.rowcount != 3:
        raise RuntimeError("Seata lock cleanup count changed")
    cursor.execute("DELETE FROM roamly_seata.branch_table WHERE xid=%s", (xid,))
    if cursor.rowcount != 1:
        raise RuntimeError("Seata branch cleanup count changed")
    cursor.execute("DELETE FROM roamly_seata.global_table WHERE xid=%s AND status=12", (xid,))
    if cursor.rowcount != 1:
        raise RuntimeError("Seata global cleanup count changed")


def verify_empty(cursor, finding):
    xid = finding["xid"]
    checks = {}
    for table in ("global_table", "branch_table", "lock_table"):
        cursor.execute(f"SELECT COUNT(*) FROM roamly_seata.`{table}` WHERE xid=%s", (xid,))
        checks[table] = cursor.fetchone()[0]
    cursor.execute("SELECT COUNT(*) FROM roamly_product.undo_log WHERE xid=%s", (xid,))
    checks["undo_log"] = cursor.fetchone()[0]
    if any(checks.values()):
        raise RuntimeError("Failed transaction metadata remains after repair")
    return checks


def main(argv=None):
    options = parse_args(argv)
    core = parse_env(ROOT / ".runtime/cloud.env")
    git_sha = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT,
                                      text=True).strip()
    with connect() as ssh:
        with forward(ssh, container_ip(ssh, "roamly-cloud-mysql-1"), 3306) as port:
            with pymysql.connect(host="127.0.0.1", port=port, user="root",
                                 password=core["MYSQL_ROOT_PASSWORD"],
                                 charset="utf8mb4", autocommit=False) as database:
                with database.cursor() as cursor:
                    finding = audit(cursor)
                    if options.confirm_repair is None:
                        database.rollback()
                        print(json.dumps({"repairRequired": True,
                            "calibrated": True,
                            "businessRowsRemaining": finding["businessRowsRemaining"],
                            "coordinatorRows": 5}, indent=2))
                        return
                    repair(cursor, finding)
                    database.commit()
                    empty = verify_empty(cursor, finding)
    evidence = {
        "schemaVersion": 1,
        "gitSha": git_sha,
        "verifiedAt": datetime.now(timezone.utc).isoformat(),
        "scope": "SEATA_FAILED_DISCOVERY_FIXTURE_RECOVERY",
        "statusBefore": "RollbackFailed",
        "manualCalibrationRequired": True,
        "businessRowsRemainingBefore": 0,
        "removed": {"globalRows": 1, "branchRows": 1, "lockRows": 3,
                    "undoRows": 1},
        "remaining": empty,
        "xidSha256": finding["xidSha256"],
        "undoSha256": finding["undoSha256"],
        "atomicDatabaseTransaction": True,
        "dataVolumesRemoved": False,
        "credentialsExposed": False,
    }
    EVIDENCE.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n",
                        encoding="utf-8")
    print(json.dumps({"repaired": True, "remainingCoordinatorRows": 0,
                      "businessRowsRemovedByRepair": 0}, indent=2))


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        print(type(error).__name__ + ": recovery gate failed", file=sys.stderr)
        raise
