import unittest

from env_file import parse_env


class EnvFileTest(unittest.TestCase):

    def test_ignores_comments_blanks_and_malformed_lines(self):
        self.assertEqual({'A': 'one', 'B': 'two'}, parse_env(
            '# comment\r\nA=one\r\n\r\nmalformed\r\nB=two\r\n'))

    def test_preserves_equals_characters_inside_values(self):
        self.assertEqual({'TOKEN': 'left=right=='}, parse_env('TOKEN=left=right==\n'))


if __name__ == '__main__':
    unittest.main()
