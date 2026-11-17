"""Offline contract tests for the stage 22 final verifier."""
from pathlib import Path
import sys
import unittest


ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))

import verify_operations_final as operations


class OperationsFinalContractTest(unittest.TestCase):
    def test_all_ten_applications_have_rollback_evidence(self):
        self.assertEqual(set(operations.APPLICATIONS), set(operations.ROLLBACK_FILES))
        for name in operations.ROLLBACK_FILES.values():
            self.assertTrue((ROOT / "docs/verification" / name).is_file(), name)

    def test_known_rollback_evidence_passes(self):
        import json
        for service, name in operations.ROLLBACK_FILES.items():
            payload = json.loads((ROOT / "docs/verification" / name).read_text(encoding="utf-8"))
            self.assertTrue(operations.rollback_passed(service, payload), service)

    def test_final_verifier_requires_isolated_stopped_restore(self):
        source = (ROOT / "scripts/verify_operations_final.py").read_text(encoding="utf-8")
        self.assertIn("Restore network is not internal", source)
        self.assertIn("Isolated restore containers were not stopped", source)
        self.assertIn("sha256sum -c SHA256SUMS", source)

    def test_no_destructive_volume_commands(self):
        source = (ROOT / "scripts/verify_operations_final.py").read_text(encoding="utf-8")
        self.assertNotIn("docker volume rm", source)
        self.assertNotIn("down -v", source)
        self.assertNotIn("docker system prune", source)


if __name__ == "__main__":
    unittest.main()
