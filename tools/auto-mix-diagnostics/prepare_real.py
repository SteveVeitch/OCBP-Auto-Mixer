"""Export preserved analysis into portable diagnostic input, never write original stores.

Two exports:
- the baseline-complete snapshot (per target) for RealLibraryBeatGridProbeTest's preserved rows;
- the CAP-1 audit old side (2026-11-08): every analysis row of the LIVE session sidecar, read
  strictly read-only, into platformAudio/build/diagnostic-real/audit/<id>.json with the tracks
  identity (uri/title) attached, so the opt-in RealLibraryDownbeatAuditProbeTest can re-capture
  the real audio files without hardcoding machine paths. The live DB is not required: when it
  is missing or unreadable this tool SKIPS the audit export with a note and still exits clean
  (the tool must not regress on machines without a live session install, review 2026-11-09).
  `OCBP_LIVE_DB` points the audit export at a different live sidecar.
"""
import json
from pathlib import Path
import sqlite3
import base64
import os

ROOT = Path(__file__).resolve().parents[2]
BASE = ROOT / '_bmad-output/test-artifacts/auto-mix-timing-diagnostic-2026-10-25/baseline-complete'

for target in ('desktop', 'android'):
    path = BASE / target / ('ocbp_auto_mixer.db' if target == 'desktop' else 'databases/ocbp_auto_mixer.db')
    db = sqlite3.connect(path.as_uri() + '?mode=ro', uri=True)
    db.row_factory = sqlite3.Row
    rows = json.loads((BASE / target / 'real-track-rows.json').read_text())
    dest = ROOT / 'platformAudio/build/diagnostic-real' / target
    dest.mkdir(parents=True, exist_ok=True)
    for row in rows:
        analysis = dict(db.execute('SELECT * FROM analysis WHERE track_id=?', (row['id'],)).fetchone())
        # AnalysisRepository stores documents as JSON bytes, not SQL schema serialization.
        for k, v in list(analysis.items()):
            if isinstance(v, bytes):
                analysis[k] = base64.b64encode(v).decode()
        (dest / (str(row['id']) + '.json')).write_text(json.dumps(analysis, indent=2))
    db.close()
    print(target, dest)


def export_audit_old_side() -> None:
    """CAP-1 audit (2026-11-08): the audit's old side is the LIVE session DB, read-only."""
    live_db = Path(os.environ.get(
        'OCBP_LIVE_DB',
        Path.home() / '.ocbp_auto_mixer/ocbp_auto_mixer.db',
    ))
    dest = ROOT / 'platformAudio/build/diagnostic-real/audit'
    if not live_db.is_file():
        print(f'audit: live DB not found at {live_db} - skipping the audit old side '
              f'(set OCBP_LIVE_DB to export one)')
        return
    dest.mkdir(parents=True, exist_ok=True)
    # resolve() before as_uri(): a relative OCBP_LIVE_DB path must fold into the guard below
    # (as_uri() raises ValueError on relative paths).
    db = None
    try:
        live_db = live_db.expanduser().resolve()
        db = sqlite3.connect(live_db.as_uri() + '?mode=ro', uri=True)
    except (sqlite3.Error, ValueError, OSError) as e:
        print(f'audit: live DB at {live_db} unreadable ({e!r}) - skipping the audit old side')
        return
    db.row_factory = sqlite3.Row
    try:
        # LEFT JOIN, not INNER: a tombstoned/removed track keeps its analysis row, so a
        # missing identity must surface as an orphan-count note, not silently vanish from
        # the audit's old side (review 2026-11-09, E8).
        rows = db.execute(
            'SELECT a.*, t.uri AS track_uri, t.title AS track_title, t.file_name AS track_file_name'
            ' FROM analysis a LEFT JOIN tracks t ON t.id = a.track_id',
        ).fetchall()
        exported_ids = set()
        orphaned = 0
        for row in rows:
            record = dict(row)
            for k, v in list(record.items()):
                if isinstance(v, bytes):
                    record[k] = base64.b64encode(v).decode()
            if record.get('track_uri') is None:
                orphaned += 1
                # Keep the orphaned analysis row (id and columns) with empty identity: the probe
                # notes it as file-absent instead of losing the row silently.
                record['track_uri'] = ''
                record['track_title'] = ''
                record['track_file_name'] = ''
            track_id = record.get('track_id')
            if track_id is None:
                continue
            (dest / (str(track_id) + '.json')).write_text(json.dumps(record, indent=2))
            exported_ids.add(int(track_id))
    except sqlite3.Error as e:
        # A locked/corrupt DB dies at query time too — same skip-note, not a crash.
        print(f'audit: live DB at {live_db} unreadable ({e!r}) - skipping the audit old side')
        return
    finally:
        if db is not None:
            db.close()
    if not exported_ids:
        # A zero-row DB cannot name the old side: never wipe previously exported rows off
        # disk just because this DB contained nothing.
        print(f'audit: live DB at {live_db} exported 0 rows - previously exported files kept untouched')
        return
    # Stale exports whose track row vanished (removed mid-session) would keep being swept; unlink
    # them — but only NUMERIC stems that are no longer current (a non-numeric file in the export
    # dir is not ours to destroy).
    for stale in sorted(dest.glob('*.json')):
        stale_id = int(stale.stem) if stale.stem.isdigit() else None
        if stale_id is None or stale_id in exported_ids:
            continue
        stale.unlink()
        print(f'audit: unlinked stale export {stale.name} (row no longer in the live DB)')
    note = f'audit {live_db} -> {dest} ({len(exported_ids)} rows, read-only)'
    if orphaned:
        note += f'; {orphaned} analysis row(s) had no tracks identity (LEFT JOIN orphans), exported with empty identity'
    print(note)


export_audit_old_side()
