---
baseline_commit: 6d966ee71194e8f40cf64c57cff9ed53752ed507
---
# Story 6.3: Outro Anatomy — classification + Mix-Out Point

Status: done

## Story

As a user,
I want the engine to know how each track ends and where to exit it,
So that a blend never keeps running over a beatless or broken ending (ENH FR-3; UJ-2).

## Acceptance Criteria

1. **Given** a track whose raw signals have been captured (Story 6.1),
   **When** sharedCore derives its Outro anatomy,
   **Then** it classifies the ending as **DJ-Friendly**, **Musical/Cold**, or **Uneven** and records a **Mix-Out Point**, both persisted as additive sidecar documents (ENH FR-3, AD-26/27).

2. **And** a DJ-Friendly Outro's Mix-Out Point sits at the start of its stripped ending block; a Musical/Cold Outro's sits before the beat drops out; an Uneven Outro's sits at the **nearest viable Phrase Boundary** (ENH FR-3).

3. **And** no DJ-style loop-to-extend is applied to an Uneven Outro in this increment (ENH FR-3 non-goal).

4. **And** every analyzed track ends with an Outro classification and a Mix-Out Point; when derivation is low-confidence it serves the MVP behaviour rather than stalling (AD-27).

5. **And** derivation is pure core logic over the port's raw signals — no platform-specific structure code (AD-27, AD-18).

## Tasks / Subtasks

- [x] **Task 1: Define data model for Outro anatomy** (AC: 1)
  - [x] Add OutroClassification enum (DJ_FRIENDLY, MUSICAL_COLD, UNEVEN) in sharedCore
  - [x] Add OutroAnatomyDoc data class with classification, mixOutPointFrame (48kHz source frames), confidence, and derivation fingerprint
  - [x] Add serialized fields to Analysis sidecar schema as additive nullable fields (AD-26)
  
- [x] **Task 2: Implement Outro derivation in sharedCore** (AC: 1, 2, 4, 5)
  - [x] Create OutroDerivation in sharedCore/src/commonMain/kotlin/com/ocbp/automixer/analysis/ as pure Kotlin
  - [x] Analyze energy envelope and beat grid from StructureSignals to classify outro type
  - [x] Compute Mix-Out Point per classification rules
  - [x] Handle low-confidence cases gracefully with fallback to MVP behavior
  
- [x] **Task 3: Integrate into analysis pipeline** (AC: 1, 4)
  - [x] Wire OutroDerivation into the analysis lane (after BeatGrid derivation)
  - [x] Persist results via AnalysisRepository as additive sidecar documents
  - [x] Ensure derivation respects presence-gating and no analysis version bump (AD-26)
  - [x] Never blocks UI/load/mix (ENH NFR-A)

- [x] **Task 4: Tests** (AC: 1-5)
  - [x] Unit tests for classification logic
  - [x] Unit tests for Mix-Out Point calculation per type
  - [x] Integration tests with sample StructureSignals
  - [x] Verify graceful degradation on low-confidence/partial signals

### Review Findings

Code review 2026-10-24, full mode, baseline `6d966ee71194e8f40cf64c57cff9ed53752ed507`. Blind Hunter, Edge Case Hunter and Acceptance Auditor completed; findings checked against live callers, detector, repository and AD-26/27/28. Outcome: changes requested; 0 decisions, 4 patches, 4 deferred sibling/pre-existing findings, 0 dismissed after deduplication. Static review only; prior green tests do not cover these cases.

- [x] [Review][Patch] **P1 — High: existing analyzed rows never acquire outro documents** — Fixed: cached Instant exposes an advisory refresh flag, controller loads and auto-DJ commitments enqueue deduplicated low-priority sibling refreshes, and Scan Library refreshes cached rows. New column-only SQL update writes the outro without changing cached MVP fields or tags. Resolver test covers absent/corrupt/stale populated rows; gated controller test proves cached BPM lands before capture finishes. Sources: blind+edge+auditor.
- [x] [Review][Patch] **P2 — High: stripped-ending logic conflicts with production spectral-flux signals** — Fixed: pool novelty into grid-beat windows, use local peak contrast to recover quiet rhythmic pulses suppressed by global onset selection, and compare per-beat novelty against the body median. Coupled 100-Hz flux/onset regression verifies the 24-second stripped-block start. Sources: blind+edge+auditor.
- [x] [Review][Patch] **P3 — High: isolated late onset masks beat dropout** — Fixed: locate the last sustained run of at least four rhythmic beat windows, rather than the final onset. Regression verifies an isolated 39.5-second hit cannot move the exit into the beatless ending after 30 seconds. Source: blind.
- [x] [Review][Patch] **P4 — Medium: outro fingerprints never invalidate stale documents** — Fixed: require an explicit matching `outro/local-rhythm-v2` fingerprint on decode; missing, old and corrupt docs degrade as absent and trigger optional refresh. Encode defaults explicitly so current documents always carry the marker. Codec and populated-cache regressions pass. Sources: blind+auditor.
- [x] [Review][Defer] **W1 — High: null-preserving saves retain stale confident phrase maps after low-confidence reanalysis** [`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepository.kt:57`] — deferred, pre-existing. PhraseDerivation returns null on LOW_CONFIDENCE, but saveAnalysis preserves the older confident map and the scheduler still trusts it. Existing ledger already tracks inability to invalidate docs; apply its authoritative-clear fix with Story 6.4 integration. Source: edge.
- [x] [Review][Defer] **W2 — High: scheduler bar fallback double-counts absolute end frame** [`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlanner.kt:96`] — deferred, pre-existing Story 7.1 carry-over. With interval 1000, now 5000, ceiling 200000 and 8 bars, valid 168000..200000 is rejected as 368000 > 200000, causing an early four-bar fallback. Compare outgoing.endFrame directly to ceiling and add an outro-only regression. Sources: blind+edge+auditor.
- [x] [Review][Defer] **W3 — Medium: compressed bar fallback chooses the earliest minimum envelope** [`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlanner.kt:104`] — deferred, pre-existing Story 7.1 carry-over. With interval 1000, now 5000, requested 8 bars and ceiling 36000, returns 12000..28000 although 20000..36000 fits a later four-bar exit, and a longer compressed window can fit. Preserve latest viable start/default duration precedence when degrading. Source: blind.
- [x] [Review][Defer] **W4 — High: passed or imminent mix-out has no prompt shortened envelope** [`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlanner.kt:100`] — deferred, pre-existing Story 7.1 carry-over. With now 5000 and confident ceiling 4000 (or insufficient runway for four bars), every candidate fails and null reaches the controller's immediate-play degradation (MixerController:2437–2441). Implement AD-28's prompt shortened-exit policy and test past/sub-floor ceilings. Source: auditor.

## Dev Notes

### Architecture constraints
- Pure core logic in sharedCore (commonMain), no platform code (AD-27, AD-18)
- Additive sidecar-only fields, no CURRENT_VERSION bump (AD-26)
- Control thread only for sidecar read/write (AD-9)
- Uses raw signals from detection port only (beat positions, Downbeat candidates, energy/novelty envelope) (AD-27)
- Low-confidence != analysis-pending; AD-8 commit gate unchanged (AD-27)

### Implementation guidance
- Follow existing patterns from Story 6.2 (BeatGridDerivation) for derivation structure
- Mix-Out Point stored in source-file frames at 48kHz anchor
- For Uneven outros, use nearest viable phrase boundary or bar boundary if Phrase map not yet available
- No loop-to-extend for Uneven outros

### Project Structure Notes
- Location: sharedCore/src/commonMain/kotlin/com/ocbp/automixer/analysis/OutroDerivation.kt
- Sidecar schema extension in sharedCore/src/commonMain/kotlin/com/ocbp/automixer/data/analysis/
- Tests: sharedCore/src/commonTest/kotlin/com/ocbp/automixer/analysis/OutroDerivationTest.kt

## Dev Agent Record

### Agent Model Used
github-copilot/gpt-6.1-sol

### Debug Log References
- RED: focused OutroDerivationTest run failed 5 of 7 cases against the carry-over implementation (classification, block start, anchored bar, weak/invalid signals).
- GREEN: focused OutroDerivationTest and TrackAnalysisResolverTest passed after fixes; added phrase-boundary test and real SQLDelight persistence coverage.
- Full regression initially exposed two inconsistent carry-over scheduler test expectations; corrected latest-viable-phrase assertion and made both signals low-confidence in the fallback fixture. Added explicit low-confidence-outro regression and confidence filtering.
- Final command (Gradle-provisioned JDK 17): `./gradlew.bat :sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest :sharedCore:compileAndroidMain :platformAudio:compileDebugKotlinAndroid :composeApp:compileDebugKotlinAndroid --console=plain` — BUILD SUCCESSFUL.
- `git diff --check` passed.
- Review patch validation: new API tests first failed compilation as expected before implementation. Focused outro/resolver regressions then passed; the gated controller test exposed only a test thread-name suffix assumption (` @coroutine#...`), corrected to verify the analysis-thread prefix.
- First full patch run: 671 shared-core tests with one failure in the existing CUE test (expected decode-ahead position 0 after playback started, observed 12288). No CUE behavior modified; the subsequent complete regression and all Android compile checks passed. This is an observed intermittent failure, not a clean-baseline reproduction.

### Completion Notes List
- Resumed pre-existing untracked implementation; used the actual `com/ocbpautomixer/core/analysis` package, matching Story 6.2 rather than the illustrative Dev Notes paths.
- Added serializable classification, source-frame Mix-Out Point, bounded confidence and per-document derivation fingerprint. Reused Story 6.1's existing nullable outro BLOB and repository merge/codec support; no duplicate schema migration or analysis-version bump.
- Classify beatless tails before considering stripped endings; derive duration from the envelope, use track-relative novelty thresholds, and require continuing steady beats for a DJ-friendly ending. Uneven exits use the nearest prior viable phrase boundary when supplied, otherwise the documented anchored-bar fallback.
- Weak, partial, malformed or unmeasured signals produce confidence-zero markers; scheduler confidence gating preserves MVP timing. No loop-extension or playback mutation is introduced by derivation.
- Wired into the existing paced analysis lane and tested persisted frame coordinates, fingerprint, unchanged BPM/key/tag writes and instant repeat resolution. The existing phrase and scheduler work was already present in the working tree; their broader story acceptance remains separate.
- All three desktop regression tasks and all three Android module compilation checks passed. No on-device listening/performance run was performed.
- Review close-out: all four selected patches applied and verified. Optional outro refresh uses a capture-only pass, no BPM/key detector calls, no tag reads/writes, no version bump, and a single-column UPDATE preserving other fields. Local beat-window derivation handles quiet tails and isolated late onsets. The four sibling/pre-existing deferrals remain tracked; Story 6.3 closes to done.

### File List
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/OutroAnatomyDoc.kt` (new carry-over, completed)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/OutroDerivation.kt` (new carry-over, corrected)
- `sharedCore/src/commonTest/kotlin/com/ocbpautomixer/core/analysis/OutroDerivationTest.kt` (new carry-over, replaced with timeline-consistent cases)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt` (shared carry-over file, outro integration)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolverTest.kt`
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (background refresh entry points; shared carry-over)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (gated cached-load regression)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepository.kt` (outro-only update)
- `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Analysis.sq` (UPDATE query only; no schema migration)
- `_bmad-output/implementation-artifacts/deferred-work.md`
- `_bmad-output/routines/logs/story-6-3-review-2026-10-24.md`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlanner.kt` (existing untracked Story 7.1 file; confidence guard only in this session)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlannerTest.kt` (existing untracked Story 7.1 file; confidence regression and fixture corrections)
- `_bmad-output/implementation-artifacts/6-3-outro-anatomy-classification-mix-out-point.md`
- `_bmad-output/implementation-artifacts/sprint-status.yaml`
- `_bmad-output/routines/logs/story-6-3-2026-10-24.md`

## Change Log
- 2026-10-19: Story created (ready-for-dev)
- 2026-10-24: Resumed carry-over implementation, corrected outro derivation, added sidecar integration and confidence-fallback coverage; desktop regressions and Android compiles passed; ready for review.
- 2026-10-24: Three-layer code review completed; applied P1–P4 by owner choice. Full desktop regression and Android compiles green; four sibling/pre-existing items deferred; review -> done.
