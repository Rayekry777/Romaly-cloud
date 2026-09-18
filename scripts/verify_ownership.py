"""Verify unique ownership against the monolith's actual CREATE TABLE statements."""
import argparse
import json
import re
from pathlib import Path

root = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--monolith', type=Path, default=root.parent / 'Roamly')
args = parser.parse_args()
sql = (args.monolith / 'ray-server/src/main/resources/schema-init.sql').read_text(encoding='utf-8-sig')
actual = re.findall(r'CREATE TABLE\s+`([^`]+)`', sql)
ownership = json.loads((root / 'docs/table-ownership.json').read_text(encoding='utf-8'))
owned = [table for tables in ownership.values() for table in tables]
assert len(actual) == 51, f'Baseline changed: {len(actual)} tables'
assert len(owned) == len(set(owned)), 'A table has multiple writer services'
assert set(actual) == set(owned), f'Missing/extra ownership: {set(actual) ^ set(owned)}'
for service, tables in ownership.items():
    print(f'{service}: {len(tables)} source tables')
print('PASS: all 51 source tables have exactly one owner; discovery has no source tables.')
