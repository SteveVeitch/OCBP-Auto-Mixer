"""Evidence-derived report for one immutable execution; never infer success from prose."""
import argparse
import json
from pathlib import Path
import shutil
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
ART = ROOT / '_bmad-output/test-artifacts/auto-mix-timing-diagnostic-2026-10-25'
p = argparse.ArgumentParser()
p.add_argument('--run-id', required=True)
a = p.parse_args()
run = ART / 'executions' / a.run_id
manifest = json.loads((run / 'manifest.json').read_text())
metrics = json.loads((run / 'metrics.json').read_text())
preservation = json.loads((ART / 'preservation.json').read_text())
shutil.copyfile(ART / 'preservation.json', run / 'preservation.json')
tests = {}
for module, folder in [('sharedCore', 'jvmTest'), ('platformAudio', 'desktopTest'), ('composeApp', 'desktopTest')]:
    totals = {k: 0 for k in ('tests', 'failures', 'errors', 'skipped')}
    files = list((ROOT / module / 'build/test-results' / folder).glob('TEST-*.xml'))
    for file in files:
        suite = ET.parse(file).getroot()
        for k in totals: totals[k] += int(suite.attrib.get(k, 0))
        dest = run / 'test-results' / module / file.name
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(file, dest)
    tests[module] = dict(totals, evidenceFiles=len(files))
(run / 'test-results/summary.json').write_text(json.dumps(tests, indent=2))
lines = [f'# Auto-mix timing diagnostic — {a.run_id}', '',
    f'Run manifest: `{run.relative_to(ROOT).as_posix()}/manifest.json`.',
    f'Inventory complete: **{manifest["complete"]}**. Partial: {manifest["partial"]}. '
    f'Desktop exit: {manifest["desktopExit"]}; Android exit: {manifest["androidExit"]}; deadline exceeded: {manifest["timedOut"]}.',
    f'Missing cases: `{manifest["missing"]}`.',
    f'Preservation checks: {sum(bool(v) for v in preservation.values())}/{len(preservation)} true.', '',
    '## Review correction and interpretation', '',
    'Earlier reports used sink.start rather than production controller.start and did not join every controller child before DB closure. Those runs remain archived but their controller causal claims are superseded. This execution uses production startup/master levels/observer, readiness wait, completed weak synthetic optional docs and cancel-and-join teardown.',
    'No production scheduling/detection/stretch correction was made. Unpause telemetry alone cannot distinguish target reached from stall/EOS escape; releaseAttribution is explicitly UNKNOWN. This degrades causal release attribution rather than inferring a boundary-decision reason.',
    'Any retire/publication explanation is a hypothesis to inspect against this run’s publications.csv/events.csv/desktop-state.csv, not a proven causal conclusion. A previous reproduction does not establish this run’s cause.', '',
    '## Controller recordings', '',
    '| Case | Harness integrity | PCM valid | Release bracket ms | Beat 4 error ms | 16-bar drift ms | Classification |',
    '|---|---|---|---|---:|---:|---|']
for name, m in sorted(metrics.items()):
    def number(v): return 'unavailable' if v is None else f'{v:.3f}'
    lines.append(f'| {name} | {m.get("harnessIntegrity")} | {m.get("pcmValid")} | {m.get("releaseErrorBracketMs")} | {number(m.get("firstBeatErrorMs"))} | {number(m.get("drift16BarsMs"))} | {m.get("classification")} |')
lines += ['', 'Absolute rational fixture truth is retained; no initial-error/drift fitting. Beats 4–68 span 16 bars; the zero-envelope first beat is not scored. Missing markers, nonfinite/clipped PCM, overflow, length mismatch, underruns and harness failures cannot pass. Measured-structure cases use actual derivation of MEASURED grids from mathematical signals; this is not musical truth.', '',
    '## Independent native controls', '']
for target in ('desktop', 'android'):
    path = run / target / 'stretch-control/validation.json'
    if path.exists():
        c = json.loads(path.read_text())
        lines.append(f'- {target}, execution `{a.run_id}`: `{json.dumps(c)}`')
    else: lines.append(f'- {target}: missing control evidence.')
lines += ['', 'Control interpretation applies only where valid=true and all gates pass. Per-channel raw RMS onsets do not use FFT/grid/predicted windows; ±2 ms bin uncertainty. A near-170 output under a requested 176 lock is a fixture-specific engine spacing finding, not a general musical claim.', '',
    '## Budget', '']
budget = run / 'android/budget/budget.json'
lines.append(budget.read_text() if budget.exists() else 'No completed budget result; inspect timeout/instrumentation evidence.')
lines += ['', '## Real music limitations', '',
    'Both fixed pairs are required by the inventory. Preserved sidecars are scheduler inputs, not independent truth. Independent decoded RMS-rise candidates carry ±20 ms uncertainty and do not establish beats/downbeats/phrases. No musical pass is awarded. No Looking Back source hashes differ across clients; same-input parity remains invalid. Source copies and actual serial/hash evidence are recorded in inputs.json.', '',
    '## Regression result evidence', '', f'`{json.dumps(tests)}`', '',
    '## Completion and limits', '',
    'Experiment completion is taken from inventory and process evidence, not timing targets. Timing failures are findings. Release escape reason remains unknown; scope cancellation may wait for blocking real optional analysis to finish, within the outer isolated-instrumentation deadline. Original captures remain archived. No commits or installed-client replacement. Spec stays in-review for parent review.']
(run / 'REPORT.md').write_text('\n'.join(lines) + '\n', encoding='utf-8')
(ART / 'REPORT.md').write_text('\n'.join(lines) + '\n', encoding='utf-8')
print(json.dumps(tests, indent=2))
print(run / 'REPORT.md')
