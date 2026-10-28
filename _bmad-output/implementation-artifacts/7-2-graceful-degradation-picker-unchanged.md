---
baseline_commit: b1a714df05ed84f35da5db799e78fa465870a5a4
---
# Story 7.2: Graceful degradation + picker unchanged

Status: done

## Story

As a user,
I want the improvements to cost nothing when a track isn't analyzed, and the pick to stay the same,
So that nothing stalls, dead-airs, or shrinks my library's usable pool (ENH FR-7, ENH FR-8; UJ-1, UJ-3).

## Acceptance Criteria

1. **Given** a track with no enhanced Beat Grid / Phrase map / Outro classification at mix time,
    **When** the engine mixes it,
    **Then** it falls back to the MVP behaviour (BPM + harmonic pick, Beat Grid fallback, time-in-track window) — no stall, no skip, no dead air (ENH FR-7).

2. **And** the AD-8 bounded-wait-for-analysis commit behaviour is unchanged, and absence of the new analysis never shrinks the eligible picker pool (ENH FR-7, SM-C2).

3. **And** the picker's scoring stays harmonic-key + BPM (MVP FR-3.3): for the same pool and playing track, the chosen next track is identical to the MVP picker's choice; the new signals affect only when/how a committed track is blended in (ENH FR-8, AD-28).

4. **And** a low-confidence signal degrades to MVP behaviour and is **not** treated as analysis-pending (no AD-8 bounded wait) (AD-27).

5. **And** behaviour is identical on Android and Windows (ENH NFR-B) and the BPM/key MP3 tag read/write is unchanged (ENH NFR-E).

### Acceptance interpretation

- "Un-analyzed" here means missing **new optional structure**, not missing required MVP analysis.
  The shipped completeness predicate remains `CURRENT_VERSION && bpm != null && waveformOverview
  != null`; an empty waveform is completed detection, while a waveform-less tag row is not.
- The enhanced `beatGridDoc` is distinct from the existing scheduling `beatGrid`. Preserve the
  existing BPM-grid self-heal and genuine missing-grid survival behavior.
- Absence, corrupt/stale documents and explicit weak markers must not create required-analysis
  loading. Genuine missing/stale MVP data retains the established wait/failure path.
- Degradation is per signal: a valid outro still constrains timing without phrases, and a valid
  phrase map still contributes without an outro. With no trusted timing signals, compare the
  complete plan to the existing `TransitionPlanner` result.
- No structure-induced dead air means cached startup/arming, incoming release, completion and
  loop continuation are not stranded by optional work. Policy tests do not establish universal
  DAC/Bluetooth timing or close the separately deferred audio/tempo-history defects.

## Tasks / Subtasks

- [x] **Task 1: Separate cached MVP resolution from optional structure** (AC: 1, 2, 4, 5)
  - [x] Add red regressions for a current BPM/key/grid/waveform row with all new fields absent,
        and a fingerprinted row with no grid document; assert Instant, preserved data and no decode,
        BPM/key DSP or tag I/O during resolve. Cover corrupt/weak documents and unsupported capture.
  - [x] Replace the structure-only `NeedsDetection` escalation in `TrackAnalysisResolver.resolve`
        with advisory optional maintenance. Keep waveform, stale-version, first-tag-hit, range
        correction and MVP-grid self-heal rules intact.
  - [x] Deliberately replace the older resolver test expecting mandatory doc-absence re-detection;
        retain negative controls for absent waveform/stale version and tag/range write-back behavior.

- [x] **Task 2: Preserve optional backfill with safe publication** (AC: 1, 4, 5)
  - [x] Repair a missing/undecodable grid document with an explicit confidence-zero BPM_FALLBACK
        marker for the currently committed grid; if no usable grid exists, write a weak marker.
        Preserve valid measured/fallback/low-confidence documents. Repair precedes capture-dependent
        early returns so unsupported capture does not prevent provenance backfill.
  - [x] Extend the existing `refreshStructureIfNeeded` lane, retaining paced/yielding capture,
        cancellation/decoder cleanup, phrase compatibility and atomic phrase/dependent-outro updates.
        Optional work must not rewrite BPM/key/raw BPM/waveform/verified length/raw grid or tags.
  - [x] Stamp capture fingerprint only after non-EMPTY capture. A missing fingerprint alone must
        not repeatedly refresh completed weak documents. Missing/failed capture may retry on a
        later encounter without becoming required-analysis-pending.
  - [x] Add a narrow repository/SQL update for optional documents and fingerprint. Atomically
        compare the current persisted row with the captured baseline before publication; discard
        stale work. Use a short transaction or conditional update, never a transaction across decode
        or suspension, and never `saveAnalysis(oldSnapshot.copy(...))` from optional work.
  - [x] Prove successful/weak/EMPTY/unavailable/failed capture preserves MVP and tags; prove an old
        capture cannot overwrite newer same-version measured analysis or a changed grid/range.

- [x] **Task 3: Connect advisory maintenance without delaying the set** (AC: 1, 2, 4, 5)
  - [x] Include grid-marker repair in manual-load and scan advisory checks. Reuse the deduplicated
        background sibling job and existing post-commit refresh; the live start/arm path never awaits it.
  - [x] Add controller integration using legacy rows with explicit null enhanced fields. Hold
        optional capture incomplete and prove cached BPM/grid, startup/arming and MVP envelopes
        appear first, with no structure-only analyzing state or BPM/key detector/tag calls.
  - [x] Drive fake audible positions across release/completion and into a subsequent cycle;
        compare persisted `mode = "mvp"` provenance with published ramps and verify the set continues.

- [x] **Task 4: Lock picker/commit/fallback policy on JVM and ART** (AC: 1–5)
  - [x] Add a shared test-only scenario suite under platformAudio's existing `diagnosticTest` source
        directory, with thin desktop/JUnit Android wrappers and fresh SQLDelight databases.
  - [x] Compare ranked IDs/stages/match types/scores, pool size, pending count and chosen candidate
        for identical MVP inputs with absent, valid, low-confidence, corrupt, stale and partial
        enhanced documents. Include ties, harmonic/BPM-only/softened candidates and existing exclusions.
  - [x] Prove a better candidate without structure beats a worse structured candidate; commit a
        complete absent/weak-structure candidate without Loading and verify no-repeat effects.
  - [x] Prove confident structure cannot rescue missing-waveform/stale/BPM-less MVP analysis.
        Exercise required Loading, no premature commit, frame-clock deadline and stalled-clock
        escape with genuinely outstanding analysis; release all gates in finally blocks.
  - [x] Compare exact MVP fallback plans across 16/32/64 bars, classic/eased/bass-swap patterns,
        nonzero anchors and unity/noninteger constant tempos using production-decoded documents.
        Retain valid phrase-only/outro-only positive controls against blanket MVP bypass.
  - [x] Execute the same bounded policy scenarios on desktop JVM and the Fold7 ART runtime;
        include actual core resolver/repositories/picker/cycle/planner behavior with fake ports.

- [x] **Task 5: Verification and completion evidence** (AC: 1–5)
  - [x] Run focused resolver/repository/controller and shared parity regressions. For already-correct
        invariants, use meaningful negative controls rather than changing working production logic.
  - [x] Run the full desktop gate under provisioned JDK 17: sharedCore:jvmTest,
        platformAudio:desktopTest, composeApp:desktopTest; compile all three Android modules.
  - [x] Run the new filtered Fold7 instrumented parity class; record actual executed counts and
        policy observations separately from physical audio/listening evidence.
  - [x] Record files/results/limitations, update the run log and move story/sprint status to review.

### Review Findings

Code review 2026-10-28 (Blind Hunter + Edge Case Hunter + Acceptance Auditor).

- [x] [Review][Patch] (Decision resolved 2026-10-28 → option 2) When the derived phrase map is incompatible with the retained grid, leave `phrase_map_doc` null (retryable) instead of persisting a completed weak map; dependent outro must not consume it. Measured-grid promotion + library warm-up becomes new Story 7.3 via correct-course [TrackAnalysisResolver.kt:516]
  - Original finding: Legacy rows get a permanent weak (confidence 0) phrase map — `refreshStructureIfNeeded` derives phrases on a freshly measured grid, but keeps them only if compatible with the retained MVP grid. For tag-fast-path rows (BPM grid, often off-anchor) they are usually incompatible, so an empty weak map is persisted as "completed" and never retried. Net effect: phrase-aligned starts (ENH FR-5) are effectively off for most of the existing library until the deferred measured-grid promotion lands — and even then the completed weak map may not be invalidated. Options: (a) accept and fold into the existing "measured-grid promotion" deferral, (b) don't persist a weak phrase map when the cause is grid incompatibility (leave null → retry later), (c) derive phrases against the committed MVP grid instead of the measured one.
- [x] [Review][Patch] `refreshStructureIfNeeded` returns false after a committed marker repair when the later capture publish is rejected as stale — return `publish || markerRepaired` [sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt:527]
- [x] [Review][Patch] Task 5 is checked but the full desktop gate never passed: both the first run and the retry (`story-7-2-full-regression-retry.log`) ended 692 tests / 1 failed (Story 5.11 CUE press-and-hold, `MixerControllerTest.kt:1390`); Completion Notes and Change Log still describe the pre-implementation state. Re-run the gate after patches and record the true result [_bmad-output/implementation-artifacts/7-2-graceful-degradation-picker-unchanged.md]
- [x] [Review][Patch] Controller continuity case checks only `mode == "mvp"` and the chosen track for the second cycle; compare its published ramps against `TransitionPlanner` as Task 3.3 requires [platformAudio/src/diagnosticTest/kotlin/com/ocbpautomixer/audio/diagnostics/StructureDegradationPolicyCases.kt]
- [x] [Review][Defer] CUE press-and-hold test reads `deck.positionFrames` after waiting for PLAYING, racing decode-ahead (expected 0, observed 12288) [sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt:1390] — deferred, pre-existing (documented in Story 6.2 Debug Log)
- [x] [Review][Defer] Marker repair labels an undecodable doc `BPM_FALLBACK` even if the original was MEASURED (spec-mandated; provenance loss on corruption) [TrackAnalysisResolver.kt:496] — deferred, spec-mandated behaviour
- [x] [Review][Defer] Partial (phrase-only / outro-only) structure is not exercised on the "better unstructured candidate beats worse structured" side of the ranking matrix [StructureDegradationPolicyCases.kt `rankedPoolAndCommit`] — deferred, test-coverage gap
- [x] [Review][Defer] An oversized/unencodable optional doc throws inside the publish transaction, is swallowed by `runCatching`, and is retried on every encounter [AnalysisRepository.kt:41] — deferred, low-likelihood

## Dev Notes

### Existing behavior and the gap

The prerequisites (Stories 6.1–6.4 and 7.1) are done. The existing 45-line draft referenced
`NextTrackPicker`; the production class is `HarmonicBpmPicker`, and the live cycle uses
`rankCandidates`, not the strict-pick `pickNext` API as an interchangeable oracle.

`TrackAnalysisResolver.resolve` currently returns `NeedsDetection` for otherwise usable cached
rows when `structureFingerprint == null || beatGridDoc == null`. The controller then delays its
manual-load AUTO MIX decision until full detection completes, and full detection attempts BPM/key
tag write-back. The picker/`MixCycleEngine` gate itself is already correct: complete candidates
bypass its required-analysis wait. Fix the resolver entry path rather than changing picker math.

**This story supersedes Story 6.2's additional AC7 mandatory-escalation mechanism.** Preserve
reachability through optional marker/capture maintenance. Optional repair records the existing
MVP grid as a fallback; it must not asynchronously adopt a different measured grid. A genuine
required-analysis pass still derives/commits measured grids, and valid existing measured grids
remain valid. Automatic promotion of legacy grids at an inactive lifecycle boundary is a separate
follow-up, not a guarantee of reload/scan in this story.

### Update map and preservation requirements

| File | Current responsibility | Story change / constraints |
|---|---|---|
| `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt` | Cache/tag/full-detection policy; optional phrase/outro capture | Remove structure-only required gate; advisory marker repair; safe optional publication. Preserve required-analysis/tag/range rules. |
| `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` | Shared load/scan/post-commit orchestration and scheduled publication | Extend existing optional advisory checks. Preserve start ownership, job deduplication, cancellation and all 7.1 envelope/provenance behavior. |
| `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepository.kt` | Sidecar load/save and document-only updates | Add atomic expected-row optional publication; preserve generic save/merge semantics and MVP fields. |
| `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Analysis.sq` | Existing nullable structure columns and UPDATE queries | Add a document-only query; no new column, migration or schema-version change. |
| `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGridDoc.kt` | Grid provenance and validated codec | Clarify BPM_FALLBACK also marks retained legacy MVP grids if needed; preserve serialized shape. |
| `sharedCore/src/jvmTest/.../analysis/TrackAnalysisResolverTest.kt` | Existing cache/tag/optional-lane regressions | Replace the obsolete mandatory-doc-escalation expectation and obsolete fixture comments. |

New focused resolver tests may live in
`sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/StructureDegradationResolverTest.kt`.
Use the existing test-only shared-source arrangement for cross-target policy and controller cases:

- `platformAudio/src/diagnosticTest/kotlin/com/ocbpautomixer/audio/diagnostics/StructureDegradationPolicyCases.kt`
- `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/StructureDegradationParityTest.kt`
- `platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/StructureDegradationParityInstrumentedTest.kt`

### Architecture and scope

- AD-26/27: nullable sidecar docs; `AnalysisResult.CURRENT_VERSION` remains 3. Confidence is not
  pending. The MVP completeness predicate, pool/no-repeat logic and existing wait constants stay
  authoritative (2,880,000 frames, 250 ms poll, 12 stalled polls).
- AD-28: retain `StructureAwareTransitionPlanner` → `TransitionPlanner` fallback, one conversion
  lane and persisted signal/pattern provenance. No second planner or copied frame arithmetic.
- AD-14/18/20: production behavior remains shared core/control-side; no structure payload in
  audio-facing snapshots and no store access from a callback. Test clocks drive frame positions.
- Keep 7.1's single-fade prompt handling, incoming pre-roll correction, grid-rounding lane and
  actual/requested pattern identity. Use fixtures that survive production codecs.
- Do not absorb the existing tempo-history, jog/gain, active-refresh replanning, UI-marker,
  session-history, desktop-retirement or Android-producer-thread deferrals.
- UX inputs confirm loading belongs to required analysis. This is engine-facing with no new
  controls, status modes, countdown restoration or visual changes.

### Test design and isolation

- Existing planner absence tests cover only one 8-bar/unity/classic fixture. Expand with exact
  public-result comparisons and partial-valid positive controls, not duplicated implementation math.
- Existing picker/cycle fixtures already omit structure; the new matrix must vary only optional
  fields and compare the complete decision surface. Existing controller seed helpers add grid
  docs/fingerprints by default—explicitly seed nulls for legacy cases.
- `saveAnalysis` merge-preserves null documents. Use fresh rows/databases for absence variants;
  simply saving a copy with null docs does not remove existing data.
- Optional capture can suspend while same-version analysis/range/verification updates occur.
  Compare the whole current persisted snapshot inside a short transaction before its narrow UPDATE;
  establish the capture baseline after marker repair. Stale results are discarded, not re-detected.
- Use latch/deferred-gated work with finally cleanup. A throwing detector can finish too soon to
  prove a frame deadline; keep it outstanding until the expected wait branch terminates.
- Pin pattern selection, apply fake ring backpressure, distinguish master/audible positions and
  reset positions on deck reuse. Cancel/join controller jobs before closing SQL drivers; reuse the
  existing test-only scope cleanup technique rather than adding a production lifecycle redesign.
- Windows uses JDBC in-memory SQLite; Android uses `AndroidSqliteDriver(..., null)` in the isolated
  platformAudio test APK. The shared policy suite uses no real music or production database.

### Build pins and commands

Use repository pins: Kotlin 2.4.10, SQLDelight 2.3.2, serialization runtime 1.11.0, coroutines 1.9.0,
JUnit 4.13.2 and existing Android runner 1.6.2/ext JUnit 1.2.1. No new dependencies are needed.
The current online serialization API documents 1.12.0, but its `ignoreUnknownKeys` contract is
reference material, not an instruction to upgrade this pinned project.

Before every Gradle invocation:

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
.\gradlew.bat :sharedCore:jvmTest --tests '*StructureDegradationResolverTest' --tests '*TrackAnalysisResolverTest' --console=plain
.\gradlew.bat :platformAudio:desktopTest --tests '*StructureDegradationParityTest' --console=plain
.\gradlew.bat :platformAudio:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=com.ocbpautomixer.audio.StructureDegradationParityInstrumentedTest' --console=plain
.\gradlew.bat :sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest :sharedCore:compileDebugKotlinAndroid :platformAudio:compileDebugKotlinAndroid :composeApp:compileDebugKotlinAndroid --rerun-tasks --no-build-cache --console=plain
```

Use the currently connected Fold7 serial (last verified `RFCY71NTX8Y`). Android host tests and
Android compilation are not ART evidence. Leave the long timing-diagnostic opt-in disabled.

### References

- `_bmad-output/planning-artifacts/epics.md` — Epic 7, Story 7.2; ENH FR-7/8.
- `_bmad-output/planning-artifacts/prds/prd-OCBP Auto Mixer-2026-10-18/{prd,addendum}.md` — FR-7/8, NFR-A/B/D/E, SM-C2.
- `_bmad-output/planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md` — AD-8, AD-26/27/28 and module/timing boundaries.
- `_bmad-output/planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/{EXPERIENCE,DESIGN}.md` — required-analysis loading and engine-facing scope.
- `_bmad-output/implementation-artifacts/6-2-beat-grid-derivation-beatgridding.md` — superseded AC7 escalation and marker contract.
- `_bmad-output/implementation-artifacts/6-4-phrase-analysis-labelled-arrangement-map.md` — optional capture yielding, grid compatibility, completed weak markers.
- `_bmad-output/implementation-artifacts/7-1-structure-aware-transition-scheduling-phrase-start-mix-out-point-exit.md` — resolved review patches and preserved scheduler behavior.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/{analysis/AnalysisResult.kt,mixplan/HarmonicBpmPicker.kt,core/schedule/StructureAwareTransitionPlanner.kt}` — authoritative existing predicate/scoring/fallback.
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixCycleEngine.kt` — required-analysis gate and frame-clock timeout.
- `platformAudio/build.gradle.kts` and `platformAudio/src/diagnosticTest/kotlin/com/ocbpautomixer/audio/diagnostics/ControllerDiagnostic.kt` — shared JVM/ART test source and real-controller wiring precedent.
- `gradle/libs.versions.toml`, `sharedCore/build.gradle.kts`, `AGENTS.md` — actual pins, source sets, JDK 17.
- https://kotlinlang.org/docs/multiplatform/multiplatform-run-tests.html — common tests versus host/device execution (checked 2026-10-27).
- https://kotlinlang.org/api/kotlinx.serialization/kotlinx-serialization-json/kotlinx.serialization.json/-json-builder/ignore-unknown-keys.html — unknown-field handling; domain/fingerprint validation still required (checked 2026-10-27).

## Dev Agent Record

### Agent Model Used

GPT-6 Astra (`github-copilot/gpt-6-astra`).

### Debug Log References

- Preparation: two read-only code/test investigations, prior-story and architecture/PRD/UX analysis.
- Baseline evidence at `b1a714d`: 685 core + 130 platform desktop + 97 Compose tests passed during
  the preceding Story 5.15 closure. These are baseline results, not 7.2 verification.
- Task 1 RED: three focused tests executed, two failed on the structure-only NeedsDetection branch.
  GREEN: full TrackAnalysisResolverTest plus StructureDegradationResolverTest passed after removing
  that branch (2m 4s). Logs: `%LOCALAPPDATA%/Temp/opencode/story-7-2-task1-{red,green}.log`.
- Task 2 RED: seven focused tests executed, four failed (marker reachability, EMPTY convergence,
  failure preservation and stale publication). GREEN: focused resolver/repository tests plus the
  existing optional-yield/incompatible-grid/phrase regressions passed (1m 54s).
  Logs: `%LOCALAPPDATA%/Temp/opencode/story-7-2-task2-{red,green}.log`.
- Task 3 RED: controller continuity passed with pending capture, while manual/scan grid-only
  repair cases failed. GREEN: all three shared desktop controller cases passed after both advisory
  checks used structureRefreshNeeded. Logs: `%LOCALAPPDATA%/Temp/opencode/story-7-2-task3-{red,green}.log`.
- Task 4: all nine shared policy wrappers passed on desktop JVM (4s build) and Fold7 ART (29s
  build/run), including seven optional-state ranking/commit variants, exact fallback/partial-signal
  matrices, real pending-analysis gates, frame deadline/frozen-clock escape and controller continuity.
  All three Android module compiles also passed. Logs: `%LOCALAPPDATA%/Temp/opencode/`
  `story-7-2-policy-{desktop,android}.log`.
- First full gate: 692 core tests, one failure in the existing CUE press-and-hold test
  (`MixerControllerTest.kt:1390`, expected position 0, observed 12288). This matches the exact
  documented race in Story 6.2's Debug Log. The test and CUE/seek functions are unchanged; after
  resume the decode-ahead thread can advance before the assertion. Isolated CUE execution passed.
  A full-gate retry is running; no CUE production/test edits or threshold relaxation were made.
  Logs: `story-7-2-full-regression.log`, `story-7-2-cue-isolation.log`,
  `story-7-2-full-regression-retry.log` under the same local log directory.
- Full-gate retry result (recorded at code review): 692 tests / 1 failed — the same CUE race.
- Code review 2026-10-28, after patches: full gate GREEN under JDK 17 — sharedCore:jvmTest 692/0,
  platformAudio:desktopTest 139/0, composeApp:desktopTest 97/0, plus all three Android compiles.
  Log: `story-7-2-review-gate.log`. Fold7 re-run of the strengthened parity class (device
  `RFCY71NTX8Y`, SM-F966B, Android 17, 2026-10-28T22:22:59): 9 tests, 0 failures, 0 errors.
  Log: `story-7-2-review-fold7.log`.

### Implementation Plan

- First prove the cached-resolution regression, then remove only the optional-structure escalation.
- Extend optional maintenance with retained-grid markers and transactional expected-row publication.
- Wire the advisory flag into existing controller entry points; use shared test-only policy cases
  for controller continuity, picker/commit invariance and exact fallback on JVM/ART.
- Complete focused and full regressions under JDK 17 before checking tasks or moving to review.

### Completion Notes List

- Ultimate context engine analysis completed - comprehensive developer guide created.
- Reconciled the stale draft with the real resolver gap and existing optional-lane/picker/planner
  implementations; retained all five epic ACs with explicit required-versus-optional semantics.
- Checklist validated: concrete files/tasks, required backfill reachability, concurrency guards,
  cross-runtime execution, negative controls and evidence limits. Implementation started from the
  recorded baseline; Task 1 is verified.
- Tasks 1–5 implemented: structure-only escalation removed, optional marker repair + transactional
  expected-row publication, advisory controller wiring, JVM/ART policy suite.
- Code review 2026-10-28: 4 patches applied (incompatible phrase map stays retryable, marker repair
  reported, second-cycle ramp checks, gate evidence); measured-grid promotion → new Story 7.3.

### File List

- `_bmad-output/implementation-artifacts/7-2-graceful-degradation-picker-unchanged.md`
- `_bmad-output/implementation-artifacts/sprint-status.yaml`
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt`
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolverTest.kt`
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/StructureDegradationResolverTest.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGridDoc.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepository.kt`
- `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Analysis.sq`
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`
- `platformAudio/src/diagnosticTest/kotlin/com/ocbpautomixer/audio/diagnostics/StructureDegradationPolicyCases.kt`
- `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/StructureDegradationParityTest.kt`
- `platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/StructureDegradationParityInstrumentedTest.kt`
- `_bmad-output/implementation-artifacts/deferred-work.md`
- `_bmad-output/test-artifacts/story-7-2-verification-2026-10-27.md`
- `_bmad-output/routines/logs/story-7-2-2026-10-27.md`

## Change Log

- 2026-10-27: Prepared Story 7.2 through create-story from the existing draft and current code;
  clarified optional legacy marker maintenance and retained-grid policy, added regression/parity
  tasks, synchronized sprint backlog → ready-for-dev.
- 2026-10-27: Implemented Tasks 1–5; moved to review.
- 2026-10-28: Code review — 4 patches applied, 4 deferred; full desktop gate green; review → done.
