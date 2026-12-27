"""Fail fast on foreign table/entity ownership, cross-database SQL and direct domain-module dependencies."""
from pathlib import Path
import json
import re
import xml.etree.ElementTree as ET

ROOT=Path(__file__).resolve().parents[1]
TECHNICAL={'undo_log','event_outbox','event_consumption','command_deduplication','flyway_schema_history'}
PROJECTIONS={'shop_discovery_projection','product_discovery_projection','discovery_projection_checkpoint'}
SERVICE_TECHNICAL={owner:set(tables) for owner,tables in json.loads(
    (ROOT/'docs/service-technical-tables.json').read_text(encoding='utf-8')).items()}


def violations(root):
    ownership=json.loads((root/'docs/table-ownership.json').read_text(encoding='utf-8'))
    service_technical_path=root/'docs/service-technical-tables.json'
    service_technical={owner:set(tables) for owner,tables in json.loads(
        service_technical_path.read_text(encoding='utf-8')).items()} \
        if service_technical_path.exists() else {}
    business={table for tables in ownership.values() for table in tables}
    errors=[]
    namespaces={'m':'http://maven.apache.org/POM/4.0.0'}
    # Voice is stateless with respect to SQL. Enforce module boundaries without creating a database.
    for owner,tables in {**ownership,'voice':[]}.items():
        allowed=(set(tables)|TECHNICAL|service_technical.get(owner,set())
                 |(PROJECTIONS if owner=='discovery' else set()))
        if owner=='voice':
            allowed=set()
        directory=root/f'roamly-{owner}'
        if owner=='voice' and not directory.exists():
            continue
        pom=ET.parse(directory/'pom.xml')
        for dependency in pom.findall('.//m:dependencies/m:dependency',namespaces):
            group=dependency.findtext('m:groupId',namespaces=namespaces)
            artifact=dependency.findtext('m:artifactId',namespaces=namespaces)
            if group=='com.roamly' and artifact not in {'roamly-api','roamly-infrastructure','roamly-clients'}:
                errors.append(f'{owner}: forbidden domain dependency {artifact}')
        for file in (directory/'src/main').rglob('*'):
            if file.suffix not in {'.java','.sql','.xml'}: continue
            source=file.read_text(encoding='utf-8-sig')
            relative=file.relative_to(root).as_posix()
            for table in re.findall(r'@TableName\s*\(\s*(?:value\s*=\s*)?"([^".]+)"',source):
                if table not in allowed: errors.append(f'{relative}: foreign entity table {table}')
            for table in re.findall(r'(?i)CREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?`?([a-z][a-z0-9_]*)`?',source):
                if table not in allowed: errors.append(f'{relative}: foreign migration table {table}')
            sql=re.sub(r'/\*.*?\*/|//[^\n]*|--[^\n]*','',source,flags=re.S)
            for operation,table in re.findall(r'(?i)\b(FROM|JOIN|UPDATE|INTO)\s+`?([a-z][a-z0-9_]*)`?',sql):
                if table in business and table not in allowed:
                    errors.append(f'{relative}: foreign {operation.upper()} table {table}')
            if re.search(r'(?i)\b(?:FROM|JOIN|UPDATE|INTO)\s+`?roamly_[a-z_]+`?\s*\.',sql):
                errors.append(f'{relative}: qualified cross-database SQL is forbidden')
    for shared in ('roamly-api','roamly-infrastructure','roamly-clients'):
        for file in (root/shared/'src/main').rglob('*.java'):
            source=file.read_text(encoding='utf-8')
            if re.search(r'\bpackage\s+[\w.]+\.(?:entity|mapper)(?:\.|;)|@TableName\b',source):
                errors.append(f'{file.relative_to(root)}: shared business entity/mapper is forbidden')
    return errors


if __name__=='__main__':
    errors=violations(ROOT)
    if errors: raise SystemExit('\n'.join(errors))
    print('PASS: service-owned SQL/entities, isolated migrations and common-only Maven dependencies.')
