"""Migrate all nine services into exact disposable empty MySQL databases."""
from __future__ import annotations

from datetime import datetime, timezone
import json
import os
from pathlib import Path
import re
import secrets
import subprocess

import pymysql

from remote import connect
from verify_database_boundaries_final import expected_tables, latest_source_version
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
OWNERS = (
    "identity", "merchant", "platform", "content", "product",
    "trade", "finance", "support", "discovery",
)
DATABASE_PATTERN = re.compile(
    r"roamly_fresh_(identity|merchant|platform|content|product|trade|finance|support|discovery)_[0-9a-f]{10}"
)
ACCOUNT_PATTERN = re.compile(
    r"roamly_f_(identity|merchant|platform|content|product|trade|finance|support|discovery)_[0-9a-f]{10}"
)


def runtime_values() -> dict[str, str]:
    """Load ignored runtime credentials without copying them to evidence."""
    return dict(
        line.split("=", 1)
        for line in (ROOT / ".runtime/cloud.env").read_text(encoding="utf-8").splitlines()
        if line and not line.startswith("#")
    )


def validate_disposable_names(database: str, account: str) -> None:
    """Reject every target outside the exact disposable namespace."""
    if DATABASE_PATTERN.fullmatch(database) is None:
        raise RuntimeError("Unsafe disposable database name")
    if ACCOUNT_PATTERN.fullmatch(account) is None:
        raise RuntimeError("Unsafe disposable account name")


def run_flyway(owner: str, database: str, account: str, password: str,
               port: int, expected_count: int) -> None:
    """Run Flyway using the disposable service account and no root credential."""
    classpath = (ROOT / "verification/boot4-probe/target/infrastructure-classpath.txt") \
        .read_text(encoding="utf-8").strip()
    arguments = ROOT / ".runtime/flyway-fresh-java.args"
    arguments.write_text(
        "-cp\n\"" + classpath.replace("\\", "/") + "\"\n\""
        + (ROOT / "scripts/VerifyFreshServiceMigrations.java").as_posix() + "\"\n\""
        + ROOT.as_posix() + "\"\n" + str(port) + "\n" + owner + "\n"
        + database + "\n" + account + "\n" + str(expected_count) + "\n",
        encoding="utf-8",
    )
    environment = dict(os.environ, FRESH_DB_PASSWORD=password)
    subprocess.run(["java", "@" + str(arguments)], env=environment, check=True)


def verify() -> dict:
    """Create, migrate, inspect and clean one isolated empty database per service."""
    ownership = json.loads((ROOT / "docs/table-ownership.json").read_text(encoding="utf-8"))
    technical = json.loads(
        (ROOT / "docs/service-technical-tables.json").read_text(encoding="utf-8"))
    values = runtime_values()
    results: dict[str, dict] = {}
    cleaned = 0

    with connect() as ssh:
        mysql_ip = container_ip(ssh, "roamly-cloud-mysql-1")
        with forward(ssh, mysql_ip, 3306) as port:
            root = pymysql.connect(
                host="127.0.0.1", port=port, user="root",
                password=values["MYSQL_ROOT_PASSWORD"], autocommit=True,
            )
            try:
                for owner in OWNERS:
                    suffix = secrets.token_hex(5)
                    database = f"roamly_fresh_{owner}_{suffix}"
                    account = f"roamly_f_{owner}_{suffix}"
                    password = secrets.token_urlsafe(32)
                    validate_disposable_names(database, account)
                    database_created = False
                    account_created = False
                    try:
                        with root.cursor() as cursor:
                            cursor.execute(
                                f"CREATE DATABASE `{database}` CHARACTER SET utf8mb4 "
                                "COLLATE utf8mb4_0900_ai_ci")
                            database_created = True
                            cursor.execute(
                                "CREATE USER %s@%s IDENTIFIED BY %s", (account, "%", password))
                            account_created = True
                            cursor.execute(
                                f"GRANT ALL PRIVILEGES ON `{database}`.* TO %s@%s",
                                (account, "%"))

                        expected = expected_tables(owner, ownership, technical)
                        run_flyway(owner, database, account, password, port, len(expected))
                        with pymysql.connect(
                            host="127.0.0.1", port=port, user=account,
                            password=password, database=database,
                        ) as isolated:
                            with isolated.cursor() as cursor:
                                cursor.execute("""
                                    SELECT table_name FROM information_schema.tables
                                    WHERE table_schema=DATABASE()
                                      AND table_name<>'flyway_schema_history'
                                """)
                                actual = {row[0] for row in cursor.fetchall()}
                                if actual != expected:
                                    raise AssertionError(f"Fresh table set differs for {owner}")
                                cursor.execute("""
                                    SELECT CONCAT('V',version),success
                                    FROM flyway_schema_history
                                    WHERE type='SQL' ORDER BY installed_rank DESC LIMIT 1
                                """)
                                latest = cursor.fetchone()
                                source = latest_source_version(owner)
                                if latest != (source, 1):
                                    raise AssertionError(
                                        f"Fresh migration version differs for {owner}: {latest}/{source}")
                                foreign = "merchant.shop" if owner == "identity" else "identity.user"
                                try:
                                    cursor.execute(f"SELECT 1 FROM roamly_{foreign} LIMIT 1")
                                except pymysql.err.OperationalError as error:
                                    if error.args[0] != 1142:
                                        raise
                                else:
                                    raise AssertionError(
                                        f"Disposable {owner} account can read a production foreign database")
                        results[owner] = {
                            "migration": source,
                            "tableCountExcludingFlyway": len(actual),
                            "crossDatabaseReadDenied": True,
                        }
                    finally:
                        with root.cursor() as cursor:
                            if database_created:
                                cursor.execute(f"DROP DATABASE `{database}`")
                            if account_created:
                                cursor.execute("DROP USER %s@%s", (account, "%"))
                        if database_created and account_created:
                            cleaned += 1
            finally:
                root.close()

    if cleaned != len(OWNERS) or set(results) != set(OWNERS):
        raise AssertionError("Not every disposable migration completed and cleaned")
    return {
        "verifiedAt": datetime.now(timezone.utc).isoformat(),
        "status": "PASSED",
        "databaseCount": len(results),
        "services": results,
        "allFreshMigrationsValidated": True,
        "allDisposableDatabasesDropped": True,
        "allDisposableAccountsDropped": True,
        "existingBusinessDatabasesModified": False,
        "credentialsExposed": False,
    }


def main() -> None:
    """Run the empty-database gate and write non-sensitive evidence."""
    evidence = verify()
    output = ROOT / "docs/verification/flyway-empty-databases.json"
    output.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("PASS: all 9 services migrated and validated from empty isolated databases; all disposable targets were removed.")


if __name__ == "__main__":
    main()
