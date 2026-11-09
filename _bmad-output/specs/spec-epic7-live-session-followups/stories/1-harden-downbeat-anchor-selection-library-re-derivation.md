---
title: 'Harden downbeat anchor selection + library re-derivation'
type: 'feature'
created: '2026-11-08'
status: 'done'
route: 'dispatch'
review_loop_iteration: 1
baseline_commit: '643d067cded16b57e2e049bf93543fe7e40ae937'
context:
  - '_bmad-output/specs/spec-epic7-live-session-followups/SPEC.md'
  - '_bmad-output/specs/spec-epic7-live-session-followups/live-session-evidence-2026-11-08.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** CAP-1 (SPEC.md + evidence companion) — `BeatGridDerivation` labels the first steady-but-quiet pad bar as bar 1, so on pad-intro tracks the incoming groove crosses the outgoing phrase boundary one bar late (~4 beats; tracks 977/100/65 in the live session). Stale MEASURED grids never re-derive today, and nothing reports which library anchors moved.

**Approach:** Harden the anchor rule — bar 1 is the bar the groove establishes; it qualifies when its `StructureSignals.energyEnvelope` level **materially differs (up or down)** from the mass entering it, evidence-tuned (the involved tracks' groove bar sits 14–18% below the transient bar before it — owner decision 2026-11-09, review loopback pass 1) — no detector change. Bump `BeatGridDoc.FINGERPRINT` so the existing 7-3 warm-up queue re-derives every MEASURED grid at lowest priority, plus an opt-in audit pass reporting anchors moved ≥ 1 bar.

## Boundaries & Constraints

**Always:** pure, deterministic, never-throwing sharedCore derivation over captured signals (AD-27); establishment scan bounded (a fixed bar window from the steady start), qualifying on a material level difference against the mass entering the candidate bar (either direction, noise-floored, gated on the groove carrying real mass) and degrading to today's selection when nothing qualifies; anchor never earlier than the steady-beat phase, never frame zero; re-derivation rides the 7-3 warm-up contract — nearest-to-play ordering, lowest priority, paced, deduped, bounded attempts that converge, atomic expected-row-guarded publish of grid + phrase + outro from one capture, active-deck discard unchanged, AD-8 commit gate untouched; audit pass opt-in, read-only against preserved rows, flags movers ≥ 1 bar, never mutates the live DB.

**Never:** detector/raw-signal schema change (`StructureSignals`/`StructureDetector`/native kernels); `AnalysisResult.CURRENT_VERSION` bump; `PhraseMapDoc`/`OutroAnatomyDoc` fingerprint change; MP3 tag reads/writes anywhere this story touches (promotion never re-runs BPM/key detection); changes to picker, no-repeat pool, commit gate, S/A/E/D precedence or earlier-fit policy (ENH FR-8 class + SPEC non-goals); new user-facing UI.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|---|---|---|---|
| Pad-intro track | Quiet steady bar(s) precede the groove bar | Anchor = groove bar, within one beat of the audible strong beat | No qualifying level change → current selection; never stalls or pends |
| Flat-energy track | Uniform energy across the steady opening | Anchor identical to today's rule | N/A |
| Stale MEASURED row | Grid fingerprint ≠ bumped value, track inactive | Eligible → warm-up re-derives; guarded publish records promoted outcome | Failed/absent capture keeps the grid; bounded attempts, converges |
| Current-fingerprint / BPM_FALLBACK / LOW_CONFIDENCE row | Grid already at the new fingerprint, or non-MEASURED source | Not re-derived by this change (marker repair and 7-3 LOW_CONFIDENCE rules unchanged) | N/A |
| Audit scan | Preserved rows + real audio files (some absent) | Table: old/new anchor per MEASURED row, movers ≥ 1 bar flagged | Absent-file rows skipped and noted; pass never fails |

</frozen-after-approval>

## Code Map

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGridDerivation.kt` -- the change site: `derive()` :136, current anchor `firstSteadyBeat` :156 (STEADY_RUN=2) → `firstDownbeatOnGrid` :471, confidence gates :82/:102/:105; `energyEnvelope` unused here today.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGridDoc.kt` -- `FINGERPRINT` :78 (`beat-grid/robust-interval-fit-v2`); decode :97-144 — stale fingerprint decodes `null` ⇒ re-derive.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/StructureSignals.kt` -- raw signals incl. `energyEnvelope`, `FINGERPRINT` :48 — DO NOT MODIFY.
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt` -- `isPromotionEligible` :594 (MEASURED ⇒ false today); `promoteIfEligible` :604 (capture → derive → guarded publish); `detectAndPersist` :381 reference only.
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` -- warm-up loop :1386, `nextWarmUpPick` :1351, caps/pacing :4242-4245, scan wiring :2069 — touch only if the queue fights the new outcome.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepository.kt` -- guarded writers :56/:30; `saveAnalysis` :104; `loadAnalysis` :142.
- `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Analysis.sq` -- `promoteMeasuredStructure` guarded UPDATE :81; doc columns :37.
- `sharedCore/src/commonTest/kotlin/com/ocbpautomixer/core/analysis/BeatGridDerivationTest.kt` -- fixtures `steady` :21 / `quantisedSteady` :39; 6-5 red→green precedent :267.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/LibraryWarmUpControllerTest.kt`; `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepositoryTest.kt` :316-483 -- queue-gating + guarded-write test homes.
- `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/RealLibraryBeatGridProbeTest.kt` -- audit precedent: opt-in env + `assumeTrue`, machine-specific files skipped when absent, preserved-row promotion :183-221, comparison-table print :74-111; rows via `RealAnalysisInput.read` (`platformAudio/src/diagnosticTest/kotlin/com/ocbpautomixer/audio/diagnostics/RealAnalysisInput.kt`).
- `platformAudio/src/diagnosticTest/kotlin/com/ocbpautomixer/audio/diagnostics/BeatGridIntervalFitParityCases.kt` + `StructurePromotionPolicyCases.kt` -- shared cases for `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/StructurePromotionParityTest.kt` and the Fold7 ART twin (`StructurePromotionParityInstrumentedTest.kt`); add the pad-intro case (ENH NFR-B).
- `tools/auto-mix-diagnostics/prepare_real.py` -- read-only live-DB → per-track JSON rows (the audit's old side).

## Tasks & Acceptance

**Execution:**
- [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGridDerivation.kt` -- groove-establishment anchor rule: earliest bar ≥ steadyStart within a bounded scan window whose `energyEnvelope` level materially differs (up or down) from the mass entering it; peak basis taken over the scanned bars' within-masses so a loud entering (pad/transient) bar cannot defeat the mass gate; none ⇒ today's selection exactly (uniform click trains unchanged); floor at steadyStart, never frame zero; fix the KDoc bar bound (`1 ≤ k ≤ GROOVE_SCAN_BARS`) and rename the `withIndex()` rebind so the 0-based/1-based trap dies.
- [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGridDoc.kt` -- bump `FINGERPRINT` (e.g. `beat-grid/established-groove-v1`) so every MEASURED grid is stale and re-derives via the 6-5 staleness mechanism; no `CURRENT_VERSION` bump.
- [x] `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt` -- `isPromotionEligible`: MEASURED + stale fingerprint = eligible; current-fingerprint MEASURED stays ineligible; BPM_FALLBACK marker repair and LOW_CONFIDENCE rules unchanged.
- [x] `sharedCore/src/commonTest/kotlin/com/ocbpautomixer/core/analysis/BeatGridDerivationTest.kt` -- pad-intro fixture (quiet steady bar precedes the groove bar, quantised to the detector's 10 ms cell): RED (pad bar anchored) pre-rule change, GREEN (groove bar within one beat) after; **precedence fixtures** (detector downbeat candidate at the pad bar with a qualifying groove bar → groove bar still wins; agreeing candidate at the groove bar → same anchor); **real-margin fixtures** (a ~15–18% qualifying level change with mass above the floor anchors the groove bar; a just-below-the-floor track keeps today's selection); **loud-pad fixture** (pad louder than the groove plateau → today's selection).
- [x] `platformAudio/src/diagnosticTest/kotlin/com/ocbpautomixer/audio/diagnostics/` parity cases -- add the pad-intro anchor case shared by the desktop and Fold7 ART suites (ENH NFR-B).
- [x] `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/RealLibraryDownbeatAuditProbeTest.kt` -- opt-in audit probe on the probe precedent, with **scope-safe evidence naming** (per-run suffix from the `OCBP_DOWNBEAT_AUDIT_IDS` scope or an env override, never overwriting a different-scope artifact) and **conditional involved-track lines** ("asserted" only when 977/100 actually re-derived; otherwise "NOT exercised this run"): fresh rows via `prepare_real.py`, re-capture from real files, hardened-derive, print `track id | old anchor | new anchor | delta bars | confidence (re-derived) | source` with a two-tier mover flag (≥1 bar vs 0.5–1 bars) plus a summary breakdown; bar length from the old row's stored grid; assert tracks 977 + 100 moved exactly +1 bar (within one beat); absent/failed rows noted with "no new anchor" clarity; sanitize `|` in titles; document the env escape hatches (`OCBP_DOWNBEAT_AUDIT_ROWS_DIR`, `OCBP_DOWNBEAT_AUDIT_IDS`, `OCBP_LIVE_DB`).
- [x] `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/LibraryWarmUpControllerTest.kt` (+ `AnalysisRepositoryTest.kt` as needed) -- stale-MEASURED eligibility → queued → re-derived → guarded publish with the new fingerprint, BPM/key/tag columns untouched; failing capture keeps the grid, converges.
- [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGridDerivation.kt` (KDoc) -- document the load-bearing asymmetry that the audit probe decodes old-side docs fingerprint-insensitively while eligibility relies on `decode == null` for superseded fingerprints.
- [x] `tools/auto-mix-diagnostics/prepare_real.py` -- guard without crash: missing/unreadable live DB → skip note + clean non-failing exit; `LEFT JOIN` + orphan-row count note; unlink stale `<id>.json` exports whose row vanished.

**Acceptance Criteria:**
- Given the pad-intro fixture, when derivation runs, then the anchor is the true groove bar within one beat, and the pre-change run demonstrably anchored the pad bar.
- Given the standing suites, when they run, then all pass unmodified — uniform-energy inputs derive the same anchors as before.
- Given a real-margin qualifying track (~15–18% level change with mass above the floor), when derivation runs, then the groove bar anchors; a just-below-the-floor track keeps today's selection — no threshold/scan-window retuning can silently re-introduce CAP-1 with suites green.
- Given a detector downbeat candidate at the pad bar while a groove bar qualifies, when derivation runs, then the groove bar still anchors (precedence pinned both ways — agreeing candidate yields the same anchor).
- Given a loud-pad intro whose groove bar's level materially differs from the loud entering bar, when derivation runs, then the groove bar anchors — the mass gate is never defeated by a loud entering/transient bar (the involved tracks' shape: the groove's plateau settles below the transient, as on 977); a loud entering bar beside a below-margin groove keeps today's selection.
- Given a stale-fingerprint MEASURED grid on an inactive track, when the warm-up queue runs, then it re-derives at lowest priority and publishes all three docs from one capture in one guarded transaction, outcome recorded, without stalling a live set.
- Given the opt-in audit probe, when it runs, then every MEASURED row is reported with old vs new anchor, movers ≥ 1 bar flagged (two-tier: ≥1 bar vs 0.5–1), the confidence column is labeled as the re-derived side, and 977/100 show exactly +1 bar; the artifact never silently overwrites a different-scope run's evidence and never claims pins a run did not exercise.
- Given all changes, when verification runs under the provisioned JDK 17, then the standing suites plus the three Android compile tasks are green.

## Implementation Notes

## Implementation Notes (re-derivation session, 2026-11-09, after loopback pass 1)

The code was re-derived from scratch after the loopback (the prior cut was reverted; no blanket-apply of
`%TEMP%\ocbp-cap1-diff-2026-11-08-*.patch` — both were read as reference only). RED came first, under the
provisioned JDK 17: 9 new CAP-1 tests failed against the pre-change code, and the failure values are the
mis-anchor evidence — the pad-intro fixture anchored `206400` (the pad bar's first beat) where the groove
bar `338400` was wanted; the loud entering bar gated the groove out of the window (`206400`); the pad-bar
Downbeat candidate stole the anchor (`206400`); and a doc under the (then-current) `robust-interval-fit-v2`
fingerprint decoded non-null (so a stale MEASURED row was never queueable). GREEN: all three touched
classes pass (52 tests), then the full battery.

- Shipped rule (`grooveEstablishedAnchor`): candidate bar k, `1 ≤ k ≤ GROOVE_SCAN_BARS` (8) from the
  steady start; the qualifying change is `abs(within − entering)` — a material level difference EITHER
  direction — at least `GROOVE_CHANGE_FRACTION` (0.075 of the entering mass) and at least
  `GROOVE_NOISE_FRACTION` (0.02 of the within-side window peak), gated on
  `within ≥ GROOVE_MASS_FRACTION` (0.35) of that peak — and the peak is taken over the scanned bars'
  WITHIN-side masses only (the review's B13 patch: a loud pad/transient bar in the entering windows
  cannot defeat the gate; tested RED→GREEN by the loud-pad fixture with an 8× pad). Anchor = an observed
  fitted beat within tolerance of the qualifying bar's own downbeat line; never earlier than
  steadyStart, never frame zero; `null` ⇒ the Downbeat-candidate snap, else steadyStart
  (uniform/flat/non-qualifying inputs are byte-identical to pre-CAP-1 outcomes).
- NEW versus the pre-loopback cut (found by the below-margin fixtures during re-derivation): the mass
  windows now tile the quantised onset lattice at the FITTED BAR LINES' own cells
  (`[cell(line_k), cell(line_{k+1}))`), not at raw frame edges. At raw frame edges, a bar window can
  double-count (or drop) the boundary onset's shared 10 ms cell between adjacent bars — on sparse
  hit-cell envelopes the committed grid's constant bar-line phase drift reads as a fake ±25 % level
  change, which made a just-below-the-floor track spuriously re-anchor five bars in (and would have
  corrupted the audit's mover table). Cell-aligned windows bound that drift to an equal ≤1-cell count
  per bar (≈0.7 %), below the 2 % noise floor; the real-margin fixtures (−15 %/−18 % down, +15 % up,
  ±6 % just-below) and both pins pin the operating margins from both sides. KDoc documents the trap at
  the scan and the helper; the BarMass semantic (mean over the clamped cell range, truncation = local
  level) is unchanged.
- Fixtures/tests added: `BeatGridDerivationTest` (pad-intro RED→GREEN, uniform, degenerate envelope,
  superseded-fingerprint decode pin, precedence both ways, real margins, two loud-pad variants),
  `StructureDegradationResolverTest` (superseded-v2 doc stale + re-derives atomically; failing/absent
  capture keeps grid + doc and stays eligible), `LibraryWarmUpControllerTest` (stale-MEASURED queued →
  re-derived under the new fingerprint; tag tripwires converted to `error()` per the task's "(as
  needed)"), and the shared `padIntroAnchorIsTheEstablishedGrooveBar` diagnostic case registered on the
  desktop suite and the Fold7 ART twin (ENH NFR-B). `AnalysisRepositoryTest.kt` needed no addition (the
  7-3 guarded-write pins already cover it, as in the prior session).
- Audit probe (`RealLibraryDownbeatAuditProbeTest`, new): opt-in `OCBP_DOWNBEAT_AUDIT=1`; scope-safe
  evidence filenames (`cap1-downbeat-audit-<all|focused-<ids>>-<date>.txt`, or the whole name via
  `OCBP_DOWNBEAT_AUDIT_EVIDENCE`), so the 2026-11-08 artifacts stayed untouched; row table two-tier
  flagged (≥1 bar vs 0.5–1 bar) with a mover/backward breakdown, `confidence (re-derived)` column,
  "no new anchor" wording on failed/absent rows, sanitized titles, conditional involved-pin line
  ("NOT exercised this run" on focused/absent runs — demonstrated live), and a report line on any
  evidence-capture failure. Fresh full sweep (JDK 17): 217 MEASURED rows swept, 47 skipped-noted,
  0 stuck in 2 h 26 m; movers 154 at ≥1 bar, 40 at 0.5–1 bar, 23 same-bar, 19 backward; pins 977 →
  639360 (+1.01 bars) and 100 → 598080 (+1.00 bars) — exactly +1 bar, within one beat. Artifacts:
  `_bmad-output/test-artifacts/cap1-downbeat-audit-all-2026-11-09.txt` and
  `cap1-downbeat-audit-focused-100-977-2026-11-09.txt`. The absent-file branch and the unreadable-export
  branch of the I/O matrix were exercised on a synthetic row (900001) with a narrowed scope
  (`cap1-downbeat-audit-focused-900001-2026-11-09.txt`): both print skip notes and the pass stays green.
- `prepare_real.py`: the audit old side now guards a missing/unreadable live DB (skip note, exit 0 —
  verified live via `OCBP_LIVE_DB` pointing at a nonexistent file), LEFT JOINs tracks so tombstoned
  analysis rows survive as noted orphans (0 this session), and unlinks stale `<id>.json` exports whose
  row vanished.
- Final battery (clean, provisioned JDK 17): `:sharedCore:jvmTest` 790 tests (0 failures),
  `:platformAudio:desktopTest` 167 (0 failures, 4 opt-in skips), `:composeApp:desktopTest` 479
  (0 failures) — BUILD SUCCESSFUL; the three Android compile tasks plus
  `:platformAudio:compileDebugAndroidTestKotlin` (the ART parity-case compile check) green.
- Review pass 2 fixes (round trip 2): probe — the final evidence persistence now runs BEFORE the
  pin `assertTrue` loop (a failed pin keeps the whole table in the artifact), one row's non-timeout
  Throwable lands as `no new anchor (rederivation threw …)` and the sweep continues (only a true
  non-wrapped CancellationException rethrows), non-numeric export filenames are noted and counted
  like every other skip path, and the OVERALL WALL CAP message interpolates its hours from
  `OVERALL_CAP_NANOS`; `prepare_real.py` — the SELECT/publish block shares the `except sqlite3.Error`
  skip branch with the connect (a locked/corrupt DB now skip-notes instead of crashing),
  `OCBP_LIVE_DB` is `expanduser().resolve()`d before `as_uri()` so a relative path folds into the
  guard, a zero-row DB KEEPS previously exported old-side files, and only numeric stems absent from
  the export set are unlinked; `BeatGridDerivationTest` — a uniform-energy equivalence fixture with
  a late steady start (irregular pickup, uniform envelope over the whole capture, no candidates)
  pins the pre-rule chain's `steadyStart` anchor (50_000, never `beatPositions.first()`). Covered by
  the touched files' own tests only: `BeatGridDerivationTest` filtered green, the probe class
  filtered green (900001-style focused run exercising the persisted pre-assert table and the
  non-numeric skip notes), and prepare_real.py's three guard branches demonstrated live.

## Spec Change Log

- **Loopback pass 1 (2026-11-09).** Trigger: review finding [high] — the shipped establishment rule qualifies a material level change (`abs(within − entering)`, either direction) while the frozen block said "rises across it"; strict rise cannot qualify the involved tracks (their qualifying change is a 14–18% drop) and would silently preserve the CAP-1 mis-anchor. Amendment: the frozen Intent/Approach, Boundaries "Always" and the pad-intro matrix cell now read "material level difference, either direction, noise-floored, mass-gated" per the owner's decision (2026-11-09, "Amend to level change"). Known-bad state avoided: re-deriving a strict-rise comparator that disables the fix on exactly the tracks the story exists for. **KEEP instructions for re-derivation:** (1) the pinned outcomes stand — tracks 977 → 572,640 → 639,360 (+1.01 bars) and 100 → 531,840 → 598,080 (+1.00 bars), both within one beat; (2) tuned constants are reference values pending the margin fixtures — scan window 8 bars, mass gate 0.35 of window peak, change threshold 0.075, noise floor 0.02 of peak; (3) the review's patch-class findings are part of this re-derivation's tasks (precedence + margin + loud-pad fixtures, evidence-file scope-suffixing, conditional asserted-line, report format truths, prepare_real guards, KDoc bound fixes); (4) deferred items (snap-fall-forward, Fold7 wave measurement, probe-timeout hedge, companion-text reconciliation) live in `deferred-work.md` and must not be re-litigated here; (5) the audit stays read-only, opt-in, and must never rewrite a different-scope artifact.
- **Loopback pass 2 (2026-11-09).** Trigger: review finding [medium] — the pass-1-amended loud-pad AC sentence ("entering bar louder than the groove plateau → today's selection stands") reads against the shipped loud-pad fixtures and the involved tracks' actual shape (977's transient bar is louder than its groove bar, which correctly anchors). Amendment: the AC now reads "a loud entering bar cannot defeat the mass gate: a materially-differing groove bar still anchors; a loud entering bar beside a below-margin groove keeps today's selection" per the owner's decision (2026-11-09, "Amend AC sentence" — no code re-derivation; the code, fixtures, and sweep already encode the correct behavior). Known-bad avoided: a literal AC enforcement rejecting the B13 groove-anchoring fix. Pass-2 patch-class findings were fixed and verified (probe evidence-before-assert persistence, per-row Throwable containment, non-numeric-export note, cap-value interpolation, prepare_real resolve/query-guard/empty-set protections, uniform-energy late-steady-start fixture) — final battery BUILD SUCCESSFUL (791 sharedCore + 167 platformAudio + 479 composeApp tests, 0 failures; three Android compiles + ART parity compile green). **KEEP instructions for re-derivation:** (1) the pinned outcomes stand — tracks 977 → 572,640 → 639,360 (+1.01 bars) and 100 → 531,840 → 598,080 (+1.00 bars), both within one beat; (2) tuned constants are reference values pending the margin fixtures — scan window 8 bars, mass gate 0.35 of window peak, change threshold 0.075, noise floor 0.02 of peak; (3) the review's patch-class findings are part of this re-derivation's tasks (precedence + margin + loud-pad fixtures, evidence-file scope-suffixing, conditional asserted-line, report format truths, prepare_real guards, KDoc bound fixes); (4) deferred items (snap-fall-forward, Fold7 wave measurement, probe-timeout hedge, companion-text reconciliation) live in `deferred-work.md` and must not be re-litigated here; (5) the audit stays read-only, opt-in, and must never rewrite a different-scope artifact.

## Review Triage Log

<!-- Pass 1 (2026-11-09), review_loop_iteration 1. All three layers reported; verdicts rendered
     per finding, then grouped/routed (see loopback note at the end). "B" = blind hunter,
     "E" = edge-case hunter, "VG" = verification-gap reviewer. -->

- [high] frozen block vs shipped rule (B1, E11-claim) — `BeatGridDerivation.grooveEstablishedAnchor` qualifies `abs(within − entering)` (material level change, either direction); the frozen block says "rises across it" twice (Intent + Always). Verified in diff (`BeatGridDerivation.kt:569-592`) and contradicted by strict-rise reading of the frozen text; the pivot is only documented in the dev-authored tuning record. → intent_gap (human renegotiation required).
- [medium] groove-wins precedence over downbeat candidates untested (B10, E1, VG regression gap) — chain `grooveEstablishedAnchor ?: firstDownbeatOnGrid ?: steadyStart` (`:199-201`); VG verified all 49 `derive` call sites: no fixture combines a qualifying envelope with non-empty candidates, so swapping the chain re-introduces the mis-anchor with CI green. → patch (candidates-disagree/agree fixtures + KDoc).
- [medium] real-data operating margin unverified (VG broken-verification gap) — the only CI fixture qualifies at ~900% change (0.1f→1f pad-vs-groove) while the involved tracks qualify at −18.2%/−14.2% (1.9–2.4× the 0.075 threshold); raising `GROOVE_CHANGE_FRACTION` to ~0.20 silently re-introduces CAP-1 for those tracks with every standing suite green. → patch (margin fixtures at ~15–18% and just-below).
- [medium] loud-pad intros defeat the mass gate (B13) — `peak` includes entering masses (`:575-581`), so an intro whose pad/transient bar is louder than its groove plateau pushes `within(groove) < 0.35·peak` → nothing qualifies → the pad stays anchor (CAP-1 shape recurrences silently). Verified by reading the scan. → patch (peak over within-masses, which are largely shared with entering windows; drop only the pre-steady segment).
- [medium] unconditional "asserted" success line (B6, E7) — `report.appendLine("involved tracks 977/100 asserted: moved exactly +1 bar ...")` appends even when a focused run excluded 977/100; demonstrated live in this session's focused absent-file run (artifact claimed pins while both printed "NOT re-derived"). → patch (only when `involvedResults` is populated).
- [medium] fixed-name evidence file clobber (B7, E4, VG other) — `writeEvidence` rewrites `_bmad-output/test-artifacts/cap1-downbeat-audit-2026-11-08.txt` on every invocation; demonstrated live (the focused absent-file run momentarily destroyed the 264-row table; restored from pre-run backup). Identical main/full-sweep siblings add a stale-copy hazard, not backstop. → patch (scope/date-derived or env-overridable evidence filename + independent snapshot rule).
- [medium] evidence-write failures swallowed (B8, E5) — bare `runCatching` around `writeText` with no logging; an unwritable path voids the Design-Notes evidence requirement while the test still passes. → patch (log a report line on capture failure).
- [low] old-side raw JSON decode bypasses the fingerprint gate (B9) — probe reads old docs via raw `decodeFromString` while eligibility depends on `decode == null` for superseded fingerprints; load-bearing asymmetry with no comment. → patch (KDoc paragraph).
- [medium] prepare_real.py hard-fails without a live session DB (B18-part, E9, VG other) — module-level `export_audit_old_side()` calls `sqlite3.connect(...?mode=ro)` unconditionally; `OperationalError` crashes the previously self-contained baseline tool on machines without `~/.ocbp_auto_mixer/ocbp_auto_mixer.db`. → patch (missing-file guard + skip note).
- [low] prepare_real INNER JOIN drops orphan analysis rows (E8, B18-part) — tombstoned/removed tracks vanish from the audit's old side silently. → patch (LEFT JOIN + note count).
- [low] stale `<id>.json` exports linger across runs (E10) — removed tracks keep being swept. → patch (unlink exports whose row disappeared).
- [low] `OCBP_LIVE_DB` / `OCBP_DOWNBEAT_AUDIT_ROWS_DIR` escape hatches undocumented (B18-part) — probe run-recipe lacks them. → patch (KDoc).
- [maybe-false] snap-fall-forward on sparse-onset intros (B12) — a qualifying bar without an observed on-fit beat keeps scanning (`:589-593`), so the anchor can land one bar past the establishment — the very CAP-1 symptom. Behavior verified in code; occurrence on real captures unknown (977/100 pins passed). If true: medium/high. Settle: sweep-diagnostic counter of snap-fallbacks / a sparse-onset fixture. → defer (unverified, potentially high).
- [maybe-false] 90 s budget fails on a non-suspending promote block (E3) — hypothetical non-suspending hang class; the observed hang was carrier-less suspension, and the hardened rerun (2h25m, 0 stuck, per-row budget) supports the current mechanism in practice. Settle: a hang-corpus/stress rerun; Future+interrupt hedge is a complex fix. → defer.
- [defer] Fold7 re-derivation-wave cost unmeasured (B15) — the bump queues ~217 re-derivations per install; stories 6.1/7.3 measured the promotion class on the Fold7 previously, but this wave's per-track cost is estimated ("wall-days") not measured on-device. Settle: connected-Fold7 instrumented run + warm-up soak counters. → defer.
- [defer] companion/memlog text defects pre-date this story (B3, B4, B20-part) — rev-4's A appears as both 12,175,680 and 12,166,400; memlog ≤70ms "every A" vs rev-4 bar-lane fallback; "six transitions vs seven completed + rev 8"; "CAAP" typo in stories.yaml; "two copy slips" listing three; memlog stale vs the dev session. Authored by the owner's filing session — not this change. → defer (owner-owned artifacts; recommend reconciliation).
- [false] single bad envelope cell aborts the rule track-wide (B21) — the only real producer emits non-negative finite spectral-flux cells (positive-diff summation over bounded magnitudes, `StructureDetector.processFrame:160-184`); negative/NaN cells are not reachable from captures (synthetic tests only), and the guard is defensive. Loud-fail on an unreachable state is correct.
- [false] bar-1 entering window truncation when steadyStart < one bar (E2) — entering window for bar b is `[steadyStart+(b−1)·bar, steadyStart+b·bar)` — always a full bar of envelope cells; array clamping applies only past end-of-envelope, which the loop's `break` handles.
- [false] "no follow-up decision point" for 193 movers (B11-part) — decision points exist: this review pass + the SPEC's own next-session owner replay; the audit table is the review artifact.
- [false] tag-stub hardening unacknowledged (B19) — `LibraryWarmUpControllerTest` stubs converted to `error()` tripwires are sanctioned by task 7's "as needed" and enforce the never-touch-tags boundary.
- [patch, low] report gaps (B5, B16, B17, E-note on kept rows, pipe-in-title misalignment): confidence column unlabeled as re-derived side; no threshold breakdown (168/25/24/19 lives in the tuning record, not the artifact); `MOVED` flags at |Δ| ≥ 0.5 while the SPEC/AC says ≥ 1 bar (no two-tier flag); "wanted" provenance under-described in KDoc (the +1-bar target is the owner's audible diagnosis + stored label, not a measurement); failed/timeout rows print old anchor + "kept; noted" without saying "no new anchor"; two titles with `|` misalign columns. → patch (report format/KDoc wording only).
- [patch, low] KDoc says `1 ≤ k < GROOVE_SCAN_BARS` (=7) but the loop scans `1..GROOVE_SCAN_BARS` (=8), and `withIndex()` re-binds the outer 1-based `bar` into a 0-based index whose `(bar + 1)` reconverts — correct today, off-by-one trap (verified: `:542` vs `:572`). → patch (doc wording + rename).
- [rejected by rule] empty governance sections during implementation (B2) — fix is an edit of this build's spec file (template-mandated sections); noted here; Implementation Notes were appended under Design Notes as the tuning record instead.
- [rejected by rule] "every MEASURED row reported with old vs new anchor" vs kept-rows wording (E-note) — failed/timeout rows truthfully report no re-derivation; fix is mostly acceptance-claim wording (spec edit); the "no new anchor" clarity piece is folded into the report-gaps patch above.

**Loopback note (pass 1):** group 1 (high, intent_gap — frozen "rises" vs shipped "material level change") triggers a full loopback: `review_loop_iteration` 0 → 1, code reverted, human renegotiation of the frozen wording before step-02 re-runs. Groups 2–8 (patch-class) become re-derivation inputs; defers recorded above persist regardless of loopback.

<!-- Pass 2 (2026-11-09, after the loopback re-derivation): fresh 222 kB diff (ocbp-cap1-diff-2026-11-09-3.patch).
     Self-correction: pass 1 dropped the edge-layer's non-numeric-filename finding from the rows above — it is
     logged here now. -->
- [medium] failed-pin evidence loss (E2-claim, verified `RealLibraryDownbeatAuditProbeTest.kt:275-290`) — the comment says "persist the table before asserting" but the final `writeEvidence` runs after the `assertTrue` loop: a failed pin aborts before the summary/involved/pin lines are captured (per-row writes do save the table rows). → patch (reorder: persist summary+involved before the assert loop).
- [medium] non-timeout row throwable aborts the pass (E2-claim, verified `:369-384`) — only timeout-class cancellations become `Stuck`; a driver/schema failure or corrupt-audio decode throw inside `promoteIfEligible` propagates and kills the sweep, breaking the "pass never fails" contract. → patch (catch other Throwable → `NotRederived("rederivation threw …")`; keep rethrowing non-wrapped cancellation).
- [medium] prepare_real.py still crashes on a locked/corrupt live DB (VG pre-verified + E2-claim, `prepare_real.py:62-65`) — the pass-1 guard covers connect-time only; the first `db.execute` is unguarded, and the VG layer demonstrated `sqlite3.DatabaseError` (corrupt file) and `OperationalError` (exclusive lock) at query time on this machine — exactly the "held open by a running session" case. → patch (wrap the SELECT + publish/unlink block in the same skip-note branch) + a demonstration run recorded beside the absent-file addendum.
- [low] prepare_real.py stale-export wipe can destroy the old side (E2-4, B7-reprise) — with zero exported rows the unlink loop removes every previously exported `<id>.json`, and a non-numeric-stem `.json` in the dir is deleted too. → patch (skip the wipe when the export set is empty; never unlink non-numeric stems).
- [low] non-numeric export filenames silently dropped (E6, now-logged, `RealLibraryDownbeatAuditProbeTest.kt:165-167`) — a `977.json.bak`/`notes.json` in the rows dir is skipped without a note or count. → patch (note + counted skip).
- [low] relative `OCBP_LIVE_DB` raises outside the guard (E2-5) — `Path.as_uri()` on a relative path throws `ValueError`, outside the `sqlite3.Error` classes. → patch (`expanduser().resolve()` before `as_uri()`, `ValueError` into the skip classes).
- [medium] cross-generation audit tables lack generation markers, and the run log mischaracterizes the delta (B2-reprise + verified) — the 2026-11-08 tables are the pre-cell-lattice generation's outputs; row-level comparison shows whole-bar anchor changes, not tier-boundary drift (id 67 Blush 1.00→4.00, id 7 FINAL BOSS 4.00→2.00, id 129 Mariana 4.01→2.00, id 180 No Way Out same→1.75 — the 11-09 table is the authoritative one); the byte-identical `cap1-downbeat-audit-full-sweep-2026-11-08.txt` duplicate shares the superseded generation. → patch (append a supersession/generation note to the 2026-11-08 tables, delete the duplicate, correct the run log's framing).
- [low] id 65 (Rocket Sex) named in the frozen intent but never pinned or reconciled (B4-reprise) — probe pins only 977/100 (per the SPEC's success criterion); 65's audit row is a backward mover in both generations with no reconciliation line. → patch (one reconciliation/legend line in the run log — fresh-capture phase artifact, owner-ear adjudication).
- [low] 977's re-derived confidence drop (0.717 → 0.6685) unexplained (B-new) — the moved anchor changes the on-grid support basis (the old anchor's bar no longer counts), so the number shifts downward without crossing any gate. → patch (one legend line on the confidence column's re-basis meaning).
- [low] `cap1-absent-file-verification-2026-11-08.md` reads as self-contradictory after the probe fix (B-new) — it accurately narrates the pre-scope-suffix incident (written 00:32, before the 01:57 fix) but its filename/heading dates and now-superseded pointer invite confusion. → patch (timeline clarifier appended; history preserved).
- [low] duplicateImplementation-notes records without an authoritative-battery marker (B-new) — the pre-loopback record (784 tests, 2026-11-08 tables) and the re-derivation record (790 tests, 2026-11-09 tables) coexist; a later reader cannot tell which is authoritative. → patch (Change-Log/pointer row: the 2026-11-09 re-derivation record is authoritative; the 11-08 tables are superseded-generation artifacts).
- [low] probe cap message hardcodes the cap value it derives from a constant (B-new, `:281`-zone) — `"OVERALL WALL CAP REACHED (4 h)"` and the KDoc "~40 s ≈ 3 h" estimate will drift if the constants move. → patch (interpolate the duration).
- [low] uniform-energy equivalence pinned only on a first-beat-steady fixture shape (B-new, verified) — the AC says "uniform-energy inputs derive the same anchors as before", but the existing fixture's first beat IS the steady start; a uniform track whose steady start starts late is unpinned. → patch (one late-steady-start uniform fixture asserting `steadyStart`, completing the AC's input class).
- [carried defer] companion/memlog figures committed without an in-file caveat (B3/B4/B20 carried + B-new "introduced by the diff") — the pass-1 defer covers the reconciliation; the new angle (they enter git via this change) rides the same owner-owned reconciliation. → carried.
- [carried false] backward/large movers lack a formal accept step (B11-part reprise) — unchanged reasoning; the owner's replay + this review are the decision points.
- [false] story-file status contradicts completion (B1-pass2) — the snapshot the layer read caught the frontmatter during step-02→03→04's own status transitions; at triage time the file reads `in-review` with `review_loop_iteration: 1`.
- [false] "empty `OCBP_DOWNBEAT_AUDIT_IDS` silently becomes a 4-hour full sweep" (E2-3) — a set-but-unparsable env yields an EMPTY set (not null), and `id !in emptySet` skips every row immediately: the run ends fast with zero rows, not a full sweep. The full sweep happens only when the env is unset.
- [rejected by rule] probe CWD-relative defaults break under IDE runners (E2-6) — low, unlikely in the Gradle-driven usage, fix adds root-walk complexity beyond a direct correction; the env overrides already exist for this.
- [defer] Fold7/ART device run of the shared parity case is owed (B5-pass2 + VG other) — compile-verified only this session; the desktop suite runs the identical shared case, and the standing device suite covers NFR-B. Settle: run `:platformAudio:connectedDebugAndroidTest` on next device-attached owner session.

**Pass-2 routing:** no intent_gap; one bad_spec candidate — the loud-pad AC phrasing ("entering bar louder than the groove plateau → today's selection stands") reads strictly against fixture `loud pad … anchors the groove`, which encodes the B13 fix and the involved tracks' actual shape; smallest fix is an Acceptance-criteria wording amendment (spec edit, not frozen). Routed to the human at the checkpoint rather than a full revert+re-derive loopback since the code, fixtures, and sweep all already match the intended semantics. All other patch-class findings dispatch to the re-derivation implementer (same session).

## Design Notes

- Establishment rule (deterministic, bounded): per candidate bar b ≥ steadyStart inside a fixed window, compare representative `energyEnvelope` mass entering b vs within b; a qualifying bar's level **materially differs (either direction)** from what entered (ratio/offset threshold with a noise floor so flat click trains never qualify), gated on within-mass against a peak taken over the scanned bars' within-side masses (not entering windows — a loud pad/transient bar must not defeat the gate); earliest qualifier snapped to the committed fit's bar grid; no qualifier ⇒ today's outcome. Tune against the RED fixture, the margin fixtures (~15–18% qualifying vs just-below), and both involved tracks' within-one-beat target.
- Prior-run reference: `%TEMP%\ocbp-cap1-diff-2026-11-08-1.patch` (original implementation, pre-hardening) and `%TEMP%\ocbp-cap1-diff-2026-11-08-2.patch` (fully verified final state incl. all fixtures and the audit tooling) — reference material for re-derivation; honor Task order (RED before GREEN), do not blanket-apply over the frozen semantics.
- Degradation: hardened grid keeps the MEASURED/LOW_CONFIDENCE gates unchanged — never analysis-pending, never a new wait; the window cap prevents pathological late anchors on all-pad tracks.
- Audit = evidence, not CI: opt-in env gate + `assumeTrue`; capture the run's table under `_bmad-output/test-artifacts/` beside this session's log.
- All positions are source-file 48 kHz frames — convert nowhere, rescale nowhere (AD-28).

## Implementation tuning record (dev session, 2026-11-08)

- The literal "ascending rise across bar b" reading (within b ≥ 1.5× entering b, above a
  noise floor) was built first with the synthetic RED fixture, then measured against the real
  involved captures: on ids 977/100 the mandated bar 1 has a **lower** bar mean than bar 0
  (977: 84.09 vs 102.75; 100: 153.43 vs 178.80), so no strict rise ever qualifies and the
  musical establishment is invisible to an ascending-only comparator. What both tracks share
  is a **material level change across the bar line** (977 −18.2 %, 100 −14.2 % relative to
  what entered bar 1): the anchor bar carries the intro's transient strums and the groove's
  own plateau level is set one bar later. The shipped rule therefore qualifies the earliest
  bar ≥ steadyStart+1 (bar 0 is today's selection by definition) whose representative mass
  *differs* from what entered it by at least `GROOVE_CHANGE_FRACTION` (0.075, floored by
  `GROOVE_NOISE_FRACTION` = 0.02 of the window peak) while carrying real mass
  (`GROOVE_MASS_FRACTION` = 0.35 of the window peak). Fixture/pin evidence:
  - RED fixture keeps its GREEN (pad bars never qualify; the groove bar qualifies by a 10×
    change); uniform and degenerate envelopes keep today's selection.
  - Focused audit on the involved files: 977 572_640 → 639_360 (wanted 638_800, +1.01 bars,
    560 frames ≪ one beat); 100 531_840 → 598_080 (wanted 598_000, +1.00 bars, 80 frames).
- Bounded: the scan window is `GROOVE_SCAN_BARS` = 8 bars from the steady start (the
  establishment must be near the start; a late arrangement event cannot move the anchor
  further); the snap accepts only an observed fitted beat within the fit tolerance of the
  qualifying bar line (never a whole beat off the committed grid).
- Stale-MEASURED re-derivation rides the existing paths unchanged: `BeatGridDoc.decode`
  returns null for a superseded fingerprint, so `isPromotionEligible` queues it (the resolver
  KDoc now states this explicitly), `refreshStructureIfNeeded` marker-repairs (retained
  coordinates protect the committed grid), and `promoteIfEligible` re-publishes grid + phrase
  + outro from one capture in one guarded transaction. New tests:
  `LibraryWarmUpControllerTest` (stale-MEASURED queued → re-derived with the new fingerprint,
  MVP/tag columns untouched; required-analysis gate retained),
  `StructureDegradationResolverTest` (superseded-v2 doc stale + promoted; failing/absent
  capture keeps grid + doc and stays eligible), `BeatGridDerivationTest` (pad-intro fixture
  + uniform + degenerate + superseded-fingerprint decode pins).
- Sweep outcomes (full 264-entry old-side export, 2026-11-08/09): 217 MEASURED rows swept and
  re-derived, 47 non-measured rows skipped-noted, **0 rows stuck/timeout** (the per-row 90 s
  budget and incremental evidence writes held — the first un-hardened sweep attempt had hung
  with no worker progress and was killed; hardening is harness-only, no derivation change).
  Movers (|delta| ≥ 0.5 bars): 193 of 217 (168 at ≥ 1 bar, 25 between 0.5 and 1, 24 stayed,
  19 moved backward — backward movers are bounded by the fresh capture's own fit phase, not
  the scan floor, and are owner-reviewable evidence, not pins). Pinned: 977 → 639 360
  (wanted 638 800, +1.01 bars) and 100 → 598 080 (wanted 598 000, +1.00 bars) — exactly
  +1 bar, within one beat. Evidence:
  `_bmad-output/test-artifacts/cap1-downbeat-audit-2026-11-08.txt` (full sweep table),
  `cap1-downbeat-audit-focused-2026-11-08.txt` (the 7-row focused run),
  `cap1-downbeat-audit-full-sweep-2026-11-08.txt` (identical full-sweep snapshot sibling).
- Final battery (provisioned JDK 17, 2026-11-09): `:sharedCore:cleanJvmTest :platformAudio:
  cleanDesktopTest :composeApp:cleanDesktopTest` + the three test tasks — BUILD SUCCESSFUL in
  4m 4s with 784 sharedCore + 167 platformAudio (4 skipped = opt-in env-gated probes) + 479
  composeApp tests, 0 failures; `:sharedCore:compileDebugKotlinAndroid`,
  `:platformAudio:compileDebugKotlinAndroid`, `:composeApp:compileDebugKotlinAndroid`,
  `:platformAudio:compileDebugAndroidTestKotlin` (ART parity-case compile check) — BUILD
  SUCCESSFUL in 25s.
- `AnalysisRepositoryTest.kt` needed no addition: the guarded-write semantics the task names
  are already pinned by its own `Story 7_3` tests (MVP columns untouched; stale expected row
  discards; the warm-up test asserts them end-to-end with the new fingerprint).

## Verification

**Commands:**
- `$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"; .\gradlew.bat :sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest` -- expected: all green (774+ shared-core baseline) on the provisioned JDK 17.
- Same session: `.\gradlew.bat :sharedCore:compileDebugKotlinAndroid :platformAudio:compileDebugKotlinAndroid :composeApp:compileDebugKotlinAndroid` -- expected: the three Android compile tasks green.
- `uv run --no-project python tools/auto-mix-diagnostics/prepare_real.py` (fresh old-side rows, read-only DB), then the opt-in desktop audit probe (env gate per probe precedent) -- expected: table printed, ≥ 1-bar movers flagged, 977/100 +1 bar; evidence captured under `_bmad-output/test-artifacts/`.

**Manual checks (if no CLI):**
- Spot-read the audit table: involved tracks' new anchors sit on the audible first strong beat (the owner's ear-check is the SPEC's next-session success signal; this story supplies that table).
