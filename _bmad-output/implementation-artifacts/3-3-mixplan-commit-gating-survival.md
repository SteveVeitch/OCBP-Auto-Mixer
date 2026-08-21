---
baseline_commit: 4755b425afa8d480ad989e58eb7364b71c5999b4
status: in-progress
---

# Story 3.3: MixPlan + commit gating + survival

Status: in-progress

<!-- Note: Validation is optional. Run validate-create-story for quality check before dev-story. -->

## Story

As a user,
I want the engine to commit to a next track with a recorded, replayable decision,
So that I can see why any pick happened and the set survives weak candidates (AD-6, AD-7).

> **Reframed 2026-08-17** (Sprint Change Proposal): defines what "commit" concretely means against
> Story 2.12's already-bounded `Deck.load()`, and names the exact repositories (Story 2.14) this
> story populates instead of a generic "MixPlan artifact."
>
> **Context source:** `spec-3-3-mixplan-commit-gating-survival.md` (loop-authored investigation at
> this baseline; intent-contract, I/O matrix, and design notes ported into Dev Notes below).

## Acceptance Criteria

**Given** a playing deck with `DeckState.bpm` and a stopped freed deck,
**When** `requestMixCycle` runs,
**Then** the best analyzed candidate is loaded onto the freed deck via `Deck.load` and a `MixPlan` recording pool → filter → score → choice → commit is persisted.
**And** given the best candidate lacks analysis, when the cycle reaches commit, then a loading state is surfaced, detection is kicked through the existing resolver lane, and the candidate commits only if analysis lands within the bounded wait — otherwise it is skipped, never committed unanalyzed (AD-8).
**And** given `Deck.load` sets `lastError`, when a candidate fails to load, then it is recorded attempted-but-failed in that cycle's `MixPlan` and the next-best candidate is tried without hanging.
**And** given no candidate fits strict tolerances, when softening runs, then BPM tolerance widens before key requirements relax, a least-bad analyzed candidate commits as `LEAST_BAD`, and the playing track is never chosen (AD-7).
**And** given every candidate is excluded, failing, or pending past waits, when the cycle ends, then `PoolStateRepository` carries `exhausted=true`, the exhausted state is surfaced, no commit occurs, and the recorded plan carries `exhausted=true`.

## Tasks / Subtasks

- [ ] Task 1: Ranked-candidate API with softening ladder in `HarmonicBpmPicker` (AC: survival + ordered fall-through)
  - [ ] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/HarmonicBpmPicker.kt` — test-first: add a ranked-candidate API implementing the softening ladder (S0 strict ±10% + Camelot → S1 BPM ±20% + Camelot → S2 BPM ±10% any key → S3 least-bad by BPM distance among analyzed candidates, emitting `LEAST_BAD`); preserve `pickNext` behavior and existing tests
- [ ] Task 2: Additive MixPlan fields (AC: attempted-but-failed recorded)
  - [ ] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/MixPlan.kt` + `MixPlanRepositoryTest.kt` — additive `attemptFailed`/`exhausted` fields with defaults + JSON round-trip including legacy rows
- [ ] Task 3: MixCycleEngine (ACs: gating, fall-through, survival, exhaustion)
  - [ ] `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixCycleEngine.kt` + `MixCycleEngineTest.kt` — NEW engine covering the full I/O matrix with fakes; analysis wait bound injectable; detection kicked through the existing resolver lane (`audioSourceFor(uri)`), never a private decode/sidecar path
- [ ] Task 4: MixerController integration (AC: integration holds true-state)
  - [ ] `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` + `MixerControllerTest.kt` — `sessionId = Uuid.random().toString()` per instance; `requestMixCycle(activeFilter, playingDeckId, freedDeckId)` launches the engine on the controller scope; success path mirrors `onTrackTap`'s dispatch sequence; loading/exhausted/refusal `DeckMessage`s; `markPlayed`; pool-state writes; `publishScheduleIfDue(freedDeck)` after commit
- [ ] Task 5: Composition-root wiring (composition proof on both targets)
  - [ ] `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt` + `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` — construct and inject the new collaborators (wiring-only)
- [ ] Task 6: Full regression per Verification, real parsed JUnit counts as evidence (checkbox discipline)

## Dev Notes

### Boundaries & constraints (from intent contract)

**Always:**
- Reference BPM comes only from the playing deck's `DeckState.bpm`; `musicalKey` only from `AnalysisRepository` — never added to `DeckState`/`MixerState`.
- Only fully analyzed candidates are ever committed; analysis-pending candidates score last-resort and are skipped at commit unless their analysis lands within the bounded wait.
- `decisionFrame` and `markPlayed` frames come from `AudioEnginePort.currentFrame()` (master clock, AD-20) — never wall-clock.
- The currently playing track is never a fallback; no-repeat exclusions always hold; every cycle records its plan via `MixPlanRepository.recordPlan()`.
- New `MixPlan` fields are additive with defaults (JSON-blob column — no `.sq` change); no `schemaVersion` (Story 3.7 owns versioning).
- Loading and pool-exhausted conditions surface through the existing deck `statusMessage` channel (`Command.DeckMessage`) in UX-DR25 tone.

**Block If:**
- An AC turns out to require an action only a human outside the repo can perform — finish everything agent-doable, commit, then set status `awaiting-operator` with an `operator_actions` list.
- Commit gating cannot be implemented without a SQL schema migration or without changing Story 3.1's recorded scoring semantics.
- The bounded wait cannot be made deterministically testable without wall-clock musical timing.

**Never:**
- No continuous auto-DJ loop or automatic cycle triggering (3.5); no transition scheduling, envelope, gain-ramp, or SoundTouch wiring (3.4); no skip/force commands (3.6 — `MatchType.OVERRIDE` stays unemitted); no serialization contract (3.7).
- No UI layout/component changes — messaging rides existing surfaces only.
- Do not touch `applyGainPassthrough`, SoundTouch classes, the 200 ms transport-sync loop, or the known-flaky `MixerControllerTest` polling-loop test (open action item).
- Half/double-time BPM confusion and `analysisVersion` checking stay deferred (deferred-work.md).

### I/O & edge-case matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| Happy commit | Analyzed harmonic candidate, freed deck stopped | Candidate loaded and playing on freed deck; plan recorded (HARMONIC or BPM_ONLY); `markPlayed` + `PoolStateRepository.upsert(exhausted=false)`; schedule republished for the freed deck | None |
| Pending lands in time | Best candidate unanalyzed, detection completes inside wait bound | Loading message on freed deck, then normal commit of that candidate | None |
| Pending times out | Detection exceeds wait bound | Candidate skipped (never committed unanalyzed); next ranked analyzed candidate commits | Skipped candidate visible in plan trail |
| Load failure | `deck.lastError` set after `load()` | Attempt flagged attempted-but-failed in the cycle plan; fall through to next-best | Playback unaffected, no hang |
| No good match | Nothing fits strict tolerances | Stepwise soften: widen BPM first, then relax key, then least-bad analyzed candidate as `LEAST_BAD` | Current track never fallback |
| Pool exhausted | All candidates excluded/failed/pending past waits | `markExhausted`; exhausted message surfaced; plan recorded with `exhausted=true`, no commit | Playing deck untouched |
| Freed deck busy | Freed deck not stopped | Cycle refuses up front; no state change | Refusal surfaced; nothing recorded as a commit |

### Code map

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/HarmonicBpmPicker.kt` — scoring + pool filtering; gains ranked output + softening ladder (`LEAST_BAD` emission); `purgeExpired` already inside
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/MixPlan.kt` — additive `CandidateRecord.attemptFailed` / `MixPlan.exhausted` fields
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/PoolStateRepository.kt` — `upsert`/`get`/`markExhausted` get first production callers; stale KDoc cleanup (deferred item)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/NoRepeatPoolRepository.kt` — `markPlayed` first production caller
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixCycleEngine.kt` — NEW: pick → gate → commit → fall-through engine
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — sessionId origin, one-shot `requestMixCycle` entry, command dispatch, `publishScheduleIfDue` hook
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/audio/Deck.kt` — `canLoad`/`load`/`lastError` contract (no changes expected)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` — message constants if needed
- `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt`, `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` — construct picker/repositories/engine (wiring-only)
- Tests: `HarmonicBpmPickerTest.kt`, `MixPlanRepositoryTest.kt`, NEW `MixCycleEngineTest.kt`, `MixerControllerTest.kt`

### Design notes

- The ladder yields one ORDERED candidate list (stage order preserved, best→worst) so commit walks it and stops at the first successful load.
- Bounded wait: `ANALYSIS_COMMIT_WAIT_MS` default 10_000 (injectable), polling `AnalysisRepository` every 250 ms with `delay()` — a deadline-driven bounded wait at a known moment (Story 3.2's documented AD-20 allowance), not a cadence.
- `sessionId` is process-scoped until Story 4.1 persists sessions; document that in the controller KDoc.
- Exhausted plans use `chosenTrackId = -1L` (documented sentinel) since `MixPlan` requires the field.
- The engine runs on `Dispatchers.Default` via the controller scope; `Deck.load`'s bounded blocking join is accepted there (`onTrackTap` precedent). Never the audio thread.
- AD-18: the engine sits beside `MixerController` (same level, may touch `Deck`); picker/scoring stay commonMain-pure.

### Verification

**Commands:**
- `:sharedCore:jvmTest` — expected: green except the known-flaky polling-loop test (if it fails, verify against clean HEAD via `git stash --include-untracked`; never fix it here)
- `:platformAudio:desktopTest`, `:platformAudio:testDebugUnitTest`, `:composeApp:desktopTest` — expected: green
- `:platformAudio:assembleDebug`, `:composeApp:assembleDebug`, `:composeApp:compileKotlinDesktop` — expected: BUILD SUCCESSFUL

**Manual checks:**
- Grep the diff: no `System.currentTimeMillis`/`nanoTime` in new code, no `OVERRIDE` emission, no `.sq` changes, no SoundTouch/gain-passthrough edits.

## Dev Agent Record

### Implementation Plan

### Debug Log

- 2026-08-21 (session 1, manual dev after bmad-loop retired): Read all Code Map sources in full
  (picker, MixPlan, repositories, Deck, MixerController, AudioEnginePort, Command, resolver,
  CamelotWheel, AudioSource + existing picker/repository tests). Wrote RED tests for Task 1's
  `rankCandidates` softening ladder (6 new tests appended to `HarmonicBpmPickerTest.kt`).
  First gradle run blocked on JAVA_HOME — resolved: use Android Studio's bundled JBR
  (`$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"` before `.\gradlew.bat`).
  RED run was interrupted by end of session; **next session: run the RED check, then implement
  GREEN** (`RankedCandidate`/`RankedPool` types + `rankCandidates` in `HarmonicBpmPicker.kt`,
  preserving `pickNext` untouched). Tasks 2-6 not started.

### Completion Notes

## File List

## Change Log
