---
title: 'Failure-class regression + cross-target parity (Epic 8, story 8.7)'
type: 'feature'
created: '2026-12-03'
status: 'done'
route: 'dispatch'
review_loop_iteration: 0
context: []
baseline_commit: 7357ede9f8565400bda8028fbd632520d54af483
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** Stories 8-1..8-6 shipped the owner grid/cue editor, its storage, the Effective Grid resolution and the cue-honoring scheduler, each verified against synthetic 120/128 BPM fixtures. Nothing yet proves the editor against the tracks that motivated it (the CAP-1 failure classes), proves that an uncalibrated track is untouched, or shows the editor behaving identically on Windows 11 and the Fold7. Each story deferred its parity run to this one (8-1 finding 23, 8-4 BH5, 8-5 Verification "full parity run is 8.7's").

**Approach:** A regression/parity gate, not a feature. (1) Pin the diagnosed CAP-1 classes as fixtures built from the real evidence values — control 166, which-bar 231/176, meter/fit-phase 65/13/126, steady-start 100 — through the real chain (editor transforms → `OwnerDocumentWriter` → analysis row → `StructureAwareTransitionPlanner` → persisted `MixPlan`). (2) Prove the control track byte-identical with and without owner documents. (3) Run the same owner-document cases on desktop JVM and Fold7 ART through the existing `platformAudio` parity lane. (4) Add the Fold7 instrumented half the editor never had. (5) Record the parity acceptance run honestly: automated / device-automated / owner-visual / not performed. One production patch is in scope because AC-4 requires it (P1 below); nothing else in engine behaviour changes.

> **Amendment 2026-12-03 (owner ruling) — replaces P1 as written.** The owner rejected
> the plan-time P1 ("refuse AUDITION whenever a cycle is armed"): the epic's AC-4 explicitly
> contemplates auditioning during a live set, FR-9's refusal rule is narrow (only while *the
> track* anchors an armed/in-flight cycle), and the increment's purpose is calibrating by ear
> while the set plays — Story 3.5 re-arms after every transition, so "refuse while armed" would
> effectively disable AUDITION during any live set. The production patch is therefore **not a
> refusal**: the audition stays allowed and the set RESUMES. The real defect (an audition load
> interrupts the armed cycle and nothing re-arms the loop) is fixed by remembering that a cycle
> was armed immediately before the load and routing the post-load re-arm through the existing
> engaged-manual-load seam (`handleManualLoadWhileEngaged` → `requestMixCycle`) with the
> auditioned track as the new playing reference. `App.kt` is unchanged. See the I/O matrix's
> LIVE-SET AUDITION row and the (amended) P1 entry under Decisions.
>
> **Amendment 2026-12-04 (review round 1, F1).** The claim that "the `isAudition` suppression
> prevents the audition from arming itself as the next candidate" held only on the branch where
> the audition landed on the PLAYING deck. When it landed on the non-playing/armed deck while the
> other deck played, `handleManualLoadWhileEngaged`'s PLAYING branch ran `armManualSelection`,
> priming the probe HELD and recording it as a MixPlan `chosenTrackId`. The re-arm path now
> carries the audition flag (`reArmAsAudition`): that branch tears the probe down and re-arms a
> FRESH pick relative to the audible reference instead. Both branches now share the invariant
> pinned by `Story 8_7 F1 - an audition on the non-playing deck never arms itself and the loop
> re-arms a fresh pick`.
>
> **Amendment 2026-12-04 (review round 2, F1-audibility).** Round 1's F1 fix freed the deck by
> stopping the probe and arming a fresh pick over it — ownership-correct but the probe was
> inaudible (a blip), contradicting AUDITION's purpose. Round 2 leaves the probe **audible** on
> the non-playing deck, arms nothing over it, and resumes the set from the still-playing reference
> when the probe ends (natural EOS / owner stop of the probe deck / re-load). Test renamed to
> `Story 8_7 F1 - an audition on the non-playing deck stays audible and the loop resumes when the
> probe ends`.

## Boundaries & Constraints

**Always:**
- Real evidence values. Fixture anchors/intervals come from `_bmad-output/test-artifacts/cap1-spotcheck-listen-sheet-2026-11-10.md`, `cap1-lead-investigation-2026-11-10.md` and the 2026-11-10 groovetrace. Where the evidence has no value (phrase/outro docs, decoded length) the fixture says so in a comment rather than implying it was measured.
- The chain under test is the real one: `OwnerDocumentWriter` guarded writes over a real SQLDelight database, `PhraseMapDoc.rebasedTo` via the writer (never hand-built re-based docs), the planner's `decide()`, the controller's own entry points (`saveOwnerGridCalibration`, `saveOwnerCue`, `onAuditionTrack`).
- Byte-identical means byte-identical: the persisted JSON of a control-track `structureSchedule` contains none of the four owner/cue keys, and the `TransitionPlan` (start + phases) equals the pre-owner plan for the same inputs.
- No owner document is ever written by a test path that bypasses the writer, except where a test deliberately seeds an invalid document to prove fail-closed reading.
- Every Gradle command runs on the provisioned JDK 17 (`%USERPROFILE%\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2` as `JAVA_HOME`).
- The parity record states, per surface and per target, which evidence class was collected. A step not performed is written as "not performed", never omitted or implied.

**Never:**
- No picker, no-repeat pool or AD-8 commit-gate change; no derivation/detector change; no tag writes; no `CURRENT_VERSION` bump; no migration; no new UI surface, control or microcopy string.
- No change to the planner's precedence, the cue predicate or the not-honored vocabulary (8-6's owner ruling stands).
- No change to how an uncalibrated row resolves, plans or serializes.
- No platform branch (`if (isAndroid)` / desktop-only code path) to make a parity test pass: a parity gap is fixed in `sharedCore`/shared `composeApp` code (AD-3/AD-18).
- No App-root test harness (the 8-4/8-5 ledger defers stand; this story does not close them).

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|---|---|---|---|
| CONTROL (AC-1) | Track 166 row (committed 1_032_480 / 16_352), no owner documents | Plan A on the 166 lattice; record's `cueHonored`/`cueNotHonoredReason`/`cueAnchorSourceFrame`/`ownerGridUsed` all `null`; persisted JSON has none of those keys | N/A |
| CONTROL-INVALID (AC-1) | Same row with undecodable bytes in one or both owner columns | Reads as no owner document: same plan, same record as CONTROL | Fail-closed decode (pre-existing); pinned as equal to CONTROL |
| WHICH-BAR (AC-2) | 231 or 176 row; owner sets bar 1 at committed/retained bar +13 | Owner doc anchor = that bar line, interval unchanged, primitives `[BAR_INDEX_NUDGE]`; stored phrase doc re-based (owner-rebase marker); next plan's A = owner anchor + k·4 bars, i.e. `(A − committedAnchor) mod 4·bar == bar` (the uncalibrated plan gives `0`) | Interval outside ±2% → `Rejected(INTERVAL_BOUND)`, nothing written |
| METER/FIT-PHASE (AC-2) | 65, 13 or 126 row; owner sets bar 1 at the bar line, then −1 BEAT | Owner anchor = bar line − interval, primitives `[BAR_INDEX_NUDGE, BEAT_PHASE_ROTATE]`; next plan's A satisfies `(A − committedAnchor + interval) mod bar == 0` | A rotate that leaves the track is refused by the transform (existing) |
| STEADY-START (AC-2 supporting) | 100 row with a persisted Suggest document; owner taps STEADY START, APPLY, SAVE | Anchor-only calibration at 531_840 (`[BAR_INDEX_NUDGE]`); plan lands on the bar-0 lattice | No document → strip disabled (existing 8-4 behavior) |
| PROVENANCE (AC-3) | Calibrated row, with a honored cue / a not-honored cue / no cue | `ownerGridUsed == true` in all three; cue fields `true`+null, `false`+reason+anchor, and three `null`s respectively — also after the arm-time prompt rebuild | Corrupt cue bytes → all three cue fields `null`, `ownerGridUsed` still `true` |
| LIVE-SET EDIT (AC-4) | Cycle armed; owner saves a calibration and a cue on the outgoing track | No new MixPlan row; armed record and published envelopes unchanged; outgoing `DeckState.beatGrid` still the committed grid; when the boundary is crossed the cycle completes and the loop re-arms | Guarded-write `Discarded` is a retry outcome (existing) |
| LIVE-SET AUDITION (AC-4) | Cycle armed or mid-fade; owner presses AUDITION on any track | **Allowed (2026-12-03 owner ruling — replaces P1's refusal).** The audition loads/plays; the interrupted cycle does not re-arm over the probe. On the playing deck the audition becomes the new reference and the loop re-arms immediately; on the non-playing/armed deck the probe stays **audible** and the loop resumes from the still-playing reference when the probe ends (natural EOS / owner stop of the probe deck / re-load). The probe is never armed HELD nor a MixPlan `chosenTrackId`. No `MIX_CYCLE_*` degrade; the narrow 8.3 refusal (the anchored track / an in-flight commit walk) is untouched | Gap P1 (amended; review round 1 F1 + round 2 audibility) — see Decisions |
| MERELY-PLAYING AUDITION (AC-4) | No cycle armed; target deck merely PLAYING | Confirm first; restart only after the owner confirms (existing 8-3 behavior) | Unchanged |
| STRETCH BOUND (AC-5) | 65 row (interval 16_540); request 16_870 / 16_871 / 16_210 / 16_209 | Saved / `Rejected(INTERVAL_BOUND)` / Saved / `Rejected(INTERVAL_BOUND)`; a rejection writes nothing and leaves no owner column set | 50·Δ ≤ current is the exact test (existing function) |
| PARITY (AC-6) | The owner-document cases run on desktop JVM and Fold7 ART | Identical owner-doc bytes, re-based phrase bytes and decision JSON on both targets against values pinned in the shared case file | Any divergence is a `sharedCore` defect, fixed there |

**Decisions (plan-time, 2026-12-03 — flagged for owner sign-off at the story checkpoint):**

- **P1 (amended 2026-12-03 by owner ruling) — an audition during a live set is allowed, and the set must resume.** Plan-time P1 proposed refusing the audition whenever a cycle was armed; the owner rejected that: on a two-deck mixer an armed cycle owns both decks, Story 3.5 re-arms after every transition, and AC-4 explicitly contemplates editing/auditioning during a live set, so the refusal would effectively disable AUDITION for the whole set (FR-9's refusal is narrowly about *the track* anchoring the cycle). The actual defect traced at plan time stands: `loadTrack` calls `interruptArmedTransition()` unconditionally and nothing re-arms the loop, so the set silently stopped. **Shipped fix:** `onAuditionTrack` snapshots whether a cycle was armed/in flight immediately before the load; the analysis child then runs the EXISTING engaged-manual-load seam with the audition flag — `engineStartManualLoad` (fresh pick relative to the auditioned deck) when nothing else plays; when the other deck plays, the probe is left AUDIBLE on the non-playing deck and nothing is armed over it, and the set resumes from the reference when the probe ends (owner stop / natural EOS / re-load; review rounds 1–2). The `isAudition` suppression, completed by `reArmAsAudition`, prevents the audition from arming itself as the next candidate on either branch. `App.kt` is unchanged (the narrow `editorAuditionBlocked` line already does the right thing). M5 was written first and failed on the re-arm wait; F1 was written red-first in both rounds (never armed; then never replaced); all pass. The narrow 8.3 refusal remains and is pinned by its own tests.
- **Fixture provenance.** 231/176 bar-line readings are marked provisional in the evidence sheet (count-mark-indistinguishable); the class membership is not in dispute, so they are used as which-bar fixtures. Track 68 is unresolved in the evidence and gets no fixture.
- **Where the shared ART cases live.** `platformAudio/src/diagnosticTest` is the repo's only source set compiled into both a desktop test set and the Android instrumented set (`StructureDegradationPolicyCases`, `BeatGridIntervalFitParityCases` precedent). `sharedCore` has no shared JVM+Android test source set, so the ART half of the owner-document cases lives there.

</frozen-after-approval>

## Code Map

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlanner.kt` — read only. `decide()` (~L88-335) is the scheduling owner; `ownerCue` is a trailing defaulted parameter.
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — **P1 (amended) patch site**: `onAuditionTrack` snapshots the armed/in-flight state and passes `reArmLoopAfterLoad` into `loadTrack` (~L1697); `loadTrack`'s two analysis arms run `handleManualLoadWhileEngaged` when `!isAudition || reArmLoopAfterLoad` (~L1382/L1423). `isTrackAnchoringMixCycle` is unchanged. Read only otherwise: `saveOwnerGridCalibration`/`saveOwnerCue` (~L1624-1642), `armCommittedTransition` provenance stamping (~L3207-3223, ~L3345-3351), the prompt rebuild's `record.copy` (~L3322), `loadTrack`'s `interruptArmedTransition()` (~L1295).
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/metadata/OwnerDocumentWriter.kt` — read only: `saveGridCalibration` (bound + re-base + re-snap, one guarded write), `withinMicroStretchBound` (exact ±2%).
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/OwnerGridCalibrationDoc.kt`, `OwnerCueDoc.kt`, `PhraseMapDoc.kt` (`rebasedTo`), `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/MixPlan.kt` (`StructureScheduleDecision` additive fields) — read only.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/editor/EditorOverlayModel.kt` — read only: `EditorEditState` transforms (`setAnchorToBarLine` L684, `nudgeBars` L711, `rotateHalfBeats` L727, `stretchInterval` L745, `applySuggestedAnchor` L692), `editorAuditionPlan` L1277.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` — **read only (P1 amended: no change needed)**. The snapshot-open `editorAuditionBlocked` (~L323) keeps the narrow `isTrackAnchoringMixCycle` guard; the audition is allowed while a cycle is armed and the set resumes instead.
- `platformAudio/build.gradle.kts` — read only: the pattern to mirror (`kotlin.srcDir("src/diagnosticTest/kotlin")` on both `desktopTest` and `androidInstrumentedTest`).
- `composeApp/build.gradle.kts` + `gradle/libs.versions.toml` — add a shared `src/parityTest/kotlin` directory to `desktopTest` and `androidInstrumentedTest`; add the Android Compose UI-test dependencies to `androidInstrumentedTest`.
- Do NOT touch: `BeatGridDerivation.kt`, `TrackAnalysisResolver.kt`, `HarmonicBpmPicker`, the warm-up/promotion lane, `BlendProgramCompiler`, tags, the schema/migrations, `EditorOverlay.kt`.

## Tasks & Acceptance

**Execution** (each task maps to the AC clauses named; new test files are justified in Dev Notes):

- [x] **T0 — Pre-flight (no AC).** Confirm `git rev-parse HEAD` = `7357ede9…` and record the real HEAD as `baseline_commit` if it moved. The working tree carries an uncommitted fix in `MixerControllerTest.kt` (the Story 5_11 CUE press-and-hold race, ~L1510-1530). Keep it: do not revert or reformat it; this story edits the same file around it.
- [x] **T1 — [sharedCore] `OwnerFailureClassRegressionTest.kt` (new, jvmTest) — AC-1, AC-2, AC-3.** Seven tests over the fixture table in Dev Notes, each through writer + repository + planner.
- [x] **T2 — [sharedCore] `MixPlanSerializationTest.kt` +1 — AC-1.** The control-track golden-encode test.
- [x] **T3 — [sharedCore] `StructureAwareTransitionPlannerTest.kt` +1 — AC-1.** The 166 control's no-structure MVP delegation.
- [x] **T4 — [sharedCore] `OwnerDocumentWriterTest.kt` +1 and `TrackAnalysisResolverTest.kt` +1 — AC-5, AC-2.** The 65-interval bound on a real interval; the 176 retained-lattice resolve.
- [x] **T5 — [sharedCore] `MixerControllerTest.kt` +6 — AC-1, AC-2, AC-3, AC-4, AC-5.** Controller-entry-point tests M1-M4, M6, M7 (Dev Notes).
- [x] **T6 — [sharedCore] Patch P1 (amended 2026-12-03; review F1 2026-12-04), red test first — AC-4.** M5 written and watched failing on the re-arm wait; then the `onAuditionTrack` re-arm snapshot + `loadTrack`'s `reArmLoopAfterLoad` seam; watched passing. Review round 1 added `reArmAsAudition` so the PLAYING branch never arms the probe (F1), with its own red-first test. No `App.kt` change was needed.
- [x] **T7 — [platformAudio] `OwnerCalibrationParityCases.kt` (new, diagnosticTest) + `OwnerCalibrationParityTest.kt` (new, desktopTest) — AC-1, AC-2, AC-3, AC-5, OGC FR-13.** Cases C1-C6; pin the expected digests from the desktop run.
- [x] **T8 — [platformAudio] `OwnerCalibrationParityInstrumentedTest.kt` (new, androidInstrumentedTest) — AC-6 (device).** Thin runner over the same cases. Compile gate green; **device run not performed — no device** (recorded in T12).
- [x] **T9 — [composeApp] `EditorOverlayModelTest.kt` +5 — AC-2, AC-5, AC-6.** Real-fixture editor-transform tests E1-E5.
- [x] **T10 — [composeApp] `src/parityTest/.../EditorOverlayParitySmoke.kt` (new) + desktop runner + build wiring — AC-6.** One shared UI smoke over the eight AC-6 surfaces, run on desktop.
- [x] **T11 — [composeApp] `EditorOverlayParityInstrumentedTest.kt` (new, androidInstrumentedTest) — AC-6 (device).** The same smoke on the Fold7: compiled and green at the Android compile gate; **run not performed — no device**.
- [x] **T12 — Parity acceptance record `_bmad-output/test-artifacts/epic8-parity-run-2026-12-03.md` (new) — AC-4, AC-6.** Per-surface, per-target evidence table; Fold7 and owner-visual rows marked "not performed" with reasons.
- [x] **T13 — Ledger and tracker.** The 8-6 "cue provenance on prompt-rebuilt plans" entry is struck/resolved (M6); the Story 5_11 CUE press-and-hold race is marked RESOLVED; every App-root-harness entry left open. `sprint-status.yaml` 8-7 entry → `review`; `README.md` untouched (not `done`).
- [x] **T14 — Review round 1 (2026-12-04).** F1: audition on the non-playing/armed deck must never arm itself — fixed with the `reArmAsAudition` branch + new red-first test `Story 8_7 F1 …`. F2: M4 strengthened with new-MixPlan/distinct-envelope evidence. N1: smoke Suggest/AUDITION/fold titles made truthful (APPLY now actually clicked; fold row corrected in T12). N2: METER_65 class-signature provenance disclosed. N3: exact alignments pinned for the three METER rows and STEADY_100.
- [x] **T15 — Review round 2 (2026-12-04, F1-audibility).** The round-1 mechanism made the probe inaudible (stopped + replaced). Now: the probe is left PLAYING on the non-playing deck, nothing is armed over it, and the set resumes from the still-playing reference when the probe ends — natural EOS (transport-sync `maybeResumeAfterAuditionProbe`), owner stop of the probe deck (`onStop` hook), or a re-load. F1 test rewritten red-first to assert probe audibility, no fresh pick, then a resume after the probe is stopped. All gates re-run green.
- [x] **T16 — Review round 3 (2026-12-04, state-machine edges).** F-A (failed audition load restores the set via `resumeSetFromAuditionInterrupt`), F-B (failed seek never parks a resume on a STOPPED deck), F-C (a replacement audition keeps the pending resume). F-D covered by a new natural-EOS test using the new fixture `deckPush` accepting-sink + `SlowEndingDecoder` seams. Red-first for F-A/B/C; the F-D attempt succeeded (no residual beyond the fake-port note). Residual QA items recorded in `deferred-work.md` (new Story 8-7 section).
- [x] **T17 — Round 5 (2026-12-04, pre-existing test-quality carried in this tree).** `onCueReleased` reordered to pause-then-seek (Story 3.12 stop-as-pause) so the deck rests exactly at the cue; new deterministic regression test red at 335_872 frames before the reorder, green after; repeated-tap release assertion kept. Ledger updated to cover both halves.

**Acceptance Criteria:**

- Given the CAP-1 class tracks as fixtures, when the regression suite runs, then the 166 control with no owner documents schedules byte-identically — plan, record and persisted JSON — and an invalid owner document on that row reads as absent (OGC FR-13, SM-C1).
- Given a which-bar calibration on 231 or 176, the Effective Grid's anchor is the owner-selected bar and the next plan's alignment lands on the owner phrase lattice; given a meter/fit-phase calibration on 65, 13 or 126 (bar-index nudge + one-beat rotate), the next plan's alignment lands on the owner's bar line minus one beat (SM-1, OGC FR-3/4).
- Every plan on an owner-calibrated grid records `ownerGridUsed = true`; every evaluated cue records honored, or not-honored with its reason, including on a prompt-rebuilt plan (OGC FR-12).
- Given a live set with a cycle armed, when the owner saves a calibration and a cue on the outgoing track, the armed plan, its envelopes and the live deck's grid are unchanged and the cycle completes into the next one (proven by a NEW MixPlan row for the new reference, not envelope presence); an audition pressed while a cycle is armed is ALLOWED and the set RESUMES without sacrificing the audition — on the playing deck the audition becomes the new reference, on the non-playing/armed deck the probe stays audible and the loop resumes from the still-playing reference when the probe ends (it is never primed HELD nor recorded as a MixPlan `chosenTrackId`); the narrow 8.3 refusal for the anchored track / an in-flight commit walk is unchanged; with nothing armed, an audition on a merely-playing deck still confirms first (OGC NFR-D, SM-3, OGC FR-9). No stalls, underruns or dead air are asserted at controller level (no degrade message, cycle completes/re-arms); the audible claim rests on the owner listening pass recorded in T12.
- A micro-stretch request one frame beyond ±2% of the current interval is rejected with nothing written, at writer and controller level (OGC FR-5, AD-29).
- Given the full feature set, when the parity acceptance run executes, entries, canvas, primitives, Suggest, cue, audition, save/revert and the fold-mid-edit decision behave identically on Windows 11 and the Fold7 (unfolded) for everything the automated suites reach; the remainder is listed in the T12 record as owner-visual or not performed (OGC NFR-A, MVP NFR-1). No parity fix lands as a platform branch.

## Implementation Notes

**2026-12-03 owner ruling (P1 replaced).** AUDITION is **allowed** during an armed/live set; the
interrupted cycle **re-arms** so the set continues. Shipped design: `loadTrack` gained a trailing
`reArmLoopAfterLoad: Boolean = false`; `onAuditionTrack` snapshots `lastArmedCommit != null ||
mixCycleEngine?.inFlightCandidateTrackId != null` immediately before the load and forwards it; both
analysis arms run `if (!isAudition || reArmLoopAfterLoad) handleManualLoadWhileEngaged(deckId,
reArmAsAudition = isAudition)`. That routes the post-load re-arm through the **existing**
engaged-manual-load path with the auditioned deck as the playing reference on the "nothing playing"
branch, and — review round 2 (F1-audibility) — leaves the probe AUDIBLE and arms nothing over it on
the "other deck PLAYING" branch, resuming the set from the reference when the probe ends
(`onStop` / natural EOS / re-load). The narrow 8.3 press-time refusal
(`isTrackAnchoringMixCycle` + any in-flight commit walk) is untouched; `App.kt` needed no change.
M5 and F1 were written first: M5 failed on the re-arm wait; F1 failed on the probe invariant and,
after round 2, on probe audibility; review round 3 added F-A/F-B/F-C red-first (failed load, failed
seek, replacement probe) and F-D (natural EOS) — all pass. A probe that never became audible
restores the set immediately (`resumeSetFromAuditionInterrupt`); a replacement probe keeps the
pending resume; the natural-EOS observer uses the same fresh-pick seam.

**Hand-computed expectation corrected at first run.** The E3 press count was hand-written as
"36 accepted, the 37th refused (Δ334)". The transform's real arithmetic gives **35 accepted** —
the 35th lands at 16_214 (Δ326) and the 36th would round to 16_205 (**Δ335** > the exact ±330
bound). The test pins 35 / 16_214 / Δ>330 (the bound's own property assertions still hold
independently, so this is a corrected hand slip, not a weakened assertion). Two other plan-time
hand slips were corrected in the same spirit: E1's 231 bar line is `beatIndex = 52` (13 bars ×
4 beats), not 53 (a beat tick); E4/the plan's `STEADY START` chip label carries the before-bar-1
time suffix when it sits before a calibrated anchor.

**Known flakes / standing policy.** The Story 5_11 CUE press-and-hold race in
`MixerControllerTest` is **resolved** in the working tree (2026-12-03): the racy
post-`PLAYING` exact-frame assert was replaced by the deterministic
`seekResetDeckPosition(DECK_1, 0)` call-log proof; the exact cue frame is still asserted on the
release half. See `deferred-work.md` (code review of 7-2). A failure there is now a regression to
investigate, never a flake to re-run. Full evidence: `:sharedCore:jvmTest --rerun-tasks` green at
906 tests on 2026-12-03 before this story's additions.

## Spec Change Log

## Review Triage Log

## Dev Notes — file-by-file blueprint

### Fixture table (48 kHz frames; conversions exact)

| Key | CAP-1 id · title | Class | Committed anchor | Interval | Bar | Owner truth | Calibration |
|---|---|---|---|---|---|---|---|
| `CONTROL_166` | 166 · Rendah – Dub Monster (VIP) | rule correct | 1_032_480 | 16_352 | 65_408 | = committed | none |
| `WHICH_BAR_231` | 231 · Voltage – Barbera (VIP) | which-bar | 1_253_280 | 16_446 | 65_784 | 2_108_472 (anchor + 13 bars; 43.926 s) | SET AS BAR 1 at that bar line |
| `WHICH_BAR_176` | 176 · Rufige Kru, Goldie & Submotive – People & Places (Submotive VIP) | which-bar, BPM_FALLBACK retained lattice | 2_348_160 | 16_733 | 66_932 | 3_218_276 (anchor + 13 bars; ≈67.06 s) | same |
| `METER_126` | 126 · MANIA – On The Gas | meter/fit-phase | 1_186_560 | 16_445 | 65_780 | 2_091_035 (bar+14 line 2_107_480 − 1 beat; 43.563 s) | SET AS BAR 1 at 2_107_480, then −1 BEAT |
| `METER_13` | 13 · A.M.C & Phantom – Lose Your Shit | meter/fit-phase | 396_960 | 16_460 | 65_840 | 2_158_180 (bar+27 line 2_174_640 − 1 beat; 44.962 s) | SET AS BAR 1 at 2_174_640, then −1 BEAT |
| `METER_65` | 65 · Rocket Sex | meter/fit-phase | 962_400 | 16_540 | 66_160 | 1_078_180 (bar+2 line 1_094_720 − 1 beat; 22.462 s) | SET AS BAR 1 at 1_094_720, then −1 BEAT |
| `STEADY_100` | 100 · WTFAMB | steady-start | 598_080 | 16_540 | 66_160 | 531_840 (steady start; 11.08 s) | STEADY START chip → APPLY |

Fixture assumptions, stated in the test file header: phrase maps are synthesized as contiguous blocks `[INTRO 4, UP 8, DROP 16, DOWN 16, OUTRO 8]` bars on the committed lattice (the real tracks' phrase/outro documents are not in the evidence set); no outro document (ceiling = decoded end); decoded length 5_000_000 frames for controller fixtures (the `newMixCycleController` default) with the playhead parked at 2_000_000. `beatGridDoc` is `GridSource.BPM_FALLBACK` for 176 (matching the live row) and `MEASURED` for the others. Expected alignments below are hand-computed: confirm them when the tests first run and correct the comments if a rounding differs.

### sharedCore (about half the work)

**NEW `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/OwnerFailureClassRegressionTest.kt`** — new rather than extending `StructureAwareTransitionPlannerTest`: the gate's identity is "the diagnosed classes as fixtures through the persisted chain", it needs the writer and a real database (the planner test is pure and already holds 14 8-6 fixtures), and it is the reviewable twin of the ART case file. Own private `inMemoryDatabase()` (the per-file idiom). Tests:

1. `AC-1 - control 166 with no owner documents plans on its committed lattice and records no owner or cue provenance` — plan with the synthesized phrase map, run-up 0, window 16, lead 2_000_000, remaining 3_000_000. Asserts `(phraseStartSourceFrame − 1_032_480) mod (4·65_408) == 0`, `alignmentAudibleFrame == phraseStartSourceFrame`, the four additive fields `null`.
2. `AC-1 - undecodable owner bytes on the control row read as absent and leave the plan and record equal` — same row saved with `ownerGridCalibrationDoc`/`ownerCueDoc` = `listOf<Byte>(0x7B, 0x22)`; asserts `Decision` equality with test 1 (plan + record).
3. `AC-2 - which-bar 231 - bar 1 at the committed bar plus 13 moves the anchor and the next plan aligns on the owner phrase lattice` — `OwnerGridCalibrationRequest(2_108_472, 16_446, [BAR_INDEX_NUDGE])` through `OwnerDocumentWriter.saveGridCalibration`; asserts `Saved`; owner doc decodes to (2_108_472, 16_446); committed columns untouched; stored phrase doc decodes against the owner grid with `ownerRebasedMarker` set; plan on the reloaded row gives `alignmentAudibleFrame == 2_897_880` (= owner anchor + 12 bars), `mode == "phrase"`, `ownerGridUsed` is the arm site's job so only the three cue fields are asserted `null` here; `(alignmentAudibleFrame − 1_253_280) mod (4·65_784) == 65_784`.
4. `AC-2 - which-bar 176 - the same nudge on a BPM_FALLBACK retained lattice lands the plan on the owner lattice` — request (3_218_276, 16_733); same shape of assertions on the 176 numbers.
5. `AC-2 - meter-fit-phase 126, 13 and 65 - bar-line anchor plus a one-beat rotate lands the plan one beat before the committed bar line` — parameterized over the three `METER_*` rows with requests built as `[BAR_INDEX_NUDGE, BEAT_PHASE_ROTATE]`; asserts `(alignmentAudibleFrame − committedAnchor + interval) mod bar == 0` and `(alignmentAudibleFrame − ownerAnchor) mod bar == 0`.
6. `AC-3 - a calibrated row records owner-grid provenance with a honored cue, a not-honored cue and no cue` — planner level on the calibrated 231 row: cue at an owner phrase boundary → `cueHonored == true`, reason `null`, anchor recorded; cue behind the playhead → `false` + `cue-no-viable-envelope` + anchor; no cue → three `null`s. (`ownerGridUsed` itself is stamped by the controller — M2/M6 cover it end to end.)
7. `AC-2 - steady-start 100 - applying the steady start as the anchor lands the plan on the bar-0 lattice` — `OwnerGridCalibrationRequest(531_840, 16_540, [BAR_INDEX_NUDGE])`; asserts `(alignmentAudibleFrame − 531_840) mod 66_160 == 0`.

**EXTEND `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/mixplan/MixPlanSerializationTest.kt`** (+1):

- `Story 8_7 - a control-track decision encodes to the pre-owner JSON shape with no owner or cue keys` — takes the record from the 166 control decision, encodes it with `Json { ignoreUnknownKeys = true }` (the `MixPlanRepository` configuration), asserts the string contains none of `cueHonored`, `cueNotHonoredReason`, `cueAnchorSourceFrame`, `ownerGridUsed`, equals a golden literal checked into the test, and decodes back equal. This pins that the writer omits default-valued fields, which is what makes the persisted row byte-identical to a pre-8.6 row.

**EXTEND `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlannerTest.kt`** (+1):

- `Story 8_7 - the 166 control fixture delegates to the legacy MVP planner byte-identically with no owner documents` — no structure signals, run-up 0; asserts `decision.plan == TransitionPlanner.planTransition(<same args>)` and the four fields `null`.

**EXTEND `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/OwnerDocumentWriterTest.kt`** (+1):

- `Story 8_7 - the 65 interval accepts a stretch of exactly two percent and rejects one frame more with nothing written` — row interval 16_540: requests 16_870 → `Saved`, 16_871 → `Rejected(INTERVAL_BOUND)`, 16_210 → `Saved`, 16_209 → `Rejected(INTERVAL_BOUND)`; after each rejection `loadAnalysis` equals the pre-request row.

**EXTEND `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolverTest.kt`** (+1):

- `Story 8_7 - resolve on the retained-lattice 176 row with an owner calibration returns the owner Effective Grid on the cache lane` — asserts `resolution.effectiveGrid == BeatGrid(3_218_276, 16_733)`, the Instant arm (no detection call), no tag write.

**No change** to `BeatGridDerivationTest.kt`, `StructureDegradationResolverTest.kt`, `AudibleBlendTimingTest.kt`: Epic 8 touches neither derivation nor degradation; their existing CAP-1 and 8-6 pins are the control's derivation-side twin and only need to stay green.

**EXTEND `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt`** (+6, placed after the Story 8_6 block, reusing `newMixCycleController`, `saveAnalysisRow`, `insertTrack`, `armCueCycleAndAwaitRecord`, `stopArmFixtures`):

- M1 `Story 8_7 - control 166 arms on its committed lattice with no owner or cue provenance on the persisted row` — AC-1. Asserts the four fields `null` and `alignmentAudibleFrame mod 65_408 == 1_032_480 mod 65_408`.
- M2 `Story 8_7 - a which-bar calibration on 231 saved through the controller lands the next armed plan on the owner lattice without touching the live deck grid` — AC-2, AC-3. `saveOwnerGridCalibration` on the playing track, then `requestMixCycle`; asserts record `ownerGridUsed == true`, `alignmentAudibleFrame == 2_897_880`, `phraseStartSourceFrame == 2_897_880`, and `DeckState.beatGrid` of DECK_1 still the committed grid until the next load.
- M3 `Story 8_7 - a meter-fit-phase calibration on 126 lands the next armed plan one beat before the committed bar line` — AC-2. Asserts `(alignmentAudibleFrame − 1_186_560 + 16_445) mod 65_780 == 0` and `ownerGridUsed == true`.
- M4 `Story 8_7 - a calibration and a cue saved on the outgoing track of an armed cycle never re-plan it and the cycle completes into the next one` — AC-4. Park at 2_000_000 with a large stalled-poll budget (the 8_3 refusal test's fixture), arm, capture the persisted record and `lastPublishedSnapshot.envelopes`, save calibration + cue on the playing track, assert one MixPlan row, equal record and envelopes, DECK_1 grid unchanged; then `setAudiblePosition` past the start and past the end (the `onSkip during the pre-roll` test's pattern) and assert DECK_2 PLAYING, DECK_1 STOPPED, no `MIX_CYCLE_` deck message, envelopes next appear on DECK_2 (the loop re-armed).
- M6 `Story 8_7 - cue provenance survives the arm-time prompt rebuild on the persisted row` — AC-3. Closes the 8-6 ledger entry. `seedCuedFixture` with a cue behind the playhead, park at 4_600_000 (40_000 frames before the 4_608_000 ceiling: the prompt class); asserts the persisted row has `mode == "prompt"`, `cueHonored == false`, `cueNotHonoredReason == "cue-no-viable-envelope"`, `cueAnchorSourceFrame` = the cue, `ownerGridUsed == false`.
- M7 `Story 8_7 - an over-bound stretch through the controller is rejected and leaves no owner column` — AC-5. `saveOwnerGridCalibration(…, Request(anchor, interval + 331))` on a 16_540 row → `Rejected(INTERVAL_BOUND)`; row unchanged.

**PATCH P1 (amended 2026-12-03) — `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` only** — AC-4.

- M5 (written first, in `MixerControllerTest.kt`): `Story 8_7 - an audition that interrupts an armed cycle re-arms the loop so the set continues` — a live set (AUTO MIX engaged, DECK_1 playing, DECK_2 armed), then `onAuditionTrack(DECK_1, <auditioned>, …, startFrame = 500_000)` on the OUTGOING deck (the `NeedsConfirm` path). Asserts: `Started`; the audition lands PLAYING on DECK_1 with its transient grid; the loop re-arms so DECK_2 receives the next armed envelope; the new MixPlan's `playingTrackId` is the auditioned track (and its `chosenTrackId` is not); no `MIX_CYCLE_*` failure/degrade message. The first run failed on the re-arm wait (10 s timeout) — the red run.
- `loadTrack` gains a trailing `reArmLoopAfterLoad: Boolean = false`; both analysis arms run `if (!isAudition || reArmLoopAfterLoad) handleManualLoadWhileEngaged(deckId)`.
- `onAuditionTrack` snapshots `val reArmLoopAfterLoad = lastArmedCommit != null || mixCycleEngine?.inFlightCandidateTrackId != null` immediately before `loadTrack` and forwards it. `isTrackAnchoringMixCycle` and the narrow press-time refusal are unchanged.
- `App.kt` is unchanged: its `editorAuditionBlocked` line already uses the narrow `isTrackAnchoringMixCycle` guard, which is exactly the ruling's rule.

### platformAudio (about a fifth)

**NEW `platformAudio/src/diagnosticTest/kotlin/com/ocbpautomixer/audio/diagnostics/OwnerCalibrationParityCases.kt`** — one `object`, the fixture table above as constants, written against plain Kotlin + `org.junit`-free helpers. Each case returns a stable string or digest so both targets can be compared with values pinned in this same file:

- C1 `controlDecisionJsonIsIdentical()` — the 166 control decision serialized; must equal `CONTROL_166_DECISION_JSON`.
- C2 `whichBarCalibrationDigest(database)` — writer on 231 and 176; SHA-256 or hex of owner doc bytes + re-based phrase bytes; must equal the pinned constant.
- C3 `meterPhaseCalibrationDigest(database)` — the same for 126, 13, 65.
- C4 `microStretchBoundOnThe65Interval(database)` — the four requests and outcomes; must equal the pinned outcome string.
- C5 `rankedPoolAndCommitAreOwnerInvariant(database)` — mirrors `StructureDegradationPolicyCases.rankedPoolAndCommit` with owner documents absent vs present; the ranking evidence must be equal (OGC FR-13: the pool and the pick never depend on owner documents).
- C6 `cueDecisionJsonIsIdentical()` — honored and not-honored records serialized; must equal the pinned strings.

**NEW `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/OwnerCalibrationParityTest.kt`** — six `@Test`s, one per case, over `JdbcSqliteDriver(IN_MEMORY)` (copy `StructureDegradationParityTest`'s `withDatabase`). The first desktop run produces the digests; paste them into the case file as the pins.

**NEW `platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/OwnerCalibrationParityInstrumentedTest.kt`** — the same six over `AndroidSqliteDriver` (copy the instrumented twin's `withDatabase`). No new build wiring is needed: both source sets already include `src/diagnosticTest/kotlin`.

### composeApp (about a third)

**EXTEND `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/EditorOverlayModelTest.kt`** (+5, real fixtures built with `EditorEditState.of(EditorGridSpan(anchor, interval, totalFrames))`):

- E1 `Story 8_7 - the 231 which-bar signature moves bar 1 onto the committed bar plus 13 as one bar-index nudge` — `setAnchorToBarLine(EditorGridElement(beatIndex = 53, frame = 2_108_472))` → anchor 2_108_472, primitives `[BAR_INDEX_NUDGE]`, `dirty`.
- E2 `Story 8_7 - the 126 meter-fit-phase signature lands bar 1 on the committed bar line minus one beat as a nudge plus a rotate` — `setAnchorToBarLine(… 2_107_480)` then `rotateHalfBeats(-2, totalFrames)` → 2_091_035, primitives `[BAR_INDEX_NUDGE, BEAT_PHASE_ROTATE]`.
- E3 `Story 8_7 - the 65 interval accepts stretch presses inside two percent and refuses the first press beyond it` — press `stretchInterval(+1)` until the state stops changing; asserts every accepted candidate satisfies `withinMicroStretchBound`, the candidate before the refusal differs from 16_540 by ≤ 330, the next `+0.1 BPM` interval (computed as `round(2_880_000 / bpm)`) differs by more than 330, and `reverted()` restores 16_540. Expected (corrected at first run): **35 presses accepted** — the 35th lands at 16_214 (Δ326); the 36th would round to 16_205 (**Δ335** > the exact ±330 bound) and is refused.
- E4 `Story 8_7 - the 100 steady-start suggestion applies as the bar-0 anchor and nothing else` — `applySuggestedAnchor(531_840, totalFrames)` → anchor 531_840, interval 16_540, primitives `[BAR_INDEX_NUDGE]`.
- E5 `Story 8_7 - a calibration on the 126 fixture leaves the audition transient grid-only and the merely-playing confirm unchanged` — `editorTransientGrid` non-null only while dirty; `editorAuditionPlan` on two merely-playing decks still returns `NeedsConfirm`.

**NEW `composeApp/src/parityTest/kotlin/com/ocbpautomixer/app/EditorOverlayParitySmoke.kt`** — one JUnit4 class (org.junit `@Test`/`@Rule`, `createComposeRule()`), a private snapshot builder for the 231-calibrated and 126-uncalibrated fixtures, and one test per AC-6 surface:

- `entries - the deck entry is enabled for an analyzed fixture and reports disabled with microcopy without a grid`
- `canvas - the calibrated snapshot names the owner grid and the committed ghost in its description`
- `primitives - SET AS BAR 1 at a bar-line cursor moves bar 1 and lights the dirty dot`
- `primitives - a beat-tick cursor leaves SET AS BAR 1 disabled`
- `suggest - a persisted document renders its chips and APPLY moves only the anchor`
- `cue - SET CUE at a bar-line cursor shows the marker flag and the status line`
- `audition - AUDITION is disabled without a cursor and shows the mid-transition microcopy when blocked`
- `save-revert - SAVE and REVERT carry their aria and REVERT restores the baseline`
- `fold-mid-edit - editorCloseRequest prompts only with unsaved edits and the folded view closes the editor`

Each asserts semantics nodes and text, not pixels (the repo has no pixel-assertion idiom).

**Build wiring** — `composeApp/build.gradle.kts`: add `kotlin.srcDir("src/parityTest/kotlin")` to `desktopTest` and to `androidInstrumentedTest`; add to `androidInstrumentedTest`: the Android Compose UI-test artifacts — new catalog entries in `gradle/libs.versions.toml` beside the existing desktop one: `compose-ui-test-junit4 = { module = "org.jetbrains.compose.ui:ui-test-junit4", version.ref = "composeMultiplatform" }` and `androidx-compose-ui-test-manifest = { module = "androidx.compose.ui:ui-test-manifest", version = "<the androidx.compose.ui version CMP 1.11.1 resolves>" }`. Check resolution once with a dependency insight before writing the tests. If the Android artifacts cannot be resolved in this environment, stop at T10, leave T11's rows in the parity record as "not performed — tooling", and report it; do not substitute a desktop-only claim.

**NEW `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/EditorOverlayParityTest.kt`** and **NEW `composeApp/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/app/EditorOverlayParityInstrumentedTest.kt`** — two thin runners (the desktop one only proves the shared file compiles and runs on desktop; its assertions are already covered there by `EditorOverlayTest`).

### What is automated, what needs the device, what is owner-visual

| AC clause | Windows 11 (automated now) | Fold7 (needs the device attached) | Owner-visual only |
|---|---|---|---|
| AC-1 control byte-identical | T1, T2, T3, M1, C1 (desktop) | C1 on ART (T8) | — |
| AC-2 which-bar / meter-phase | T1, M2, M3, E1, E2, E4 | C2, C3 on ART; smoke "primitives"/"suggest" | the editor canvas reads sensibly on the real tracks |
| AC-3 provenance | T1 test 6, M2, M6, C6 | C6 on ART | — |
| AC-4 live set | M4, M5, M7 (controller level) | — | a set keeps playing while the owner edits, saves and auditions; no audible stall, underrun or dead air; the confirm dialog appears on a merely-playing deck; an audition during an armed cycle resumes the set (audition allowed) |
| AC-5 ±2% bound | T4, M7, E3, C4 | C4 on ART | the Interval −/+ buttons disable at the bound |
| AC-6 parity | T10 + the existing 645 desktop tests | T8, T11 (`connectedDebugAndroidTest`) | TalkBack labels on the Fold7; the fold-mid-edit prompt and Android system-back dismissal; full-bleed sheet layout on the unfolded Fold7 versus the windowed desktop sheet |
| Standing audio suites | `:platformAudio:desktopTest` | `:platformAudio:connectedDebugAndroidTest` (the 7-4/7-5 eight-case suite, Oboe, promotion, degradation) | listening pass |

**Parity record (T12)** — `_bmad-output/test-artifacts/epic8-parity-run-2026-12-03.md`: one table row per AC-6 surface × target with the evidence class (`automated`, `device-automated`, `owner-visual`, `not performed`), the command and result count, the device/serial or "not attached", and a list of anything not performed with the reason.

### Effort split

sharedCore ≈ 50% (one new test class, four extended, six controller tests, the P1 re-arm seam) · composeApp ≈ 30% (five model tests, the shared smoke, build wiring, two runners) · platformAudio ≈ 20% (one case file, two runners).

## Dev Agent Record

**Status:** implemented 2026-12-03 against baseline `7357ede9`; `review` 2026-12-04; **`done` 2026-12-04** after the Fold7 device run closed AC-6 and the owner's visual/audible pass accepted the remainder.

**Evidence:**
- `:sharedCore:jvmTest` — **930 tests, 0 failures** (baseline 906 + 24: 7 `OwnerFailureClassRegressionTest`, 1 golden-encode, 1 MVP delegation, 1 writer bound, 1 resolver, M1–M7 controller, F1, F-A/F-B/F-C/F-D, and the CUE release-ordering regression).
- `:platformAudio:desktopTest` — **173 tests, 0 failures** (baseline 167 + 6 parity cases).
- `:composeApp:desktopTest` — **660 tests, 0 failures** (baseline 645 + 5 editor model + 9 shared parity smoke + 1 desktop runner).
- `:composeApp:compileDebugKotlinAndroid` — green.
- `:platformAudio:compileDebugAndroidTestKotlin` — green.
- `:composeApp:compileDebugAndroidTestKotlin` - green (the Android Compose UI-test artifacts resolved).
- `:platformAudio:connectedDebugAndroidTest` - **50 tests, 0 failures, 7 skipped** on the Fold7
  (`SM-F966B`, Android 17), 2026-12-04, `BUILD SUCCESSFUL` 1m16s — the audio parity cases, Oboe,
  promotion and degradation suites, plus `OwnerCalibrationParityInstrumentedTest` (C1-C6).
- `:composeApp:connectedDebugAndroidTest` - **16 tests, 0 failures, 0 skipped** on the same device,
  `BUILD SUCCESSFUL` 2m10s — the 9 shared editor parity smoke surfaces executed on ART (plus the
  wiring test and 6 `MediaPlaybackService` cases). **AC-6's cross-target requirement is met.**
- Two tooling defects were found ONLY by that device run and are fixed here: D8 rejects the shared
  smoke's backticked names containing spaces below DEX 040 (minSdk 23 -> DEX 039), and Compose's
  transitive `espresso-core:3.5.0` reflectively calls `InputManager.getInstance()`, removed in
  Android 17 (now pinned to 3.7.0). Both test/tooling-only; no production change.
- Red-green: M5 failed on the re-arm wait (10 s) before the patch and passed after it; E3's hand count corrected from 36 to 35 at first run (see Implementation Notes); F1, F-A, F-B and F-C each failed against the pre-fix code and pass with the fix; F-D was covered by a new test that reaches natural EOS.
- Parity record: `_bmad-output/test-artifacts/epic8-parity-run-2026-12-03.md` (Fold7 rows now
  device-automated with the executed case names; only the owner-visual/audible rows remain not
  performed).

**Key decisions (for review):**
- P1 replaced by the owner's 2026-12-03 ruling: audition allowed, set resumes via the existing `handleManualLoadWhileEngaged`/`requestMixCycle` seam (`loadTrack(reArmLoopAfterLoad)`), no `App.kt` change. Review round 1 (F1) completed the invariant on the other reachable branch (`reArmAsAudition`: fresh pick, never the probe).
- The parity cases carry pinned hex/JSON strings produced by the desktop run and compared on both targets; C5 pins only score/key/bpm evidence (never auto-increment track IDs).
- The shared Compose smoke is compiled into both test source sets via `src/parityTest/kotlin`; the two runners are thin wiring proofs (the surface tests themselves run from the shared file on each target).

### Review round 1 (independent test-gate verification, 2026-12-04)

**F1 (fixed, red-first).** The audition could arm itself as the next candidate when it landed on
the non-playing/armed deck while the other deck played (`handleManualLoadWhileEngaged`'s PLAYING
branch → `armManualSelection`). Fix: `handleManualLoadWhileEngaged(deckId, reArmAsAudition = false)`;
the PLAYING branch with the flag tears the probe down (`completeStopDeckCore`) and re-arms a FRESH
pick via `requestMixCycle(playingDeckId = otherDeckId, freedDeckId = auditionDeck)`; the HELD
re-classification forwards the flag; `loadTrack`'s analysis arms pass
`reArmAsAudition = isAudition`. Non-audition callers are byte-identical (default `false`). New test
(fails against the disabled branch, passes with it):
`Story 8_7 F1 - an audition on the non-playing deck never arms itself and the loop re-arms a fresh
pick` — asserts the audition load/seek/play, no MixPlan `chosenTrackId` ever equals the auditioned
track (made unambiguous by filtering the probe out of the picker's genre), the new plan's
`playingTrackId` is the audible reference, and the freed deck receives the fresh pick (not HELD).
Stale KDocs at `loadTrack` (`isAudition`, `reArmLoopAfterLoad`) and both analysis-arm comments
rewritten; the frozen-intent block got a dated amendment (no silent edit).

**F2 (fixed).** M4's `envelopes.containsKey(DECK_2)` was satisfied pre-completion. It now waits on
a NEW MixPlan row (`history.size == 2`, `planId != armed`, `playingTrackId == completedTrackId`)
whose `startAudibleFrame` equals the new DECK_2 envelope's `startFrame`, plus an assert that the
DECK_2 envelope start differs from the armed (incoming) one. Existing assertions kept. M5's
plan lookup was also hardened to select the post-audition row by `planId` (both plans share the
fake clock's `decision_frame = 0`, so `getLatestPlan` cannot order them).

**N1 (fixed).** The smoke's Suggest test now selects the bar-3 chip and clicks APPLY, asserting
the anchor moved to 360_000 with the interval unchanged. The fold test is retitled to what it
actually asserts (the pure `editorCloseRequest` decision; the App-root fold prompt is deferred),
and the T12 rows for Suggest/fold/audition were corrected to match the named tests.

**N2 (disclosed).** `METER_65` keeps the class-signature owner truth 1_078_180 (bar+2 line −
1 beat, 16_540) and the fixture header now states that the evidence sheet's 65 candidate is
1_077_600 (22.45 s), 580 frames earlier, so it is not implied to be a measured anchor. The class
("bar line − 1 beat") is what the fixture exercises; tracks 13/126 match their evidence values.

**N3 (fixed).** Exact `alignmentAudibleFrame` values are pinned for all three METER rows
(126 → 3_932_875, 13 → 2_948_260, 65 → 2_930_660) and STEADY_100 → 3_442_880, in addition to the
phase-modulo assertions.

**Review-round-1 verification.** Fresh `--rerun-tasks` gates: `:sharedCore:jvmTest` **925 / 0**,
`:platformAudio:desktopTest` **173 / 0**, `:composeApp:desktopTest` **660 / 0**; the three compile
gates green; device runs still not performed (no device). One aggregate run hit the documented
class-wide `MixerControllerTest` Story 3_12 aggregate-pressure flake (PAUSED vs STOPPED); it
passed in isolation and on the full aggregate re-run, and no production change was made for it.

### Review round 3 (2026-12-04) — audition-resume state-machine edges

QA named four edges; three silently stopped the set. All are fixed (F-D covered by a new test).

- **F-A (fixed, red-first).** A failed audition *load* returned from `loadTrack` before the
  analysis child (the only re-arm site), so the interrupted cycle vanished. The failure path now
  calls `resumeSetFromAuditionInterrupt(deckId)` when `reArmLoopAfterLoad` (or a pending probe)
  applies: an honest `LOAD_FAILED` outcome is preserved, nothing is started on that deck, and the
  set re-arms a fresh pick through the existing `requestMixCycle` seam relative to the audible
  reference. Test: `Story 8_7 F-A - a failed audition load during an armed cycle restores the set`
  (red: plan history stayed at 1; green: a second plan with `playingTrackId == reference`).
- **F-B (fixed, red-first).** A failed audition *seek* left the deck STOPPED but the analysis
  child still parked `auditionProbeReArmDeck`, suppressing the loop forever. The probe branch now
  gates on the actual post-load transport (store projection): a deck that is not PLAYING never
  parks a resume; `resumeSetFromAuditionInterrupt` restores the set instead. Test:
  `Story 8_7 F-B - a failed audition seek never suppresses the loop`.
- **F-C (fixed, red-first).** A second audition computed `reArmLoopAfterLoad == false` (the first
  interrupt already nulled `lastArmedCommit`), and `loadTrack` cleared the pending flag, so the
  first probe's resume was silently lost. `loadTrack` now clears the pending flag only for a
  **non-audition** load; a replacement audition keeps it, so stopping the final probe resumes the
  set. Test: `Story 8_7 F-C - a replacement audition keeps the pending resume and stopping it
  restores the set`.
- **F-D (covered).** The natural-EOS resume is now exercised:
  `Story 8_7 F-D - a natural end-of-stream on an audition probe resumes the set`, using two new
  test seams — `newMixCycleController(deckPush = …)` (the fixture's decks otherwise have a
  permanently "full" ring and never decode to EOS) and `SlowEndingDecoder` (a paced short
  decoder). The test runs `controller.start()`, lets the 480_000-frame probe reach
  `isAtEndOfStream`, and asserts a fresh plan without any owner stop. No product residual; the
  only caveat is the fake render port's lack of real ring backpressure (documented in the ledger).
- **Nits.** The dead `|| mixCycleEngine?.inFlightCandidateTrackId != null` in the re-arm snapshot
  was removed (the press-time guard above refuses that state; KDoc updated); M6's cue comment now
  reads "bar line 20 bars in (`barIndex = 21` on the 1-based reading)"; the parity record's AC-4
  row no longer lists M7, the gate wording matches the commands, and the sprint status no longer
  says "six compile gates".

**Residuals recorded in `deferred-work.md`** (new "Deferred from: Story 8-7 …" section): auto-mix
is suspended for the whole probe duration (a probe outlasting the reference ends the set); the
transient audition grid is invisible to plan provenance on the M5 path; M6 seeds the cue through
`saveAnalysis`; METER_65's class-signature anchor; pause/never-ending probe has no recovery other
than stop/re-load; the Fold7 half of the parity gate was never executed (no device), with the
commands to run.

**Review-round-3 verification.** Fresh `--rerun-tasks` gates: `:sharedCore:jvmTest` **929 / 0**
(925 + F-A/B/C/D), `:platformAudio:desktopTest` **173 / 0**, `:composeApp:desktopTest` **660 / 0**;
`:composeApp:compileDebugKotlinAndroid`, `:platformAudio:compileDebugAndroidTestKotlin` and
`:composeApp:compileDebugAndroidTestKotlin` green; device runs not performed (no device).

### Review round 4 (2026-12-04) — CUE release ordering (pre-existing test-quality fix)

Not part of the Story 8-7 feature delta; carried in the same working tree because it is the release
half of the same structural race the earlier press-half fix addressed.

- `MixerController.onCueReleased` previously seeked the cue point and then paused. `Deck.seekTo`
  restarts the decode-ahead only for a PLAYING deck, so between the seek and the pause the deck
  advanced and the pause froze a non-cue frame.
- It now pauses first (`onStop`, Story 3.12 stop-as-pause — deck stays loaded, position retained)
  and then seeks. A PAUSED deck is repositioned without a decode-ahead restart, so it rests exactly
  at the cue deterministically.
- Red-first: new test `Story 5_11 - CUE release pauses before the seek so the deck rests exactly
  at the cue` holds the post-seek publish open 250 ms (the real scheduler-load window). Against the
  old order it failed with `positionFrames = 335_872`; green after the reorder. The repeated-tap
  test keeps its exact release assertion (plus a settle wait); no test pinned the old call order
  (checked all `recordedCalls()` sequences).
- Verification: fresh gates sharedCore **930 / 0**, platformAudio **173 / 0**, composeApp
  **660 / 0**, all compile gates green, device runs not performed (no device). Ledger entry updated
  to cover both halves.

### Review round 2 (2026-12-04) — F1 audibility

**Defect.** Round 1's F1 branch freed the deck by `completeStopDeckCore` + immediate
`requestMixCycle`, so the probe was stopped and replaced in milliseconds — the owner never heard
the corrected groove (the increment's purpose).

**Shipped mechanism.**
- `MixerController.handleManualLoadWhileEngaged`'s `reArmAsAudition` branch now only records
  `auditionProbeReArmDeck = deckId` and returns: the probe keeps playing, nothing is armed over it.
- Resume seams (all existing except the probe-end observers):
  - **Owner stop of the probe deck** — `onStop` hooks the pending flag: genuine
    `completeStopDeckCore` (the probe is not a set member, so this is not Story 3.12
    stop-as-pause), then `maybeContinueAutoDjLoop(reference, probeDeck)`.
  - **Natural end-of-stream** — the transport-sync lane calls
    `maybeResumeAfterAuditionProbe(deckId, deck)` right after `sweepNaturalEndOfStream`; it fires
    only once the deck is at EOS AND the audible tail has drained
    (`NaturalEndOfStreamTracker.cleared`), then routes through the same `maybeContinueAutoDjLoop`
    (Story 3.11 generation guards + live-state checks).
  - **Re-load** — `loadTrack` on the probe deck clears the pending flag (the new load's own
    ownership decision owns the deck).
  - The flag is also cleared by a fresh `requestMixCycle`, `onResetDecks`, and any auto-DJ
    disengage; the resume never runs when the reference deck is no longer PLAYING.
- KDocs updated (`loadTrack.reArmLoopAfterLoad`, `isAudition`, `onAuditionTrack`,
  `handleManualLoadWhileEngaged`, the new `auditionProbeReArmDeck` field and
  `maybeResumeAfterAuditionProbe`).

**Test (red-first).** `Story 8_7 F1 - an audition on the non-playing deck stays audible and the
loop resumes when the probe ends`. Against the round-1 code the "probe still playing" wait failed
(the deck was replaced). The rewritten test now asserts: the probe is PLAYING the auditioned
track with its transient grid after a bounded settle; still exactly one MixPlan row; the probe is
never a `chosenTrackId`; then `onStop(probeDeck)` and a NEW plan appears with the reference deck
still PLAYING and the freed deck receiving the fresh pick.

**Residual limitation (stated honestly).** The natural-EOS resume is wired but **not exercised by
an automated test** in this suite (no controller fixture drives a real deck to `isAtEndOfStream`).
The owner-stop resume is the tested end-of-probe path. A *pause* of the probe deck does not end
the probe (it stays pending until stop/EOS/re-load), and a second audition that replaces the probe
while no cycle is armed is outside the ruling's re-arm scope (that audition does not re-arm the
loop).

**Review-round-2 verification.** Fresh `--rerun-tasks` gates: `:sharedCore:jvmTest` **925 / 0**,
`:platformAudio:desktopTest` **173 / 0**, `:composeApp:desktopTest` **660 / 0**; the three compile
gates green; device runs not performed (no device).


## File List

Landed (all as planned except `App.kt`, which the amended P1 did not need):

- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/OwnerFailureClassRegressionTest.kt` (new)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/mixplan/MixPlanSerializationTest.kt` (modified)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlannerTest.kt` (modified)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/OwnerDocumentWriterTest.kt` (modified)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolverTest.kt` (modified)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (modified)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (modified — P1 as amended 2026-12-03: the audition re-arm seam; no refusal change)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` (**not modified** — P1 as amended needs no UI change; the narrow `editorAuditionBlocked` guard stays)
- `platformAudio/src/diagnosticTest/kotlin/com/ocbpautomixer/audio/diagnostics/OwnerCalibrationParityCases.kt` (new)
- `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/OwnerCalibrationParityTest.kt` (new)
- `platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/OwnerCalibrationParityInstrumentedTest.kt` (new)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/EditorOverlayModelTest.kt` (modified)
- `composeApp/src/parityTest/kotlin/com/ocbpautomixer/app/EditorOverlayParitySmoke.kt` (new)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/EditorOverlayParityTest.kt` (new)
- `composeApp/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/app/EditorOverlayParityInstrumentedTest.kt` (new)
- `composeApp/build.gradle.kts`, `gradle/libs.versions.toml` (modified)
- `_bmad-output/test-artifacts/epic8-parity-run-2026-12-03.md` (new)
- `_bmad-output/implementation-artifacts/deferred-work.md`, `sprint-status.yaml` (modified; `README.md` **not** touched — story is `review`, not `done`)

## Change Log

- 2026-12-03: story planned (`ready-for-dev`) against baseline `7357ede9`. Regression/parity gate for Epic 8; one in-scope patch (P1, audition during an armed cycle) pending the red test and owner sign-off.
- 2026-12-03: P1 **amended by owner ruling** — AUDITION stays allowed during a live set and the interrupted cycle re-arms through the existing engaged-manual-load seam (`loadTrack(reArmLoopAfterLoad)`); `App.kt` unchanged. Frozen intent, I/O matrix, AC-4, Decisions, Code Map and T6 updated to the ruling.
- 2026-12-04: implemented T0–T13. Suites: sharedCore 924 / platformAudio 173 / composeApp 660, 0 failures; all five compile gates green. Fold7 connected runs and all owner-visual rows recorded as **not performed** (no device / no listening pass) in `_bmad-output/test-artifacts/epic8-parity-run-2026-12-03.md`. Status → `review`.
- 2026-12-04: review round 1 (independent test-gate verification) applied — F1 (audition on the non-playing/armed deck no longer arms itself; `reArmAsAudition` + fresh pick, red-first test), F2 (M4 now proves a NEW MixPlan/distinct next-cycle envelope; M5 plan lookup hardened), N1 (smoke Suggest actually clicks APPLY; fold title/row truthful), N2 (METER_65 class-signature provenance disclosed), N3 (exact alignments pinned for the METER rows and STEADY_100). Fresh `--rerun-tasks` gates: sharedCore **925** / platformAudio **173** / composeApp **660**, 0 failures; compile gates green; device runs not performed (no device).
- 2026-12-04: review round 2 — F1 audibility fix: the probe is no longer stopped/replaced; it stays audible on the non-playing deck and the set resumes when it ends (owner stop via `onStop`, natural EOS via the transport-sync lane, or re-load), all through `maybeContinueAutoDjLoop`. F1 test rewritten red-first (`… stays audible and the loop resumes when the probe ends`). Fresh `--rerun-tasks` gates: sharedCore **925** / platformAudio **173** / composeApp **660**, 0 failures; compile gates green; device runs not performed (no device).
- 2026-12-04: review round 3 — F-A (failed audition load restores the set), F-B (failed seek never parks a resume), F-C (replacement audition keeps the pending resume) fixed red-first; F-D (natural-EOS resume) covered by a new test via the `deckPush`/`SlowEndingDecoder` fixture seams. Nits cleared; QA residuals recorded in `deferred-work.md`. Fresh `--rerun-tasks` gates: sharedCore **929** / platformAudio **173** / composeApp **660**, 0 failures; all three compile gates green; device runs not performed (no device).
- 2026-12-04 (R5, pre-existing test-quality fix carried in this tree — not part of the Story 8-7 feature delta): the `Story 5_11 - a repeated CUE tap…` position race was the release half of the same structural ordering flaw. `MixerController.onCueReleased` now pauses FIRST (stop-as-pause, Story 3.12) then seeks — a PAUSED deck is repositioned without restarting the decode-ahead, so it rests exactly at the cue. New deterministic regression test (`… CUE release pauses before the seek …`) red at 335_872 frames before the reorder, green after; the release assertion in the repeated-tap test is kept (not weakened). Fresh gates: sharedCore **930** / platformAudio **173** / composeApp **660**, 0 failures; compile gates green; device runs not performed (no device).
- 2026-12-04: **code review complete; owner accepted the story at `review`.** Independent test gate
  (fresh `--rerun-tasks`, XML counts) plus a QA acceptance audit; five fix rounds, every finding
  either fixed red-first or recorded in `deferred-work.md`. At that point the Fold7/ART half of AC-6
  and the owner-visual/audible rows were recorded not performed, and the owner accepted that gap.
- 2026-12-04 (device run, AC-6 closed): the Fold7 was attached (`SM-F966B`, Android 17) and both
  instrumented suites executed - `:platformAudio:connectedDebugAndroidTest` **50 / 0 failed / 7
  skipped**, `:composeApp:connectedDebugAndroidTest` **16 / 0 failed / 0 skipped**, the shared
  editor parity smoke running unchanged on ART from the same `src/parityTest` source as desktop.
  **AC-6's cross-target requirement is met**; the parity record's Fold7 column is now
  `device-automated` with the executed case names. Two defects only a device run could reveal were
  fixed: (1) `minSdk 23` produces DEX 039, where D8 forbids spaces in method names, so the smoke's
  backticked names made `:composeApp:dexBuilderDebugAndroidTest` fail outright - renamed to
  underscore identifiers with a comment in the file; (2) Compose's transitive `espresso-core:3.5.0`
  calls `InputManager.getInstance()` by reflection, removed in Android 17, so every smoke case died
  in `Espresso.onIdle` before touching a widget - `espresso-core` pinned to 3.7.0. Both
  test/tooling-only; no production behaviour changed. The release APK was reinstalled afterwards
  (`E7134A37...`, release cert `ef057408...`).
  **Still open, and the only unperformed rows left in the parity record: the owner-visual/audible
  checks** (AC-4's "no stall, underrun or dead air" listening pass, the bound-button disable, the
  fold-mid-edit prompt, real-track canvas readability). The story therefore stays at `review` - it
  is not marked `done` while an AC clause rests on an ear that has not heard it.
- 2026-12-04 (owner sign-off, story `done`): the owner ran the visual/audible pass on the restored
  release build and accepted the result ("all good"), closing the last unperformed rows. Story
  8-7 -> `done`; Epic 8 -> `done`. Every AC now has evidence of the class it asks for: automated on
  Windows, device-automated on the Fold7, owner-visual/audible by the owner.
- 2026-12-04 (review-applied, M4 stabilization): the reviewer's own independent full-suite gate caught M4 (`a calibration and a cue saved on the outgoing track of an armed cycle...`) failing at 930/1 **despite** the implementer's verified 930/0 - the failure is order-sensitive and only appears in aggregate. Two distinct races, both test-side, both fixed by the reviewer:
  1. A **throwing predicate**: the post-completion wait called `envelopes.getValue(DECK_2)` inside `waitUntil`. Between the completion revoke and the new cycle's publish the map legitimately has no `DECK_2` key, so it threw `NoSuchElementException` instead of returning `false` and retrying (now `get`). The same pattern in a pre-existing `waitUntil` (the mid-window boundary test) was hardened identically.
  2. An **empty baseline captured by construction**: `armedEnvelopes` was read immediately after the MixPlan row appeared, but the controller records the plan before publishing envelopes (the ordering the Story 7.1 ledger entry documents), so the baseline was `{}` and the "envelopes unchanged after save" assertion compared a real map against nothing. The test now waits for the arm's own publish (both decks carrying a ramp) before capturing.
  No production code changed; no assertion was weakened. Evidence: full `:sharedCore:jvmTest --rerun-tasks` green twice consecutively (7m09s / 7m11s) after the fix, XML **930 tests / 0 failures**; `:platformAudio:desktopTest` **173 / 0** (4 pre-existing `@Assumption` skips), `:composeApp:desktopTest` **660 / 0**.

## Design Notes

The gate proves three different things and keeps them separate. *Byte-identical* is a statement about bytes: the same `TransitionPlan`, the same `StructureScheduleDecision`, and persisted JSON with no owner or cue keys — the last one only holds because the four additive fields default to `null` and the repository's `Json` omits defaults, which is why the golden-encode test exists rather than an equality check alone. *Lands there* is a statement about lattice phase: a which-bar calibration keeps the lattice and moves bar 1, so the proof is that the plan's phrase boundary sits a whole number of bars — but not a multiple of four — off the committed four-bar grid; a meter/fit-phase calibration moves the lattice by one beat, so the proof is the plan's alignment sitting one beat before a committed bar line. *Identical on both targets* is a statement about evidence: shared cases with pinned digests run on two runtimes, plus a list of what only a person can check.

P1 (as amended) changes availability the other way: an audition is allowed during an armed cycle — on a two-deck mixer the armed cycle owns both decks, and the editor's purpose is calibrating by ear during a live set — but the interrupted cycle must then RE-ARM through the existing engaged-manual-load path with the auditioned track as the new reference, or the set would silently stop. The patch owns the resume, not a refusal.

## Verification

**Commands** (PowerShell; `JAVA_HOME` must point at the provisioned JDK 17):

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
.\gradlew.bat :sharedCore:jvmTest
.\gradlew.bat :platformAudio:desktopTest
.\gradlew.bat :composeApp:desktopTest
.\gradlew.bat :composeApp:compileDebugKotlinAndroid
.\gradlew.bat :platformAudio:compileDebugAndroidTestKotlin
.\gradlew.bat :composeApp:compileDebugAndroidTestKotlin
# Fold7 attached (unfolded):
.\gradlew.bat :platformAudio:connectedDebugAndroidTest
.\gradlew.bat :composeApp:connectedDebugAndroidTest
```

Expected: all green. The Story 5_11 CUE press-and-hold race in `MixerControllerTest` is fixed in the working tree; a failure there is a regression to investigate, not a flake to re-run.

**Manual checks (recorded in the T12 parity record, both targets):**

- Open the editor on a which-bar track from the deck strip and from a library row; set bar 1 at the audible groove start; save; on the track's next load the transition starts there.
- With a set running: edit and save on the outgoing deck — the set does not interrupt; apply an audition during an armed cycle — the set resumes with the auditioned track as the new reference; with nothing armed, AUDITION on a playing deck asks before restarting.
- Hold Interval − or + at the bound: the button disables with the bound reason.
- Fold (or switch to the folded view on Windows) with unsaved edits: the save-or-discard prompt appears; with no edits the editor closes.
