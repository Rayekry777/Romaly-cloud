"""Offline safety checks for the Platform realtime VM verifier."""
from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[1]


class PlatformRealtimeVerifierContractTest(unittest.TestCase):
    def test_fixture_cleanup_and_gateway_evidence_are_explicit(self):
        source = (ROOT / "scripts/verify_platform_realtime.py").read_text(encoding="utf-8")
        self.assertIn("fixture_admin_id = cursor.lastrowid", source)
        self.assertIn("DELETE FROM admin_user WHERE id=%s", source)
        self.assertIn("ExitStack() as fixture_cleanup", source)
        self.assertIn("fixture_cleanup.callback(delete_admin_fixture", source)
        self.assertIn("platformRealtimeVerified=True", source)
        self.assertIn("Gateway deployment changed during realtime verification", source)
        self.assertNotIn("DELETE FROM admin_user WHERE username LIKE", source)


if __name__ == "__main__":
    unittest.main()
