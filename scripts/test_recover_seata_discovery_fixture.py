"""Offline safety tests for the calibrated Seata recovery utility."""
from pathlib import Path
import sys
import unittest


ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))

import recover_seata_discovery_fixture as recovery


SOURCE = (ROOT / "scripts/recover_seata_discovery_fixture.py").read_text(encoding="utf-8")


class SeataDiscoveryFixtureRecoveryTest(unittest.TestCase):
    def test_target_and_repair_confirmation_are_exact(self):
        with self.assertRaises(SystemExit):
            recovery.parse_args(["--confirm-target", "192.168.126.200"])
        options = recovery.parse_args(["--confirm-target", "192.168.126.129"])
        self.assertIsNone(options.confirm_repair)
        with self.assertRaises(SystemExit):
            recovery.parse_args(["--confirm-target", "192.168.126.129",
                                 "--confirm-repair", "yes"])

    def test_repair_is_bounded_and_default_is_read_only(self):
        self.assertIn("if options.confirm_repair is None", SOURCE)
        self.assertIn("database.rollback()", SOURCE)
        self.assertIn("WHERE xid=%s AND status=12", SOURCE)
        self.assertIn("business facts still exist; automatic repair is forbidden", SOURCE)
        self.assertIn("sum(undo_counts.values()) != 1", SOURCE)

    def test_broad_destructive_operations_are_absent(self):
        lowered = SOURCE.lower()
        for forbidden in ("truncate table", "drop table", "down -v", "volume prune",
                          "system prune", "docker rm", "rm -rf"):
            self.assertNotIn(forbidden, lowered)


if __name__ == "__main__":
    unittest.main()
