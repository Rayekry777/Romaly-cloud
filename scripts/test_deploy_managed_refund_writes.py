"""Offline contracts for database-clock refund lease fixtures."""
import importlib.util
from pathlib import Path
import sys
import unittest
from unittest.mock import patch


PATH = Path(__file__).with_name("deploy_managed_refund_writes.py")
sys.path.insert(0, str(PATH.parent))
SPEC = importlib.util.spec_from_file_location("deploy_managed_refund_writes", PATH)
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class _LeaseDatabase:
    """Record one explicit lease-expiry transaction without a real database."""

    def __init__(self, fail_update=False):
        self.events = []
        self.fail_update = fail_update

    def begin(self):
        self.events.append("begin")

    def commit(self):
        self.events.append("commit")

    def rollback(self):
        self.events.append("rollback")

    def cursor(self):
        database = self

        class Cursor:
            def __enter__(self):
                return self

            def __exit__(self, *_):
                return False

            def execute(self, sql, parameters=None):
                database.events.append(("update", sql, parameters))
                if database.fail_update:
                    raise RuntimeError("injected lease update failure")

        return Cursor()


class ManagedRefundLeaseFixtureContractTest(unittest.TestCase):
    def _verify(self, seconds, future):
        calls = []

        def query(database, sql, parameters=None):
            calls.append((database, sql, parameters))
            return (seconds,)

        database = object()
        with patch.object(MODULE, "query_one", side_effect=query):
            MODULE.verify_fixture_lease(database, 91, future)
        self.assertEqual(1, len(calls))
        self.assertIs(database, calls[0][0])
        normalized = "".join(calls[0][1].upper().split())
        self.assertIn(
            "TIMESTAMPDIFF(SECOND,CURRENT_TIMESTAMP(6),LEASE_UNTIL)", normalized)
        self.assertEqual((91,), calls[0][2])

    def test_future_fixture_uses_database_relative_seconds_strictly_above_30(self):
        self._verify(31, True)
        for seconds in (None, 30, 0, -1):
            with self.subTest(seconds=seconds), self.assertRaises(AssertionError):
                self._verify(seconds, True)

    def test_expired_fixture_uses_database_relative_seconds_strictly_below_zero(self):
        self._verify(-1, False)
        for seconds in (None, 0, 1, 31):
            with self.subTest(seconds=seconds), self.assertRaises(AssertionError):
                self._verify(seconds, False)

    def test_expire_fixture_lease_updates_with_database_clock_then_commits(self):
        database = _LeaseDatabase()

        def query(connection, sql, parameters=None):
            connection.events.append(("read", sql, parameters))
            return (-120,)

        with patch.object(MODULE, "query_one", side_effect=query):
            MODULE.expire_fixture_lease(database, 92)

        self.assertEqual("begin", database.events[0])
        update = database.events[1]
        self.assertEqual("update", update[0])
        normalized = "".join(update[1].upper().split())
        self.assertIn(
            "LEASE_UNTIL=TIMESTAMPADD(SECOND,-120,CURRENT_TIMESTAMP(6))", normalized)
        self.assertEqual((92,), update[2])
        self.assertEqual("read", database.events[2][0])
        self.assertEqual((92,), database.events[2][2])
        self.assertEqual("commit", database.events[-1])
        self.assertNotIn("rollback", database.events)

    def test_expire_fixture_lease_rolls_back_update_failure_and_never_commits(self):
        database = _LeaseDatabase(fail_update=True)
        with patch.object(MODULE, "query_one") as query, self.assertRaisesRegex(
                RuntimeError, "injected lease update failure"):
            MODULE.expire_fixture_lease(database, 93)

        self.assertEqual("begin", database.events[0])
        self.assertEqual("update", database.events[1][0])
        self.assertEqual((93,), database.events[1][2])
        self.assertEqual("rollback", database.events[-1])
        self.assertNotIn("commit", database.events)
        query.assert_not_called()

    def test_valid_lease_insert_is_generated_by_mysql_without_python_datetime(self):
        module_source = PATH.read_text(encoding="utf-8")
        statement = next(line for line in module_source.splitlines()
                         if "INSERT INTO voucher_refund_attempt" in line)
        normalized = "".join(statement.upper().split())
        self.assertIn(
            "TIMESTAMPADD(SECOND,600,CURRENT_TIMESTAMP(6))", normalized)
        self.assertEqual(3, statement.count("%s"))

        for forbidden in (
                "BUSINESS_TIMEZONE", "business_now", "timedelta",
                "mirrorLocalDateTime"):
            with self.subTest(forbidden=forbidden):
                self.assertNotIn(forbidden, module_source)


if __name__ == "__main__":
    unittest.main()
