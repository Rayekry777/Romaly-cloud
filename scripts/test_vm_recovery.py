"""Regression gates for post-reboot release and exposure drift."""
import copy
import unittest

from verify_vm_recovery import SERVICES, INFRA, operations, validate_snapshot


class VmRecoveryTest(unittest.TestCase):
    def setUp(self):
        self.manifests = {name: {'imageId': 'sha256:' + name} for name in SERVICES}
        self.containers = {name: {'running': True, 'health': 'healthy', 'oomKilled': False,
            'readOnlyRoot': True, 'imageId': 'sha256:' + name, 'ports': {}}
            for name in (*SERVICES, *INFRA)}
        self.containers['gateway']['ports'] = {'8080/tcp': [
            {'HostIp': '0.0.0.0', 'HostPort': '18080'},
            {'HostIp': '::', 'HostPort': '18080'}]}

    def test_ipv4_and_ipv6_gateway_bindings_are_one_allowed_endpoint(self):
        self.assertEqual([], validate_snapshot(self.containers, self.manifests))

    def test_stale_image_cannot_pass_even_if_healthy(self):
        self.containers['product']['imageId'] = 'sha256:older'
        self.assertIn('product: differs from authoritative release image',
                      validate_snapshot(self.containers, self.manifests))

    def test_unexpected_container_cannot_publish_middleware(self):
        self.containers['extra'] = copy.deepcopy(self.containers['mysql'])
        self.containers['extra']['ports'] = {'3306/tcp': [{'HostPort': '3306'}]}
        self.assertIn('Published ports differ from Gateway-only 18080 contract',
                      validate_snapshot(self.containers, self.manifests))

    def test_running_application_requires_real_healthcheck(self):
        self.containers['support']['health'] = None
        self.assertIn('support: application health check required',
                      validate_snapshot(self.containers, self.manifests))

    def test_missing_service_and_oom_fail_closed(self):
        del self.containers['finance']
        self.containers['merchant']['oomKilled'] = True
        errors = validate_snapshot(self.containers, self.manifests)
        self.assertIn('finance: missing container', errors)
        self.assertIn('merchant: OOM reported', errors)

    def test_openapi_path_metadata_is_not_an_operation(self):
        document = {'paths': {'/v1/cities': {'parameters': [], 'summary': 'Cities',
            'get': {'operationId': 'listCities'}}}}
        self.assertEqual({('get', '/v1/cities', 'listCities')}, operations(document))


if __name__ == '__main__':
    unittest.main()
