"""Offline safety and evidence-contract tests for the Discovery DLQ verifier."""
from pathlib import Path
import unittest

import verify_discovery_dead_letter as verifier


ROOT = Path(__file__).resolve().parents[1]
SOURCE = (ROOT / "scripts/verify_discovery_dead_letter.py").read_text(encoding="utf-8")


class DiscoveryDeadLetterVerifierTest(unittest.TestCase):
    def test_target_confirmation_is_exact(self):
        with self.assertRaises(SystemExit):
            verifier.parse_args(["--confirm-target", "192.168.126.200"])
        self.assertEqual("192.168.126.129",
                         verifier.parse_args(["--confirm-target", "192.168.126.129"]).confirm_target)

    def test_destructive_remote_operations_are_absent(self):
        lowered = SOURCE.lower()
        for forbidden in ("down -v", "volume prune", "system prune", "rm -rf", "docker rm"):
            self.assertNotIn(forbidden, lowered)

    def test_probe_modes_and_least_privilege_credentials_are_fixed(self):
        self.assertEqual({
            "send-discovery-shop-poison",
            "seed-discovery-shop-dead-letter",
            "validate-discovery-dead-letter",
            "replay-discovery-dead-letter",
        }, verifier.PROBE_MODES)
        self.assertTrue(verifier.REPLAYER_CREDENTIALS.endswith("/dead-letter-replayer.json"))
        self.assertTrue(verifier.DISCOVERY_DEAD_LETTER_SECRET.endswith(
            "/roamly-discovery-dead-letter.secret"))
        self.assertIn("noDatabaseCredentialsInReplayer", SOURCE)

    def test_cleanup_is_exact_and_keeps_the_inbox_guard(self):
        self.assertIn("DELETE FROM shop_discovery_projection WHERE shop_id IN (%s,%s)", SOURCE)
        self.assertNotIn("DELETE FROM event_consumption", SOURCE)
        self.assertIn('"validInboxReplayGuardRetained": True', SOURCE)
        self.assertIn('"brokerMessagesRetainedByPolicy": True', SOURCE)

    def test_evidence_does_not_claim_unverified_resilience(self):
        for pending in ("power failure", "multi-executor", "multi-broker", "TLS",
                        "stage 21 full monolith parity"):
            self.assertIn(pending, SOURCE)
        self.assertIn('"poisonReplayAttempted": False', SOURCE)
        self.assertIn('"credentialsExposed": False', SOURCE)

    def test_application_runtime_is_not_updated(self):
        self.assertNotIn("docker compose up", SOURCE)
        self.assertNotIn("target(ssh", SOURCE)
        self.assertIn("application_snapshot(ssh) != before_containers", SOURCE)
        self.assertIn("Discovery runtime state changed", SOURCE)


if __name__ == "__main__":
    unittest.main()
