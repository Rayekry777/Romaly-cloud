"""Offline contracts for the Product global-outcome XXL-JOB rollout."""
from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[1]


class ProductGlobalOutcomeJobContractTest(unittest.TestCase):
    def test_provisioner_creates_inactive_serial_job(self):
        source = (ROOT / 'scripts/product_xxl_job.py').read_text(encoding='utf-8')
        self.assertIn("GLOBAL_OUTCOME_SCHEDULE = '0/5 * * * * ? *'", source)
        self.assertIn("'productGlobalOutcomeRecovery'", source)
        self.assertIn("'SERIAL_EXECUTION',60,2", source)
        self.assertIn("'',0,0,0", source)

    def test_verifier_preserves_held_event_and_cleans_fixture(self):
        source = (ROOT / 'scripts/verify_product_audit_job.py').read_text(encoding='utf-8')
        self.assertIn("('UNKNOWN', None, 'PENDING', 0)", source)
        self.assertIn("DELETE FROM event_outbox WHERE event_id=%s', (outcome_event,)", source)
        self.assertIn("set_active(scheduler, outcome_job[0], True, 5000)", source)
        self.assertIn("_wait_jobs_quiet(scheduler, (job_id, outcome_job_id))", source)

    def test_deployment_records_both_scheduler_boundaries(self):
        source = (ROOT / 'scripts/deploy_product_audit_job.py').read_text(encoding='utf-8')
        self.assertIn("productGlobalOutcomeXxlJobVerified", source)
        self.assertIn("productGlobalOutcomeLocalFallbackDisabled", source)
        self.assertNotIn('docker image prune', source)
        self.assertNotIn('docker builder prune', source)

    def test_reused_audit_probe_ignores_discovery_outbox_events(self):
        source = (ROOT / 'scripts/verify_product_draft_create.py').read_text(encoding='utf-8')
        self.assertGreaterEqual(source.count("event_type='OperationAuditRecorded'"), 2)


if __name__ == '__main__':
    unittest.main()
