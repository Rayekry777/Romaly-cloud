"""Exercise the development generator without connecting or creating service keys."""

import unittest
from datetime import datetime, timezone
from pathlib import Path

from configure_agent129 import configure


class ConfigureAgent129Test(unittest.TestCase):
    def setUp(self):
        self.now = datetime(2026, 1, 1, tzinfo=timezone.utc)
        self.env = {"identity": {}, "trade": {"SPRING_DATA_REDIS_DATABASE": "3"},
                    "platform": {}, "product": {}, "voice": {"SPRING_DATA_REDIS_DATABASE": "0"}}
        self.pairs = []

    def apply(self, **overrides):
        configure(self.env, lambda *args: self.pairs.append(args), overrides, now=self.now)

    def test_candidate_requires_manifest_and_reset_is_explicit(self):
        with self.assertRaises(ValueError):
            self.apply(VOICE_AGENT_V2_ENABLED="true")
        self.apply(VOICE_AGENT_V2_ENABLED="true", VOICE_QUALITY_MANIFEST="e" * 64)
        self.assertEqual("true", self.env["voice"]["VOICE_AGENT_V2_ENABLED"])
        self.assertNotIn("VOICE_QUALITY_MANIFEST", self.env["voice"])
        self.assertEqual("e"*64, self.env["platform"]["VOICE_QUALITY_MANIFEST"])
        self.apply()
        self.assertEqual("", self.env["platform"]["VOICE_QUALITY_MANIFEST"])
        self.assertEqual("false", self.env["voice"]["VOICE_AGENT_V2_ENABLED"])

    def test_noncommercial_weather_requires_explicit_switch_and_clears_stale_values(self):
        self.apply(VOICE_DEV_OPEN_METEO_ENABLED="true")
        self.assertEqual("true", self.env["voice"]["VOICE_DEV_OPEN_METEO_ENABLED"])
        self.assertNotIn("VOICE_DEV_OPEN_METEO_ENABLED", self.env["trade"])
        self.apply()
        self.assertEqual("false", self.env["voice"]["VOICE_DEV_OPEN_METEO_ENABLED"])
        with self.assertRaises(ValueError):
            self.apply(VOICE_DEV_OPEN_METEO_ENABLED="yes")

    def test_example_keeps_queries_and_disables_external_calls_and_actions(self):
        path = Path(__file__).resolve().parents[1] / "deploy" / "voice-agent129.env.example"
        values = dict(line.split("=", 1) for line in path.read_text(encoding="utf-8").splitlines()
                      if line.strip() and not line.startswith("#"))
        self.apply(**values)
        self.assertEqual("true", self.env["voice"]["VOICE_ENABLED"])
        self.assertNotIn("VOICE_MODEL", self.env["voice"])
        self.assertNotIn("VOICE_FLASH_MODEL", self.env["voice"])
        self.assertEqual("", self.env["voice"]["VOICE_MODEL_ENDPOINT"])
        self.assertEqual("", self.env["voice"]["ROAMLY_DEEPSEEK_FREE_ONLY"])
        self.assertEqual("default", self.env["platform"]["ROAMLY_AI_EXPECTED_INSTANCES"])
        self.assertEqual("", self.env["voice"]["VOICE_VERIFIED_FREE_FEATURES"])
        self.assertEqual("0", self.env["voice"]["VOICE_FREE_DAILY_REQUESTS"])
        self.assertNotIn("DASHSCOPE_API_KEY", self.env["voice"])
        self.assertNotIn("AMAP_WEB_KEY", self.env["voice"])
        self.assertEqual("false", self.env["trade"]["VOICE_ACTIONS_ENABLED"])
        self.assertEqual("3", self.env["trade"]["SPRING_DATA_REDIS_DATABASE"])
        self.assertEqual("0", self.env["trade"]["VOICE_LEASE_DATABASE"])
        self.assertNotIn("SPRING_DATASOURCE_HIKARI_CONNECTION_INIT_SQL", self.env["trade"])
        self.assertIn("sessionVariables=time_zone=%27%2B08:00%27", self.env["trade"]["SPRING_DATASOURCE_URL"])
        for domain in ("identity", "trade", "product", "platform"):
            self.assertEqual("true", self.env[domain]["SPRING_FLYWAY_VALIDATE_ON_MIGRATE"])
            self.assertEqual("true", self.env[domain]["SPRING_FLYWAY_CLEAN_DISABLED"])
            self.assertEqual("false", self.env[domain]["SPRING_FLYWAY_BASELINE_ON_MIGRATE"])
        self.assertEqual([
            ("voice", "-", "voice-identity-v2",
             "identity.consumer.verify identity.memory.read identity.memory.express"),
            ("voice", "-", "voice-identity-v3",
             "identity.consumer.verify identity.memory.read identity.memory.express identity.history.read identity.history.write"),
            ("identity", "LEARNING", "identity-learning-v1", "trade.learning.read"),
            ("voice", "AI", "voice-platform-ai-v1", "platform.ai.sync", "ROAMLY_AI_TRUSTED_KEYS"),
            ("platform", "RETENTION", "platform-retention-v1", "identity.retention.preview"),
        ], self.pairs)

    def test_incompatible_redis_db_fails_before_pair_generation(self):
        self.env["identity"]["SPRING_DATA_REDIS_DATABASE"] = "5"
        with self.assertRaises(ValueError):
            self.apply()
        self.assertFalse(self.pairs)

    def test_preserves_existing_trade_time_zone(self):
        url = "jdbc:mysql://mysql:3306/roamly_trade?sessionVariables=time_zone=%27%2B08:00%27"
        self.env["trade"]["SPRING_DATASOURCE_URL"] = url
        self.apply()
        self.assertEqual(url, self.env["trade"]["SPRING_DATASOURCE_URL"])

    def test_expiry_and_daily_limit_are_checked_before_allowing_actions(self):
        values = dict(VOICE_VERIFIED_FREE_FEATURES="PLUS", VOICE_FREE_DAILY_REQUESTS="1",
                      VOICE_FREE_UNTIL="2026-01-02T00:00:00Z", DASHSCOPE_API_KEY="test-only",
                      VOICE_ACTIONS_ENABLED="true")
        for changed in ({"VOICE_FREE_DAILY_REQUESTS": "0"},
                        {"VOICE_FREE_UNTIL": "2026-01-01T00:00:59Z"},
                        {"DASHSCOPE_API_KEY": ""}, {"VOICE_VERIFIED_FREE_FEATURES": "FLASH"},
                        {"VOICE_VERIFIED_FREE_FEATURES": "PLUS,ROUTE"},
                        {"VOICE_VERIFIED_FREE_FEATURES": "PLUS,OTHER"},
                        {"VOICE_ENABLED": "false"}, {"DB_PASSWORD": "forbidden"}):
            with self.subTest(changed=changed), self.assertRaises(ValueError):
                self.apply(**(values | changed))
            self.assertFalse(self.pairs)
        # The old provider window does not authorize the new text model.
        with self.assertRaises(ValueError):
            self.apply(**values, VOICE_ENABLED="true")
        text = dict(ROAMLY_DEEPSEEK_FREE_ONLY="deepseek-v4.1-flash-1214",
                    ROAMLY_DEEPSEEK_VERIFIED_UNTIL="2026-01-02T00:00:00Z",

                    VOICE_MODEL_ENDPOINT="https://workspace.example.invalid/generation",
                    DASHSCOPE_API_KEY="test-only", VOICE_ACTIONS_ENABLED="true")
        for changed in ({"ROAMLY_DEEPSEEK_FREE_ONLY": "alias"}, {"DASHSCOPE_API_KEY": ""},
                        {"ROAMLY_DEEPSEEK_VERIFIED_UNTIL": "2026-01-01T00:00:30Z"}):
            with self.subTest(changed=changed), self.assertRaises(ValueError):
                self.apply(**(text | changed))
        self.apply(**text, VOICE_ENABLED="true")
        self.assertNotIn("DASHSCOPE_API_KEY", self.env["platform"])
        self.assertNotIn("ROAMLY_QUOTA_TOKEN", self.env["trade"])
        self.assertNotIn("ROAMLY_QUOTA_TOKEN", self.env["platform"])
        self.assertIn("ROAMLY_DEEPSEEK_FREE_ONLY", self.env["voice"])
        self.assertEqual("true", self.env["trade"]["VOICE_ACTIONS_ENABLED"])
        self.assertNotIn("DASHSCOPE_API_KEY", self.env["trade"])
        self.assertNotIn("DASHSCOPE_API_KEY", self.env["identity"])


if __name__ == "__main__":
    unittest.main()
