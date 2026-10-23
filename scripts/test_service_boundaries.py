"""Negative regression checks for the architectural guard, using a disposable minimal repository."""
import json
from pathlib import Path
import tempfile
import unittest
from verify_service_boundaries import SERVICE_TECHNICAL, violations


class BoundariesTest(unittest.TestCase):
    def test_review_media_recovery_table_is_platform_local_only(self):
        self.assertEqual({'platform'}, {owner for owner, tables in SERVICE_TECHNICAL.items()
                                       if 'media_review_binding_state' in tables})
        self.assertEqual({'platform'}, {owner for owner, tables in SERVICE_TECHNICAL.items()
                                       if 'business_media_voucher_binding_state' in tables})

    def test_foreign_entity_join_schema_and_direct_dependency_are_rejected(self):
        with tempfile.TemporaryDirectory() as temporary:
            root=Path(temporary); (root/'docs').mkdir()
            (root/'docs/table-ownership.json').write_text(json.dumps({'identity':['user'],'trade':['voucher_order']}))
            for owner in ('identity','trade'):
                directory=root/f'roamly-{owner}'; (directory/'src/main/java').mkdir(parents=True)
                (directory/'pom.xml').write_text('<project xmlns="http://maven.apache.org/POM/4.0.0"><dependencies/></project>')
            self.assertEqual([],violations(root))
            (root/'roamly-identity/src/main/java/Forbidden.java').write_text(
                '@TableName("voucher_order") class Forbidden {}\n'
                'String sql="SELECT * FROM user u JOIN voucher_order v ON u.id=v.user_id";\n'
                'String other="UPDATE roamly_trade.voucher_order SET status=1";')
            (root/'roamly-identity/pom.xml').write_text('<project xmlns="http://maven.apache.org/POM/4.0.0"><dependencies><dependency><groupId>com.roamly</groupId><artifactId>roamly-trade</artifactId></dependency></dependencies></project>')
            failures=violations(root)
            for expected in ('foreign entity','foreign JOIN','cross-database SQL','forbidden domain dependency'):
                self.assertTrue(any(expected in failure for failure in failures),failures)


if __name__=='__main__': unittest.main()
