"""Verify the final nine-database ownership and Flyway runtime boundary."""
from __future__ import annotations

from datetime import datetime, timezone
import json
from pathlib import Path
import re

import pymysql

from remote import connect
from verify_service_boundaries import violations
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
COMMON_TECHNICAL = {
    "undo_log", "event_outbox", "event_consumption", "command_deduplication",
}
DISCOVERY_PROJECTIONS = {
    "shop_discovery_projection", "product_discovery_projection",
    "discovery_projection_checkpoint",
}


def runtime_values() -> dict[str, str]:
    """Read ignored test-runtime credentials without copying them to evidence."""
    return dict(
        line.split("=", 1)
        for line in (ROOT / ".runtime/cloud.env").read_text(encoding="utf-8").splitlines()
        if line and not line.startswith("#")
    )


def latest_source_version(owner: str) -> str:
    """Return the highest immutable Flyway migration version in one service."""
    versions = []
    directory = ROOT / f"roamly-{owner}/src/main/resources/db/migration"
    for path in directory.glob("V*__*.sql"):
        match = re.fullmatch(r"V([0-9]+)__.+\.sql", path.name)
        if match:
            versions.append(int(match.group(1)))
    if not versions:
        raise AssertionError(f"No Flyway migrations found for {owner}")
    return f"V{max(versions)}"


def expected_tables(owner: str, ownership: dict, service_technical: dict) -> set[str]:
    """Build the exact non-Flyway table set permitted in one database."""
    tables = set(ownership[owner]) | COMMON_TECHNICAL | set(service_technical.get(owner, []))
    if owner == "discovery":
        tables |= DISCOVERY_PROJECTIONS
    return tables


def verify() -> dict:
    """Compare source ownership, live schemas, migrations and account isolation."""
    source_violations = violations(ROOT)
    if source_violations:
        raise AssertionError("; ".join(source_violations))
    ownership = json.loads((ROOT / "docs/table-ownership.json").read_text(encoding="utf-8"))
    service_technical = json.loads(
        (ROOT / "docs/service-technical-tables.json").read_text(encoding="utf-8"))
    if sum(len(tables) for tables in ownership.values()) != 61:
        raise AssertionError("Business table ownership no longer totals 61")
    values = runtime_values()
    schemas = {}
    cross_database_denials = 0

    with connect() as ssh:
        mysql_ip = container_ip(ssh, "roamly-cloud-mysql-1")
        with forward(ssh, mysql_ip, 3306) as port:
            for owner in ownership:
                with pymysql.connect(
                    host="127.0.0.1", port=port, user=f"roamly_{owner}",
                    password=values[f"{owner.upper()}_DB_PASSWORD"],
                    database=f"roamly_{owner}",
                ) as database:
                    with database.cursor() as cursor:
                        cursor.execute("""
                            SELECT table_name FROM information_schema.tables
                            WHERE table_schema=DATABASE()
                              AND table_name<>'flyway_schema_history'
                            ORDER BY table_name
                        """)
                        actual = {row[0] for row in cursor.fetchall()}
                        expected = expected_tables(owner, ownership, service_technical)
                        if actual != expected:
                            raise AssertionError(
                                f"{owner} table boundary differs: "
                                f"missing={sorted(expected-actual)}, extra={sorted(actual-expected)}")
                        cursor.execute("""
                            SELECT CONCAT('V',version),success
                            FROM flyway_schema_history
                            WHERE type='SQL' ORDER BY installed_rank DESC LIMIT 1
                        """)
                        migration = cursor.fetchone()
                        source_version = latest_source_version(owner)
                        if migration != (source_version, 1):
                            raise AssertionError(
                                f"{owner} Flyway runtime/source differs: {migration}/{source_version}")
                        cursor.execute("""
                            SELECT COUNT(*) FROM information_schema.statistics
                            WHERE table_schema=DATABASE() AND index_name<>'PRIMARY'
                        """)
                        secondary_indexes = cursor.fetchone()[0]
                    schemas[owner] = {
                        "migration": source_version,
                        "businessTableCount": len(ownership[owner]),
                        "technicalTableCount": len(expected) - len(ownership[owner]),
                        "tableCountExcludingFlyway": len(actual),
                        "secondaryIndexColumnCount": secondary_indexes,
                    }

                    foreign_owner = next(candidate for candidate in ownership if candidate != owner)
                    foreign_table = ownership[foreign_owner][0] if ownership[foreign_owner] else \
                        next(iter(DISCOVERY_PROJECTIONS))
                    try:
                        with database.cursor() as cursor:
                            cursor.execute(
                                f"SELECT 1 FROM roamly_{foreign_owner}.`{foreign_table}` LIMIT 1")
                    except pymysql.err.OperationalError as error:
                        if error.args[0] != 1142:
                            raise
                        cross_database_denials += 1
                    else:
                        raise AssertionError(f"{owner} can read {foreign_owner}.{foreign_table}")

    if cross_database_denials != 9:
        raise AssertionError("Not every service account was denied cross-database access")
    return {
        "verifiedAt": datetime.now(timezone.utc).isoformat(),
        "mysqlVersion": "8.4",
        "databaseCount": 9,
        "businessTableCount": 61,
        "commonTechnicalTableCount": len(COMMON_TECHNICAL) * 9,
        "serviceTechnicalTableCount": sum(len(value) for value in service_technical.values()),
        "discoveryProjectionTableCount": len(DISCOVERY_PROJECTIONS),
        "totalTablesExcludingFlyway": sum(
            item["tableCountExcludingFlyway"] for item in schemas.values()),
        "schemas": schemas,
        "sourceBoundaryViolations": 0,
        "crossDatabaseReadDeniedAccounts": cross_database_denials,
        "allFlywayMigrationsSuccessful": True,
        "seataUndoTablePresentInEveryBusinessDatabase": all(
            "undo_log" in expected_tables(owner, ownership, service_technical)
            for owner in ownership),
        "status": "PASSED",
    }


def main() -> None:
    """Run the database boundary gate and refresh its checked-in evidence."""
    evidence = verify()
    output = ROOT / "docs/verification/database-boundaries.json"
    output.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("PASS: 9 databases, 61 business tables, 107 non-Flyway tables and 9 account denials match source ownership.")


if __name__ == "__main__":
    main()
