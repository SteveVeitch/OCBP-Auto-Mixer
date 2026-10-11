---
key: 5-10
title: "Auto-mix toggle button (top toolbar, rearm-on-enable)"
epic: 5
status: review
baseline_commit: a740448ee2b6653e9228bd9f78d8acbc4af290c9
---

# Story 5.10: Auto-mix toggle button (top toolbar, rearm-on-enable)

As a user,
I want a clearly visible button in the top toolbar that lets me enable and disable auto-mix mode,
So that I can switch between fully hands-free DJ automation and manual control at any time without losing my place in the mix.

## Context

`MixerState.autoDjEngaged` already exists and is the single source of truth for whether the auto-DJ loop is running (Story 3.5, FR-4.1). The engine's `MixCycleEngine` / `MixerController` gates every mix-cycle action on this flag; `Command.AutoDjEngagedChanged` is the reducer path for toggling it; `MixerController.onAutoDjEngagedChanged()` is the public API. What is absent today is a **user-facing button** that explicitly toggles the flag at will, independent of track selection or transport controls.

When the user *disables* auto-mix from the toolbar button, the playing deck continues uninterrupted — only the pick/schedule/arm loop stops. When the user *enables* it again (while a track is already playing), the controller must re-arm the loop seamlessly from the current mix position, exactly as if the set had been started fresh.

### Re-arm behaviour (the "seamless" requirement)

`maybeEngageAutoDj` is the existing bootstrap entry point — but it runs as part of track-load analysis resolution and always checks `wasIdleMixer` (a pre-tap snapshot). That path is not suitable here; a direct re-arm from a running deck is needed.

The correct re-arm path mirrors `maybeReArmRestoredSet` (Story 4.1) and `maybeContinueAutoDjLoop` (Story 3.5): dispatch `AutoDjEngagedChanged(true)`, then immediately call `requestMixCycle(playingDeckId, freedDeckId)` — the same two-step used by every other re-arm point in the controller. No grace delay applies (that delay is "first human tap on an idle mixer" only — loop-continuation and session-restore both skip it already).

## Acceptance Criteria

### AC-1 — The toolbar button appears in the top row of the unfolded view

**Given** the unfolded mixer view,
**When** it is displayed,
**Then** an "AUTO MIX" toggle button is present in the top toolbar row, to the right of the existing Reset Decks button and MasterVolumeKnob, and to the left of the Scan Library area.

- The button is ≥ 48 dp tall (UX-DR touch floor).
- When `autoDjEngaged == true`, the button displays the label "AUTO MIX" with `AccentActive` fill (matching the sync-indicator's "locked" colour — it's the automation-active colour in the token system, UX-DR17/UX-DR13).
- When `autoDjEngaged == false`, the button displays the label "AUTO MIX" with `SurfaceRaised` fill and `InkPrimary` label — the same idle state used by every other chip in the toolbar.
- The folded view does **not** render this button (UX-DR20 folded-content list excludes toolbar controls).

### AC-2 — Disabling auto-mix stops future mix cycles without interrupting the playing deck

**Given** auto-mix is engaged and a track is playing (possibly mid-transition),
**When** I press the AUTO MIX button to disable it,
**Then** `autoDjEngaged` becomes `false` immediately.
**And** the currently playing deck continues playing uninterrupted.
**And** any armed transition that is **not yet windowed** (not yet in the active gain-ramp phase — `candidateWindowed == false` in engine terminology) is interrupted: the held deck is released, its envelope is revoked, and the freed deck is stopped — same as `interruptArmedTransition()`.
**And** any transition that **is already windowed** (mid-fade, `candidateWindowed == true`) is **allowed to complete** — the engine does not abort a blend already audible to the user.
**And** no new mix cycle is started after the current one finishes.

> **Design note — mid-transition interrupt policy**: When the user disables auto-mix while a transition is windowed (actively fading), aborting the blend mid-fade would produce an audible cut. The correct behaviour is to let the already-committed fade complete, then stop the loop. This mirrors the existing "skip mid-window" policy (AD-17: "envelope aborts only at the next bar boundary"; the non-windowed case is different because the blend has not yet started). The controller already distinguishes windowed vs non-windowed in `requestMixCycle`'s own guard; the disable handler uses the same check.

### AC-3 — Enabling auto-mix re-arms the loop seamlessly from the current position

**Given** auto-mix is disengaged and exactly one deck is currently playing a track,
**When** I press the AUTO MIX button to enable it,
**Then** `autoDjEngaged` becomes `true` immediately.
**And** `requestMixCycle` is called at once (no grace delay) with the playing deck as `playingDeckId` and the stopped deck as `freedDeckId`.
**And** the mix cycle picks, preloads, and arms the next track using the same filter that was last used by the engine (or a fresh default filter if none was active).
**And** playback of the currently playing deck continues without interruption, gap, or audible artefact.

**Given** auto-mix is disengaged and both decks are stopped (no active playback),
**When** I press the AUTO MIX button to enable it,
**Then** `autoDjEngaged` becomes `true` and no `requestMixCycle` is fired — the user must manually load a track to start a set (matching the existing "auto-DJ bootstraps only after a human track-tap" invariant).

### AC-4 — TalkBack / accessibility

**Given** the AUTO MIX toggle button,
**When** TalkBack is active,
**Then** the button's `contentDescription` reflects its current state: `"Auto mix, enabled"` when engaged, `"Auto mix, disabled"` when not.
- Role is `Role.Switch` or `Role.Button` (either is acceptable; Switch communicates the on/off nature better).

### AC-5 — `MixerController.onToggleAutoDj()` is the single public entry point

**Given** the new behaviour,
**When** it is implemented,
**Then** a new `fun onToggleAutoDj()` method is added to `MixerController` (alongside the existing `onAutoDjEngagedChanged`):
- If currently `true` → calls the disable path (AC-2): `interruptArmedTransition()` (non-windowed only; windowed transitions run to completion), then `store.dispatch(Command.AutoDjEngagedChanged(false))`.
- If currently `false` → calls the enable path (AC-3): `store.dispatch(Command.AutoDjEngagedChanged(true))`, then if exactly one deck is playing, calls `requestMixCycle(playingDeckId, freedDeckId)`.
- The UI calls `onToggleAutoDj()` on button press; `onAutoDjEngagedChanged()` remains unchanged for its existing callers (session restore, reset, etc.).

### AC-6 — Two regression tests cover the toggle paths

**Given** the two toggle paths,
**When** unit tests are run in `:sharedCore:jvmTest`,
**Then** at minimum:

1. `"onToggleAutoDj disable — stops the loop but lets a windowed transition complete"`: sets up an armed windowed transition, calls `onToggleAutoDj()`, verifies `autoDjEngaged == false` and the transition envelope was NOT interrupted.
2. `"onToggleAutoDj enable — re-arms immediately when a deck is playing"`: loads a track on Deck 1, waits for it to start playing with `autoDjEngaged == false`, calls `onToggleAutoDj()`, verifies `autoDjEngaged == true` and a mix cycle was requested (observable via `mixCycleJob` being non-null or the mock engine receiving a pick request).

### AC-7 — Full test suite remains green

**Given** the new code,
**When** `:sharedCore:jvmTest`, `:platformAudio:desktopTest`, and `:composeApp:desktopTest` are run,
**Then** all pass with no new failures.

## Technical Notes

- **`interruptArmedTransition()` already exists.** Its windowed/non-windowed distinction is already present — `requestMixCycle` reads `candidateWindowed` before deciding whether to interrupt. The disable path needs the same read: if `candidateWindowed == true`, don't call `interruptArmedTransition()` and let the fade finish; only set `autoDjEngaged = false` so `maybeContinueAutoDjLoop` no-ops when the transition completes.
- **`lastMixCycleFilter`.** `requestMixCycle` already has a `activeFilter` parameter; `onToggleAutoDj`'s enable path passes `lastMixCycleFilter` (the filter used by the most recent cycle, already stored as a field), falling back to a fresh `LibraryFilter()` if null.
- **Toolbar slot.** The button goes between the `MasterVolumeKnob` spacer and the `Spacer(weight(1f))` in `MixerScreen`'s top toolbar `Row` (lines 173–189 of the current `MixerScreen.kt`). The `Spacer(weight(1f))` then pushes the Scan Library cluster to the right as before.
- **`autoDjBootstrapEnabled`.** This field gates `maybeEngageAutoDj`; it is unrelated to `onToggleAutoDj`. The new method bypasses `maybeEngageAutoDj` entirely and calls `requestMixCycle` directly.

## Tasks

- [x] **Task 1** — Add `fun onToggleAutoDj()` to `MixerController`: implement the disable path (windowed-transition guard + `AutoDjEngagedChanged(false)`) and the enable path (`AutoDjEngagedChanged(true)` + conditional `requestMixCycle`).
- [x] **Task 2** — Add the two regression tests in `MixerControllerTest` (AC-6 items 1 and 2). Verify they go red before Task 1, green after.
- [x] **Task 3** — Add `onToggleAutoDj: () -> Unit` parameter to `MixerScreen`; add the AUTO MIX toggle chip to the top toolbar row (between `MasterVolumeKnob` and the weight-1 spacer). Wire fill colour to `autoDjEngaged` parameter (also new — add `autoDjEngaged: Boolean` to `MixerScreen`'s param list).
- [x] **Task 4** — Thread `autoDjEngaged` and `onToggleAutoDj` through `App.kt` to `MixerScreen`.
- [x] **Task 5** — Run `:sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest`; confirm all green.

## Dev Agent Record

### Debug Log

- Red-phase (Task 2 before Task 1): `:sharedCore:compileTestKotlinJvm` failed with two
  `Unresolved reference 'onToggleAutoDj'` errors (MixerControllerTest.kt:2674 and :2702), proving the
  new tests bind to the not-yet-existing method.
- Green after Task 1: `:sharedCore:jvmTest --tests "com.ocbpautomixer.core.core.MixerControllerTest"`
  → BUILD SUCCESSFUL.
- Full suite: `:sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest` → one failure,
  `Story 3_12 - onStop on DECK_1 pauses only DECK_1 and never clears its source or touches DECK_2`
  ("no engine call for DECK_2 may fire while stopping DECK_1"). That test passed in isolation
  (`--rerun-tasks`) and the full `:sharedCore:jvmTest` passed on an immediate full rerun — pre-existing
  order/timing flakiness, unrelated to 5.10 (no `onStop` code path was touched). Both full-suite
  reruns green (578 tests).

### Completion Notes

- `MixerController.onToggleAutoDj()` added alongside `onAutoDjEngagedChanged()` (unchanged for its
  existing callers — session restore/reset/exhaustion). Disable path: reads `lastArmedCommit != null
  && armedTransitionBoundaryCrossed` to distinguish an armed-but-not-yet-windowed transition (calls
  `interruptArmedTransition()`, then dispatches `false`) from a windowed one (left to complete; only
  the flag is dropped, so `maybeContinueAutoDjLoop`/`scheduleCycleRetry` no-op on completion). It also
  resets `mixCycleFailedAttempts` on a fresh engagement so a failure streak never leaks across a
  disengage/re-engage. Enable path: dispatches `true`, then — only when exactly one deck is PLAYING
  and the other is STOPPED — immediately calls `requestMixCycle(lastMixCycleFilter, playingDeckId,
  freedDeckId)` with no grace delay. Both a tool-triggered windowed-disabled blend and the
  tap-triggered re-arm are covered by new `MixerControllerTest` cases (AC-6).
- `MixerScreen` gained `autoDjEngaged: Boolean = false` and `onToggleAutoDj: () -> Unit = {}`
  (defaulted so the `WaveformMixMarkersTest` call site compiles unchanged) and a new
  `AutoMixToggleButton` chip in the unfolded top toolbar row, immediately right of `MasterVolumeKnob`
  and left of the Scan Library cluster (AC-1). Engaged = `AccentActive` fill with a `SurfaceBase`
  label (chosen for AA contrast across all three Story 5.9 palettes — light `InkPrimary` on the bright
  dark-theme green would fail); idle = `SurfaceRaised` + `InkPrimary`. `Role.Switch` +
  `contentDescription` "Auto mix, enabled"/"Auto mix, disabled" (AC-4). Folded view renders none (the
  row lives only in the UNFOLDED branch, UX-DR20).
- `App.kt` threads the two new params from `mixerState.autoDjEngaged` and
  `mixerController::onToggleAutoDj`.
- Story `baseline_commit` was `NO_VCS`; set to the real pre-work HEAD
  `a740448ee2b6653e9228bd9f78d8acbc4af290c9` per the repo's story convention.

## File List

- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — added `onToggleAutoDj()`.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` — added two Story 5.10 regression tests (AC-6).
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` — added `autoDjEngaged`/`onToggleAutoDj` params, the `AutoMixToggleButton` composable, and its toolbar slot.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` — threaded the two new params through to `MixerScreen`.

## Change Log

- 2026-10-10: Story 5.10 implemented — `MixerController.onToggleAutoDj()` (windowed-safe disable + immediate re-arm enable), AUTO MIX toggle chip in the unfolded top toolbar, `App.kt` wiring, and two regression tests. `:sharedCore:jvmTest`, `:platformAudio:desktopTest`, `:composeApp:desktopTest` all green.
- 2026-10-10: review triage/patch phase (DN-1 + P-4 + P-5) — enable path re-arms onto a PAUSED freed deck (commit over the paused candidate) and surfaces a visible "waiting for a free deck" state on the AUTO MIX toggle (`autoDjPendingFreeDeck` transient flag, amber Warning ring) for HELD / both-playing waits; in-flight-load guard added to the enable path; `maybeEngageAutoDj` bootstraps a cycle when a manual load lands on an otherwise-idle engaged mixer. 4 new `onToggleAutoDj` tests + 1 bootstrap test, all green on Temurin 17.

## Review Findings

### Code Review 2026-10-10

**Decision needed:**

- [x] [Review][Decision] AUTO MIX enable silently engages with no mix cycle when the freed deck is not genuinely STOPPED — [MixerController.kt:1315-1325]. The re-arm guard requires `transportState == STOPPED`; a freed deck left PAUSED (Story 3.12 stop-as-pause — the normal manual flow), HELD (rapid off→on during armed/HELD), or both-decks-PLAYING engages the flag with no cycle, no retry, and no user-facing state — green toggle over dead air. AC-3's Given ("exactly one deck is currently playing") is met by a paused other deck, yet the Then never fires. Decide: allow re-arm onto a PAUSED/loaded freed deck (commit over it), and/or refuse/surface a state when the freed deck cannot be re-armed now.
  - **Resolved 2026-10-10 (user decision):** re-arm onto a loaded-but-PAUSED freed deck — commit over it, replacing the paused candidate. `MixCycleEngine.runCycle`'s freed-deck gate was widened from STOPPED-only to STOPPED-or-PAUSED and the enable path re-arms on PAUSED as well. HELD and both-decks-PLAYING still wait (no forced interrupt), but the wait is no longer silent: a new transient `MixerState.autoDjPendingFreeDeck` flag (UI: an amber "waiting" ring + TalkBack copy on the AUTO MIX toggle) is set when enabling finds no re-armable deck. Implementation: see the applied patches below (`MixCycleEngine.kt`, `MixerController.kt`, `MixerState.kt`, `Command.kt`, `MixerReducer.kt`, `MixerScreen.kt`).

**Patch:**

- [x] [Review][Patch] Enable path omits the in-flight-load guard — [MixerController.kt:1317-1325]. `maybeEngageAutoDj` bails when `loadJobs[otherDeckId]?.isActive` (:2535); `onToggleAutoDj` does not — an in-flight manual load on the freed deck races the commit's `Deck.load()` and the auto-DJ steals a track the user is mid-loading. Add the same short-circuit.
  - **Resolved 2026-10-10:** the `onToggleAutoDj` enable path now short-circuits on `loadJobs[freedDeckId]?.isActive == true` exactly like `maybeEngageAutoDj` (P-4, folded into the DN-1 re-arm rework).
- [x] [Review][Patch] Engage-with-both-stopped then load never bootstraps the loop — [MixerController.kt:1302-1326] + [maybeEngageAutoDj :2530-2532]. AC-3's second Given documents "the user must manually load a track to start a set", but once engaged `wasIdleMixer` is false and `maybeEngageAutoDj` bails on `autoDjEngaged`, so the manual load starts no cycle — the engaged mixer sits idle, then dead air on the first track. Bootstrap a cycle when engaged and a manual load lands on an otherwise-idle mixer.
  - **Resolved 2026-10-10 (P-5):** `maybeEngageAutoDj` reworked — the already-engaged path no longer consults `wasIdleMixer` (it re-derives "otherwise idle" from the other deck STOPPED + no in-flight load) and bootstraps the first cycle; `AutoDjEngagedChanged(true)` + `mixCycleFailedAttempts = 0` fire only on the fresh-engage path. New test: `toggle on with both decks stopped then a manual load bootstraps the first cycle` (AC-3 second Given).
