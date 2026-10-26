"""Deadline-controlled isolated instrumentation; timeout evidence survives process termination."""
import argparse
import json
import os
from pathlib import Path
import subprocess

p = argparse.ArgumentParser()
p.add_argument('--serial', required=True)
p.add_argument('--run-id', required=True)
p.add_argument('--out', required=True)
p.add_argument('--partial', action='store_true')
a = p.parse_args()
out = Path(a.out)
out.mkdir(parents=True, exist_ok=False)
variants = ['seeded-unity', 'seeded-stretch', 'detected-unity', 'measured-structure']
inventory = [f'{v}-{r}' for v in variants for r in range(1, 4)] + ['stretch-control', 'budget']
manifest = dict(runId=a.run_id, serial=a.serial, expected={
    'desktop': [c for c in inventory if c != 'budget'] + ['real-76-220', 'real-220-30'],
    'android': inventory + ['real-76-228', 'real-228-30']}, partial=a.partial,
    desktopExit=None, androidExit=None, timedOut=False)
(out / 'manifest.json').write_text(json.dumps(manifest, indent=2))
adb = str(Path(os.environ['LOCALAPPDATA']) / 'Android/Sdk/platform-tools/adb.exe')
args = [adb, '-s', a.serial, 'shell', 'am', 'instrument', '-w', '-e', 'ocbpTimingDiagnostic', '1',
    '-e', 'runId', a.run_id, '-e', 'class', 'com.ocbpautomixer.audio.AutoMixTimingDiagnosticTest',
    'com.ocbpautomixer.audio.test/androidx.test.runner.AndroidJUnitRunner']
try:
    result = subprocess.run(args, capture_output=True, timeout=1100)
    text = (result.stdout + result.stderr).decode(errors='replace')
    manifest['androidExit'] = 0 if result.returncode == 0 and 'OK (4 tests)' in text else 1
except subprocess.TimeoutExpired as exc:
    text = ((exc.stdout or b'') + (exc.stderr or b'')).decode(errors='replace')
    manifest.update(androidExit=124, timedOut=True)
    subprocess.run([adb, '-s', a.serial, 'shell', 'am', 'force-stop', 'com.ocbpautomixer.audio.test'], check=True)
(out / 'instrumentation.txt').write_text(text)
(out / 'manifest.json').write_text(json.dumps(manifest, indent=2))
print(text)
