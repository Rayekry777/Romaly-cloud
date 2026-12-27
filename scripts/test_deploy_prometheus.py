import ast
from pathlib import Path
import unittest

import yaml


ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "scripts/deploy_prometheus.py"


def configured_services():
    tree = ast.parse(SCRIPT.read_text(encoding="utf-8"))
    assignment = next(
        node for node in tree.body
        if isinstance(node, ast.Assign)
        and any(isinstance(target, ast.Name) and target.id == "SERVICES"
                for target in node.targets)
    )
    return tuple(ast.literal_eval(assignment.value))


class PrometheusDeploymentContractTest(unittest.TestCase):
    def test_all_gateway_and_business_applications_are_scraped(self):
        self.assertEqual(
            {
                "gateway", "identity", "merchant", "platform", "content",
                "product", "trade", "finance", "support", "discovery", "voice",
            },
            set(configured_services()),
        )
        config = yaml.safe_load(
            (ROOT / "deploy/prometheus/prometheus.yml").read_text(encoding="utf-8")
        )
        jobs = {entry["job_name"]: entry for entry in config["scrape_configs"]}
        expected = {f"roamly-{service}" for service in configured_services()}
        self.assertEqual(expected | {"alertmanager", "seata-server"}, set(jobs))
        for service in configured_services():
            job = jobs[f"roamly-{service}"]
            self.assertEqual("/actuator/prometheus", job["metrics_path"])
            self.assertEqual(
                [f"{service}:9090"],
                job["static_configs"][0]["targets"],
            )
        self.assertEqual("/metrics", jobs["seata-server"]["metrics_path"])
        self.assertEqual(["seata-server:9898"],
                         jobs["seata-server"]["static_configs"][0]["targets"])

    def test_management_targets_remain_internal(self):
        source = SCRIPT.read_text(encoding="utf-8")
        self.assertIn("public_status('/actuator/prometheus') != 404", source)
        self.assertIn("runtime image differs from its verified deployment", source)
        self.assertIn("Seata runtime image differs from its verified deployment", source)
        self.assertIn("count(seata_transaction)", source)
        self.assertNotIn("SHARED_SERVICE_SOURCES", source)
        self.assertNotIn("ports", yaml.safe_load(
            (ROOT / "deploy/prometheus/prometheus.yml").read_text(encoding="utf-8")
        ))


if __name__ == "__main__":
    unittest.main()
