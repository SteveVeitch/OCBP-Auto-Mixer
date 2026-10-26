---
baseline_commit: 6d966ee71194e8f40cf64c57cff9ed53752ed507
---
# Story 7.1: Structure-aware transition scheduling (phrase start + Mix-Out-Point exit)

Status: done

## Story

As a user,
I want transitions to start on a phrase and finish before the outgoing track breaks down,
So that a hands-free set reads as intentional (ENH FR-5, ENH FR-6; UJ-2, UJ-3).

## Acceptance Criteria

1. **Given** a committed next track and the outgoing track's Phrase map + Mix-Out Point,
   **When** the mix window approaches,
   **Then** the transition's start frame corresponds to a **Phrase Boundary** of the playing pattern and the envelope completes **at or before the outgoing track's Mix-Out Point** (ENH FR-5, ENH FR-6, AD-28).

2. **And** scheduling is **one owned function** using Story 3.2's frame-position target mechanism — the existing Mix Window (16/32/64 bars) governs the envelope duration over that start (ENH FR-5, AD-20/28).

3. **And** the **precedence total order** holds: Mix-Out Point is a hard ceiling; the Mix Window is a default duration (not a floor) and may compress; the start snaps to the latest Phrase Boundary that still allows a viable envelope; if none qualifies it degrades to a **bar-phase start**, and failing that exits with a shortened envelope at a defined minimum-envelope floor rather than dead-airing (AD-28).

4. **And** all sidecar positions are read in **source-file frames at the 48 kHz anchor** and converted into the audible space (committed tempo + the AD-25 bend term) **exactly once, at schedule time** in sharedCore's grid math (AD-28).

5. **And** the chosen start boundary, the Mix-Out Point, and which signals fed the decision are written into the **MixPlan** (ENH FR-5, AD-6/28).

6. **And** the signals are **control-thread reads only** — never mixed into the audio-facing DeckState/MixerState snapshot (AD-28, AD-14), and the "Next track in N bars" microcopy stays schedule-driven (UX-DR25).

## Tasks / Subtasks

- [x] **Task 1: Create structure-aware scheduler** (AC: 1, 2, 3)
  - [x] Add StructureAwareTransitionPlanner in sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/
  - [x] Implement precedence: Mix-Out ceiling → phrase boundary start → bar-phase fallback → compressed/min envelope
  - [x] One owned function, uses existing TransitionPattern/TransitionPlan
  - [x] Read PhraseMapDoc and OutroAnatomyDoc from sidecar

- [x] **Task 2: Integrate into MixerController** (AC: 1, 4, 5, 6)
  - [x] Wire structure-aware planning when signals present
  - [x] Convert positions at schedule time (source frames at 48kHz anchor → audible space)
  - [x] Record start/Mix-Out Point/signals in MixPlan
  - [x] Never touch audio snapshots

- [x] **Task 3: Tests** (AC: 1-6)
  - [x] Unit tests for precedence rules
  - [x] Tests with/without phrase/outro data
  - [x] Verify Mix-Out ceiling enforced
  - [x] Verify graceful degradation

### Review Findings

2026-10-24 full review, baseline `6d966ee71194e8f40cf64c57cff9ed53752ed507`. Blind Hunter, Edge Case Hunter and Acceptance Auditor completed. Live-source triage: **0 decisions, 6 patches, 5 deferred, 1 dismissed** after deduplication. Outcome: changes requested. Static review; no test execution during this review. References below identify the reviewed working tree.

- [ ] [Review][Patch] **P1 — High: short envelopes cannot execute faithfully through polled phase publication** [`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt:2477–2562`] — Prompt mode can schedule 240 frames, while eased/bass-swap phase one holds outgoing unity for 120 frames and only phase two fades. Controller publishes phase two after awaitAudibleBoundary's default 250 ms delay (2715–2724), so full outgoing gain can persist hundreds of milliseconds beyond the recorded endpoint. Persistence/publication/boundary delay can also exhaust short runway before incoming release. Make emergency execution deliver its committed envelope without depending on sub-poll phase swaps, revalidate immediate-release runway, and test controller/render behavior rather than planner endpoints alone. AC1–3/AD-28. Sources: blind+edge+auditor.
- [ ] [Review][Patch] **P2 — High: prompt envelope can finish before incoming pre-roll becomes audible** [`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt:2483,2509–2517`] — With outgoing exit one second away and incoming measured anchor two seconds from source start, immediate release still shifts incoming gain by two seconds. Outgoing finishes while incoming remains at gain zero; bass-swap EQ can additionally hold completion waiting for the incoming shifted target. Explicitly resolve unavailable pre-roll for emergency exits and test no silent handoff with long incoming anchor. AC1–3/AD-28. Sources: blind+edge.
- [ ] [Review][Patch] **P3 — Medium: extra full-bar preparation lead rejects viable phrase boundaries** [`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlanner.kt:53–73`] — At interval 24000, now 950000, phrase start 960000 and exit 1536000, a six-bar envelope fits, but lead 1046000 rejects the phrase and selects a shorter non-phrase fallback. AD-28 prioritizes a still-viable phrase; preparation requirements must reflect actual release feasibility rather than an unconditional full bar. Add near-boundary phrase/bar regressions. Sources: blind+auditor.
- [ ] [Review][Patch] **P4 — Medium: phrase conversion drifts from the committed bar-grid rounding lane** [`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlanner.kt:31–33,60`] — Absolute source/tempo conversion differs from BarPhaseMath's rounded beat spacing. Grid interval 24000, tempo 1.05f, phrase at source 38400000 yields about 36571430, but bar 400 in the committed schedule is 36571200: 230 frames off. Unify phrase/bar target conversion in the existing musical grid math while keeping the Mix-Out ceiling safe; test noninteger tempo at late track positions. AC1/4/AD-20/28. Sources: blind+edge.
- [ ] [Review][Patch] **P5 — Medium: persisted decision omits the committed transition pattern** [`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/MixPlan.kt:105–114`] — Eased crossfade and bass-swap can share every recorded value but produce different gain/EQ phases; controller randomly selects the pattern at 2444. Store stable pattern identity (and any parameters needed for replay) with additive compatibility, and verify round-trip/re-anchor provenance. AD-6 replayability/AC5. Source: blind.
- [ ] [Review][Patch] **P6 — Medium: phrase planner fixtures fail production document validation** [`sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlannerTest.kt:19–25`] — phraseMap(16000,24000) gives the first section eight bars at 4000 frames/bar, ending 48000 instead of 24000. PhraseMapDoc.decode rejects the fixture, but tests bypass decoding and exercise a path unavailable to its serialized equivalent. Use valid contiguous 4/8/16/32-bar spans and codec-round-trip fixtures before planner assertions. Task 3 verification. Source: blind.
- [x] [Review][Defer] **W1 — High: tempo-history origin is missing from source-target conversion** [`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/BarPhaseMath.kt:32–36`] — deferred, pre-existing position model. Playback counters accumulate across tempo changes; after 60 seconds at unity then 0.95, source exit 120 seconds is reached at audible 123.158 seconds, not absolute 120/0.95 = 126.316. New source exits expose this inherited mapping defect; a source/audible tempo-epoch contract is needed across engines/core before exact live-tempo ceiling claims hold. Sources: blind+edge+auditor.
- [x] [Review][Defer] **W2 — Medium: jog tape coordinates and per-sample gain interpolation disagree** [`platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt:776–796`] — deferred, pre-existing AD-25 render issue. Tape advances at bend rate, gain loop advances by unity per output sample, then the counter catches up at chunk end. Android mirrors it (OboeEngine:883–899). Positive jog can render post-ceiling source samples with positive gain within a chunk; incoming and outgoing independent tape clocks also diverge during active bend. Sources: edge+auditor.
- [x] [Review][Defer] **W3 — Medium: analysis refresh completion does not re-anchor an armed fallback** [`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt:1138–1146`] — deferred, pre-existing analysis-story integration. Structure captured after an MVP arm only updates sidecar; a newly discovered earlier exit is ignored until another arm. Add an event-driven safe pre-boundary refresh/replan policy in a follow-up. Source: blind.
- [x] [Review][Defer] **W4 — Medium: displayed mix markers still predict MVP/EOF timing** [`composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt:1037–1048`] — deferred, pre-existing carry-over already recorded in Story 6.4 W4. The new controller fixture's actual phrase start is 16 seconds earlier than its MVP preview. Source: blind.
- [x] [Review][Defer] **W5 — Medium: actual session save omits MixPlan data** [`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt:712–727`] — deferred, pre-existing session persistence scope. SQL records schedule enrichment, but buildSnapshot supplies no activePlan/planHistory, so schema round-trip does not prove actual session preservation of the new record. Correct the misleading comment/claim and separately address session timeline preservation. Source: blind.

Dismissed: extending a future ceiling by the named 240-frame minimum in prompt mode is the explicit AD-28 too-near/minimum-envelope exception, already disclosed in implementation notes. It does not itself require a separate patch; faithful execution of that exception is P1/P2.

### Review Patch Resolution — 2026-10-24

- [x] P1: Prompt plans use a single classic fade, fully evaluable by the existing render gain node without a second phase publication. Controller revalidates short windows immediately before commitment, arms/releases incoming before outgoing begins an immediate fade, and records delivered pattern/timing.
- [x] P2: If incoming pre-roll cannot fit the remaining preparation time, emergency handoff drops that pre-roll and uses a single fade without shifted EQ children. Controller regression verifies nonzero incoming gain halfway through the prompt ramp despite a two-second incoming anchor.
- [x] P3: Removed the unconditional full-bar lead from structure-aware phrase/bar viability. A future phrase with adequate envelope runway now wins; regression proves the formerly rejected near-boundary start.
- [x] P4: Musical phrase boundaries convert using the committed grid's rounded beat interval and anchor through BarPhaseMath.sourceGridBoundaryToAudible. The independently converted hard exit remains a ceiling; a 400-bar, 1.05-tempo regression verifies exact agreement with committed bar targets.
- [x] P5: Additive schedule fields record actual patternId, requestedPatternId and incomingPreRollFrames. Emergency fallback records classic versus the requested bass-swap/eased pattern. Serialization and repeated repository update tests preserve this provenance.
- [x] P6: Phrase test helper now constructs contiguous permitted spans and round-trips every fixture through the production codec before planning assertions.

All six patch findings above are resolved by these entries. Five inherited deferrals remain open in the ledger. Focused RED: two planner regressions failed before P3/P4 fixes; controller regression then failed before the pre-roll correction. Focused planner/controller/repository/serialization checks passed afterward. Full run initially hit the documented intermittent HELD-session restore assertion (685 shared-core tests, one failure); the complete rerun passed, including Android compilation. No baseline reproduction was performed in this patch phase.

## Dev Notes

### Architecture constraints
- AD-28: one owned function, precedence total order, source-file frames at 48kHz anchor converted once at schedule time, control-thread only, record in MixPlan
- AD-26: sidecar-only reads
- AD-18: pure core logic
- AD-21: crossfader not automated by structure signals

### Implementation guidance
- Follow TransitionPlanner patterns
- Read via AnalysisRepository
- Keep picker unchanged (Story 7.2)

## Dev Agent Record

### Agent Model Used
github-copilot/gpt-6.1-sol

### Debug Log References
- RED: StructureAwareTransitionPlannerTest, 10 cases, 3 failures against carry-over code: absolute-end double count, premature compressed fallback and null passed-ceiling exit.
- GREEN: focused planner/serialization checks passed after planner replacement; controller integration and repository update tests passed after adding schedule enrichment of the existing plan row. A test-injection compile error was corrected by making controller session identity injectable with its original UUID default.
- Full verification with provisioned JDK 17: `./gradlew.bat :sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest :sharedCore:compileAndroidMain :platformAudio:compileDebugKotlinAndroid :composeApp:compileDebugKotlinAndroid --console=plain` — BUILD SUCCESSFUL in 3m 38s.
- `git diff --check` passed.
- Review verification: full desktop regression and Android module compilation command passed on rerun (2m 11s); first run hit the previously documented HELD restore flake. See Review Patch Resolution for individual evidence.

### Completion Notes
- Replaced the incomplete carry-over planner with one pure AD-28 decision owner. Trusted phrase starts are preferred latest-first; windows compress to the exit ceiling. Without viable phrases, preserve the latest full-window bar start, then the latest minimum-viable compressed bar start. Low-confidence/absent structure preserves the existing MVP planner result.
- A past or too-near Mix-Out cannot be met retroactively: use a prompt envelope from the current audible position, with a named 240-frame (5 ms at 48 kHz) emergency floor, and persist mode `prompt`. Ordinary viable envelopes stay at/before the hard ceiling; prompt exception is explicit and tested across all shipped patterns. No wall-clock scheduling.
- Positions convert at schedule time through BarPhaseMath.sourceToAudibleFrame. Both desktop and Android audible counters already advance by actual post-stretch tape consumption including AD-25 jog (DesktopAudioEngine:731/796, OboeEngine:642/899), so no additional bend subtraction is applied: that would double-count it. No platform audio/render snapshot schema changes.
- Added additive nullable MixPlan.structureSchedule with chosen start/end, source phrase/Mix-Out positions, converted exit, signals, mode and tempo. Controller enriches the same committed decision through a single-row UPDATE, not a duplicate INSERT; re-anchor can update the same record. Legacy plans decode with null and the serialized populated record round-trips.
- Controller integration test uses real SQLDelight plan persistence and checks that recorded phrase start matches the published outgoing envelope. Repository regression verifies repeated schedule enrichment preserves one decision row and its ordering. Picker scoring/no-repeat behavior untouched.
- Story AC6's countdown microcopy remains superseded by approved Story 2.24 (persistent “Next track in N bars” was intentionally removed); no obsolete line restored. UI mix-marker prediction divergence remains the separately recorded visualization follow-up, outside this story's tasks.
- Completed desktop regressions and Android compilation; no on-device listening/parity run performed. Existing working tree contains Story 6.3/6.4 carry-over in shared files; baseline remains actual HEAD and no commits made.
- Review close-out: all six selected patches implemented; prompt/unavailable-pre-roll cases use render-complete single fades with actual/requested pattern provenance. Inherited tempo-history and within-chunk jog-coordinate limitations remain deferred; exact live-tempo/jog ceiling behavior is not claimed verified by these tests. MixPlan data is stored in SQL; actual session save still omits plan history as recorded in W5.

### File List
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlanner.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/BarPhaseMath.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/MixPlan.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/MixPlanRepository.kt`
- `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/MixPlans.sq`
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixCycleEngine.kt`
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlannerTest.kt`
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt`
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/mixplan/MixPlanSerializationTest.kt`
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/mixplan/MixPlanRepositoryTest.kt`
- `_bmad-output/implementation-artifacts/7-1-structure-aware-transition-scheduling-phrase-start-mix-out-point-exit.md`
- `_bmad-output/implementation-artifacts/sprint-status.yaml`
- `_bmad-output/implementation-artifacts/deferred-work.md`
- `_bmad-output/routines/logs/story-7-1-2026-10-24.md`
- `_bmad-output/routines/logs/story-7-1-review-2026-10-24.md`

## Change Log
- 2026-10-24: Resumed unfinished scheduling implementation; implemented precedence, prompt exit and persisted decision provenance, with controller/repository/serialization regressions; desktop suites and Android compiles passed; status -> review.
- 2026-10-24: Applied six review patches; focused regressions and full desktop/Android verification passed. Five inherited deferrals retained; status -> done.
