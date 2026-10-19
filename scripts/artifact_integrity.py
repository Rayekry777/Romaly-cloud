"""Reject a Boot application JAR that embeds stale local reactor dependencies."""
from hashlib import sha256
from io import BytesIO
from pathlib import Path
from zipfile import ZipFile


_IGNORED_ENTRIES = {
    'META-INF/MANIFEST.MF',
}


def _archive_content_digest(source):
    """Hash entry names and bytes while ignoring ZIP timestamps and manifest build metadata."""
    digest = sha256()
    with ZipFile(source) as archive:
        names = sorted(
            name for name in archive.namelist()
            if not name.endswith('/') and name not in _IGNORED_ENTRIES)
        for name in names:
            digest.update(len(name).to_bytes(4, 'big'))
            digest.update(name.encode('utf-8'))
            content = archive.read(name)
            digest.update(len(content).to_bytes(8, 'big'))
            digest.update(content)
    return digest.digest()


def require_embedded_dependencies(application_jar, dependency_jars):
    """Require every local dependency JAR to match the copy inside the Boot application."""
    application_jar = Path(application_jar)
    dependencies = [Path(path) for path in dependency_jars]
    missing = [str(path) for path in [application_jar, *dependencies] if not path.is_file()]
    if missing:
        raise SystemExit('Package the committed reactor before deployment: ' + ', '.join(missing))

    with ZipFile(application_jar) as application:
        entries = set(application.namelist())
        for dependency in dependencies:
            nested_name = 'BOOT-INF/lib/' + dependency.name
            if nested_name not in entries:
                raise SystemExit(
                    f'{application_jar.name} does not embed required dependency {dependency.name}')
            nested_digest = _archive_content_digest(BytesIO(application.read(nested_name)))
            current_digest = _archive_content_digest(dependency)
            if nested_digest != current_digest:
                raise SystemExit(
                    f'{application_jar.name} embeds stale {dependency.name}; run a clean reactor package')
