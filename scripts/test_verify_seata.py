"""Offline contract tests for the Seata runtime verifier."""
from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[1]
SOURCE = (ROOT / "scripts/verify_seata.py").read_text(encoding="utf-8")


class SeataRuntimeVerifierTest(unittest.TestCase):
    def test_restart_log_gate_uses_a_bound_utc_window(self):
        self.assertIn("date -u +%Y-%m-%dT%H:%M:%SZ", SOURCE)
        self.assertIn("docker logs --since", SOURCE)
        self.assertIn("shlex.quote(restart_since)", SOURCE)
        self.assertNotIn("docker logs --tail 200", SOURCE)


if __name__ == "__main__":
    unittest.main()
