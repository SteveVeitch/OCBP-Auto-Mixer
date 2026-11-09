# Run: CAP-1 harden downbeat anchor + library re-derivation (story 1 re-implementation) — 2026-11-09

## Summary
Re-implemented spec story 1 (`spec-epic7-live-session-followups`) from scratch after review loopback
pass 1: the groove-establishment anchor rule in `BeatGridDerivation` (material level difference either
direction, within-side mass-gate peak, cell-lattice mass windows, bounded 8-bar scan), the
`BeatGridDoc.FINGERPRINT` bump to `beat-grid/established-groove-v1` driving whole-library re-derivation
through the existing 7-3 warm-up queue, and the opt-in read-only CAP-1 downbeat audit probe. RED was
demonstrated before GREEN (9 fixture failures were the mis-anchor evidence), the focus-audit pins
reproduced exactly, and a fresh 264-row full sweep completed 0-stuck with both involved pins at exactly
+1 bar.

## Agents

### 🔧 build subagent (dispatch: spec story 1 — re-derivation)
**Tools used:** read, edit, write, shell (gradle/python), glob, grep, skill (write-run-logs)
**Files changed:**
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGridDerivation.kt` (the rule:
  `grooveEstablishedAnchor` + constants + KDocs + cell-lattice mass helper)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGridDoc.kt` (FINGERPRINT bump)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt`
  (eligibility KDoc/comments; no functional change needed)
- `sharedCore/src/commonTest/kotlin/com/ocbpautomixer/core/analysis/BeatGridDerivationTest.kt`
  (padIntro fixture + 9 CAP-1 tests)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/StructureDegradationResolverTest.kt`
  (+2 tests), `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/LibraryWarmUpControllerTest.kt`
  (refactor + stale-MEASURED re-derivation test + tag tripwires)
- `platformAudio/src/diagnosticTest/kotlin/com/ocbpautomixer/audio/diagnostics/BeatGridIntervalFitParityCases.kt`
  (`padIntroAnchorIsTheEstablishedGrooveBar`), `.../RealAnalysisInput.kt` (`AuditRow`/`readAudit`)
- `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/RealLibraryDownbeatAuditProbeTest.kt` (new)
- `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/StructurePromotionParityTest.kt`,
  `platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/StructurePromotionParityInstrumentedTest.kt`
  (register the parity case)
- `tools/auto-mix-diagnostics/prepare_real.py` (audit old-side export + guards)
- `_bmad-output/specs/spec-epic7-live-session-followups/stories/1-...md` (task checkboxes + Implementation Notes)

**Commands run:** RED/GREEN filtered `gradlew` runs; `:platformAudio:desktopTest`; the full battery
`:sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest` (clean + rerun); three Android
compile tasks + `:platformAudio:compileDebugAndroidTestKotlin`; the focused/full opt-in audit sweeps
(`OCBP_DOWNBEAT_AUDIT=1`, `--rerun-tasks`); focused absent-file sweep (rows dir 900001);
`uv run --no-project python tools/auto-mix-diagnostics/prepare_real.py` (+ no-live-DB guard demo).

**Commands run (artifacts produced):**
- `_bmad-output/test-artifacts/cap1-downbeat-audit-all-2026-11-09.txt` (full sweep: 217 swept, 47
  skipped-noted, 0 stuck, 2 h 26 m; movers 154 ≥1 bar / 40 at 0.5–1 / 23 same-bar, 19 backward)
- `_bmad-output/test-artifacts/cap1-downbeat-audit-focused-100-977-2026-11-09.txt` (pins)
- `_bmad-output/test-artifacts/cap1-downbeat-audit-focused-900001-2026-11-09.txt` (absent-file + unreadable branches)

#### Actions
- Read the story spec, SPEC.md, live-session evidence companion, both reference patches
  (`%TEMP%\ocbp-cap1-diff-2026-11-08-{1,2}.patch`) and the review-triage patch-class findings.
- RED-first: added the CAP-1 fixtures/tests, ran the three touched classes → 9 failures with the
  mis-anchor values captured (pad bar `206400` anchored, loud-pad gate defeat, candidate steal,
  stale-v2 decoding non-null).
- Implemented the amended rule + fingerprint bump; fixed the new cell-lattice window defect exposed
  by the below-margin fixtures (drifting edge double-counted/dropped the shared boundary cell → fake
  ±25 % level change on sparse hit-cell envelopes).
- Verified: full battery green twice (clean run: sharedCore 790/0, platformAudio 167/0 with 4 opt-in
  skips, composeApp 479/0); Android compile tasks green incl. the ART androidTest compile; focused
  audit pins exact (977: 572640→639360 +1.01 bars; 100: 531840→598080 +1.00 bars); full sweep with
  0 stuck rows; absent-file/unreadable-export branches green; `prepare_real.py` missing-DB guard exits 0.
- Updated the story file: ticked all 9 execution checkboxes, appended the Implementation Notes
  (re-derivation session) record. Frozen block/Change Log/Triage Log untouched.

#### Narrative
The dispatch was a loopback re-derivation: the prior implementation had been reverted because the frozen
block said "rises across the anchor" while the shipped rule (correctly) qualified either-direction
changes. This session rebuilt the rule honoring the 2026-11-09 amendment, took the review's B13 patch
(within-side mass-gate peak) as the design, and discovered + fixed one further defect the review had not
found (window-edge cell leakage on sparse envelopes) using the mandated below-margin fixtures as the RED
driver. The audit tooling was rebuilt with all of pass-1's report-format patches (scope-suffixed evidence
names, conditional pinned-lines, two-tier mover flags, labeled columns, "no new anchor" wording,
sanitized titles, breakdown, evidence-failure reporting, documented escape hatches) and the pins were
re-demonstrated against the real library.

## Test Results
✅ RED first: 9/9 new CAP-1 tests failed pre-change (mis-anchor demonstrated); then
- `:sharedCore:jvmTest` — 790 passed, 0 failed, 0 skipped
- `:platformAudio:desktopTest` — 167 passed, 0 failed, 4 skipped (opt-in env-gated probes)
- `:composeApp:desktopTest` — 479 passed, 0 failed
- `:sharedCore:compileDebugKotlinAndroid :platformAudio:compileDebugKotlinAndroid
  :composeApp:compileDebugKotlinAndroid :platformAudio:compileDebugAndroidTestKotlin` — green
- Opt-in audit (real library): focused runs green with pins exact; full sweep green, 0 stuck rows

## Commits
No commits this session (dispatch delivered working-tree state on the `baseline_commit`
643d067c*; the parent session owns the commit step).

## Notes
- Instrumented ART parity case is compile-verified only (no device run this session).
- Review pass-2 fixes (same session): probe — final evidence persistence moved BEFORE the pin
  assertions (failed pins keep their whole table), non-timeout Throwable per row → NotRederived
  (only true non-wrapped CancellationException rethrown), non-numeric export names noted/counted
  like other skip paths, wall-cap message interpolated from OVERALL_CAP_NANOS; prepare_real.py —
  SELECT/publish wrapped in the same sqlite3.Error skip branch (verified live with a no-tables
  stand-in), relative OCBP_LIVE_DB resolved before as_uri (verified), zero-row DBs keep prior
  exports (verified: 264 files survive) and non-numeric stems are never unlinked (verified with a
  junk file); BeatGridDerivationTest — uniform-energy equivalence fixture with a late steady
  start (irregular pickup, uniform envelope, no candidates) asserting the pre-rule chain's
  steadyStart (50_000, not beatPositions.first()).
- The moved-before-assert persistence keeps the summary/involved/pin lines in the artifact even
  when a pin fails; the 900001-focused run demonstrates the pre-assert persisted table shape.- The full sweep's mover distribution differs slightly from the pre-loopback sweep at tier boundaries
  (168/25 → 154/40, 23 same-bar, 19 backward both) — owner-reviewable evidence, not pins; the
  involved pins held exactly.
- Deferred pass-1 items (snap-fall-forward, Fold7 wave cost, probe-timeout hedge, companion-text
  reconciliation) remain in `implementation-artifacts/deferred-work.md`, untouched per the loopback
  instruction.
- The loud-pad AC row was implemented as two fixtures: entering bar materially louder with a
  qualifying down-change → the groove bar anchors (the B13 fix pin, RED pre-fix); a loud pad at the
  plateau's own level → today's selection stands (the frozen AC's literal outcome).
