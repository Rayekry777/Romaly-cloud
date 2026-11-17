"""Offline safety and contract checks for the Trade V6 deployment gate."""
from pathlib import Path
import inspect
import json
import sys
import unittest


ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))
import deploy_trade_global_commit as deploy


class TradeGlobalCommitDeploymentContractTest(unittest.TestCase):
    def test_release_is_bound_to_sha_and_image(self):
        valid = {"gitSha": "a" * 40, "imageId": "sha256:" + "b" * 64,
                 "release": deploy.REMOTE_ROOT + "/releases/" + "a" * 40 + "/trade-feature"}
        deploy.validate_release(valid)
        for key, value in (("gitSha", "invalid"), ("imageId", "latest"),
                           ("release", deploy.REMOTE_ROOT + "/trade")):
            broken = dict(valid)
            broken[key] = value
            with self.assertRaises(RuntimeError):
                deploy.validate_release(broken)

    def test_script_preserves_data_and_cleans_only_owned_fixtures(self):
        source = inspect.getsource(deploy)
        self.assertIn("product_global_commit_delivery WHERE global_xid=%s", source)
        self.assertIn("DROP DATABASE `{database}`", source)
        self.assertIn("DROP USER %s@%s", source)
        self.assertIn("finally:", source)
        self.assertIn("target(ssh, previous)", source)
        self.assertIn("sftp.remove(release + \"/application.jar\")", source)
        for forbidden in ("down -v", "volume rm", "system prune", "image prune",
                          "docker builder prune", "DROP DATABASE roamly_trade"):
            self.assertNotIn(forbidden, source)

    def test_v6_and_two_worker_gates_are_explicit(self):
        source = inspect.getsource(deploy)
        self.assertIn('versions != "1,2,3,4,5,6"', source)
        self.assertIn("error.args[0] != 1146", source)
        self.assertIn("ThreadPoolExecutor(max_workers=2)", source)
        self.assertIn("wait_query(trade", source)
        self.assertIn("value[1] >= 1 and value[2] is None", source)
        self.assertIn('state[1] != 1', source)
        self.assertIn('recovered[1] != 2', source)
        self.assertIn("wait_xxl_ready(primary_port, access_token)", source)
        self.assertIn("wait_xxl_ready(replica_port, access_token)", source)
        self.assertIn("enable_and_verify_schedule(final_trade, final_xxl)", source)
        self.assertIn("trigger_status=1,trigger_next_time=%s", source)
        self.assertIn("observed[2] == 200 and pending == 0", source)
        self.assertIn("restore_schedule(failed_xxl, schedule_restore)", source)

    def test_xxl_error_message_redacts_access_token(self):
        request_bodies = []

        class Response:
            status = 200

            def __enter__(self):
                return self

            def __exit__(self, *_):
                return False

            def read(self):
                return b'{"code":500,"msg":"token-secret handler rejected"}'

        original = deploy.urllib.request.urlopen
        def open_request(request, **_kwargs):
            request_bodies.append(request.data)
            return Response()

        deploy.urllib.request.urlopen = open_request
        try:
            with self.assertRaisesRegex(RuntimeError, "<redacted>") as raised:
                deploy.xxl_run(9996, "token-secret", 1)
            self.assertNotIn("token-secret", str(raised.exception))
            self.assertTrue(request_bodies[0].startswith(b'{"jobId":'))
            self.assertFalse(request_bodies[0].startswith(b'"'))
            payload = json.loads(request_bodies[0])
            self.assertEqual("BEAN", payload["glueType"])
            self.assertEqual((0, 1), (payload["broadcastIndex"], payload["broadcastTotal"]))
        finally:
            deploy.urllib.request.urlopen = original


if __name__ == "__main__":
    unittest.main()
