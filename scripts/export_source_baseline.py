"""Export compiled HTTP mappings and schema evidence from a fixed monolith commit."""
import hashlib
import json
import re
import subprocess
import xml.etree.ElementTree as ET
from pathlib import Path

root = Path(__file__).resolve().parents[1]
source = root.parent / 'Roamly'
baseline = root / 'docs/baseline'
baseline.mkdir(parents=True, exist_ok=True)
runtime = root / '.runtime'
runtime.mkdir(exist_ok=True)
sha = subprocess.check_output(['git', '-C', str(source), 'rev-parse', 'HEAD'], text=True).strip()
if not sha.startswith('61530c8'):
    raise SystemExit('Monolith HEAD changed; baseline must be explicitly reviewed.')
if subprocess.check_output(['git', '-C', str(source), 'status', '--porcelain'], text=True).strip():
    raise SystemExit('Monolith has uncommitted changes; cannot claim a commit-exact baseline.')
report = source / 'ray-server/target/surefire-reports/TEST-com.ray.shared.contract.ControllerMappingContractTest.xml'
props = {p.attrib['name']: p.attrib['value'] for p in ET.parse(report).findall('./properties/property')}
classpath = props['java.class.path']
args = runtime / 'export-java.args'
args.write_text('-cp\n"' + classpath.replace('\\', '/') + '"\n"' + (root / 'scripts/ExportControllerMappings.java').as_posix() + '"\n"' + (baseline / 'operations.json').as_posix() + '"\n', encoding='utf-8')
subprocess.run(['java', '@' + str(args)], check=True, cwd=root)
sqlpath = source / 'ray-server/src/main/resources/schema-init.sql'
sql = sqlpath.read_text(encoding='utf-8-sig')
owners = json.loads((root / 'docs/table-ownership.json').read_text())
inverse = {t: s for s, tables in owners.items() for t in tables}
schemas = []
for match in re.finditer(r'CREATE TABLE\s+`([^`]+)`\s*\((.*?)\)\s*ENGINE\s*=\s*(.*?);', sql, re.S):
    table, body, options = match.groups()
    columns = []
    constraints = []
    for line in body.splitlines():
        line = line.strip().rstrip(',')
        column = re.match(r'`([^`]+)`\s+(.*)', line)
        if column: columns.append({'name': column[1], 'definition': column[2]})
        elif line: constraints.append(line)
    schemas.append({'table': table, 'owner': inverse[table], 'columns': columns, 'constraints': constraints, 'options': options})
assert len(schemas) == 51
(baseline / 'schema.json').write_text(json.dumps(schemas, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
fixture_sources = [source / 'docs/project-details' / name for name in ['后端功能与接口细节说明.md', '数据库表结构与开发数据说明.md', '计费、补贴与结算计算细节.md', '退款客服与资金结算业务细节.md']]
for p in fixture_sources:
    (baseline / p.name).write_bytes(p.read_bytes())
manifest = {'sourceCommit': sha, 'kind': 'SOURCE_EVIDENCE_NOT_RUNTIME_OPENAPI', 'sourceFiles': {str(p.relative_to(source)).replace('\\', '/'): hashlib.sha256(p.read_bytes()).hexdigest() for p in [sqlpath, *fixture_sources]}, 'businessTableCount': len(schemas), 'runtimeOpenApi': '未实现'}
(baseline / 'manifest.json').write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
print('Exported schema definitions, constraints and original business documents; runtime capture still required.')
