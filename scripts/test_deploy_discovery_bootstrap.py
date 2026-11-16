"""Offline safety and contract tests for the Discovery bootstrap VM gate."""

from pathlib import Path
import json
import sys
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))

import deploy_discovery_bootstrap as deploy
from discovery_snapshot_identity import _validated_credential
from discovery_xxl_job import (BOOTSTRAP_HANDLER, BOOTSTRAP_SCHEDULE,
                               EXECUTOR_ADDRESS)
from service_identity_keys import generate


SOURCE = (ROOT / "scripts/deploy_discovery_bootstrap.py").read_text(encoding="utf-8")
JOB_SOURCE = (ROOT / "scripts/discovery_xxl_job.py").read_text(encoding="utf-8")
IDENTITY_SOURCE = (ROOT / "scripts/discovery_snapshot_identity.py").read_text(encoding="utf-8")


class DiscoveryBootstrapDeploymentTest(unittest.TestCase):
    def test_target_confirmation_is_exact(self):
        with self.assertRaises(SystemExit):
            deploy.parse_args(["--confirm-target", "192.168.126.200"])
        self.assertEqual("192.168.126.129",
                         deploy.parse_args(["--confirm-target", "192.168.126.129"])
                         .confirm_target)

    def test_reviewed_job_contract_is_stable(self):
        self.assertEqual("discoveryProjectionBootstrap", BOOTSTRAP_HANDLER)
        self.assertEqual("0 30 3 * * ? *", BOOTSTRAP_SCHEDULE)
        self.assertEqual("http://discovery:9992", EXECUTOR_ADDRESS)
        self.assertIn("'SERIAL_EXECUTION',900,1", JOB_SOURCE)
        self.assertIn("trigger_next_time", JOB_SOURCE)

    def test_compose_merge_preserves_existing_capabilities(self):
        compose = {"name": "roamly-cloud", "services": {"discovery": {
            "image": "old", "read_only": True,
            "env_file": ["core.env", "product-events.env"],
            "environment": {"RAY_DISCOVERY_EVENTS_ENABLED": "true"},
        }}}
        deploy.configure_service(compose, "sha256:" + "a" * 64, "executor.env", 2)
        service = compose["services"]["discovery"]
        self.assertEqual(["core.env", "product-events.env", "executor.env"], service["env_file"])
        self.assertEqual("true", service["environment"]["RAY_DISCOVERY_EVENTS_ENABLED"])
        self.assertEqual("2", service["environment"]["RAY_DISCOVERY_BOOTSTRAP_PAGE_SIZE"])
        self.assertEqual(["9992"], service["expose"])
        self.assertNotIn("ports", service)

    def test_compose_reconfiguration_does_not_duplicate_executor_env(self):
        compose = {"name": "roamly-cloud", "services": {"discovery": {
            "image": "old", "read_only": True, "env_file": ["executor.env"],
            "environment": {}, "expose": ["9992"],
        }}}
        deploy.configure_service(compose, "new", "executor.env", 200)
        self.assertEqual(["executor.env"], compose["services"]["discovery"]["env_file"])
        self.assertEqual(["9992"], compose["services"]["discovery"]["expose"])

    def test_snapshot_identity_merge_is_additive_for_three_services(self):
        compose = {"services": {name: {"read_only": True, "env_file": [name + ".env"]}
                                for name in ("merchant", "product", "discovery")}}
        deploy.configure_snapshot_identities(compose, {
            "merchant": "merchant-snapshot.env", "product": "product-snapshot.env",
            "discovery": "discovery-snapshot.env"})
        for name in ("merchant", "product", "discovery"):
            self.assertEqual([name + ".env", name + "-snapshot.env"],
                             compose["services"][name]["env_file"])

    def test_compose_environment_cannot_override_snapshot_identity(self):
        compose = {"services": {name: {"read_only": True, "env_file": [], "environment": {}}
                                for name in ("merchant", "product", "discovery")}}
        compose["services"]["product"]["environment"] = {
            "RAY_INTERNAL_DISCOVERY_TRUSTED_KEYS": "{}"}
        with self.assertRaises(RuntimeError):
            deploy.configure_snapshot_identities(compose, {
                "merchant": "m.env", "product": "p.env", "discovery": "d.env"})

    def test_snapshot_credential_scope_and_key_pair_are_validated(self):
        private, trust = generate("roamly-discovery", "discovery-product-snapshot-v1",
                                  ["product.discovery.snapshot-read"])
        credential = {"privateKey": private, "trustedKeys": json.loads(trust)}
        self.assertIs(credential, _validated_credential(credential, "product"))
        credential["trustedKeys"]["discovery-product-snapshot-v1"]["scopes"] = ["wrong"]
        with self.assertRaises(RuntimeError):
            _validated_credential(credential, "product")

    def test_host_ports_and_writable_root_are_rejected(self):
        for extra in ({"ports": ["9992:9992"]}, {"read_only": False}):
            service = {"image": "old", "read_only": True, "environment": {}}
            service.update(extra)
            compose = {"name": "roamly-cloud", "services": {"discovery": service}}
            with self.assertRaises(RuntimeError):
                deploy.configure_service(compose, "new", "executor.env", 2)

    def test_verifier_requires_committed_sources(self):
        self.assertIn('git", "status", "--porcelain", "--", *SOURCES', SOURCE)
        self.assertIn("Commit Discovery bootstrap sources and verifier first", SOURCE)

    def test_failure_and_resume_are_real_runtime_gates(self):
        self.assertIn('docker stop " + PRODUCT_CONTAINER', SOURCE)
        self.assertIn('trigger(ssh, databases["xxl"], job_id, 500)', SOURCE)
        self.assertIn('docker start " + PRODUCT_CONTAINER', SOURCE)
        self.assertIn('retry_source_unavailable=True', SOURCE)
        self.assertIn('checkpoint[1] != failed["productRunId"]', SOURCE)

    def test_manual_trigger_uses_authenticated_internal_admin_without_address_override(self):
        self.assertIn('/auth/doLogin', SOURCE)
        self.assertIn('/jobinfo/trigger', SOURCE)
        self.assertIn('"addressList": ""', SOURCE)
        self.assertIn('xxl_job_login_token', SOURCE)
        self.assertNotIn('set_job(database, job_id, True)', SOURCE)

    def test_only_transport_unavailability_is_retryable_after_source_restart(self):
        retryable = (1, 200, 500, deploy.EXECUTOR_ADDRESS,
                     "java.net.SocketException: Network is unreachable")
        refused = (2, 200, 500, deploy.EXECUTOR_ADDRESS,
                   "java.net.ConnectException: Connection refused")
        business_failure = (3, 200, 500, deploy.EXECUTOR_ADDRESS,
                            "IllegalStateException: invalid projection state")
        self.assertTrue(deploy.retryable_source_unavailable(retryable))
        self.assertTrue(deploy.retryable_source_unavailable(refused))
        self.assertFalse(deploy.retryable_source_unavailable(business_failure))
        self.assertFalse(deploy.retryable_source_unavailable(
            (4, 200, 200, deploy.EXECUTOR_ADDRESS, "success")))
        self.assertEqual(8, deploy.trigger.__defaults__[-1])

    def test_scheduler_state_is_not_replaced_with_an_extra_minute_run(self):
        self.assertIn("preserve_scheduler_state", SOURCE)
        self.assertIn("restore_job_state", SOURCE)
        self.assertIn("job_was_next", SOURCE)
        self.assertNotIn('set_job(databases["xxl"], job_id, True, 60_000)', SOURCE)

    def test_authority_rows_are_validated_before_discovery_replacement(self):
        validation = SOURCE.index("source_validation = validate_authority_sources")
        configure = SOURCE.index("configure_service(compose, image, executor_env, 2)")
        deploy_runtime = SOURCE.index("deploy_discovery(ssh, release)")
        self.assertLess(validation, configure)
        self.assertLess(configure, deploy_runtime)
        self.assertIn('"merchantInvalidRows": 0', SOURCE)
        self.assertIn('"productInvalidRows": 0', SOURCE)

    def test_projection_fences_and_cleanup_are_asserted(self):
        self.assertIn('concurrent[0:2] != ("并发新事实", 99)', SOURCE)
        self.assertIn('missing_source != 1 or stale != 0', SOURCE)
        self.assertIn('"sourceRowsRemaining": 0, "projectionRowsRemaining": 0', SOURCE)
        self.assertNotIn("TRUNCATE", SOURCE.upper())
        self.assertNotIn("DELETE FROM discovery_projection_checkpoint", SOURCE)

    def test_multi_page_and_final_runtime_page_size_are_both_required(self):
        self.assertIn('int(match.group(1)) < 2 or int(match.group(2)) < 2', SOURCE)
        self.assertIn('configure_service(compose, image, executor_env, 2)', SOURCE)
        self.assertIn('configure_service(compose, image, executor_env, 200)', SOURCE)

    def test_rollback_is_forward_schema_only(self):
        self.assertIn('compose_command(previous["release"])', SOURCE)
        self.assertIn('"databaseDowngraded": False', SOURCE)
        self.assertIn('"volumesRemoved": False', SOURCE)
        self.assertNotIn("docker compose down", SOURCE.lower())
        self.assertNotIn("docker volume", SOURCE.lower())
        self.assertNotIn("docker system prune", SOURCE.lower())

    def test_only_snapshot_participants_are_recreated(self):
        self.assertIn('up -d --no-deps --wait --wait-timeout 240 discovery', SOURCE)
        self.assertIn('merchant product discovery', SOURCE)
        self.assertIn('restore_previous_services', SOURCE)
        self.assertIn('Product image or isolation changed after identity activation', SOURCE)
        self.assertIn('Merchant image or isolation changed after identity activation', SOURCE)
        self.assertIn('Finance V9 runtime changed', SOURCE)

    def test_snapshot_identity_is_scoped_and_never_reported(self):
        self.assertIn('merchant.discovery.reference-read', IDENTITY_SOURCE)
        self.assertIn('product.discovery.snapshot-read', IDENTITY_SOURCE)
        self.assertIn('if credentials["merchant"]["privateKey"] ==', IDENTITY_SOURCE)
        self.assertIn('privateMaterialNotReported', IDENTITY_SOURCE)
        self.assertNotIn('print(', IDENTITY_SOURCE)

    def test_evidence_is_written_only_for_success(self):
        success = SOURCE.index('"scope": "DISCOVERY_RESTARTABLE_FULL_BOOTSTRAP"')
        all_passed = SOURCE.index('"allPassed": True', success)
        pointer = SOURCE.index('publish_pointers(ssh,', all_passed)
        evidence = SOURCE.index('EVIDENCE.write_text', pointer)
        self.assertLess(success, all_passed)
        self.assertLess(all_passed, pointer)
        self.assertLess(pointer, evidence)

    def test_secret_values_are_not_part_of_evidence(self):
        self.assertIn('"credentialsExposed": False', SOURCE)
        self.assertNotIn('print(core)', SOURCE)
        self.assertNotIn('print(xxl)', SOURCE)
        self.assertNotIn('"password": core', SOURCE)

    def test_parse_args_does_not_need_network(self):
        with patch.object(deploy, "HOST", "test-host"):
            self.assertEqual("test-host", deploy.parse_args(
                ["--confirm-target", "test-host"]).confirm_target)


if __name__ == "__main__":
    unittest.main()
