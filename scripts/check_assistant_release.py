"""CI release check for the trusted candidate report. Never writes evidence."""
from pathlib import Path
import json
import os
import re
import shutil
import subprocess
import sys

root = Path(__file__).resolve().parents[1]
cases = json.loads((root / 'docs/assistant-cases.json').read_text(encoding='utf-8'))
if [c['id'] for c in cases] != [f'C{i:03}' for i in range(1, 121)]:
    sys.exit('BLOCK: invalid scenario catalog')
if not re.fullmatch(r'[a-f0-9]{64}', os.environ.get('ASSISTANT_EXPECTED_BINDING', '')):
    sys.exit('BLOCK: missing trusted ASSISTANT_EXPECTED_BINDING')
report = Path(os.environ.get('ASSISTANT_REPORT', ''))
if not report.is_absolute() or report.is_symlink() or not report.is_file():
    sys.exit('BLOCK: missing ASSISTANT_REPORT')
cmd = [shutil.which('mvn') or 'mvn', '-B', '-ntp', '-pl', 'roamly-platform', '-am', 'test',
       '-Dtest=AssistantQualityTest#releaseEvidence', '-Dassistant.release=true',
       '-Dsurefire.failIfNoSpecifiedTests=false', '-DskipTests=false']
output = subprocess.run(cmd, cwd=root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
if output.returncode or not re.search(rb'Tests run: 1, Failures: 0, Errors: 0, Skipped: 0,.*AssistantQualityTest', output.stdout):
    sys.stderr.buffer.write(output.stdout[-3000:])
    sys.exit('BLOCK: release evidence failed or was not executed')
print('PASS: candidate evidence verified')
