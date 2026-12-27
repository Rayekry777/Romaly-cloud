"""Offline guard for current microservice Java packages; excludes monolith and historical evidence."""
from pathlib import Path
import re


ROOT = Path(__file__).resolve().parents[1]
DOMAINS = {
    'identity', 'merchant', 'platform', 'content', 'product',
    'trade', 'finance', 'support', 'discovery', 'voice',
}
ROLES = {
    'controller', 'service', 'repository', 'mapper', 'entity', 'dto', 'vo',
    'config', 'security', 'client', 'event', 'job', 'transaction', 'storage',
    'realtime', 'channel', 'result', 'utils', 'enums', 'exception',
}
SHARED = {
    'api': DOMAINS | {'event'},
    'clients': DOMAINS,
    'infrastructure': {'event', 'security', 'observability'},
}
CURRENT_PROBES = (
    'verify_merchant_rocketmq_tracing.py', 'verify_observability_final.py',
    'verify_rocketmq_tracing.py', 'verify_xxl_job_tracing.py',
)


def violations(root: Path) -> list[str]:
    """Return actionable errors without reading target outputs or modifying files."""
    errors = []
    for module in sorted(root.glob('roamly-*')):
        owner = module.name.removeprefix('roamly-')
        if owner not in DOMAINS | {'gateway'} | SHARED.keys():
            continue
        base = f'com.roamly.{owner}'
        for kind in ('main', 'test'):
            source_root = module / 'src' / kind / 'java'
            for path in sorted(source_root.rglob('*.java')):
                text = path.read_text(encoding='utf-8-sig')
                label = path.relative_to(root).as_posix()
                found = re.search(r'^\s*package\s+([\w.]+)\s*;', text, re.M)
                if not found:
                    errors.append(f'{label}: missing package declaration')
                    continue
                package = found[1]
                if path.relative_to(source_root).parent.as_posix() != package.replace('.', '/'):
                    errors.append(f'{label}: package does not match directory')
                if re.search(r'\bcom\.ray\b', text):
                    errors.append(f'{label}: legacy com.ray package reference')
                joined = re.sub(r'"\s*\+\s*"', '', text)
                for target in re.findall(r'src/(?:main|test)/java/[\w/]+\.java', joined):
                    if not (module / target).is_file():
                        errors.append(f'{label}: missing test source reference {target}')
                if package != base and not package.startswith(base + '.'):
                    errors.append(f'{label}: package must belong to {base}')
                    continue
                suffix = package.removeprefix(base).lstrip('.')
                role = suffix.split('.')[0] if suffix else ''
                if owner in SHARED:
                    if role not in SHARED[owner]:
                        errors.append(f'{label}: shared module requires a domain/responsibility directory')
                    if role in {'mapper', 'entity'} or '@TableName' in text:
                        errors.append(f'{label}: shared business persistence is forbidden')
                elif not suffix:
                    application = owner.title() + 'Application'
                    valid = path.stem == application if kind == 'main' else path.stem.startswith(application)
                    if not valid:
                        errors.append(f'{label}: flat service root; choose a responsibility directory')
                elif role not in ROLES:
                    errors.append(f'{label}: unknown responsibility directory {role}')
                if kind == 'main' and owner not in SHARED:
                    for ending, expected in (
                        ('Controller', 'controller'), ('ServiceImpl', 'service.impl'),
                        ('Repository', 'repository'), ('Mapper', 'mapper'),
                        ('Configuration', 'config'), ('Transaction', 'transaction'),
                    ):
                        if path.stem.endswith(ending) and not (
                            suffix == expected or suffix.startswith(expected + '.')
                        ):
                            errors.append(f'{label}: {ending} belongs in {expected}')
                    for annotation in ('ComponentScan', 'MapperScan', 'SpringBootApplication'):
                        for scan in re.findall(r'@' + annotation + r'\(([^)]*)\)', text, re.S):
                            for scanned in re.findall(r'"(com\.[\w.]+)"', scan):
                                if scanned != base and not scanned.startswith(base + '.'):
                                    errors.append(f'{label}: {annotation} scans outside own service')
        resources = module / 'src/main/resources'
        for path in resources.rglob('*'):
            if path.suffix in {'.yml', '.yaml', '.xml', '.properties'} and re.search(
                r'\bcom\.ray\b', path.read_text(encoding='utf-8-sig')
            ):
                errors.append(f'{path.relative_to(root).as_posix()}: legacy resource class reference')
    for name in CURRENT_PROBES:
        path = root / 'scripts' / name
        if not path.exists():
            continue
        for target in re.findall(
            r'roamly-[a-z]+/src/(?:main|test)/java/[\w/]+\.java',
            path.read_text(encoding='utf-8'),
        ):
            if not (root / target).is_file():
                errors.append(f'scripts/{name}: missing source path {target}')
    return errors


if __name__ == '__main__':
    failures = violations(ROOT)
    if failures:
        raise SystemExit('\n'.join(failures))
    print('PASS: package paths, service roles, shared modules, scan boundaries and current probes.')
