import unittest

from alloy_positions import valid_positions


class AlloyPositionsTest(unittest.TestCase):

    def test_accepts_empty_and_mapping_documents(self):
        self.assertTrue(valid_positions(''))
        self.assertTrue(valid_positions('positions: {}\n'))
        self.assertTrue(valid_positions('"/var/lib/docker/containers/a.log": "123"\n'))

    def test_rejects_truncated_or_sequence_documents(self):
        self.assertFalse(valid_positions('positions: [\n'))
        self.assertFalse(valid_positions('- one\n- two\n'))


if __name__ == '__main__':
    unittest.main()
