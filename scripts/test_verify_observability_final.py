"""Offline contract tests for the final observability acceptance verifier."""
import importlib.util
from pathlib import Path
import sys
import unittest


ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "scripts/verify_observability_final.py"
sys.path.insert(0, str(ROOT / "scripts"))


def load_module():
    spec = importlib.util.spec_from_file_location("verify_observability_final", SCRIPT)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class ObservabilityFinalContractTest(unittest.TestCase):
    def test_static_contract_covers_all_handlers_and_dependencies(self):
        module = load_module()
        static, handlers = module.collect_static_contract()
        self.assertEqual(20, len(handlers))
        self.assertEqual(19, static["xxlSourceFileCount"])
        self.assertEqual(6, static["businessLocalFallbackCount"])
        self.assertTrue(all(
            all(checks.values()) for checks in static["dependencies"].values()))

    def test_verifier_does_not_persist_runtime_secret_values_or_raw_logs(self):
        source = SCRIPT.read_text(encoding="utf-8")
        self.assertIn("secret_matches", source)
        self.assertIn("lokiRecentLogLineCount", source)
        self.assertNotIn('"rawLogs"', source)
        self.assertNotIn('"secretValues"', source)

    def test_verifier_requires_exact_source_and_runtime_handler_sets(self):
        source = SCRIPT.read_text(encoding="utf-8")
        self.assertIn("runtime_handlers != handlers", source)
        self.assertIn('len(job_rows) != 20', source)
        self.assertIn('block != "SERIAL_EXECUTION"', source)


if __name__ == "__main__":
    unittest.main()
