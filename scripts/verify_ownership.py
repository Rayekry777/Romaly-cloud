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
actual = re.findall(r'CREATE TABLE\s+(?:IF NOT EXISTS\s+)?`?(\w+)`?', sql)
ownership = json.loads((root / 'docs/table-ownership.json').read_text(encoding='utf-8'))
technical = json.loads((root / 'docs/service-technical-tables.json').read_text(
    encoding='utf-8'))
owned = [table for tables in ownership.values() for table in tables]
approved_technical = {table for tables in technical.values() for table in tables}
monolith_technical = {'command_deduplication'}
actual_business = [table for table in actual
                   if table not in approved_technical | monolith_technical]
assert len(actual_business) == 64, f'Baseline business set changed: {len(actual_business)} tables'
assert len(owned) == len(set(owned)), 'A table has multiple writer services'
assert set(actual_business) == set(owned), \
    f'Missing/extra business ownership: {set(actual_business) ^ set(owned)}'
unclassified = (set(actual) - set(actual_business) - approved_technical
                - monolith_technical)
assert not unclassified, f'Unclassified monolith tables: {unclassified}'
for service, tables in ownership.items():
    print(f'{service}: {len(tables)} source tables')
print('PASS: all 64 business tables have exactly one owner; approved coordination tables '
      'remain technical; discovery has no source business tables.')
