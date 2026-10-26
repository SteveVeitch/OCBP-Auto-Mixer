"""Read-only client evidence acquisition. Never opens an original SQLite DB writable."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import sqlite3
import subprocess
import urllib.parse

ROOT = Path(__file__).resolve().parents[2]
ADB = Path(os.environ['LOCALAPPDATA']) / 'Android/Sdk/platform-tools/adb.exe'
PACKAGE = 'com.ocbpautomixer.app'

def command(args, required=True):
    p = subprocess.run([str(a) for a in args], cwd=ROOT, capture_output=True)
    if required and p.returncode:
        raise RuntimeError(f'{args}: {p.stderr.decode(errors="replace")}')
    return p

def sha(data):
    return hashlib.sha256(data).hexdigest()

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--out', required=True)
    parser.add_argument('--serial', default='RFCY71NTX8Y')
    args = parser.parse_args()
    out = Path(args.out).resolve()
    out.mkdir(parents=True, exist_ok=False)
    manifest = {'files': [], 'errors': [], 'audio': [], 'serial': args.serial}
    def store(name, data):
        dest = out / name
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_bytes(data)
        manifest['files'].append({'path': name, 'sha256': sha(data), 'bytes': len(data)})
    def adb(*words, required=True):
        return command([ADB, '-s', args.serial, *words], required)
    for name, gitargs in [('status.txt', ['status', '--porcelain=v1', '-uall']),
                          ('dirty.patch', ['diff', '--binary', 'HEAD']),
                          ('head.txt', ['rev-parse', 'HEAD']),
                          ('history.txt', ['log', '-10', '--oneline'])]:
        store('git/' + name, command(['git', *gitargs]).stdout)
    # Capture untracked CONTENT, not just filenames, before diagnostic additions.
    for name in command(['git', 'ls-files', '--others', '--exclude-standard', '-z']).stdout.decode().split('\0'):
        if name and not name.startswith('_bmad-output/test-artifacts/auto-mix-timing-diagnostic-2026-10-25/'):
            store('untracked/' + name, (ROOT / name).read_bytes())
    store('device/identity.txt', adb('shell', 'getprop').stdout)
    store('device/package.txt', adb('shell', 'dumpsys', 'package', PACKAGE).stdout)
    store('host-java.txt', command([Path.home() / '.gradle/jdks/eclipse_adoptium-17-amd64-windows.2/bin/java.exe', '-version']).stderr)
    databases = []
    desktop = Path.home() / '.ocbp_auto_mixer'
    for path in desktop.iterdir():
        if path.suffix == '.db':
            source = sqlite3.connect(path.as_uri() + '?mode=ro', uri=True)
            target = out / 'desktop' / path.name
            target.parent.mkdir(exist_ok=True)
            with sqlite3.connect(target) as backup:
                source.backup(backup)
            source.close()
            databases.append(('desktop', target))
            manifest['files'].append({'path': str(target.relative_to(out)), 'sha256': sha(target.read_bytes())})
        elif path.is_file() and path.suffix in ('.json', '.properties', '.yaml', '.toml'):
            store('desktop/' + path.name, path.read_bytes())
    listing = adb('shell', 'run-as', PACKAGE, 'find', 'files', 'shared_prefs', 'databases', '-type', 'f', required=False)
    store('device/private-file-inventory.txt', listing.stdout + listing.stderr)
    expected = {'files/session.json', 'databases/ocbp_auto_mixer.db', 'shared_prefs/ocbp_auto_mixer_config.xml'}
    discovered = set(listing.stdout.decode().splitlines())
    if not expected.issubset(discovered):
        raise RuntimeError(f'Incomplete Android baseline enumeration: missing {sorted(expected - discovered)}; stderr={listing.stderr!r}')
    for name in listing.stdout.decode().splitlines():
        data = adb('exec-out', 'run-as', PACKAGE, 'cat', name).stdout
        store('android/' + name, data)
    android_db = out / 'android/databases/ocbp_auto_mixer.db'
    # Client is at rest; retain DB/WAL/SHM bytes together. Query only a writable evidence copy.
    if android_db.exists():
        databases.append(('android', android_db))
    wanted = ('Bigwanar', 'Wubber Subber', 'No Looking Back')
    for target, path in databases:
        with sqlite3.connect(path.as_uri() + '?mode=ro', uri=True) as db:
            db.row_factory = sqlite3.Row
            columns = [r[1] for r in db.execute('PRAGMA table_info(tracks)')]
            store(target + '/track-schema.json', json.dumps(columns).encode())
            rows = [dict(r) for r in db.execute('SELECT * FROM tracks') if any(t.casefold() in str(r['title']).casefold() for t in wanted)]
            store(target + '/real-track-rows.json', json.dumps(rows, indent=2).encode())
            for row in rows:
                uri = row['uri']
                record = {'target': target, 'title': row['title'], 'uri': uri}
                try:
                    if target == 'desktop':
                        local = urllib.parse.unquote(urllib.parse.urlparse(uri).path).lstrip('/') if uri.startswith('file:') else uri
                        data = Path(local).read_bytes()
                    else:
                        decoded = urllib.parse.unquote(uri)
                        if 'primary:' not in decoded:
                            raise ValueError('No primary-storage mapping; explicit SAF copy required')
                        local = '/sdcard/' + decoded.rsplit('primary:', 1)[1]
                        data = adb('exec-out', 'cat', local).stdout
                    record.update(sha256=sha(data), bytes=len(data))
                    store(f'inputs/{target}/{row["id"]}.mp3', data)
                except Exception as exc:
                    record['error'] = str(exc)
                    manifest['errors'].append(str(exc))
                manifest['audio'].append(record)
    (out / 'manifest.json').write_text(json.dumps(manifest, indent=2), encoding='utf-8')
    print(json.dumps(manifest, indent=2))

if __name__ == '__main__':
    main()
