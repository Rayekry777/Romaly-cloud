"""Offline contract tests for the public API implementation inventory."""
from pathlib import Path
import sys
import unittest
import tempfile
from unittest.mock import patch


ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))

import verify_public_api_inventory as inventory


class PublicApiInventoryTest(unittest.TestCase):

    @classmethod
    def setUpClass(cls):
        cls.matrix, cls.drift = inventory.build_inventory()

    def test_all_frozen_public_operations_are_owned_and_deployed(self):
        summary = self.matrix["summary"]
        self.assertEqual(214, summary["frozenBaselineOperations"])
        self.assertEqual(8, summary["retiredOperations"])
        self.assertEqual(17, summary["storageWechatExtensions"])
        self.assertEqual(206, summary["activeBaselineOperations"])
        self.assertEqual(206, summary["deployedPublicOperationsCovered"])
        self.assertEqual(0, summary["missingPublicOperations"])
        self.assertEqual(206, summary["securityMatchedOperations"])

    def test_all_public_operations_are_implemented(self):
        development = [row for row in self.matrix["operations"]
                       if row["implementationStatus"] == "开发中"]
        self.assertEqual([], development)
        self.assertEqual({"已实现": 206},
                         self.matrix["summary"]["implementationStatusCounts"])

    def test_extra_routes_are_explicitly_bounded(self):
        self.assertEqual(87, self.matrix["summary"]["extraInternalOperations"])
        proposal, = [row for row in self.drift["extraInternalOperations"]
                     if row["path"] == "/internal/v1/voice/proposals"]
        self.assertEqual("POST", proposal["method"])
        owner, = proposal["services"]
        self.assertEqual("trade", owner["service"])
        self.assertEqual([{"ServiceIdentity": []}], owner["security"])
        self.assertEqual(14, self.matrix["summary"]["gatewayReviewedAliases"])
        self.assertTrue(all(row["path"].startswith("/internal/")
                            for row in self.drift["extraInternalOperations"]))

    def test_assistant_extensions_match_the_deployed_service_and_operation_id(self):
        deployed = inventory.deployed_operations()
        for name, expected_count in (("voice", 26), ("ai-admin", 22), ("storage-wechat",17)):
            ops = inventory.load_json(inventory.BASELINE_DIR / f"{name}-operations.json")
            self.assertEqual(expected_count, len(ops))
            self.assertEqual(expected_count, len({(op["method"], op["path"]) for op in ops}))
            for op in ops:
                route = (op["method"], op["path"])
                with self.subTest(route=route):
                    expected = "AuthController_wechat" if route==("POST","/v1/auth/wechat-sessions") else op["operationId"]
                    self.assertEqual([(op["owner"], expected)],
                                     [(v["service"], v["operationId"]) for v in deployed.get(route, [])])

    def test_contract_drift_is_reported_instead_of_hidden(self):
        self.assertGreater(self.drift["summary"]["operationIdDrift"], 0)
        self.assertGreater(self.drift["summary"]["responseDeclarationDrift"], 0)
        self.assertEqual(
            self.drift["summary"]["operationIdDrift"],
            len(self.drift["operationIdDifferences"]))

    def test_generating_inventory_retains_json_without_recreating_historical_markdown(self):
        with tempfile.TemporaryDirectory() as directory:
            with patch.object(inventory, "BASELINE_DIR", Path(directory)):
                inventory.write_outputs(self.matrix, self.drift)
            self.assertEqual({"implementation-matrix.json", "contract-drift.json"},
                             {path.name for path in Path(directory).iterdir()})


if __name__ == "__main__":
    unittest.main()
