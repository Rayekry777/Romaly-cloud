import copy
import importlib.util
from pathlib import Path
import sys
import unittest
from unittest.mock import MagicMock, patch


ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))
SPEC = importlib.util.spec_from_file_location(
    "deploy_discovery_shop_events", ROOT / "scripts/deploy_discovery_shop_events.py")
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class DiscoveryShopDeploymentContractTest(unittest.TestCase):
    def test_rejects_destructive_remote_commands(self):
        for command in ("docker compose down", "docker compose down -v",
                        "docker volume prune", "docker system prune",
                        "rm -rf /home/ub001/roamly-cloud", "docker image prune"):
            with self.subTest(command=command), self.assertRaises(ValueError):
                MODULE.guard_remote_command(command)

    def test_target_confirmation_is_exact(self):
        with patch.object(MODULE, "HOST", "192.168.126.129"):
            self.assertEqual("192.168.126.129",
                MODULE.parse_args(["--confirm-target", "192.168.126.129"]).confirm_target)
            with self.assertRaises(SystemExit):
                MODULE.parse_args(["--confirm-target", "192.168.126.130"])

    def test_evidence_never_starts_as_verified(self):
        value = MODULE.evidence_skeleton("a" * 40, "/safe/release", {
            "merchant": "/old/merchant", "discovery": "/old/discovery"})
        self.assertFalse(value["allPassed"])
        self.assertFalse(any(value["transport"].values()))
        self.assertFalse(any(value["versioning"].values()))
        self.assertFalse(value["rollback"]["volumesRemoved"])
        self.assertFalse(value["rollback"]["databaseDowngraded"])
        self.assertEqual("roamly-discovery-dead-letter", value["acl"]["deadLetterProducer"])
        self.assertFalse(value["acl"]["deadLetterPublishOnly"])
        self.assertFalse(value["acl"]["deadLetterReadDenied"])
        self.assertIn("custom dead-letter replay", value["notVerified"])

    def test_compose_merge_preserves_existing_message_capabilities(self):
        compose = {"name": "roamly-cloud", "services": {
            "merchant": {"image": "old-m", "pull_policy": "never", "read_only": True,
                         "env_file": ["core.env", "merchant-realtime.env"], "environment": {}},
            "discovery": {"image": "old-d", "pull_policy": "never", "read_only": True,
                          "env_file": ["core.env", "product-consumer.env"],
                          "environment": {"RAY_DISCOVERY_EVENTS_ENABLED": "true"}},
        }}
        value = MODULE.configure_compose(copy.deepcopy(compose),
            {"merchant": "sha256:" + "1" * 64, "discovery": "sha256:" + "2" * 64},
            "shop-producer.env", "shop-consumer.env", "discovery-dead-letter.env")
        self.assertIn("merchant-realtime.env", value["services"]["merchant"]["env_file"])
        self.assertIn("product-consumer.env", value["services"]["discovery"]["env_file"])
        self.assertIn("shop-producer.env", value["services"]["merchant"]["env_file"])
        self.assertIn("shop-consumer.env", value["services"]["discovery"]["env_file"])
        self.assertIn("discovery-dead-letter.env",
                      value["services"]["discovery"]["env_file"])
        self.assertEqual("true", value["services"]["discovery"]["environment"]
                         ["RAY_DISCOVERY_SHOP_EVENTS_ENABLED"])
        self.assertEqual("true", value["services"]["merchant"]["environment"]
                         ["RAY_MERCHANT_DISCOVERY_EVENTS_ENABLED"])

    def test_verified_release_merge_uses_each_service_own_manifest(self):
        merchant = {"name": "roamly-cloud", "networks": {"default": {}}, "services": {
            "merchant": {"image": "verified-merchant", "env_file": ["merchant.env"]},
            "gateway": {"image": "gateway"},
        }}
        discovery = {"name": "roamly-cloud", "networks": {"default": {}}, "services": {
            "discovery": {"image": "verified-discovery", "env_file": ["discovery.env"]},
            "gateway": {"image": "older-gateway"},
        }}
        value = MODULE.merge_verified_compose(copy.deepcopy(merchant), discovery)
        self.assertEqual("verified-merchant", value["services"]["merchant"]["image"])
        self.assertEqual("verified-discovery", value["services"]["discovery"]["image"])
        self.assertEqual("gateway", value["services"]["gateway"]["image"])

    def test_verified_release_merge_rejects_network_mismatch(self):
        merchant = {"name": "roamly-cloud", "networks": {"default": {}},
                    "services": {"merchant": {}}}
        discovery = {"name": "roamly-cloud", "networks": {"other": {}},
                     "services": {"discovery": {}}}
        with self.assertRaises(RuntimeError):
            MODULE.merge_verified_compose(merchant, discovery)

    def test_compose_rejects_host_ports_and_writable_roots(self):
        base = {"name": "roamly-cloud", "services": {
            "merchant": {"read_only": True, "env_file": []},
            "discovery": {"read_only": True, "env_file": []},
        }}
        with self.assertRaises(RuntimeError):
            value = copy.deepcopy(base); value["services"]["merchant"]["ports"] = ["8080:8080"]
            MODULE.configure_compose(value, {"merchant": "m", "discovery": "d"},
                                     "p", "c", "dlq")
        with self.assertRaises(RuntimeError):
            value = copy.deepcopy(base); value["services"]["discovery"]["read_only"] = False
            MODULE.configure_compose(value, {"merchant": "m", "discovery": "d"},
                                     "p", "c", "dlq")

    def test_source_contains_forward_only_and_double_rollback_guards(self):
        source = (ROOT / "scripts/deploy_discovery_shop_events.py").read_text(encoding="utf-8")
        self.assertIn('SERVICES = ("merchant", "discovery")', source)
        self.assertIn('target(ssh, previous[name], name)', source)
        self.assertIn('"databaseDowngraded": False', source)
        self.assertIn('"volumesRemoved": False', source)
        self.assertIn('shared.finance_runtime_guard', source)
        self.assertIn('product_pointer', source)
        self.assertNotIn('docker compose down', source)
        self.assertNotIn('docker volume rm', source)

    def test_runtime_gate_has_reachable_success_only_after_business_cleanup(self):
        source = (ROOT / "scripts/deploy_discovery_shop_events.py").read_text(encoding="utf-8")
        self.assertNotIn("Business scenario gate not yet attached to exact cleanup", source)
        self.assertIn('cleanup != {"ownedRowsRemaining": 0, "outboxRowsRemaining": 0}', source)
        self.assertIn('evidence["allPassed"] = True', source)
        self.assertIn("verify_business_flows", source)
        self.assertIn("restore_previous", source)

    def test_xxl_job_and_runtime_environment_contracts_are_explicit(self):
        source = (ROOT / "scripts/deploy_discovery_shop_events.py").read_text(encoding="utf-8")
        self.assertIn('JOB_HANDLER = "merchantDiscoveryDelivery"', source)
        self.assertIn('JOB_SCHEDULE = "0/5 * * * * ? *"', source)
        self.assertIn("'FIRST'", source)
        self.assertIn("'SERIAL_EXECUTION'", source)
        self.assertIn("executor_timeout", source)
        self.assertIn("executor_fail_retry_count", source)
        self.assertIn("RAY_MERCHANT_DISCOVERY_ROCKETMQ_ACCESS_KEY", source)
        self.assertIn("RAY_DISCOVERY_SHOP_ROCKETMQ_ACCESS_KEY", source)
        self.assertIn("RAY_MERCHANT_DISCOVERY_EVENTS_ENABLED", source)
        self.assertIn("RAY_DISCOVERY_SHOP_EVENTS_ENABLED", source)
        self.assertIn("RAY_DISCOVERY_DEAD_LETTER_ROCKETMQ_ACCESS_KEY", source)
        self.assertIn('DEAD_LETTER_PRODUCER = "roamly-discovery-dead-letter"', source)
        self.assertIn('"Topic:"+D,"Pub"', source)

    def test_disposable_empty_migration_is_exact_and_cleaned(self):
        source = (ROOT / "scripts/deploy_discovery_shop_events.py").read_text(encoding="utf-8")
        for text in ("verify_empty_merchant_migration", "roamly_merchant_check_",
                     "merchant_check_", "range(1, 6)", "disposable_tables != formal_tables",
                     'freshV1ToV5=True', "DROP DATABASE", "DROP USER", "docker rm"):
            self.assertIn(text, source)
        self.assertIn('evidence["notVerified"].remove("fresh empty Merchant V1 through V5 migration")', source)

    def test_disposable_history_waits_while_flyway_table_does_not_exist(self):
        root = MagicMock()
        cursor = root.cursor.return_value.__enter__.return_value
        cursor.execute.side_effect = MODULE.pymysql.err.ProgrammingError(
            1146, "history table does not exist yet")

        self.assertEqual((), MODULE.disposable_flyway_history(root, "safe_database"))

    def test_disposable_history_does_not_hide_other_database_errors(self):
        root = MagicMock()
        cursor = root.cursor.return_value.__enter__.return_value
        cursor.execute.side_effect = MODULE.pymysql.err.ProgrammingError(1044, "denied")

        with self.assertRaises(MODULE.pymysql.err.ProgrammingError):
            MODULE.disposable_flyway_history(root, "safe_database")

    def test_runtime_scenarios_cover_business_outages_and_exact_cleanup(self):
        source = (ROOT / "scripts/deploy_discovery_shop_events.py").read_text(encoding="utf-8")
        for text in ("/approval", "/suspension", "/activation", "/reviews",
                     "docker stop roamly-cloud-discovery-1",
                     "docker stop roamly-cloud-rocketmq-broker-1",
                     "cleanup_business_flows", "wait_event", "wait_projection",
                     "delivery_state", "verify_full_snapshot",
                     '"/v1/auth/session"', '"/v1/admin/auth/logout"'):
            self.assertIn(text, source)
        self.assertIn('username = "disc-review-" + nonce', source)
        self.assertLessEqual(len("disc-review-" + "f" * 16), 32)
        self.assertIn("ORDER BY aggregate_version DESC,created_at DESC,event_id DESC", source)
        self.assertNotIn("ORDER BY id DESC", source)

    def test_runtime_scenarios_cover_duplicate_ordering_and_effect_rollback(self):
        source = (ROOT / "scripts/deploy_discovery_shop_events.py").read_text(encoding="utf-8")
        for text in ("insert_synthetic_shop_event", "duplicate shop event confirmation",
                     "Old shop version/time event overwrote projection",
                     "same-version newer shop event",
                     "Shop Inbox/effect transaction did not roll back together",
                     "Shop poison replay guard allowed a projection effect"):
            self.assertIn(text, source)
        self.assertIn('"失" * 129', source)
        self.assertIn('duplicateEventIdDeduplicated=flow["duplicateEventIdDeduplicated"]', source)
        self.assertIn('evidence["notVerified"].remove(item)', source)

    def test_one_returns_the_complete_row_for_multi_column_assertions(self):
        database = MagicMock()
        cursor = database.cursor.return_value.__enter__.return_value
        cursor.fetchone.return_value = ("门店", 7, "occurred", "projected")

        value = MODULE.one(database, "SELECT * FROM projection WHERE shop_id=%s", (42,))

        self.assertEqual(("门店", 7, "occurred", "projected"), value)
        cursor.execute.assert_called_once_with(
            "SELECT * FROM projection WHERE shop_id=%s", (42,))


if __name__ == "__main__":
    unittest.main()
