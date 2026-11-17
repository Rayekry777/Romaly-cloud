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

    def test_deployer_requires_private_endpoint_and_probe_requires_transaction_metric(self):
        source = SCRIPT.read_text(encoding="utf-8")
        probe = (ROOT / "scripts/verify_seata_transactions.py").read_text(encoding="utf-8")
        ast.parse(source)
        ast.parse(probe)
        self.assertNotIn("'seata_transaction{' not in metrics", source)
        self.assertIn("'seata_transaction{' not in metrics", probe)
        self.assertIn("'transactionMetricVerified': False", source)
        self.assertIn("'transactionMetricVerified': True", probe)
        self.assertIn("if container['HostConfig']['PortBindings']", source)
        self.assertNotIn("down -v", source)


if __name__ == "__main__":
    unittest.main()
