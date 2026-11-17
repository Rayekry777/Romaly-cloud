"""Offline contract tests for the Trade XXL-JOB definitions."""
from pathlib import Path
import sys
import unittest


ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))

import trade_xxl_job as jobs


class TradeXxlJobContractTest(unittest.TestCase):

    def test_product_commit_delivery_is_bounded_and_serial(self):
        source = Path(jobs.__file__).read_text(encoding="utf-8")
        self.assertEqual("0/5 * * * * ? *", jobs.GLOBAL_COMMIT_SCHEDULE)
        self.assertIn("tradeProductGlobalCommitDelivery", source)
        self.assertIn("'SERIAL_EXECUTION',60,2", source)
        self.assertIn("global_commit_job != global_commit_expected", source)


if __name__ == "__main__":
    unittest.main()
