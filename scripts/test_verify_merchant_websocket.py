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


if __name__ == "__main__":
    unittest.main()
