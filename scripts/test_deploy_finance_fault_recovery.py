import inspect
import sys
from pathlib import Path
import unittest


SCRIPTS = Path(__file__).resolve().parent
sys.path.insert(0, str(SCRIPTS))
import deploy_finance_fault_recovery as subject


class FinanceFaultRecoveryDeploymentTest(unittest.TestCase):
    def test_evidence_merge_preserves_prior_verified_capabilities(self):
        previous = {"settlementRetryVerified": True, "refundExecutionWorkerVerified": True,
                    "gitSha": "old"}
        merged = subject.merge_evidence(previous, sha="new", image_id="sha256:new",
                                        release="/release", verified_at="now")
        self.assertTrue(merged["settlementRetryVerified"])
        self.assertTrue(merged["refundExecutionWorkerVerified"])
        self.assertTrue(merged["refundWorkerSigkillRecoveryVerified"])
        self.assertTrue(merged["settlementWorkerSigkillRecoveryVerified"])
        self.assertTrue(merged["workerRollbackVerified"])
        self.assertTrue(merged["fullFinanceDomainImplemented"])
        self.assertEqual([], merged["notImplemented"])
        self.assertNotIn("process kill", merged["notVerified"])

    def test_sources_exclude_unreviewed_user_scripts(self):
        self.assertNotIn("scripts/deploy_product_delete.py", subject.SOURCES)
        self.assertNotIn("scripts/deploy_finance_merchant_today.py", subject.SOURCES)

    def test_real_kill_contract_requires_durable_lease_and_exit_137(self):
        source = inspect.getsource(subject.hard_kill_and_restore)
        self.assertIn("processing_attempt", source)
        self.assertIn("activate(job_database", source)
        self.assertIn("processing_attempt(lease_database", source)
        self.assertEqual(2, source.count("activate(job_database"))
        self.assertIn("database lease expiry after SIGKILL", source)
        self.assertIn("docker kill --signal=KILL", source)
        self.assertIn('ExitCode"] != 137', source)
        self.assertIn("docker update --restart=unless-stopped", source)

    def test_no_destructive_or_global_cleanup_command(self):
        source = Path(subject.__file__).read_text(encoding="utf-8")
        for forbidden in ("down -v", "docker image prune", "docker builder prune",
                          "docker system prune", "volume rm"):
            self.assertNotIn(forbidden, source)


if __name__ == "__main__":
    unittest.main()
