"""Offline tests for the final database boundary verifier."""
from pathlib import Path
import sys
import unittest


ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))

import verify_database_boundaries_final as boundary


class DatabaseBoundaryFinalTest(unittest.TestCase):
    def test_source_versions_follow_immutable_migrations(self):
        expected = {
            "identity": "V5", "merchant": "V6", "platform": "V8",
            "content": "V3", "product": "V3", "trade": "V8",
            "finance": "V9", "support": "V2", "discovery": "V4",
        }
        self.assertEqual(expected, {
            owner: boundary.latest_source_version(owner) for owner in expected})

    def test_exact_table_count_follows_ownership_documents(self):
        import json
        ownership = json.loads(
            (ROOT / "docs/table-ownership.json").read_text(encoding="utf-8"))
        service_technical = json.loads(
            (ROOT / "docs/service-technical-tables.json").read_text(encoding="utf-8"))
        self.assertEqual(["voice_trade_action"], [t for t in ownership["trade"] if t.startswith("voice_")])
        self.assertNotIn("voice", ownership)
        self.assertEqual(61, sum(len(value) for value in ownership.values()))
        self.assertEqual(107, sum(len(boundary.expected_tables(
            owner, ownership, service_technical)) for owner in ownership))


if __name__ == "__main__":
    unittest.main()
