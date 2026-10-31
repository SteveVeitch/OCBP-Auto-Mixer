# Run: Audible run-up investigation — 2026-10-31

## Summary
Investigated a new owner report of abrupt, run-up-unaware auto-mixes while the independent UI patch build continued in the background. Confirmed the desired behavior on both targets: fade audibly during run-up and extend when needed, respecting the outgoing Mix-Out Point. Captured this as separate engine intent with source and read-only Windows MixPlan evidence; no implementation or audio fix is claimed.

## Agents

### 🔍 GPT-6.1 Sol (primary, read-only engine investigation)
**Tools used:** read (9×, including one unsuccessful guessed SQL path corrected by glob), glob (6×), grep (4×), question (2×), shell (1×), patch (1×).
**Files changed:** `_bmad-output/implementation-artifacts/intent-audible-run-up-mixing-2026-10-31.md`, `_bmad-output/test-artifacts/mix-run-up-investigation-2026-10-31.md`, `_bmad-output/routines/logs/mix-run-up-investigation-2026-10-31.md`
**Commands run:** One `uv run --no-project python -c ...` read-only SQLite scheduling-summary query against the configured Windows app database.

#### Actions
- Traced incoming first-bar pre-roll, shifted gain/EQ publishing, outgoing structure-aware scheduling and the late-runway fallback.
- Compared structure-aware phrase selection with the older MVP marker prediction.
- Located diagnostic log paths; no repository log was available.
- Asked the owner target/intro behavior and long-run-up policy questions; recorded Both, Fade during run-up, Extend when needed.
- Located the configured Windows database through the app's source and inspected 15 of 564 MixPlan rows with `mode=ro` and `query_only`.
- Found scheduled 5.363s and 6.370s phrase-mode fades, and a 37.962s run-up paired with a 26.715s fade.
- Wrote a separate intent and evidence report without editing engine, audio, UI, database, music files or the frozen control-layout spec.

#### Narrative
The current silent-pre-roll policy differs from the owner's newly confirmed desire for an audible intro blend, and structure-aware windows can be much shorter than the selected default. Saved decisions support the timing concern but are not a live listening reproduction. The next engine plan must make audible start/alignment/end meanings explicit and respect the existing SDD invariants rather than merely moving the graphical marker or weakening the safe exit ceiling.

## Test Results
No tests or builds run for this investigation. Read-only source/database evidence only; no audible/device validation.

## Commits
No commits this session.

## Notes
- The separate UI review-patch agent is still running; it was neither polled nor instructed to change engine timing.
- This engine intent is not an implementation-ready spec. Finish the UI/APK checkpoint before beginning its independent planning/approval flow.
- No Android data/diagnostic capture occurred; shared source and a Windows cache do not establish physical Fold7 timing parity.
