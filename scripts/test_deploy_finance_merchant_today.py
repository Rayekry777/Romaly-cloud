"""Offline regression tests for merchant daily finance deployment metadata."""
from pathlib import Path
import sys
import unittest

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'scripts'))

from deploy_finance_merchant_today import merge_deployment_evidence


class MergeDeploymentEvidenceTest(unittest.TestCase):

    def test_finance_capability_does_not_regress_later_migration_or_scope(self):
        current = {
            'databaseMigration': 'V9',
            'flywayVersions': [str(value) for value in range(1, 10)],
            'notImplemented': ['resource exports'],
            'notVerified': ['process kill'],
            'latestChecks': ['execution lease database clock'],
        }

        merged = merge_deployment_evidence(
            current, name='finance', sha='a' * 40,
            image_id='sha256:' + 'b' * 64, release='/release',
            verified_at='2026-11-16T00:00:00+00:00', checks=['daily summary'])

        self.assertEqual('V9', merged['databaseMigration'])
        self.assertEqual([str(value) for value in range(1, 10)],
                         merged['flywayVersions'])
        self.assertEqual(['resource exports'], merged['notImplemented'])
        self.assertEqual(['process kill'], merged['notVerified'])
        self.assertEqual(['execution lease database clock'], merged['latestChecks'])
        self.assertTrue(merged['merchantTodayFinanceImplemented'])

    def test_trade_scope_is_not_appended_on_repeated_deployment(self):
        current = {'scope': 'trade aggregate; finance daily summary read'}

        first = merge_deployment_evidence(
            current, name='trade', sha='a' * 40,
            image_id='sha256:' + 'b' * 64, release='/release',
            verified_at='2026-11-16T00:00:00+00:00', checks=['daily summary'])
        second = merge_deployment_evidence(
            first, name='trade', sha='c' * 40,
            image_id='sha256:' + 'd' * 64, release='/release-2',
            verified_at='2026-11-16T01:00:00+00:00', checks=['daily summary'])

        self.assertEqual(current['scope'], second['scope'])
        self.assertTrue(second['financeDailySummaryImplemented'])


if __name__ == '__main__':
    unittest.main()
