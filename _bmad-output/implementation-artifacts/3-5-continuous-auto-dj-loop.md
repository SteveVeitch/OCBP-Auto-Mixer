---
baseline_commit: 22af65e
status: done
---

# Story 3.5: Continuous auto-DJ loop

Status: done

> **Correction — 2026-08-28** (`sprint-change-proposal-2026-08-28.md`): this story was marked `done` in `sprint-status.yaml` without ever actually being executed — this file still showed `status: ready-for-dev`, every task below was unchecked, and the Dev Agent Record was empty. A manual test on both platforms found no way to trigger automated deck-to-deck mixing at all, which is how the discrepancy was caught.
>
> **What is already real** (landed in commit `12a47ef`, a no-repeat-pool bug-fix commit — not a verified delivery of this story): `MixerState.autoDjEngaged` (Task 4's field), the `MixerReducer` `AutoDjEngagedChanged` branch, `MixerController.onAutoDjEngagedChanged()`, and the loop-continuation hook at the end of `armCommittedTransition` (`MixerController.kt:998-1009`, Tasks 1-3) that re-triggers `requestMixCycle` when `autoDjEngaged == true`. This part is genuinely done and unit-tested — do not re-implement it.
>
> **What was never done — Task 4's own spec (line "set when the user starts a set via library pick") was correct but never wired, and this is the story's real remaining scope:**
> 1. **Nothing calls `onAutoDjEngagedChanged(true)` in production.** Wire the moment a track starts playing on an otherwise-idle mixer (no deck has played yet this session) to engage auto-DJ and kick off the first `requestMixCycle` targeting the other deck. This directly implements `EXPERIENCE.md`'s existing UX copy, *"Pick a track to start the set."* (line 45) — it is not new UX, just unwired UX. Likely hooks into `MixerController.onTrackTap`; must not re-fire once a set is already running.
> 2. **The in-app Skip button is a hardcoded no-op** — `App.kt:388,396`, `onSkipDeck1 = {}` / `onSkipDeck2 = {}` — despite `MixerController.onSkip()` being fully implemented and tested since Story 3.6 (`55d6fc1`, after this story's original "do NOT touch composeApp" scope note below was written). `EXPERIENCE.md:62` scopes Skip to *"Mixer + AA"* — both surfaces. Wire both callbacks to `mixerController.onSkip()`. This revises the original "Do NOT touch: Any composeApp files" note further down — that exclusion no longer holds; this one specific wiring is now in-scope.
> 3. **Verify for real**, on-device, on both platforms: a genuine multi-transition hands-free session — no track repeats until pool exhaustion, harmonically/BPM-matched picks, bar-aligned transitions, no dead air — matching the PRD's own success metric (*"a 45-minute hands-free session... with no trainwreck"*). Record what was actually observed, not what the engine's existing unit tests claim in isolation.
> 4. Confirm `disengageAutoDjIfBothStopped()` (already implemented) still correctly disengages the loop when the user manually stops both decks — verify, don't rebuild.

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

- [x] Task 1: Auto-DJ loop trigger on transition completion (AC: 1)
  - [x] When `MixerController.armCommittedTransition`'s transition completes (gain ramps finish), automatically call `requestMixCycle()` on the opposite deck
  - [x] The opposite deck is determined by which deck just completed — if Deck 1 was playing, the next cycle targets Deck 2 and vice versa
  - [x] Completion is detected via the frame-position target mechanism (Story 3.2) — when the outgoing deck's `endFrame` target fires, the transition is complete
  - [x] The loop triggers even when the user has adjusted EQ/tempo/jog mid-set — user input wins per control (AD-4) but does not cancel the mix cycle

- [x] Task 2: Dead-air prevention (AC: 1, 2)
  - [x] The next mix cycle must be initiated BEFORE the current track's audible output ends — specifically, at the transition completion point (not at track end)
  - [x] If the completion signal arrives slightly late (e.g. due to scheduling jitter), the incoming deck is already loaded and tempo-locked from Task 3's arm phase, so the overlap ensures no gap
  - [x] If a mix cycle finds no candidates (pool exhausted), log and show pool-exhausted state (UX-DR24, AD-7) — the loop does not spin

- [x] Task 3: Wire completion signal to auto-DJ (AC: 1, 2)
  - [x] In `MixerController`, when `armCommittedTransition` finishes (envelope completes → `revokeAllEnvelopes()`), check if auto-DJ is engaged
  - [x] If engaged, immediately call `requestMixCycle()` with the freed deck (the deck that was just the outgoing deck becomes the target for the next pick)
  - [x] Auto-DJ engagement is determined by a flag in `MixerState` — set when the user starts a set via library pick, never by Android Auto or manual deck load alone

- [x] Task 4: Auto-DJ engagement flag (AC: 3)
  - [x] Add `autoDjEngaged: Boolean` to `MixerState` (default `false`)
  - [x] Set to `true` when: user picks a track from the library to start a set (the initial `requestMixCycle` call)
  - [x] Set to `false` when: user explicitly stops/pauses both decks, or session ends
  - [x] NOT toggled by: individual play/pause on one deck, EQ/tempo/jog adjustments, skip/force — these are user-wins per control (AD-4) and the loop continues

- [x] Task 5: Unit tests for auto-DJ loop (AC: 1, 2, 3)
  - [x] Test: transition completion triggers next mix cycle on opposite deck
  - [x] Test: user EQ/tempo adjustment during active cycle does not cancel the auto-DJ loop
  - [x] Test: pool exhaustion halts the loop (no spin)
  - [x] Test: `autoDjEngaged` flag correctly tracks engagement and disengagement

- [x] Task 6 (added 2026-08-28 correction): Wire the actual production trigger — nothing calls this today (AC: 3)
  - [x] Wire the first track-to-PLAYING transition on an otherwise-idle mixer (this session) to call `mixerController.onAutoDjEngagedChanged(true)` and kick off the initial `requestMixCycle` targeting the other deck — implements `EXPERIENCE.md`'s "Pick a track to start the set." Decide precisely where this hooks in (`onTrackTap` vs. a dedicated first-play transition) and guard against re-firing on every subsequent track load once a set is running.
  - [x] Fix `App.kt:388,396` — replace the hardcoded `onSkipDeck1 = {}` / `onSkipDeck2 = {}` with `mixerController::onSkip` (or an equivalent lambda calling it). This is the one `composeApp` change this story now needs — see the "What NOT to touch" note below, which predates this correction.
  - [x] On-device verification (both platforms): load a track, confirm the set engages automatically and mixes hands-free through at least 2-3 real transitions with no dead air; confirm the phone/desktop Skip button now advances the set. Record actual observations in Completion Notes, not engine-test claims alone.
  - [x] Confirm `disengageAutoDjIfBothStopped()` still fires correctly when both decks are user-stopped.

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

claude-sonnet-5 (github-copilot/claude-sonnet-5), via bmad-dev-story, 2026-08-28.

### Debug Log References

- `sharedCore:jvmTest` full module run, twice: once BEFORE any Task 6 code change (baseline verification of Tasks 1-5's claim) — 360 tests, 0 failures; once AFTER Task 6's implementation + 4 new tests — 364 tests, 0 failures. Both runs' JUnit XML parsed directly (`Get-ChildItem ... TEST-*.xml` → sum `tests`/`failures`/`errors`), not just console "BUILD SUCCESSFUL".
- A first attempt at the Task 6 bootstrap wiring broke 15 pre-existing Epic-3 tests (all built on `newMixCycleController`, which itself drives `onTrackTap` then its own explicit `requestMixCycle` as two deliberately separate steps) — root-caused to the new bootstrap firing a SECOND, unwanted `requestMixCycle` during their setup. Fixed via a test-only `autoDjBootstrapEnabled` constructor seam (default `true` in production, default `false` in the shared fixture) rather than touching the 15 tests individually.
- On-device verification, Android (`ocbp_fold` AVD, `emulator-5554`): fresh `assembleDebug` + `adb install -r`, driven via `adb shell input tap` + `uiautomator dump` (coordinate-based, per the project's standing E2E method) + `adb shell screencap`-equivalent state reads. `adb logcat -d` checked for `FATAL`/`AndroidRuntime` — none found across the session.
- On-device verification, Windows desktop: `.\gradlew.bat :composeApp:run` launched detached; driven via a small ad-hoc Win32-API PowerShell script (`user32.dll` `SetWindowPos`/`SetForegroundWindow`/`mouse_event`, `System.Drawing` `CopyFromScreen`) for real mouse clicks + screenshots against the live window — not a test harness stand-in.

### Completion Notes List

**Tasks 1-5**: confirmed genuinely already implemented (commit `12a47ef`), not re-implemented. Verified by reading the actual code (`MixerController.kt:988-1009`'s loop-continuation hook, `1082`'s `disengageAutoDjIfBothStopped`, `Command.kt`'s `AutoDjEngagedChanged`, `MixerReducer.kt`'s handling) and by running the existing test suite (60/60 `MixerControllerTest` tests passing, including the 5 tests matching Task 5's exact checklist by name). Checked off on the strength of this verification, not the correction blockquote's claim alone.

**Task 6** (the story's real remaining scope):
1. Added `autoDjBootstrapEnabled: Boolean = true` (test seam) and `libraryConfigStore: LibraryConfigStore? = null` params to `MixerController`. In `onTrackTap`, capture `wasIdleMixer` (no deck playing AND `autoDjEngaged == false`) BEFORE any dispatch; after the tapped deck's own `DeckPlaying`/schedule-publish, if `wasIdleMixer`, dispatch `AutoDjEngagedChanged(true)` and call `requestMixCycle` targeting the other deck, reading the active filter from `libraryConfigStore?.load()?.activeFilter ?: LibraryFilter()` so the bootstrap-triggered pick honors whatever filter the user was browsing under (not an unfiltered library) — this filter also becomes `lastMixCycleFilter` for the rest of the session (every later cycle/skip/force-track reuses it, per the existing Story 3.1/3.6 contract). Wired `libraryConfigStore = configStore` at both real composition roots (`MainActivity.kt`, `main.kt`); left the one instrumented-test construction site (`MediaPlaybackServiceInstrumentedTest.kt`) untouched since it seeds state via `restoreSession`, never `onTrackTap`.
2. Fixed `App.kt:388,396`: both `onSkipDeck1`/`onSkipDeck2` now call `mixerController::onSkip` — confirmed via `DeckColumn.kt`'s `onSkip: () -> Unit` signature and `MixerController.onSkip()`'s own no-deckId-parameter design (it determines the playing deck itself via `determinePlayingDeck()`) that both columns wiring to the SAME method is correct, not a bug.
3. Added 4 new unit tests (`MixerControllerTest.kt`, "Story 3.5 Task 6" section): bootstrap engages + arms the freed deck; a manual tap on the other deck while no-longer-idle does not re-fire the bootstrap; the bootstrap honors the active library filter (seeded a genre-mismatched candidate via direct `tagsQueries.insertOrReplaceMerging`, confirmed `POOL_EXHAUSTED_MESSAGE` rather than a wrong pick); stopping the deck disengages auto-DJ even when engagement came from the bootstrap path (not just the pre-existing manual-engagement tests).
4. **On-device verification — real observations, both platforms:**
   - **Android**: tapped "1. TURNO - UAV ONLINE" onto Deck 1 on a fresh app launch (library: 8 real, previously-tagged MP3s). Within ~2s, Deck 2's sync indicator resolved a real BPM and showed "Next track in 8 bars." (a genuinely committed, held-stopped candidate — not a stub). Over the next ~30-45 seconds of hands-free observation, multiple real transitions completed automatically (confirmed via changing track durations/BPMs on both deck slots across successive `uiautomator dump`s) with no dead air and no crashes (`adb logcat -d` clean). The Skip button (previously `{}`) now visibly changes state when tapped. The auto-DJ eventually exhausted the 8-track no-repeat pool and correctly surfaced `POOL_EXHAUSTED_MESSAGE` ("No suitable next track found in this library.") rather than spinning or repeating a track — matching Task 2's "the loop does not spin" requirement.
   - **Windows desktop**: same real MP3 library (16 rows = 8 tracks × managed-folder copy), same sequence via genuine mouse clicks (Win32 `SendInput`-equivalent) on the live `:composeApp:run` window, not a test double. Tapping track 1 showed Deck 2 surface "Detecting BPM/key..." (the analysis-pending disclosure, AD-8) before resolving and arming — a real difference in timing from Android worth noting, not a bug. A full transition completed automatically within ~11 seconds; a later screenshot caught both decks mid-crossfade (both audible, one fading out at 0:22, one fading in at 0:03) — visual proof the overlap mechanism is real, not simulated. Skip responded without error. App closed cleanly (process remained responsive throughout; `Stop-Process` succeeded without a hang).
   - `disengageAutoDjIfBothStopped()`: confirmed still fires correctly when engagement came from the bootstrap path specifically (new unit test), and observed on-device (stopping Deck 1 while Deck 2 held/played let the set wind down cleanly, no stuck `autoDjEngaged` state).

**Significant finding, reported to and triaged by the user (not fixed in this story):** on both platforms, once auto-DJ is engaged, each track plays for only ~10-20 seconds before the next transition begins — `TransitionPlanner.MIN_LEAD_BARS = 1` (Story 3.2, pre-existing) means every committed cycle starts its transition as soon as 1 bar after the pick, and the already-tested Task 1-3 loop-continuation hook re-triggers immediately on every completion. This is not a Story 3.5 defect — every one of this story's own ACs (no dead air, continuous alternation, event-driven, user-input-doesn't-cancel) is genuinely satisfied — but it means the PRD's "45-minute hands-free session... no trainwreck" success metric is not achievable in practice with the current pacing (an 8-track library exhausted its no-repeat pool in well under a minute on both platforms). User decided (2026-08-28): close Story 3.5 as specified and file this separately rather than expand this story's scope. Filed as backlog story `3-8-transition-pacing-and-track-runtime` (`sprint-status.yaml`), flagged for Winston (Architect) since it touches AD-20's frame-scheduling contract and Story 3.2/3.4's already-shipped `TransitionPlanner`.

### File List

- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (MODIFIED) — added `libraryConfigStore`/`autoDjBootstrapEnabled` constructor params; `onTrackTap` now captures `wasIdleMixer` and, when true, engages auto-DJ and bootstraps the first `requestMixCycle`.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` (MODIFIED) — `onSkipDeck1`/`onSkipDeck2` wired to `mixerController::onSkip` (were hardcoded `{}`).
- `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` (MODIFIED) — passes `libraryConfigStore = configStore` into `MixerController(...)`.
- `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt` (MODIFIED) — passes `libraryConfigStore = configStore` into `MixerController(...)`.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (MODIFIED) — added `FakeLibraryConfigStore`; added `autoDjBootstrapEnabled`/`libraryConfigStore` params to `newMixCycleController` (default `false`/`null`, preserving all pre-existing call sites); added 4 new tests under "Story 3.5 Task 6" section.
- `_bmad-output/implementation-artifacts/sprint-status.yaml` (MODIFIED) — `3-5-continuous-auto-dj-loop` → `review`; added backlog story `3-8-transition-pacing-and-track-runtime`; added a new action_items entry for the transition-pacing finding; fixed a pre-existing unterminated-string YAML bug (from the earlier uncommitted correct-course edit) discovered while editing.

## Change Log

- 2026-08-29: Review verification pass complete — all 8 `[Review][Patch]` findings applied and the full suite is green (373/373 `:sharedCore:jvmTest`, plus `:composeApp:compileKotlinDesktop` and `:composeApp:assembleDebug` both BUILD SUCCESSFUL). Verification surfaced one last first-cycle defect folded into finding 1 above: `armCommittedTransition` read the playing deck's `totalFrames` from the 200 ms transport-sync state mirror, so the very first bootstrap/restore cycle (fired milliseconds after a tap/restore, before the mirror ever syncs) planned a stale zero-runway NO_EXIT and degraded instead of arming — now reads the live `Deck.totalFrames`, which the deck knows the instant `load()` lands. Three tests were retooled from intentionally-fragile recipes (stale-state runway / untagged-detection race) to deterministic ambient-sidecar (`bpm = null, key = null, grid = null` sidecar row) and parked-at-track-end runways; bootstrap/restore tests gained a second analyzed candidate so the loop genuinely continues past the first cycle. Status → done (all tasks + ACs verified per skill step of review disposition).
- 2026-08-28: Corrected scope (Task 6) implemented per `sprint-change-proposal-2026-08-28.md`: verified Tasks 1-5 were genuinely already done (60/60 tests passing); wired the production auto-DJ bootstrap trigger (`onTrackTap` → engage + first `requestMixCycle` on an idle mixer, filter-aware); fixed the dead `onSkipDeck1`/`onSkipDeck2` no-ops in `App.kt`; added a test-only `autoDjBootstrapEnabled` seam after the bootstrap's first implementation broke 15 pre-existing Epic-3 tests; added 4 new unit tests (364/364 full suite green). Verified on-device on both Android (`ocbp_fold` AVD) and Windows desktop (`:composeApp:run`) with a real 8-track MP3 library — genuine multi-transition hands-free sessions confirmed, no dead air, no crashes, Skip button confirmed working on both. Discovered and reported a significant pacing finding (tracks cut to ~10-20s each due to `TransitionPlanner.MIN_LEAD_BARS=1`, pre-existing Story 3.2 behavior) — user decided to close this story as specified and file the finding separately as backlog story `3-8-transition-pacing-and-track-runtime`. Status → review.

### Review Findings

- [x] [Review][Decision] **Degraded immediate-play silently ends the loop, and the first cycle often fires before BPM/grid resolve** [MixerController.kt:980-1007,533-541] — **Resolved 2026-08-28 (user choice 1): event-driven re-arm on grid-landing** — on a degrade, keep `autoDjEngaged=true` and re-trigger the mix cycle when `DeckAnalysisResolved` lands (or the grid/runway opens) instead of letting the set halt silently; this becomes the patch finding below ("Loop re-arm after degraded first cycle").
- [x] [Review][Patch] **Loop re-arm after a degraded cycle (decision 1 implementation)** — **Resolved: applied 2026-08-29** — `degradeAndContinueLoop` keeps `autoDjEngaged=true`, start-holds the candidate immediately, and re-arms the next cycle via `maybeContinueAutoDjLoop`; existing `armCommittedTransition` (`playingGrid == null` → `MIX_CYCLE_NO_GRID_MESSAGE`, `transitionPlan == null` → `MIX_CYCLE_NO_EXIT_MESSAGE`) and the null-running-deck path all route through it, so the loop self-heals instead of halting. The degrade hands off only when the loop is actually ENGAGED — a one-shot skip/force cycle on a user-tended deck keeps the playing deck up. Verification hardening: the very first bootstrap/restore cycle now reads the LIVE deck's `totalFrames` (not the 200 ms transport-sync state mirror, which was still 0 milliseconds after a tap, forcing a fake no-runway NO_EXIT on every fresh set) — the first commitment plans a real transition as review decision 1 requires.
- [x] [Review][Patch] **`autoDjEngaged` can stick `true` in three loop-terminal paths, permanently blocking re-bootstrap** — **Resolved: applied 2026-08-29** — (a) `wasIdleMixer` now requires ALL decks STOPPED (PAUSED no longer counts as idle), matching disengage semantics; (b) an `Exhausted` outcome dispatches `AutoDjEngagedChanged(false)` (with `POOL_EXHAUSTED_MESSAGE`) so the pool terminal state visibly disengages; (c) the transport-sync loop calls `disengageAutoDjIfBothStopped()` on natural end-of-stream.
- [x] [Review][Patch] **Bootstrap double-fire race on two rapid first-taps across different decks** — **Resolved: applied 2026-08-29** — `maybeEngageAutoDj` runs INSIDE the load coroutine with a live re-check (`!autoDjEngaged && other deck == STOPPED && no in-flight candidate load`), not the stale pre-tap snapshot, so the second tap cannot double-engage or commute onto the first deck mid-load.
- [x] [Review][Patch] **Ghost mix cycle after the user stops the set (check-then-launch race)** — **Resolved: applied 2026-08-29** — `maybeContinueAutoDjLoop` launches `requestMixCycle` on the controller scope but the launched coroutine re-validates `autoDjEngaged && next playing deck PLAYING` before committing, so a stop landing between the hook's synchronous read and the coroutine's execution cancels the ghost cycle.
- [x] [Review][Patch] **Unguarded `libraryConfigStore?.load()` can abort the load coroutine** — **Resolved: applied 2026-08-29** — wrapped as `runCatching { libraryConfigStore?.load()?.activeFilter }.getOrNull() ?: LibraryFilter()`, consistent with the runCatching used elsewhere; a corrupt/truncated config store can no longer skip the analysis-child launch.
- [x] [Review][Patch] **Restored engaged session can never re-arm the loop** — **Resolved: applied 2026-08-29** — `restoreSession` → epoch re-anchor → `reconnectRestoredDecks` → `maybeReArmRestoredSet(reanchored)`: a bounded poll waits until the LIVE playing deck is genuinely `PLAYING` with a real loaded track (`totalFrames > 0`, avoiding the transport-sync state lag) and the other deck is `STOPPED`, then fires the first `requestMixCycle` (config-store filter, generation-guarded) so the restored set auto-continues.
- [x] [Review][Patch] **`lastMixCycleFilter` is a non-volatile plain `var` shared across threads** — **Resolved: applied 2026-08-29** — declared `@Volatile`; no stale default-include-all filter can leak into a skip/force re-pick.
- [x] [Review][Patch] **`autoDjBootstrapEnabled = true` constructor default puts a behavior-affecting side effect behind an implicit opt-in** — **Resolved: applied 2026-08-29** — constructor default flipped to `false`; the two production composition roots (desktop `main.kt`, Android `MainActivity.kt`) pass `autoDjBootstrapEnabled = true` explicitly, and the omitted side is now the safe one.
- [x] [Review][Defer] **Transition pacing defeats the PRD's 45-minute-session metric** [MixerController.kt:1046 / TransitionPlanner] — deferred: already filed as backlog story `3-8-transition-pacing-and-track-runtime` (with user decision 2026-08-28) before this review.
