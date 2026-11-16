"""Offline safety tests for the Gateway rollback drill."""
from pathlib import Path
import inspect
import sys
import unittest


ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))
import verify_gateway_rollback as rollback


class GatewayRollbackContractTest(unittest.TestCase):
    def test_release_identity_is_bound_to_sha(self):
        valid = {"gitSha": "a" * 40, "imageId": "sha256:" + "b" * 64,
                 "release": rollback.REMOTE_ROOT + "/releases/" + "a" * 40 + "/gateway"}
        rollback.validate_release(valid)
        for key, value in (("gitSha", "invalid"), ("imageId", "latest"),
                           ("release", rollback.REMOTE_ROOT + "/gateway")):
            broken = dict(valid)
            broken[key] = value
            with self.assertRaises(RuntimeError):
                rollback.validate_release(broken)

    def test_script_has_no_destructive_docker_operations(self):
        source = inspect.getsource(rollback)
        self.assertIn("finally:\n            deploy(ssh, current)", source)
        self.assertIn("validate_only_gateway_port", source)
        for forbidden in ("down -v", "volume rm", "system prune", "image prune",
                          "docker rm", "docker rmi"):
            self.assertNotIn(forbidden, source)


if __name__ == "__main__":
    unittest.main()
