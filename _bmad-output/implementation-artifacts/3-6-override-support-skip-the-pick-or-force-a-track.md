---
baseline_commit: 12a47ef
status: done
---

# Story 3.6: Override support — skip the pick or force a track

Status: done

## Story

As a user,
I want to take control when I disagree with the engine,
So that I can skip its choice or force a specific track to play now (FR-3.6).

## Acceptance Criteria

- **Given** a committed or scheduled next track,
- **When** I press skip,
- **Then** the engine discards the pick and re-picks at the next bar boundary (FR-3.6).
- **And** when skip lands mid-transition, the envelope is aborted and the re-pick happens at the next bar boundary (AD-17).
- **And** when I force a specific track, that track plays now regardless of the picker's score, and it is recorded as an override in the MixPlan (FR-3.6, AD-6).
- **And** the forced/skipped track updates the no-repeat pool so the same track is not immediately re-picked (AD-6).

## Tasks / Subtasks

- [x] **Task 1:** `MixCycleEngine.runCycle` force-track early-exit path (AC: 3)
  - [x] Add `forceTrackId: Long? = null` parameter to `MixCycleEngine.runCycle()`
  - [x] Add `libraryRepository: LibraryRepository` constructor parameter to `MixCycleEngine`
  - [x] When `forceTrackId != null`: resolve track via `libraryRepository.getById()`, bypass picker, load onto freed deck, commit, record `MixPlan` with `MatchType.OVERRIDE`
  - [x] Mark forced track as played in no-repeat pool
  - [x] Handle nonexistent track → `MixCycleOutcome.Refused`
  - [x] Handle undecodable track → `MixCycleOutcome.Refused`

- [x] **Task 2:** `MixerController.onSkip()` (AC: 1, 2)
  - [x] Add `onSkip()` method to `MixerController`
  - [x] Calls `interruptArmedTransition()` to abort any in-flight envelope
  - [x] Determines playing deck via `determinePlayingDeck()` helper
  - [x] Stops the freed deck (clears discarded candidate)
  - [x] Calls `requestMixCycle()` on the freed deck

- [x] **Task 3:** `MixerController.onForceTrack()` (AC: 3)
  - [x] Add `onForceTrack(deckId, forceTrackId)` method to `MixerController`
  - [x] Calls `interruptArmedTransition()` then `completeStopDeckCore(deckId)`
  - [x] When other deck is playing: calls `requestMixCycle(forceTrackId=...)`
  - [x] When no playing deck: falls back to `onTrackTap()` for immediate load

- [x] **Task 4:** Supporting infrastructure (AC: 4)
  - [x] Add `DeckId.other()` extension function in `DeckId.kt`
  - [x] Add `Tracks.selectById` SQL query in `Tracks.sq`
  - [x] Add `LibraryRepository.getById(id)` method
  - [x] Add `SelectById.toLibraryTrack()` mapping in `LibraryRepository`

- [x] **Task 5:** Unit tests (AC: 1–4)
  - [x] Test: `forceTrackId` bypasses picker, commits with `MatchType.OVERRIDE`
  - [x] Test: nonexistent force-track returns `Refused`
  - [x] Test: undecodable force-track returns `Refused`
  - [x] Test: force-track records plan correctly
  - [x] Test: `onSkip()` interrupts armed transition and re-picks
  - [x] Test: `onSkip()` with no playing deck is a no-op
  - [x] Test: `onForceTrack()` loads forced track when other deck is playing
  - [x] Test: `onForceTrack()` falls back to `onTrackTap` when no playing deck
  - [x] Test: `onForceTrack()` interrupts armed transition before loading

## Dev Notes

### Implementation summary

The implementation touched 8 files with 381 insertions:

**Production code:**
- `MixCycleEngine.kt` — `forceTrackId` param, `libraryRepository` constructor param, force-track early-exit path with `MatchType.OVERRIDE` plan recording
- `MixerController.kt` — `forceTrackId` param on `requestMixCycle()`, `onSkip()`, `onForceTrack()`, `determinePlayingDeck()` helper, `LibraryRepository` import
- `DeckId.kt` — `other()` extension function
- `LibraryRepository.kt` — `getById()` method, `SelectById.toLibraryTrack()` mapping
- `Tracks.sq` — `selectById` SQL query

**Test code:**
- `MixCycleEngineTest.kt` — 4 force-track tests
- `MixerControllerTest.kt` — 3 onSkip/onForceTrack tests

### What NOT to touch

- `platformAudio` files — this story is pure control-thread logic
- `composeApp` files — no UI changes for skip/force controls (those are future stories)
- The auto-DJ loop (Story 3.5) — it continues working unchanged; skip/force are orthogonal entry points

### References

- Source: `_bmad-output/planning-artifacts/epics.md#Story 3.6`
- Source: `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixCycleEngine.kt` — force-track path
- Source: `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — onSkip, onForceTrack

## Dev Agent Record

### Agent Model Used

### Debug Log References

### Completion Notes List

- Implemented and pushed as commit `55d6fc1` (2026-08-26)
- 317 tests pass, no regressions
- Story file retroactively created — implementation was done inline after Story 3.5

### File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/DeckId.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/LibraryRepository.kt`
- `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Tracks.sq`
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixCycleEngine.kt`
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixCycleEngineTest.kt`
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt`
- `_bmad-output/implementation-artifacts/sprint-status.yaml`
