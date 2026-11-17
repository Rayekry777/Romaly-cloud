"""Offline contract tests for the provisioned runtime dashboard."""
import ast
import json
from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[1]
SCRIPT = (ROOT / "scripts/deploy_grafana.py").read_text(encoding="utf-8")
DASHBOARD = json.loads((ROOT / "deploy/grafana/dashboards/roamly-runtime-overview.json")
                       .read_text(encoding="utf-8"))


class GrafanaDeploymentContractTest(unittest.TestCase):
    def test_operational_panels_have_fixed_datasources_and_queries(self):
        ast.parse(SCRIPT)
        panels = {panel["title"]: panel for panel in DASHBOARD["panels"]}
        seata = panels["Seata transaction outcomes"]
        message = panels["Message delivery retry/backlog signals"]
        task = panels["XXL-JOB task failure signals"]
        self.assertEqual("roamly-prometheus", seata["datasource"]["uid"])
        self.assertIn("seata_transaction", seata["targets"][0]["expr"])
        for panel in (message, task):
            self.assertEqual("roamly-loki", panel["datasource"]["uid"])
            self.assertIn("count_over_time", panel["targets"][0]["expr"])
        self.assertIn("不是精确队列深度", message["description"])

    def test_deployer_executes_each_new_panel_query(self):
        self.assertIn("Grafana Seata transaction panel query returned no series", SCRIPT)
        self.assertIn("Grafana Loki operational signal panel query failed", SCRIPT)
        self.assertIn("'messagePanelIsExactQueueDepth': False", SCRIPT)
        self.assertNotIn("down -v", SCRIPT)

    def test_tempo_gate_generates_a_current_private_trace(self):
        self.assertIn("def post_synthetic_trace", SCRIPT)
        self.assertIn("roamly-grafana-verification", SCRIPT)
        self.assertIn("verify-grafana-tempo", SCRIPT)
        self.assertIn("/api/traces/{trace_id}", SCRIPT)
        self.assertNotIn("service.name%3Droamly-verification", SCRIPT)


if __name__ == "__main__":
    unittest.main()
