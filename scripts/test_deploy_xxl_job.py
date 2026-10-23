"""Regression tests for safe XXL-JOB schema initialization and recovery."""
import unittest

from deploy_xxl_job import DEPLOY, EXPECTED_TABLES, recovery_statements


class XxlJobSchemaRecoveryTest(unittest.TestCase):
    """Verify empty, complete, partial and unexpected schema handling."""

    def test_empty_database_uses_full_pinned_schema(self):
        selected = recovery_statements(DEPLOY / 'tables_xxl_job.sql', [])
        self.assertGreater(len(selected), len(EXPECTED_TABLES))
        self.assertTrue(any(statement.startswith('INSERT INTO `xxl_job_user`') for statement in selected))

    def test_complete_database_executes_nothing(self):
        self.assertEqual([], recovery_statements(DEPLOY / 'tables_xxl_job.sql', EXPECTED_TABLES))

    def test_partial_database_creates_only_missing_table(self):
        existing = [table for table in EXPECTED_TABLES if table != 'xxl_job_log']
        selected = recovery_statements(DEPLOY / 'tables_xxl_job.sql', existing)
        self.assertEqual(1, len(selected))
        self.assertTrue(selected[0].startswith('CREATE TABLE `xxl_job_log`'))

    def test_unexpected_table_is_rejected(self):
        with self.assertRaisesRegex(RuntimeError, 'unexpected tables'):
            recovery_statements(DEPLOY / 'tables_xxl_job.sql', ['untrusted_table'])


if __name__ == '__main__':
    unittest.main()
