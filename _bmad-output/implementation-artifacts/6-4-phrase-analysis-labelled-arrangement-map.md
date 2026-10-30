---
baseline_commit: 6d966ee71194e8f40cf64c57cff9ed53752ed507
---
# Story 6.4: Phrase Analysis — labelled arrangement map

Status: done

## Story

As a user,
I want each track's arrangement mapped into labelled phrases,
So that transitions have musical boundaries to align to (ENH FR-4; UJ-3).

## Acceptance Criteria

1. **Given** a track whose raw signals have been captured (Story 6.1),
   **When** sharedCore derives its Phrase map,
   **Then** it produces ordered **Phrase Labels** (Intro / Up / Down / Drop / Outro) with boundaries at 4/8/16/32-bar granularity, persisted as an additive sidecar document (ENH FR-4, AD-26/27).

2. **And** every Phrase boundary falls on a **bar line of the track's Beat Grid** (ENH FR-4).

3. **And** the map exposes, at minimum, boundaries usable as transition start points and an Outro block usable to bound a transition (ENH FR-4).

4. **And** an un-analyzed track has no Phrase map and is scheduled via the MVP fallback (ENH FR-7 groundwork).

5. **And** derivation is pure core logic over the port's raw signals (AD-27, AD-18).

## Tasks / Subtasks

- [x] **Task 1: Define data model for Phrase map** (AC: 1)
  - [x] Add PhraseLabel enum (INTRO, UP, DOWN, DROP, OUTRO) in sharedCore
  - [x] Add PhraseBoundary data class (startFrame, barCount, label)
  - [x] Add PhraseMapDoc data class with ordered boundaries and confidence
  - [x] Add serialized fields to Analysis sidecar schema as additive nullable fields (AD-26)

- [x] **Task 2: Implement Phrase derivation in sharedCore** (AC: 1, 2, 5)
  - [x] Create PhraseDerivation in sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/ as pure Kotlin
  - [x] Segment track using energy envelope, novelty, and beat grid
  - [x] Label segments (Intro/Up/Down/Drop/Outro) based on energy/profile
  - [x] Snap boundaries to bar lines of Beat Grid at 4/8/16/32-bar granularity
  - [x] Compute confidence, handle low-confidence gracefully

- [x] **Task 3: Integrate into analysis pipeline** (AC: 1, 3, 4)
  - [x] Wire PhraseDerivation into the analysis lane (after BeatGrid and Outro derivation)
  - [x] Persist results via AnalysisRepository as additive sidecar documents
  - [x] Ensure presence-gating and no analysis version bump (AD-26)
  - [x] Never blocks UI/load/mix (ENH NFR-A)

- [x] **Task 4: Tests** (AC: 1-5)
  - [x] Unit tests for segmentation and labeling
  - [x] Unit tests for bar-aligned boundary snapping
  - [x] Integration tests with sample StructureSignals
  - [x] Verify boundaries fall on bar lines

### Review Findings

2026-10-24 full review against baseline `6d966ee71194e8f40cf64c57cff9ed53752ed507`; Blind Hunter, Edge Case Hunter and Acceptance Auditor completed. Live-call-path triage: **0 decisions, 5 patches, 5 deferred, 2 dismissed** after deduplication. Outcome: changes requested. Review was static; implementation test runs were not repeated during review. Line references below refer to the reviewed working tree.

- [x] [Review][Patch] **P1 — High: refreshed phrases can be off the committed playback grid** — Resolved: phrase documents carry source grid anchor/interval; refresh degrades incompatible measurements to a completed weak marker without changing the committed grid. Cache and MixerController consumption validate against that grid. Nonzero-anchor regression verifies half-bar mismatch fails closed. Sources: blind+edge+auditor.
- [x] [Review][Patch] **P2 — High: optional phrase enrichment monopolizes required-analysis worker** — Resolved: optional capture is suspendable and delays between chunks, releasing the serial analysis worker for required detection. Cancellation closes the decoder and is rethrown. Regression queues required detection after a long optional capture starts and proves it finishes within two seconds while optional capture remains active. Sources: blind+edge+auditor.
- [x] [Review][Patch] **P3 — Medium: new phrase map leaves a phrase-dependent Uneven outro stale** — Resolved: recapture recomputes existing UNEVEN exits using current trusted phrase starts. A single SQL UPDATE publishes phrase and dependent outro together. Integration regression verifies the new exit lies on a phrase boundary. Sources: blind+edge.
- [x] [Review][Patch] **P4 — Medium: EMPTY optional recapture preserves stale phrase confidence** — Resolved: completed EMPTY capture writes an explicit confidence-zero phrase marker and weak dependent exit; unavailable/failed capture still returns without fabricating completion. Regression starts with a confident map and stale outro and proves invalidation plus subsequent refresh convergence. Source: edge.
- [x] [Review][Patch] **P5 — Medium: parseable malformed phrase maps remain trusted** — Resolved: v2 fingerprint, explicit grid provenance, bar alignment, positive bounded interval, overflow-safe contiguous span checks, and committed-grid compatibility at cache/consumer boundary. Ordered off-grid, broken spans and mismatched-grid cache cases fail closed. Source: blind.
- [x] [Review][Defer] **W1 — Medium: partial decode is cached as whole-track phrase completion** [`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt:664–685`] — deferred, pre-existing corrupt-tail policy/capture-only path. A decoder exception is swallowed as EOF; captured-prefix phrases can label a premature Outro or persist a permanent weak marker, with no completion provenance. Revisit capture completeness and retry policy separately from shipped verified-length truncation semantics. Source: blind.
- [x] [Review][Defer] **W2 — Medium: re-detection without structure retains stale outro data** [`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt:459–461`] — deferred, pre-existing Story 6.3/repository null-preservation behavior. This story overwrites phrase confidence, but a null outro still merge-preserves the old trusted exit. Broader structure invalidation remains in the existing ledger. Source: edge.
- [x] [Review][Defer] **W3 — High: scheduler adds start to an already absolute end** [`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlanner.kt:96`] — deferred, pre-existing Story 7.1; already tracked as Story 6.3 W2. Rejects valid near-end plans and falls back to premature mixes. Sources: blind+edge.
- [x] [Review][Defer] **W4 — Medium: UI mix markers still use MVP scheduling** [`composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt:1037–1048`] — deferred, pre-existing Story 7.1 scheduler wiring. Playback consumes phrase/outro timing while start preview uses TransitionPlanner and end marker stays at EOF. Track this parity follow-up when structure-aware scheduling is completed. Source: blind.
- [x] [Review][Defer] **W5 — Medium: structure decisions are absent from persisted MixPlan** [`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt:2445–2466`] — deferred, pre-existing Story 7.1 incomplete task. MixPlan has no chosen phrase start/Mix-Out/provenance fields; playback timing cannot be replayed from the recorded picker plan. AD-28 explicitly assigns this to scheduling integration. Source: blind.

Dismissed after validation: (1) omitted incomplete final four-bar segment is the documented conservative granularity policy; AC3 requires a usable Outro block, not complete EOF coverage; (2) global spread alone is an imperfect confidence heuristic, but the proposed equal-body-plus-silent-outro case supplies a real structural change and does not prove an AC violation. Corpus calibration remains unverified rather than a demonstrated code defect.

## Dev Notes

### Architecture constraints
- Pure core logic in sharedCore (commonMain), no platform code (AD-27, AD-18)
- Additive sidecar-only fields, no CURRENT_VERSION bump (AD-26)
- Control thread only for sidecar read/write (AD-9)
- Uses raw signals from detection port only (AD-27)
- Boundaries must align to Beat Grid bar lines (AD-28)

### Implementation guidance
- Follow patterns from BeatGridDerivation/OutroDerivation
- Use energy envelope for segmentation, beat grid for bar alignment
- Boundaries at 4/8/16/32-bar granularity as specified
- Phrase map enables Epic 7 phrase-aligned transitions

### Project Structure Notes
- Location: sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/PhraseMapDoc.kt, PhraseDerivation.kt
- Sidecar schema extension already has phrase_map_doc BLOB in schema/AnalysisResult
- Tests: sharedCore/src/commonTest/kotlin/com/ocbpautomixer/core/analysis/PhraseDerivationTest.kt

## Dev Agent Record

### Agent Model Used
github-copilot/gpt-6.1-sol

### Debug Log References
- RED: PhraseDerivationTest — 5 cases, 4 failures against the carry-over implementation (labels, true bar lengths, fallback markers and codec invariants).
- GREEN: pure derivation cases passed after implementation. Integration run exposed the previous controller assertion's outro-only assumption; updated it to verify both optional documents and the low-confidence phrase marker. An added span-length fixture was adjusted from 21 to 17 four-bar blocks to genuinely exercise all 4/8/16/32 span lengths.
- Final provisioned-JDK-17 command: `./gradlew.bat :sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest :sharedCore:compileAndroidMain :platformAudio:compileDebugKotlinAndroid :composeApp:compileDebugKotlinAndroid --console=plain` — BUILD SUCCESSFUL (2m 7s).
- `git diff --check` passed.
- Review patch regression: initial focused run exposed P1/P2/P3 against the still-old refresh body (incompatible map stayed confident, required work timed out, exit stayed off phrase starts); after corrected implementation all 58 focused cases passed. A syntax typo in newly added assertions was corrected before executable regression evidence was collected.
- Final patch verification with provisioned JDK 17: all three desktop test tasks and all three Android compile checks passed, BUILD SUCCESSFUL in 3m 39s; `git diff --check` passed.

### Completion Notes List
- Resumed pre-existing untracked PhraseMapDoc/PhraseDerivation/tests, correcting beats-as-bars arithmetic and inconsistent capture fixtures. Source-frame four-bar blocks are anchored on the measured grid; equal labels merge into true 4/8/16/32-bar spans, never beyond captured duration. Partial final four-bar blocks are omitted rather than inventing complete phrases.
- Relative novelty-profile changes select Intro/Up/Down/Drop/Outro labels. Deterministic confidence combines measured-grid confidence with observed profile contrast; flat/weak/malformed/short/fallback captures remain untrusted. The labels are an analysis heuristic, not a manually validated music corpus result.
- Added explicit per-document fingerprint and strict ordering/span codec checks. Empty confidence-zero documents record completed low-confidence analysis without becoming pending or causing repeated refresh.
- Reused the existing nullable phrase_map_doc column; added only a phrase-column UPDATE query, no schema migration or CURRENT_VERSION bump. Cached missing/corrupt/stale maps refresh on the existing low-priority paced capture lane without BPM/key detection or tag writes. One background capture refreshes optional documents; live mix/load commitment never awaits it.
- Completed detection always writes a phrase result or confidence-zero marker. This supersedes the stale-confident-phrase failure from Story 6.3 W1 without changing generic fast-path merge-preserve behavior; existing repository TOCTOU concerns remain separate.
- Integration ordering is grid -> phrase -> outro because Story 6.3 consumes phrase starts for uneven-outro exits. This preserves the existing dependency and avoids an outro/phrase cycle despite Task 3's illustrative order wording.
- Tests cover all five labels, true bar spans and anchored source positions, amplitude invariance, malformed/weak signals, fingerprint failures, existing-cache upgrade, unchanged MVP/tag data, stale-map replacement and latch-gated non-blocking controller refresh. No on-device listening/performance measurement performed.
- Review close-out: P1–P5 resolved; phrase v2 documents carry grid provenance, optional recapture yields the worker, and dependent phrase/outro documents publish atomically. Five sibling/pre-existing deferrals remain recorded. Story closes review -> done after successful regression/compilation checks.

### File List
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/PhraseMapDoc.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/PhraseDerivation.kt`
- `sharedCore/src/commonTest/kotlin/com/ocbpautomixer/core/analysis/PhraseDerivationTest.kt`
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt`
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolverTest.kt`
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepository.kt`
- `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Analysis.sq`
- `_bmad-output/implementation-artifacts/6-4-phrase-analysis-labelled-arrangement-map.md`
- `_bmad-output/implementation-artifacts/sprint-status.yaml`
- `_bmad-output/implementation-artifacts/deferred-work.md`
- `_bmad-output/routines/logs/story-6-4-2026-10-24.md`
- `_bmad-output/routines/logs/story-6-4-review-2026-10-24.md`
- Shared files also contain pre-existing Story 6.3/7.1 working-tree changes; file list records this story's touches, not ownership of all baseline diff hunks.

## Change Log
- 2026-10-19: Story created (ready-for-dev)
- 2026-10-24: Corrected and completed phrase derivation, additive cached refresh and stale-confidence invalidation; desktop regression and Android compilation green; status -> review.
- 2026-10-24: Three-layer review completed; applied five patches with regression coverage and successful desktop/Android checks. Five deferrals recorded; status -> done.
