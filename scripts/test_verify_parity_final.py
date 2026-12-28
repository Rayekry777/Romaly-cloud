"""Offline contract tests for the active routes and reviewed extensions."""
from pathlib import Path
import sys
import unittest


ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))

import verify_parity_final as parity
import verify_public_api_inventory as inventory


class ParityFinalContractTest(unittest.TestCase):
    def test_every_owner_has_focused_runtime_evidence(self):
        self.assertEqual(set(inventory.SERVICES), set(parity.SERVICE_EVIDENCE))
        self.assertTrue(all(parity.SERVICE_EVIDENCE.values()))
        for names in parity.SERVICE_EVIDENCE.values():
            for name in names:
                self.assertTrue((ROOT / "docs/verification" / name).is_file(), name)

    def test_all_active_baseline_operations_accept_a_monolith_operation_id(self):
        matrix, _ = inventory.build_inventory()
        operations = matrix["operations"]
        self.assertEqual(206, len(operations))
        self.assertTrue(all(
            row["operationIdMatchesRuntime"] or row["operationIdMatchesAnnotation"]
            for row in operations))

    def test_protected_probe_rejects_success_and_server_error(self):
        source = (ROOT / "scripts/verify_parity_final.py").read_text(encoding="utf-8")
        self.assertIn("status < 400 or status >= 500", source)
        self.assertIn("Protected route accepted or failed 5xx", source)

    def test_gateway_owner_resolves_shadowed_service_declarations(self):
        baseline = [{"method": "POST", "path": "/v1/admin/{resource}/export",
                     "owner": "platform"}]
        documents = {
            "platform": {"paths": {"/v1/admin/{resource}/export": {
                "post": {"operationId": "exportAdminResource", "responses": {"200": {}}}
            }}},
            "finance": {"paths": {"/v1/admin/{resource}/export": {
                "post": {"operationId": "exportFinanceResource", "responses": {"200": {}}}
            }}},
        }
        operations, shadowed = parity.index_operations(documents, baseline)
        self.assertEqual("platform", operations[("POST", "/v1/admin/{resource}/export")]["service"])
        self.assertEqual("finance", shadowed[0]["service"])

    def test_route_probe_is_openapi_content_type_aware(self):
        source = (ROOT / "scripts/verify_parity_final.py").read_text(encoding="utf-8")
        self.assertIn('value.startswith("multipart/form-data")', source)
        self.assertIn('current.get("requestContentTypes", [])', source)

    def test_exact_cross_domain_evidence_is_required(self):
        self.assertIn("trade-payment-race.json", parity.CONCURRENCY_EVIDENCE)
        self.assertIn("finance-fault-recovery.json", parity.CONCURRENCY_EVIDENCE)
        self.assertIn("finance-settlement-generation.json", parity.FINANCIAL_EVIDENCE)
        self.assertIn("database-boundaries.json", parity.SYSTEM_EVIDENCE)


if __name__ == "__main__":
    unittest.main()
