"""Generate the executable route ownership resource from the reviewed monolith inventory."""
import json
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
source=json.loads((ROOT/'docs/baseline/operations.json').read_text(encoding='utf-8'))
for file in ('gateway-aliases.json','voice-operations.json','ai-admin-operations.json'):
    source.extend(json.loads((ROOT/'docs/baseline'/file).read_text(encoding='utf-8')))
if len({(o['method'],o['path']) for o in source})!=len(source) or len({o['operationId'] for o in source})!=len(source):
    raise ValueError('Duplicate gateway route')
source.sort(key=lambda o: (o['path'],o['method']))
target=ROOT/'roamly-gateway/src/main/resources/routes/operations.json'
target.parent.mkdir(parents=True,exist_ok=True)
target.write_text(json.dumps([{k:o[k] for k in ('method','path','operationId','owner')} for o in source],
    ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
print('Generated '+str(len(source))+' operation-level gateway routes.')
