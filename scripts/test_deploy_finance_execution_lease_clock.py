"""Offline safety-contract tests for the finance execution-lease deployment gate."""
import copy
import importlib.util
import inspect
from pathlib import Path
import re
import sys
import unittest
from unittest.mock import patch


PATH = Path(__file__).with_name("deploy_finance_execution_lease_clock.py")
sys.path.insert(0, str(PATH.parent))
SPEC = importlib.util.spec_from_file_location("deploy_finance_execution_lease_clock", PATH)
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class _RecordingRoot:
    """Minimal disposable-schema recorder; it never connects to a database."""

    def __init__(self):
        self.statements = []

    def cursor(self):
        root = self

        class Cursor:
            def __enter__(self):
                return self

            def __exit__(self, *_):
                return False

            def execute(self, sql, parameters=None):
                root.statements.append((sql, parameters))

        return Cursor()


class _TransactionalRoot:
    """Record transaction order and optionally fail a selected schedule update."""

    def __init__(self, fail_update=None):
        self.events = []
        self.fail_update = fail_update
        self.update_count = 0

    def begin(self):
        self.events.append("begin")

    def commit(self):
        self.events.append("commit")

    def rollback(self):
        self.events.append("rollback")

    def cursor(self):
        root = self

        class Cursor:
            rowcount = 0

            def __enter__(self):
                return self

            def __exit__(self, *_):
                return False

            def execute(self, sql, parameters=None):
                root.update_count += 1
                root.events.append(("update", root.update_count, sql, parameters))
                if root.update_count == root.fail_update:
                    raise RuntimeError("injected schedule update failure")
                self.rowcount = 1

        return Cursor()


class FinanceExecutionLeaseDeploymentContractTest(unittest.TestCase):
    """Keep maintenance, migration and runtime-failure gates fail closed."""

    def test_quiesced_compose_is_pure_and_disables_every_external_worker(self):
        original = {
            "services": {
                "finance": {
                    "image": "sha256:old",
                    "pull_policy": "always",
                    "environment": {"PRESERVED": "value"},
                },
                "gateway": {"image": "sha256:gateway"},
            }
        }
        before = copy.deepcopy(original)

        quiet = MODULE.quiesced_compose(original, "sha256:quiet")

        self.assertEqual(before, original)
        self.assertIsNot(original, quiet)
        self.assertIsNot(original["services"]["finance"],
                         quiet["services"]["finance"])
        self.assertEqual("value", quiet["services"]["finance"]["environment"]["PRESERVED"])
        self.assertEqual("sha256:quiet", quiet["services"]["finance"]["image"])
        environment = quiet["services"]["finance"]["environment"]
        expected = {
            "XXL_JOB_ENABLED": "false",
            "RAY_ROCKETMQ_REFUND_CONSUMER_ENABLED": "false",
            "RAY_ROCKETMQ_FINANCE_PRODUCER_ENABLED": "false",
            "SEATA_ENABLED": "false",
            "SPRING_CLOUD_NACOS_DISCOVERY_ENABLED": "false",
        }
        for name, value in expected.items():
            with self.subTest(name=name):
                self.assertEqual(value, environment.get(name))

    def test_runtime_quiescence_gate_checks_every_effective_disable_flag(self):
        source = inspect.getsource(MODULE.assert_quiesced)
        for name in (
                "XXL_JOB_ENABLED", "RAY_ROCKETMQ_REFUND_CONSUMER_ENABLED",
                "RAY_ROCKETMQ_FINANCE_PRODUCER_ENABLED", "SEATA_ENABLED",
                "SPRING_CLOUD_NACOS_DISCOVERY_ENABLED"):
            with self.subTest(name=name):
                self.assertIn(name, source)

    def test_disk_preflight_accepts_below_91_percent_with_exactly_15_gib_free(self):
        free = 15 * 1024 ** 3
        with patch.object(MODULE, "capture",
                          return_value=f"100000000000 70000000000 {free} 90%"):
            result = MODULE.disk_check(object())
        self.assertEqual(90, result["usePercent"])
        self.assertEqual(free, result["availableBytes"])

    def test_disk_preflight_rejects_91_percent_or_less_than_15_gib_free(self):
        free = 15 * 1024 ** 3
        cases = (
            f"100000000000 91000000000 {free} 91%",
            f"100000000000 70000000000 {free - 1} 90%",
        )
        for output in cases:
            with self.subTest(output=output), patch.object(
                    MODULE, "capture", return_value=output), self.assertRaisesRegex(
                    RuntimeError, "below91%.*at least15GiB"):
                MODULE.disk_check(object())

    @staticmethod
    def _schedule_rows(root, sql):
        root.events.append(("select", sql))
        return (
            (11, "financeOutboxDelivery", 1, 101, 91),
            (12, "financeRefundExecution", 1, 102, 92),
            (13, "financeSettlementGeneration", 1, 103, 93),
        )

    def test_pause_jobs_locks_exact_schedules_and_commits_all_three_updates(self):
        root = _TransactionalRoot()
        with patch.object(MODULE, "rows", side_effect=lambda connection, sql:
                          self._schedule_rows(connection, sql)):
            values = MODULE.pause_jobs(root)

        self.assertEqual(3, len(values))
        self.assertEqual("begin", root.events[0])
        self.assertEqual("select", root.events[1][0])
        self.assertIn("ORDER BY id FOR UPDATE", root.events[1][1])
        updates = [event for event in root.events if isinstance(event, tuple)
                   and event[0] == "update"]
        self.assertEqual(3, len(updates))
        self.assertTrue(all("SET trigger_status=0" in event[2] for event in updates))
        self.assertEqual("commit", root.events[-1])
        self.assertNotIn("rollback", root.events)

    def test_pause_jobs_rolls_back_partial_failure_and_never_commits(self):
        root = _TransactionalRoot(fail_update=2)
        with patch.object(MODULE, "rows", side_effect=lambda connection, sql:
                          self._schedule_rows(connection, sql)), self.assertRaisesRegex(
                          RuntimeError, "injected schedule update failure"):
            MODULE.pause_jobs(root)

        self.assertEqual("begin", root.events[0])
        self.assertEqual("select", root.events[1][0])
        self.assertIn("FOR UPDATE", root.events[1][1])
        self.assertEqual(2, root.update_count)
        self.assertEqual("rollback", root.events[-1])
        self.assertNotIn("commit", root.events)

    def test_disposable_database_identity_requires_exact_ten_lowercase_hex(self):
        for suffix in ("", "abc", "a" * 9, "a" * 11, "ABCDEF0123", "01234567-g",
                       "0123456789;drop"):
            with self.subTest(suffix=suffix), self.assertRaisesRegex(
                    RuntimeError, "Unsafe disposable database identity"):
                MODULE.empty_migration(_RecordingRoot(), 3306, "classpath", "/migration", suffix)

    def test_valid_disposable_identity_is_the_only_created_and_dropped_target(self):
        root = _RecordingRoot()
        suffix = "0123456789"
        versions = tuple((str(number), 1) for number in range(1, 10))
        tables = (("flyway_schema_history",), ("voucher_refund_attempt",))

        def rows(_root, sql, parameters=None):
            if "flyway_schema_history" in sql:
                return versions
            if "table_schema=%s" in sql:
                self.assertEqual(("roamly_lease_clock_" + suffix,), parameters)
            else:
                self.assertIn("table_schema='roamly_finance'", sql)
                self.assertIsNone(parameters)
            return tables

        with patch.object(MODULE, "java_probe", return_value={"migrationsExecuted": 9}), \
                patch.object(MODULE, "rows", side_effect=rows):
            result = MODULE.empty_migration(
                root, 3306, "classpath", "/migration", suffix)

        sql = [statement for statement, _ in root.statements]
        self.assertIn("CREATE DATABASE `roamly_lease_clock_0123456789` CHARACTER SET utf8mb4", sql)
        self.assertIn("DROP DATABASE `roamly_lease_clock_0123456789`", sql)
        self.assertNotIn("roamly_finance", "\n".join(sql))
        self.assertEqual(9, result["migrationsExecuted"])

    def test_source_checks_legacy_only_as_a_never_started_network_none_artifact(self):
        source = PATH.read_text(encoding="utf-8")
        offline = inspect.getsource(MODULE.offline_legacy_contract)
        self.assertNotIn("target_retry(ssh, previous['release'], 'finance')", source)
        self.assertNotIn('target_retry(ssh, original, \'finance\')', source)
        self.assertNotIn("old_quiet", source)
        targets = re.findall(r"target_retry\(ssh,\s*([^,]+),\s*'finance'\)", source)
        self.assertTrue(targets)
        self.assertEqual({"current_quiet", "release"}, set(targets))
        self.assertIn("target_retry(ssh, current_quiet, 'finance')", source)
        self.assertIn("offline_legacy_contract(ssh, previous['imageId']", source)
        self.assertIn("docker create --name", offline)
        self.assertIn("--network none", offline)
        self.assertIn("--read-only", offline)
        self.assertIn("docker cp", offline)
        self.assertIn("docker rm ' + name", offline)
        self.assertNotIn("docker start", offline)
        self.assertIn("capture(ssh, 'docker stop ' + CONTAINER)", source)
        self.assertIn("delivery['failureRecovery'] = 'current-image-workers-disabled'", source)
        self.assertIn("delivery['failureRecovery'] = 'finance-stopped'", source)

    def test_generated_java_uses_packaged_repositories_services_and_transaction_template(self):
        source = MODULE.PROBE_SOURCE
        required = (
            "new FinanceRefundRepository(jdbc)",
            "new FinanceSettlementCommandRepository(jdbc)",
            "new FinanceRefundExecutionLeaseService(refund,clock,seconds)",
            "new FinanceSettlementExecutionLeaseService(settle,clock,seconds)",
            "new TransactionTemplate(new DataSourceTransactionManager(ds))",
            "tx.execute(state ->",
        )
        for marker in required:
            with self.subTest(marker=marker):
                self.assertIn(marker, source)
        self.assertNotRegex(source.upper(), r"UPDATE\s+VOUCHER_REFUND_ATTEMPT")
        self.assertNotRegex(source.upper(), r"UPDATE\s+SETTLEMENT_ATTEMPT")
        self.assertNotIn("lease_until=TIMESTAMPADD", source)

    @staticmethod
    def _states():
        states = {
            "finance": {"running": True, "health": "healthy", "imageId": "sha256:current",
                        "readOnlyRoot": True, "ports": {}},
            "gateway": {"running": True, "health": "healthy", "imageId": "sha256:gateway",
                        "readOnlyRoot": True,
                        "ports": {"8080/tcp": [{"HostPort": "18080"}]}},
            "rocketmq-broker": {"running": True, "health": "healthy",
                                "imageId": "sha256:broker", "readOnlyRoot": True,
                                "ports": {}},
        }
        for index in range(20):
            states[f"component-{index}"] = {
                "running": True, "health": "healthy", "imageId": f"sha256:{index}",
                "readOnlyRoot": True, "ports": {},
            }
        return states

    def _final_isolation(self, log):
        def capture(_ssh, command):
            if "docker ps -a" in command:
                return ""
            if "docker logs" in command:
                return log
            self.fail("Unexpected command: " + command)

        with patch.object(MODULE, "snapshot", return_value=self._states()), \
                patch.object(MODULE, "capture", side_effect=capture):
            return MODULE.final_isolation(object(), "sha256:current", {})

    def test_real_out_of_memory_error_is_rejected(self):
        with self.assertRaisesRegex(AssertionError, "runtime/security log check failed"):
            self._final_isolation(
                "Exception in thread worker java.lang.OutOfMemoryError: Java heap space")

    def test_jvm_on_out_of_memory_flag_is_not_misclassified_as_an_actual_error(self):
        result = self._final_isolation(
            'CommandLine flags: -XX:OnOutOfMemoryError="kill -9 %p" -XX:+HeapDumpOnOutOfMemoryError')
        self.assertEqual([18080], result["publishedPorts"])

    def test_failed_routing_stop_preserves_recovery_facts_and_skips_cleanup(self):
        primary = RuntimeError("routing isolation failed")
        delivery = {"existingEvidence": "retained"}
        fixtures = {"refund": {"expired": (1, 2)}}
        with patch.object(MODULE, "capture", side_effect=RuntimeError("stop failed")):
            permitted = MODULE.stop_after_routing_failure(object(), primary, delivery)

        self.assertFalse(permitted)
        self.assertEqual("retained", delivery["existingEvidence"])
        self.assertTrue(delivery["fixtureFactsPreservedForRoutingSafety"])
        self.assertTrue(any("Immediate maintenance stop failed: RuntimeError" in note
                            for note in getattr(primary, "__notes__", ())))

        with patch.object(MODULE, "cleanup") as cleanup:
            MODULE.cleanup_owned_if_safe(object(), fixtures, permitted, delivery)
        cleanup.assert_not_called()
        self.assertEqual("preserved-for-safe-manual-recovery",
                         delivery["fixturesRemaining"])


if __name__ == "__main__":
    unittest.main()
