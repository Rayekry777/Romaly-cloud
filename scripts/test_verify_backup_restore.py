"""Offline safety gates for the isolated backup/restore verifier."""
from pathlib import Path
import sys
import unittest


ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))

import verify_backup_restore as verifier


class BackupRestoreContractTest(unittest.TestCase):
    def test_restore_project_has_internal_network_and_no_ports(self):
        info = {name: {
            "Image": "sha256:" + name,
            "Config": {"Image": "image:" + name, "Cmd": [], "Env": [], "Healthcheck": None},
            "HostConfig": {"Tmpfs": {}},
        } for name in (
            "mysql", "redis", "nacos", "xxl-job-admin", "grafana",
            "rocketmq-nameserver", "rocketmq-broker", "seaweedfs",
        )}
        info["redis"]["Config"]["Healthcheck"] = {
            "Test": ["CMD-SHELL", 'REDISCLI_AUTH=$REDIS_PASSWORD redis-cli ping'],
            "Interval": 5_000_000_000, "Timeout": 3_000_000_000, "Retries": 3,
        }
        document = verifier.compose_document("roamly-restore-test", info, {
            "restore_env": "/x/restore.env", "nacos_env": "/x/nacos.env",
            "xxl_env": "/x/xxl.env", "grafana_env": "/x/grafana.env",
            "rocket_auth": "/x/auth", "rocket_tools": "/x/tools", "s3_config": "/x/s3",
        })
        self.assertTrue(document["networks"]["default"]["internal"])
        self.assertTrue(all("ports" not in service for service in document["services"].values()))
        self.assertTrue(all(service["restart"] == "no" for service in document["services"].values()))
        self.assertIn("$$REDIS_PASSWORD", document["services"]["redis"]["healthcheck"]["test"][1])

    def test_read_only_job_restore_preserves_runtime_tmpfs(self):
        source = (ROOT / "scripts/verify_backup_restore.py").read_text(encoding="utf-8")
        self.assertIn('infos["xxl-job-admin"]["HostConfig"].get("Tmpfs")', source)
        self.assertIn('infos["rocketmq-broker"]["HostConfig"].get("Tmpfs")', source)

    def test_redis_restore_uses_container_expansion_and_byte_marker(self):
        source = (ROOT / "scripts/verify_backup_restore.py").read_text(encoding="utf-8")
        self.assertIn('value.replace("$", "$$")', source)
        self.assertIn('redis_marker_hash = hashlib.sha256', source)
        self.assertIn('OBSERVATION_ONLY_BECAUSE_TTL_KEYS_EXPIRE', source)
        self.assertIn('archive_volume(ssh, "roamly-cloud_redis-data", backup, "redis-data.tar")', source)
        self.assertIn('restore_volume(ssh, project + "_redis-data", backup, "redis-data.tar")', source)

    def test_restore_volumes_are_project_scoped(self):
        source = (ROOT / "scripts/verify_backup_restore.py").read_text(encoding="utf-8")
        self.assertIn('f"{project}_{key}"', source)
        self.assertNotIn("docker compose down -v", source)
        self.assertNotIn("docker volume rm", source)
        self.assertNotIn("docker system prune", source)
        self.assertIn("chown 1000:1000 /backup/{archive}", source)

    def test_evidence_never_contains_runtime_environment(self):
        source = (ROOT / "scripts/verify_backup_restore.py").read_text(encoding="utf-8")
        self.assertNotIn('evidence["environment"]', source)
        self.assertIn('"credentialsExposed": False', source)

    def test_all_required_data_products_are_restored(self):
        source = (ROOT / "scripts/verify_backup_restore.py").read_text(encoding="utf-8")
        for value in ("mysql", "redis", "rocketmq-store", "seaweedfs-data",
                      "nacos-data", "xxl-job-admin", "grafana-data"):
            self.assertIn(value, source)
        self.assertIn("chmod 444", source)


if __name__ == "__main__":
    unittest.main()
