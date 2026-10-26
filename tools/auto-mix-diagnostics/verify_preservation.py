"""Compare original dirty files and original client bytes against captured evidence."""
import hashlib
import json
import os
from pathlib import Path
import sqlite3
import subprocess

ROOT = Path(__file__).resolve().parents[2]
ART = ROOT / '_bmad-output/test-artifacts/auto-mix-timing-diagnostic-2026-10-25'
BASE = ART / 'baseline-complete'
ADB = Path(os.environ['LOCALAPPDATA']) / 'Android/Sdk/platform-tools/adb.exe'
result = {}
for path in (ART / 'baseline/untracked').rglob('*'):
    if path.is_file():
        relative = path.relative_to(ART / 'baseline/untracked')
        if str(relative).startswith('tools') or relative.name == 'spec-auto-mix-timing-diagnostic.md': continue
        result['original-untracked/' + str(relative)] = path.read_bytes() == (ROOT / relative).read_bytes()
initial_patch = (ART / 'baseline/git/dirty.patch').read_bytes()
tracked = subprocess.check_output(['git', 'diff', '--binary', 'HEAD', '--', 'sharedCore', '_bmad-output/implementation-artifacts/deferred-work.md', '_bmad-output/implementation-artifacts/sprint-status.yaml'], cwd=ROOT)
result['original-tracked-diff'] = tracked == initial_patch
for original in (BASE / 'android').rglob('*'):
    if original.is_file() and str(original.relative_to(BASE / 'android')).startswith(('files', 'shared_prefs', 'databases')):
        relative = original.relative_to(BASE / 'android').as_posix()
        current = subprocess.check_output([str(ADB), '-s', 'RFCY71NTX8Y', 'exec-out', 'run-as', 'com.ocbpautomixer.app', 'cat', relative])
        result['client/android/' + relative] = current == original.read_bytes()
for row in json.loads((BASE / 'manifest.json').read_text())['audio']:
    if row['target'] == 'desktop':
        current = Path(row['uri']).read_bytes()
    else:
        import urllib.parse
        path = '/sdcard/' + urllib.parse.unquote(row['uri']).rsplit('primary:', 1)[1]
        current = subprocess.check_output([str(ADB), '-s', 'RFCY71NTX8Y', 'exec-out', 'cat', path])
    result['audio/' + row['target'] + '/' + row['title']] = hashlib.sha256(current).hexdigest() == row['sha256']
desktop = Path.home() / '.ocbp_auto_mixer'
result['client/desktop/config'] = (desktop / 'config.json').read_bytes() == (BASE / 'desktop/config.json').read_bytes()
def dump(path):
    with sqlite3.connect(path.as_uri() + '?mode=ro', uri=True) as db:
        return '\n'.join(db.iterdump())
result['client/desktop/database-logical'] = dump(desktop / 'ocbp_auto_mixer.db') == dump(BASE / 'desktop/ocbp_auto_mixer.db')
(ART / 'preservation.json').write_text(json.dumps(result, indent=2))
print(json.dumps(result, indent=2))
assert all(result.values()), 'Original evidence changed; inspect preservation.json'
