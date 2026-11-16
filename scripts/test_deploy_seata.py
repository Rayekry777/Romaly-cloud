import ast
from pathlib import Path
import unittest

import yaml


ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "scripts/deploy_seata.py"


class SeataDeploymentContractTest(unittest.TestCase):
    def test_prometheus_metrics_are_private_and_enabled(self):
        config = yaml.safe_load(
            (ROOT / "deploy/seata/application.yml").read_text(encoding="utf-8")
        )
        metrics = config["seata"]["metrics"]
        self.assertEqual(
            {
                "enabled": True,
                "registry-type": "compact",
                "exporter-list": "prometheus",
                "exporter-prometheus-port": 9898,
            },
            metrics,
        )
        compose = yaml.safe_load(
            (ROOT / "deploy/seata/compose.yaml").read_text(encoding="utf-8")
        )
        self.assertNotIn("ports", compose["services"]["seata-server"])

    def test_deployer_requires_transaction_metric_and_no_host_binding(self):
        source = SCRIPT.read_text(encoding="utf-8")
        ast.parse(source)
        self.assertIn("'seata_transaction{' not in metrics", source)
        self.assertIn("if container['HostConfig']['PortBindings']", source)
        self.assertNotIn("down -v", source)


if __name__ == "__main__":
    unittest.main()
