"""Validate and preserve Alloy Docker log positions during recovery."""
from datetime import datetime, timezone

import yaml


POSITIONS = '/var/lib/alloy/data/loki.source.docker.roamly/positions.yml'


def valid_positions(content):
    """Return whether persisted positions are an empty or mapping YAML document."""
    try:
        value = yaml.safe_load(content)
    except yaml.YAMLError:
        return False
    return value is None or isinstance(value, dict)


def archive_invalid_positions(ssh, image, read_output, execute):
    """Archive an invalid positions file and let Alloy rebuild only its cursor state."""
    content = read_output(
        ssh,
        f"docker run --rm --entrypoint /bin/sh "
        f"-v roamly-cloud_alloy-data:/var/lib/alloy/data {image} "
        f"-c 'if [ -f {POSITIONS} ]; then cat {POSITIONS}; fi'")
    if not content or valid_positions(content):
        return None
    stamp = datetime.now(timezone.utc).strftime('%Y%m%dT%H%M%SZ')
    archive = f'/var/lib/alloy/data/recovery/positions-corrupt-{stamp}.yml'
    command = (
        f"docker run --rm --user 0 --entrypoint /bin/sh "
        f"-v roamly-cloud_alloy-data:/var/lib/alloy/data {image} "
        f"-c 'mkdir -p /var/lib/alloy/data/recovery && "
        f"mv {POSITIONS} {archive} && chown -R 473:473 /var/lib/alloy/data'")
    if execute(ssh, command):
        raise RuntimeError('Invalid Alloy positions file could not be archived')
    return archive
