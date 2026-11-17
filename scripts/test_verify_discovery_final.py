"""Offline safety and contract tests for the Discovery final VM verifier."""
from pathlib import Path
import sys
import unittest


ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))

import verify_discovery_final as verifier


SOURCE = (ROOT / "scripts/verify_discovery_final.py").read_text(encoding="utf-8")


class DiscoveryFinalVerifierTest(unittest.TestCase):
    class _Cursor:
        def __init__(self):
            self.call = None

        def __enter__(self):
            return self

        def __exit__(self, *_):
            return False

        def execute(self, sql, args):
            self.call = (sql, args)

    class _Database:
        def __init__(self):
            self.last = None

        def cursor(self):
            self.last = DiscoveryFinalVerifierTest._Cursor()
            return self.last

    def test_target_confirmation_is_exact(self):
        with self.assertRaises(SystemExit):
            verifier.parse_args(["--confirm-target", "192.168.126.200"])
        self.assertEqual("192.168.126.129", verifier.parse_args(
            ["--confirm-target", "192.168.126.129"]).confirm_target)

    def test_percentile_is_nearest_rank(self):
        values = list(range(1, 101))
        self.assertEqual(50, verifier.percentile_nearest_rank(values, 50))
        self.assertEqual(95, verifier.percentile_nearest_rank(values, 95))
        with self.assertRaises(ValueError):
            verifier.percentile_nearest_rank([], 95)

    def test_finished_is_never_treated_as_committed(self):
        self.assertEqual("COMMITTED", verifier.seata_terminal_outcome("Committed"))
        self.assertEqual("ROLLED_BACK", verifier.seata_terminal_outcome("Rollbacked"))
        self.assertEqual("ROLLED_BACK", verifier.seata_terminal_outcome("TimeoutRollbacked"))
        self.assertEqual("UNKNOWN", verifier.seata_terminal_outcome("Finished"))
        self.assertEqual("UNKNOWN", verifier.seata_terminal_outcome("Committing"))

    def test_trigger_builder_is_exact_and_bounded(self):
        value = verifier.trigger_sql("verify_discovery_rollback_12345678", "voucher_order",
            "NEW.idempotency_key='key-1'", "discovery rollback")
        self.assertIn("BEFORE INSERT ON `voucher_order`", value)
        with self.assertRaises(ValueError):
            verifier.trigger_sql("unsafe", "voucher_order", "1=1", "bad")
        with self.assertRaises(ValueError):
            verifier.trigger_sql("verify_discovery_rollback_12345678", "user", "1=1", "bad")

    def test_projection_fixture_binding_matches_schema(self):
        database = self._Database()
        reference = {"type": 3, "category": 1, "categoryName": "美食",
                     "typeName": "小吃", "city": "330100", "district": "330106",
                     "longitude": 120.1, "latitude": 30.2}
        verifier.insert_shop_projection(database, 1, reference, "marker", 1, 50, 4, 3)
        self.assertEqual(13, len(database.last.call[1]))
        self.assertEqual((1, "marker门店1", 3, 1, "美食", "小吃"),
                         database.last.call[1][:6])

    def test_destructive_container_and_volume_operations_are_absent(self):
        lowered = SOURCE.lower()
        for forbidden in ("down -v", "volume prune", "system prune", "rm -rf",
                          "docker compose down", "docker rm", "truncate table"):
            self.assertNotIn(forbidden, lowered)

    def test_query_and_failure_matrix_are_fixed(self):
        self.assertIn('marker + "查询"', SOURCE)
        for sort in verifier.SORTS:
            self.assertIn('"' + sort + '"', SOURCE)
        for code in ("DISTANCE_REQUIRES_COORDINATES", "INVALID_SHOP_SORT",
                     "INCOMPLETE_COORDINATES", "CITY_NOT_FOUND",
                     "INVALID_CATEGORY", "VALIDATION_FAILED"):
            self.assertIn(code, SOURCE)
        self.assertIn("query_path(reference, marker, size=101)", SOURCE)
        self.assertNotIn('query_path(reference, marker) + "&size=101"', SOURCE)
        self.assertIn("range(100)", SOURCE)
        self.assertIn('metrics["p95Ms"] >= 3000', SOURCE)

    def test_cleanup_is_exact_and_inbox_is_retained(self):
        self.assertIn("Seata still owns the Discovery fixture", SOURCE)
        self.assertIn("FROM roamly_seata.lock_table", SOURCE)
        self.assertIn("DELETE FROM product_discovery_projection WHERE product_id IN", SOURCE)
        self.assertIn("DELETE FROM shop_discovery_projection WHERE shop_id IN", SOURCE)
        self.assertNotIn("DELETE FROM event_consumption", SOURCE)
        self.assertIn('"inboxReplayGuardsRetained": True', SOURCE)

    def test_evidence_is_bounded_and_does_not_claim_production_ha(self):
        failure = verifier.safe_failure(RuntimeError("secret body"))
        self.assertEqual({"failureType": "RuntimeError"}, failure)
        self.assertNotIn("secret", str(failure))
        for pending in ("power-loss durability", "multi-broker or multi-instance HA",
                        "TLS/mTLS", "stage 21 full monolith parity"):
            self.assertIn(pending, SOURCE)
        self.assertIn('"credentialsExposed": False', SOURCE)


if __name__ == "__main__":
    unittest.main()
