"""Offline safety and contract tests for the Gateway deployment gate."""
from pathlib import Path
import inspect
import sys
import unittest

import yaml


ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))

import deploy_gateway as deploy


class GatewayDeploymentContractTest(unittest.TestCase):

    def test_compose_injects_only_the_required_redis_secret(self):
        document = deploy.compose_document(
            "sha256:" + "a" * 64, "/restricted/gateway.env",
            {"RAY_GATEWAY_SERVICES_IDENTITY": "lb://roamly-identity"})
        service = document["services"]["gateway"]
        environment = service["environment"]

        self.assertEqual("redis", environment["REDIS_HOST"])
        self.assertEqual("6379", environment["REDIS_PORT"])
        self.assertEqual("${REDIS_PASSWORD:?}", environment["REDIS_PASSWORD"])
        self.assertNotIn(deploy.CORE_ENV, service["env_file"])
        self.assertTrue(service["read_only"])
        self.assertEqual(["18080:8080"], service["ports"])
        self.assertTrue(environment["GATEWAY_RATE_LIMIT_ENABLED"] == "true")
        self.assertEqual("20", environment["GATEWAY_RATE_LIMIT_REPLENISH_RATE"])
        self.assertEqual("40", environment["GATEWAY_RATE_LIMIT_BURST_CAPACITY"])
        self.assertTrue(environment["GATEWAY_DOCS_ENABLED"] == "true")
        self.assertNotIn("database", {key.lower() for key in environment})

        command = deploy.compose_command(
            deploy.REMOTE_ROOT + "/releases/" + "b" * 40 + "/gateway",
            "config --quiet")
        self.assertIn("--env-file " + deploy.CORE_ENV, command)
        self.assertNotIn("REDIS_PASSWORD=", command)

    def test_documentation_allowlist_is_exactly_nine_services(self):
        valid = {"urls": [{"name": service, "url": "/v3/api-docs/" + service}
                           for service in deploy.SERVICES]}
        deploy.validate_swagger_config(valid)
        invalid = {"urls": valid["urls"] + [
            {"name": "unknown", "url": "/v3/api-docs/unknown"}]}
        with self.assertRaises(RuntimeError):
            deploy.validate_swagger_config(invalid)

    def test_only_gateway_18080_is_accepted(self):
        deploy.validate_only_gateway_port(
            "roamly-cloud-gateway-1|0.0.0.0:18080->8080/tcp, [::]:18080->8080/tcp\n")
        for invalid in ("", "roamly-cloud-redis-1|0.0.0.0:6379->6379/tcp\n",
                        "roamly-cloud-gateway-1|0.0.0.0:18081->8080/tcp\n"):
            with self.assertRaises(RuntimeError):
                deploy.validate_only_gateway_port(invalid)

    def test_remote_preflight_enforces_disk_and_broker_thresholds(self):
        result = deploy.validate_remote_preflight("74|52428800", "healthy")
        self.assertEqual(74, result["rootUsedPercent"])
        self.assertTrue(result["brokerHealthy"])
        for disk, health in (("75|52428800", "healthy"),
                             ("74|1048576", "healthy"),
                             ("74|52428800", "unhealthy"),
                             ("invalid", "healthy")):
            with self.assertRaises(RuntimeError):
                deploy.validate_remote_preflight(disk, health)

    def test_new_sha_does_not_inherit_stale_runtime_verification(self):
        previous = {
            "gitSha": "a" * 40,
            "imageId": "sha256:" + "b" * 64,
            "release": deploy.REMOTE_ROOT + "/releases/" + "a" * 40 + "/gateway",
            "rollbackDrillCompleted": True,
            "merchantWebSocketRouteVerified": True,
            "verifiedAt": "stale",
        }
        evidence = deploy.build_deployment_evidence(
            previous, "c" * 40, "sha256:" + "d" * 64,
            "runtime@sha256:" + "e" * 64,
            deploy.REMOTE_ROOT + "/releases/" + "c" * 40 + "/gateway",
            {"publicRoute": 200}, {"rootUsedPercent": 74})

        self.assertFalse(evidence["rollbackDrillCompleted"])
        self.assertFalse(evidence["merchantWebSocketRouteVerified"])
        self.assertFalse(evidence["platformRealtimeVerified"])
        self.assertNotIn("verifiedAt", evidence)
        self.assertEqual(previous["gitSha"], evidence["previousVerified"]["gitSha"])

    def test_production_docs_are_closed_and_redis_database_is_fixed(self):
        common = yaml.safe_load((ROOT / "roamly-gateway/src/main/resources/application.yml")
                                .read_text(encoding="utf-8"))
        production = yaml.safe_load((ROOT / "roamly-gateway/src/main/resources/application-prod.yml")
                                    .read_text(encoding="utf-8"))
        redis = common["spring"]["data"]["redis"]
        self.assertEqual(4, redis["database"])
        self.assertEqual("2s", redis["connect-timeout"])
        self.assertEqual("2s", redis["timeout"])
        self.assertFalse(production["ray"]["gateway"]["docs"]["enabled"])
        self.assertFalse(production["springdoc"]["api-docs"]["enabled"])

    def test_failure_injection_always_restores_redis_and_never_deletes_data(self):
        source = inspect.getsource(deploy)
        self.assertIn("finally:\n        restore_redis(client)", source)
        self.assertIn("GATEWAY_RATE_LIMITED", source)
        self.assertIn("GATEWAY_RATE_LIMIT_UNAVAILABLE", source)
        self.assertIn('sftp.remove(release + "/application.jar")', source)
        for forbidden in ("down -v", "volume rm", "system prune", "network prune"):
            self.assertNotIn(forbidden, source)


if __name__ == "__main__":
    unittest.main()
