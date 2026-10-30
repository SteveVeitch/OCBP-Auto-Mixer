"""Copy preserved audio/analysis into ONLY the isolated test package."""
from pathlib import Path
import os
import subprocess
import hashlib
import argparse
import json

ROOT = Path(__file__).resolve().parents[2]
ADB = Path(os.environ['LOCALAPPDATA']) / 'Android/Sdk/platform-tools/adb.exe'
p = argparse.ArgumentParser()
p.add_argument('--serial', required=True)
p.add_argument('--manifest', required=True)
a = p.parse_args()
prefix = [str(ADB), '-s', a.serial]
records = []
package = 'com.ocbpautomixer.audio.test'
subprocess.run(prefix + ['shell', 'run-as', package, 'mkdir', '-p', 'files/inputs'], check=True)
base = ROOT / '_bmad-output/test-artifacts/auto-mix-timing-diagnostic-2026-10-25/baseline-complete/inputs/android'
for id in (30, 76, 228):
    for suffix in ('mp3', 'json'):
        path = base / f'{id}.mp3' if suffix == 'mp3' else ROOT / f'platformAudio/build/diagnostic-real/android/{id}.json'
        # Own diagnostic temporary staging only; hash-verify the private copy before use.
        data = path.read_bytes()
        remote = f'/data/local/tmp/ocbp-diagnostic-{id}.{suffix}'
        subprocess.run(prefix + ['push', str(path), remote], check=True)
        subprocess.run(prefix + ['shell', 'run-as', package, 'cp', remote, f'files/inputs/{id}.{suffix}'], check=True)
        actual = subprocess.check_output(prefix + ['exec-out', 'run-as', package, 'cat', f'files/inputs/{id}.{suffix}'])
        assert hashlib.sha256(actual).digest() == hashlib.sha256(data).digest(), f'Copy hash mismatch: {id}.{suffix}'
        print(id, suffix, len(actual), hashlib.sha256(actual).hexdigest())
        records.append(dict(name=f'{id}.{suffix}', bytes=len(actual), sha256=hashlib.sha256(actual).hexdigest()))
Path(a.manifest).write_text(json.dumps(dict(serial=a.serial, inputs=records), indent=2))
