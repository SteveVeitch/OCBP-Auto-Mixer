# Run: v1.0.0 live listening pass — CAP-2/3 verified, CAP-1 fails with new evidence — 2026-11-10

## Summary

Ran the outstanding live listening pass against the v1.0.0 release build (Windows) from
`listening-pass-checklist-v1.0.0.md`, logging results as the owner reported them.
**CAP-2 (gain/EQ readback) verified PASS** and **CAP-3 (truthful totals) verified 6/6 exact** —
two of the three SPEC success signals hold live. **CAP-1 (kick on the bar) FAILED**: 4 of 7
evidence transitions were out by ear with signed, per-track errors (977 ~4 beats late, 100 ~12
late, 65 ~2 EARLY, 114 ~8 suspect), plus a displayed-marker vs audible-start mismatch on A1/A5
and early-vs-line on A6. A read-only DB investigation ruled the scheduler and grid freshness
clean and narrowed the defect to anchor-truth/delivery — filed in `deferred-work.md`.

## Agents

### 🔧 build / primary agent (results logging + DB investigation + ledger entry)
**Tools used:** shell (~12×), edit (7×), write (3×), read (4×), glob (1×)
**Files changed:** `_bmad-output/test-artifacts/listening-pass-results-v1.0.0.md`,
`_bmad-output/test-artifacts/listening-pass-v1.0.0-screenshots/shot-1..6.png`,
`_bmad-output/implementation-artifacts/deferred-work.md`, `_bmad-output/routines/logs/` (this log)
**Commands run:** `uv run --no-project python` read-only queries against
`C:/Users/steve/.ocbp_auto_mixer/ocbp_auto_mixer.db` (mix_plans / analysis / audit cross-check);
`Copy-Item`/`Rename-Item` to preserve the 6 uploaded screenshots.

#### Actions
- **Results logged live as reported:** Pass C 6/6 exact (977 3:22, 149 2:11, 114 4:34, 178 6:22,
  100 2:39, 65 2:18 — all match decoded lengths within floor-rounding); Pass B gain+bass-EQ
  readback confirmed ("moving correctly as per mix"); Pass A verdicts A1 ❌ (~4 late), A3 ❓
  (~8 suspect, needs re-run), A5 ❌ (~12 late), A6 ❌ (~2 early, direction reversed), A2/A4 no
  complaint; owner stopped the session after 65's cycle.
- **DB investigation (read-only, app closed at the end):** (1) every flagged transition's
  planned `incomingPreRollFrames` equals the incoming track's CURRENT re-derived anchor within
  ≤300 frames — no stale-anchor planning; (2) all 264 rows carry fresh grid columns + the
  `established-groove-v1` doc fingerprint; (3) A1's A (10,852,800) is a genuine phrase boundary
  of outgoing 17's re-based phrase map (boundaries start exactly at 17's new anchor 531,840);
  (4) cross-check of the CAP-1 audit artifact's per-track moves (977 +1.01, 100 +1.00, 114
  +1.05, 65 −1.74 BACKWARD, 178 0.00 same-bar) against the owner's ear — signed per-track
  scatter, 65 the only backward mover and the only early report.
- **Verdict:** scheduler/grid-freshness ruled out; remaining defect is in anchor truth
  (derivation landing ≠ audible groove) or S/audible-start delivery vs the displayed marker.
  Filed in `deferred-work.md` (new 2026-11-10 section) with evidence pointers and four
  read-only-first next-session leads.
- **Screenshots preserved:** 6 uploads copied to
  `_bmad-output/test-artifacts/listening-pass-v1.0.0-screenshots/shot-1..6.png` (owner
  attachment order, mapped by upload timestamp).

#### Narrative

The session treated the pass as evidence collection, not gate-chasing: each owner report was
logged verbatim with its timestamp context, the DB was only queried read-only, and the failure
classification was deliberately narrowed before filing (plans, grids, and phrase lattices
verified against each other first). The honest outcome: two CAP fixes verified live, one
failing with genuinely new evidence — the errors are signed and per-track rather than the
uniform one-bar-late class CAP-1 was built to fix, which means the 2026-11-08 diagnosis was
incomplete and the derivation rule's landing needs owner-in-the-loop verification, not another
blind re-derive.

## Test Results

No automated tests run this session (listening pass + read-only DB queries only; the release
build's 1,449-test suite was the session's verification baseline).

## Commits

- (this commit) results file + 6 screenshots + deferred-work CAP-1 entry + run log.
- Prior context: release verified + committed earlier today (`e32cfff`, `bc9dd15`).

## Notes

- **ASK THE OWNER AGAIN NEXT SESSION:** one-line captions for the six screenshots in
  `_bmad-output/test-artifacts/listening-pass-v1.0.0-screenshots/` (shot-1 … shot-6, owner
  attachment order 2026-11-10). The owner deferred this — this session's model cannot view
  images, and the owner will switch to a screenshot-capable model. The captions anchor the
  CAP-3 readout = strip-total proof (the SPEC's explicit ask), automation-glow-on-driven-
  controls evidence, and any committed S/A/E marker shots. Until captions exist, the Evidence
  section of `listening-pass-results-v1.0.0.md` is pending.
- **Open verification items carried forward:** Pass A re-run for A3 (114) once the anchor
  question is understood; Pass B's two sub-checks (automation-glow, takeover/hand-back) were
  not explicitly observed; Fold7 leg of CAP-2/CAP-3 not run (separate cache — warm-up before
  judging).
- **Investigation leads filed in deferred-work.md** (2026-11-10 section): phrase-map
  gridStartFrame re-basing per track; 65 old-vs-new anchor A/B by ear; 178/MVP-mode bar-phase
  for the 12-beat A5 anomaly; the marker-vs-audible-start mismatch. Do scheduler or freshness
  re-checks first next time — they are already ruled clean by this session's audit.
