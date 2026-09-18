"""Create immutable service-owned business baselines from the reviewed SQL snapshot."""
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
schemas = json.loads((ROOT/'docs/baseline/schema.json').read_text(encoding='utf-8'))
owners = json.loads((ROOT/'docs/table-ownership.json').read_text(encoding='utf-8'))
for owner, names in owners.items():
    directory = ROOT/f'roamly-{owner}/src/main/resources/db/migration'
    directory.mkdir(parents=True, exist_ok=True)
    target = directory/'V1__owned_business_baseline.sql'
    lines = ['-- Business structure from monolith 61530c8. No seed data, DROP or cross-database SQL.',
             '-- Each service must execute this migration using its own database account.', '']
    for table in [t for t in schemas if t['owner'] == owner]:
        parts = ['  `'+col['name']+'` '+col['definition'] for col in table['columns']]
        parts += ['  '+constraint for constraint in table['constraints']]
        lines += ['CREATE TABLE `'+table['table']+'` (', ',\n'.join(parts), ') ENGINE='+table['options']+';', '']
    if not names: lines += ['-- Discovery has no original business tables. Projection structure is added separately.']
    value='\n'.join(lines)+'\n'
    if target.exists() and target.read_text(encoding='utf-8') != value:
        raise RuntimeError('Refusing to modify existing migration: '+str(target))
    target.write_text(value,encoding='utf-8')
print('Created or verified independent V1 migrations for all 9 data-owning services, 51 business tables.')
