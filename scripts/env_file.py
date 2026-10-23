"""Small helpers for deployment environment files without exposing values."""


def parse_env(content):
    """Parse non-comment KEY=VALUE lines while preserving values after the first equals sign."""
    return dict(line.split('=', 1) for line in content.splitlines()
                if line and not line.startswith('#') and '=' in line)
