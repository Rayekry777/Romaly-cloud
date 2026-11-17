"""Contract tests for the nine-service disposable Flyway gate."""
from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[1]
SOURCE = (ROOT / "scripts/verify_flyway_empty_databases.py").read_text(encoding="utf-8")
JAVA = (ROOT / "scripts/VerifyFreshServiceMigrations.java").read_text(encoding="utf-8")


class FreshFlywayGateTest(unittest.TestCase):
    def test_targets_are_exact_disposable_names(self):
        self.assertIn("DATABASE_PATTERN.fullmatch(database)", SOURCE)
        self.assertIn("ACCOUNT_PATTERN.fullmatch(account)", SOURCE)
        self.assertIn('secrets.token_hex(5)', SOURCE)

    def test_cleanup_is_exact_and_finally_guarded(self):
        self.assertIn("finally:", SOURCE)
        self.assertIn('cursor.execute(f"DROP DATABASE `{database}`")', SOURCE)
        self.assertIn('cursor.execute("DROP USER %s@%s", (account, "%"))', SOURCE)
        self.assertNotIn("DROP DATABASE IF EXISTS", SOURCE)

    def test_each_service_uses_least_privilege_account(self):
        self.assertIn("GRANT ALL PRIVILEGES ON `{database}`.*", SOURCE)
        self.assertIn("FRESH_DB_PASSWORD", JAVA)
        self.assertIn("cleanDisabled(true)", JAVA)

    def test_gate_checks_tables_versions_and_foreign_denial(self):
        self.assertIn("actual != expected", SOURCE)
        self.assertIn("latest_source_version(owner)", SOURCE)
        self.assertIn("error.args[0] != 1142", SOURCE)

    def test_evidence_never_contains_credentials_or_disposable_names(self):
        evidence_block = SOURCE[SOURCE.index('return {\n        "verifiedAt"'):]
        self.assertNotIn('password', evidence_block.lower())
        self.assertNotIn('database =', evidence_block)
        self.assertIn('"credentialsExposed": False', evidence_block)


if __name__ == "__main__":
    unittest.main()
