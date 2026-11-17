"""Offline safety contracts for the Support multipart parity deployment."""
from pathlib import Path
import sys
import unittest


ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))

import deploy_support_multipart_parity as deployment


class SupportMultipartParityDeploymentTest(unittest.TestCase):
    def test_all_three_login_domains_are_covered(self):
        self.assertEqual(3, len(deployment.PATHS))
        self.assertTrue(any("/users/me/" in path for path in deployment.PATHS))
        self.assertTrue(any("/merchant/" in path for path in deployment.PATHS))
        self.assertTrue(any("/admin/" in path for path in deployment.PATHS))

    def test_expected_contract_is_exact(self):
        deployment.assert_current_contract({
            path: {"status": 400, "code": "INVALID_PARAMETER"}
            for path in deployment.PATHS
        })
        with self.assertRaises(AssertionError):
            deployment.assert_current_contract({
                path: {"status": 500, "code": "INTERNAL_ERROR"}
                for path in deployment.PATHS
            })

    def test_tool_has_no_destructive_volume_operation(self):
        source = (ROOT / "scripts/deploy_support_multipart_parity.py").read_text(
            encoding="utf-8")
        self.assertNotIn("down -v", source)
        self.assertNotIn("volume prune", source)
        self.assertIn("previous_release", source)

    def test_openapi_gate_counts_methods_on_shared_paths(self):
        self.assertEqual(2, deployment.public_operation_count({
            "paths": {
                "/v1/example": {"get": {}, "post": {}, "parameters": []},
                "/internal/v1/example": {"get": {}},
            }
        }))


if __name__ == "__main__":
    unittest.main()
