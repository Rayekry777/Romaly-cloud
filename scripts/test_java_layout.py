"""Regression checks for package drift and unsafe Spring scans introduced during refactors."""
from pathlib import Path
import tempfile
import unittest

from verify_java_layout import violations


class JavaLayoutTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)

    def source(self, path, text):
        target = self.root / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding='utf-8')

    def test_grouped_classes_and_application_are_allowed(self):
        for name, package in (
            ('TradeApplication', 'com.roamly.trade'),
            ('controller/OrderController', 'com.roamly.trade.controller'),
            ('service/impl/OrderServiceImpl', 'com.roamly.trade.service.impl'),
        ):
            self.source('roamly-trade/src/main/java/com/roamly/trade/' + name + '.java',
                        f'package {package}; class {name.split("/")[-1]} {{}}')
        self.assertEqual([], violations(self.root))

    def test_flat_service_and_mismatched_package_are_rejected(self):
        self.source('roamly-trade/src/main/java/com/roamly/trade/OrderController.java',
                    'package com.roamly.trade; class OrderController {}')
        self.source('roamly-trade/src/test/java/com/roamly/trade/BadTest.java',
                    'package com.roamly.trade.service; class BadTest {}')
        failures = '\n'.join(violations(self.root))
        self.assertIn('flat service root', failures)
        self.assertIn('Controller belongs in controller', failures)
        self.assertIn('package does not match directory', failures)

    def test_legacy_import_and_foreign_scan_are_rejected(self):
        self.source('roamly-trade/src/main/java/com/roamly/trade/config/AppConfiguration.java',
                    'package com.roamly.trade.config;\nimport com.ray.entity.Order;\n'
                    '@ComponentScan("com.roamly") class AppConfiguration {}')
        failures = '\n'.join(violations(self.root))
        self.assertIn('legacy com.ray', failures)
        self.assertIn('scans outside own service', failures)

    def test_shared_root_and_persistence_are_rejected(self):
        self.source('roamly-clients/src/main/java/com/roamly/clients/OrderClient.java',
                    'package com.roamly.clients; class OrderClient {}')
        self.source('roamly-api/src/main/java/com/roamly/api/trade/Order.java',
                    'package com.roamly.api.trade; @TableName("voucher_order") class Order {}')
        failures = '\n'.join(violations(self.root))
        self.assertIn('requires a domain/responsibility directory', failures)
        self.assertIn('shared business persistence', failures)

    def test_stale_current_probe_is_rejected_but_historical_data_is_ignored(self):
        self.source('scripts/verify_rocketmq_tracing.py',
                    'SOURCE="roamly-identity/src/main/java/com/ray/Old.java"')
        self.source('docs/verification/snapshot.java', 'package com.ray; class Old {}')
        failures = violations(self.root)
        self.assertEqual(1, len(failures), failures)
        self.assertIn('missing source path', failures[0])

    def test_legacy_resource_reference_is_rejected(self):
        self.source('roamly-trade/src/main/resources/mappers/order.xml',
                    '<mapper namespace="com.ray.mapper.OrderMapper"/>')
        self.assertIn('legacy resource', '\n'.join(violations(self.root)))

    def test_concatenated_stale_java_test_path_is_rejected(self):
        self.source('roamly-trade/src/test/java/com/roamly/trade/repository/OrderTest.java',
                    'package com.roamly.trade.repository; class OrderTest { '
                    'String source="src/main/java/com/roamly/trade/" + "Order.java"; }')
        self.assertIn('missing test source reference', '\n'.join(violations(self.root)))


if __name__ == '__main__':
    unittest.main()
