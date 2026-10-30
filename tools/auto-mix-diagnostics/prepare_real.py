"""Export preserved analysis into portable diagnostic input, never write original stores."""
import json
from pathlib import Path
import sqlite3
import base64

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
