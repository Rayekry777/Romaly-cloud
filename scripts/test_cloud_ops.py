"""Behavioral checks for target isolation and bounded remote operations."""
import argparse
from pathlib import Path
import unittest
from unittest.mock import MagicMock

from cloud_ops import APPLICATIONS, Target, check_configs, parse_args, remote_command


class CloudOpsTest(unittest.TestCase):
    def setUp(self):
        self.target = Target("new-server.example", "deploy", "/srv/roamly",
                             "roamly-lab", 2222, Path("key"), Path("known"))

    def test_status_uses_explicit_project_without_historical_target(self):
        command = remote_command(argparse.Namespace(action="status"), self.target)
        self.assertIn("com.docker.compose.project=roamly-lab", command)
        self.assertNotIn("192.168.", command)
        self.assertNotIn("inspect", command)

    def test_logs_are_bounded_and_exact(self):
        options = argparse.Namespace(action="logs", service="trade", tail=50, since=3)
        self.assertEqual("docker logs --tail 50 --since 3m roamly-lab-trade-1",
                         remote_command(options, self.target))

    def test_lifecycle_is_fenced_to_application_and_labels(self):
        command = remote_command(argparse.Namespace(action="restart", service="trade"), self.target)
        self.assertIn("com.docker.compose.service", command)
        self.assertIn("roamly-lab|trade", command)
        with self.assertRaises(ValueError):
            remote_command(argparse.Namespace(action="stop", service="mysql"), self.target)

    def test_traversal_and_shell_injection_are_rejected(self):
        for changes in ({"root": "/"}, {"root": "/srv/../etc"}, {"host": "host;id"},
                        {"user": "u;id"}, {"project": "p;id"}, {"port": 0}):
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                Target(**dict(self.target.__dict__, **changes)).validate()

    def test_config_check_rejects_manifest_outside_release_directory(self):
        client = MagicMock()
        stream = client.open_sftp.return_value.__enter__.return_value.open.return_value.__enter__.return_value
        stream.read.return_value = '{"release":"/etc","imageId":"unused"}'
        with self.assertRaises(ValueError):
            check_configs(client, self.target)
        client.exec_command.assert_not_called()

    def test_parser_requires_target_and_bounds_log_size(self):
        with self.assertRaises(SystemExit):
            parse_args(["status"])
        with self.assertRaises(SystemExit):
            parse_args(["--host", "host", "--user", "deploy", "--root", "/srv/roamly",
                        "--key", "key", "logs", "trade", "--tail", "501"])


if __name__ == "__main__":
    unittest.main()
