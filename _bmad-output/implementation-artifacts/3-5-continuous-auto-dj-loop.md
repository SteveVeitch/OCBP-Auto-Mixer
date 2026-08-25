---
baseline_commit: 22af65e
status: ready-for-dev
---

# Story 3.5: Continuous auto-DJ loop

Status: ready-for-dev

## Story

As a user,
I want the auto-DJ to keep alternating decks without dead air,
So that the set runs indefinitely with no manual nudging (FR-4.1).

## Acceptance Criteria

**Given** the auto-DJ engaged,
**When** a transition completes,
**Then** the control thread immediately begins the next mix cycle — pick → schedule → transition — on the opposite deck, with no dead air between tracks (FR-4.1, AD-2).
**And** all timing is frame-position driven by the master clock; the control thread is event-driven, never polling on a cadence (AD-20).
**And** the loop keeps running across user adjustments (EQ/tempo/jog) since user input wins per control without cancelling the cycle (AD-4).

## Tasks / Subtasks

- [ ] Task 1: Auto-DJ loop trigger on transition completion (AC: 1)
  - [ ] When `MixerController.armCommittedTransition`'s transition completes (gain ramps finish), automatically call `requestMixCycle()` on the opposite deck
  - [ ] The opposite deck is determined by which deck just completed — if Deck 1 was playing, the next cycle targets Deck 2 and vice versa
  - [ ] Completion is detected via the frame-position target mechanism (Story 3.2) — when the outgoing deck's `endFrame` target fires, the transition is complete
  - [ ] The loop triggers even when the user has adjusted EQ/tempo/jog mid-set — user input wins per control (AD-4) but does not cancel the mix cycle

- [ ] Task 2: Dead-air prevention (AC: 1, 2)
  - [ ] The next mix cycle must be initiated BEFORE the current track's audible output ends — specifically, at the transition completion point (not at track end)
  - [ ] If the completion signal arrives slightly late (e.g. due to scheduling jitter), the incoming deck is already loaded and tempo-locked from Task 3's arm phase, so the overlap ensures no gap
  - [ ] If a mix cycle finds no candidates (pool exhausted), log and show pool-exhausted state (UX-DR24, AD-7) — the loop does not spin

- [ ] Task 3: Wire completion signal to auto-DJ (AC: 1, 2)
  - [ ] In `MixerController`, when `armCommittedTransition` finishes (envelope completes → `revokeAllEnvelopes()`), check if auto-DJ is engaged
  - [ ] If engaged, immediately call `requestMixCycle()` with the freed deck (the deck that was just the outgoing deck becomes the target for the next pick)
  - [ ] Auto-DJ engagement is determined by a flag in `MixerState` — set when the user starts a set via library pick, never by Android Auto or manual deck load alone

- [ ] Task 4: Auto-DJ engagement flag (AC: 3)
  - [ ] Add `autoDjEngaged: Boolean` to `MixerState` (default `false`)
  - [ ] Set to `true` when: user picks a track from the library to start a set (the initial `requestMixCycle` call)
  - [ ] Set to `false` when: user explicitly stops/pauses both decks, or session ends
  - [ ] NOT toggled by: individual play/pause on one deck, EQ/tempo/jog adjustments, skip/force — these are user-wins per control (AD-4) and the loop continues

- [ ] Task 5: Unit tests for auto-DJ loop (AC: 1, 2, 3)
  - [ ] Test: transition completion triggers next mix cycle on opposite deck
  - [ ] Test: user EQ/tempo adjustment during active cycle does not cancel the auto-DJ loop
  - [ ] Test: pool exhaustion halts the loop (no spin)
  - [ ] Test: `autoDjEngaged` flag correctly tracks engagement and disengagement

## Dev Notes

### Scope boundaries — read before writing any code

This story wires the AUTO-DJ LOOP — the glue that makes the set continuous. It depends on all of Stories 3.1–3.4 being complete:

- **Story 3.1** (picker): provides `requestMixCycle()` — picks the next track
- **Story 3.2** (scheduling): provides frame-position targets — the timing backbone
- **Story 3.3** (commit gating): provides `armCommittedTransition()` — loads and arms the transition
- **Story 3.4** (envelopes): provides the volume ramps and completion signal

This story does NOT:
- Re-implement any of those pieces
- Add new UI controls (no new buttons/screens)
- Change the audio path (no new render-graph nodes)
- Handle override support (Story 3.6's scope)

### Architecture decisions

- **AD-2**: Hybrid engine — control thread drives the loop; the render thread reads committed state. The loop runs on the control thread's coroutine scope, never inside the audio callback.
- **AD-4**: User input wins per control — EQ/tempo/jog adjustments dispatch commands that the reducer applies. The auto-DJ loop continues because it runs on a separate coroutine, not because it ignores user input.
- **AD-20**: Master frame clock owns all timing — the completion signal is frame-position driven, never wall-clock.
- **AD-7**: Survival mode — when no good match exists, soften stepwise; the current track is never the fallback.

### Completion signal mechanism

The transition completion is detected when the outgoing deck's `endFrame` target fires in the frame-position target evaluation (Story 3.2). At that point:

1. `armCommittedTransition`'s finally block runs (`revokeAllEnvelopes()` if generation matches)
2. The outgoing deck's gain ramps are revoked (identity gain)
3. The incoming deck is now the "playing" deck
4. The outgoing deck is now "free" and becomes the target for the next pick

The auto-DJ hook goes AFTER the finally block — check `autoDjEngaged`, if true, call `requestMixCycle(freedDeckId)`.

### What NOT to touch

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerState.kt` — add `autoDjEngaged` field only
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — add loop trigger in `armCommittedTransition` completion path
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` — add `AutoDjEngagedChanged` command if needed

Do NOT touch:
- Any `platformAudio` files — this story is pure control-thread logic
- Any `composeApp` files — no UI changes
- Any deck/transport logic beyond the engagement flag

### Existing code patterns

Follow Story 3.4's established patterns for `MixerController`:
- Commands flow through `store.dispatch(Command(...))` → `MixerReducer` → `MixerState`
- Control-thread operations use `scope.launch { ... }` (coroutine scope from `MixerController`)
- Mix cycles are dispatched via `requestMixCycle()` → `mixCycleJob = scope.launch { ... }`
- The `interruptArmedTransition()` function (Story 3.4 review patch) cancels the current mix cycle — the auto-DJ loop must NOT call this on user adjustments

### Testing approach

- Unit tests in `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt`
- Follow existing patterns: mock `AudioEnginePort`, inject test `LibraryRepository`, `AnalysisRepository`, `NoRepeatPoolRepository`
- The auto-DJ loop test needs a mock that signals completion — either a fake audio engine or direct frame-advancement injection
- Test file already has infrastructure for mix-cycle testing (Stories 3.1–3.4 added it)

### References

- [Source: _bmad-output/planning-artifacts/epics.md#Story 3.5]
- [Source: _bmad-output/planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md — AD-2, AD-4, AD-7, AD-20]
- [Source: sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt — armCommittedTransition, requestMixCycle]
- [Source: sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixCycleEngine.kt — MixCycleJob completion]

## Dev Agent Record

### Agent Model Used

### Debug Log References

### Completion Notes List

### File List
