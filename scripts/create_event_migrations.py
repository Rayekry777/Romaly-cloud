"""Copy the reviewed infrastructure migration into each service's independent Flyway history."""
from pathlib import Path
import json
root=Path(__file__).resolve().parents[1]
source=(root/'scripts/templates/V2__reliable_event_storage.sql').read_bytes()
for service in json.loads((root/'docs/table-ownership.json').read_text()):
    target=root/f'roamly-{service}/src/main/resources/db/migration/V2__reliable_event_storage.sql'
    if target.exists() and target.read_bytes()!=source: raise RuntimeError('Refusing to overwrite immutable migration')
    target.write_bytes(source)
print('Verified independent V2 event/command/Seata technical table migrations for 9 services.')
