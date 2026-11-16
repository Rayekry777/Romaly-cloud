"""Offline safety tests for the merchant WebSocket VM verifier."""
from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[1]


class MerchantWebSocketVerifierContractTest(unittest.TestCase):

    def test_verified_release_uses_exact_sha_and_safe_feature_directory(self):
        source = (ROOT / "scripts/verify_merchant_websocket.py").read_text(encoding="utf-8")

        self.assertIn("expected_prefix = REMOTE_ROOT + '/releases/' + platform['gitSha'] + '/'", source)
        self.assertIn("re.escape(expected_prefix) + r'[a-z0-9-]+'", source)
        self.assertIn("sftp.stat(release + '/compose.yaml')", source)
        self.assertNotIn("r'/releases/[a-f0-9]{40}/platform'", source)

    def test_direct_handshakes_have_request_ids_and_fixtures_are_fenced(self):
        source = (ROOT / "scripts/verify_merchant_websocket.py").read_text(encoding="utf-8")

        self.assertIn("X-Roamly-Request-Id: websocket-", source)
        self.assertIn("traceparent: 00-", source)
        self.assertIn("fixture_shop_ids = []", source)
        self.assertIn("fixture_account_ids = []", source)
        self.assertIn("DELETE FROM merchant_account WHERE id IN", source)
        self.assertIn("DELETE FROM shop WHERE id IN", source)
        self.assertIn("cleanup_db.commit()", source)


if __name__ == "__main__":
    unittest.main()
