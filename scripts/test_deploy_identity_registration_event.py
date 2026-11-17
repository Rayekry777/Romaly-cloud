import json
import sys
from pathlib import Path
import unittest


SCRIPTS = Path(__file__).resolve().parent
sys.path.insert(0, str(SCRIPTS))
import deploy_identity_registration_event as subject


class IdentityRegistrationEventDeploymentTest(unittest.TestCase):
    def test_minimal_payload_accepts_only_string_user_id(self):
        self.assertTrue(subject.validate_payload('{"userId":"42"}', "42"))
        for invalid in ({"userId": 42}, {"userId": "42", "phone": "13800000000"}, {}):
            with self.subTest(invalid=invalid), self.assertRaises(AssertionError):
                subject.validate_payload(json.dumps(invalid), "42")

    def test_pointer_merge_preserves_later_verified_fields(self):
        previous = {"avatarVerified": True, "identityAuditDeliveryJobVerified": True,
                    "gitSha": "old", "registrationEventVerified": False}
        result = {"eventIds": ["event-1", "event-2"]}
        merged = subject.merge_evidence(previous, sha="new", image_id="sha256:new",
                                        release="/verified/release", verified_at="now", result=result)
        self.assertTrue(merged["avatarVerified"])
        self.assertTrue(merged["identityAuditDeliveryJobVerified"])
        self.assertTrue(merged["registrationEventVerified"])
        self.assertEqual(["event-1", "event-2"], merged["registrationEventIds"])

    def test_dirty_scope_does_not_include_unreviewed_product_script(self):
        self.assertNotIn("scripts/deploy_product_delete.py", subject.SOURCES)
        self.assertIn("scripts/deploy_identity_registration_event.py", subject.SOURCES)
        self.assertIn("scripts/test_deploy_identity_registration_event.py", subject.SOURCES)


if __name__ == "__main__":
    unittest.main()
