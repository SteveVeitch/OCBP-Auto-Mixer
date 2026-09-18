---
title: "Sprint Change Proposal — Post-implementation deck surface polish, transport semantics, auto-mix rearm, and sync accuracy"
date: 2026-09-14
status: approved
trigger: "User-reported (2026-09-14): batch of 13 change requests covering post-implementation deck surface polish (reset decks, iconography, labels, EQ double-tap gesture, master volume knob relocation, crossfader sizing), auto-mix rearm after user skip/override, sync accuracy indicator, and transport semantics rework (Stop as hold, Skip scoped to next-only, Play as resume). Discovered during general manual testing of the fully shipped feature set."
---

# Sprint Change Proposal — 2026-09-14 (UI polish + transport semantics + auto-mix rearm + sync)

## 1. Issue Summary

After the full feature set shipped (Stories 1-1 through 5-2, all done or in review), general
manual testing surfaced 13 change requests spanning UI polish, transport behavior corrections,
and an auto-mix loop stability bug. The requests fall into three clusters:

**Cluster A — Deck surface polish (requests 1, 3–9, 11):**
Visual and interaction refinements to the already-built mixer UI. None change the audio
engine; all land in `composeApp` (UI) + `Command`/`MixerReducer` (state) with minimal
`sharedCore` surface.

**Cluster B — Transport semantics (request 13):**
Stop/Skip/Play behavior rework. Currently `onStop` → `completeStopDeckCore` clears the
decoded track, resets position, clears `nowPlayingTrackId`, and disengages auto-DJ when both
decks stop. The user's spec: Stop holds both decks in place (no clear); Skip is next-track
only; Play resumes or controls the playing deck; automation survives through stop. This
touches `MixerController.kt` (stop/skip/play paths), `MixerReducer.kt` (new
`Command.DeckHeld`/`Command.ResetDecks` branches), and `DeckTransportState` — a meaningful
sharedCore behavioral change.

**Cluster C — Auto-mix rearm bug (requests 2, 10):**
After the user presses Skip to override the engine's pick, the alternate track mixes in fine,
but the auto-DJ loop fails to re-arm the subsequent mix cycle. Root cause suspects:
`disengageAutoDjIfBothStopped` firing in `completeStopDeckCore` during the skip path
(`MixerController.kt:1140`), or the `lastMixCycleFilter` not being re-stored correctly after
the skip's `requestMixCycle` call. Fix lives in `MixerController.kt` (onSkip/skip path) and
may affect `maybeContinueAutoDjLoop`.

---

## 2. Impact Analysis

### Epic impact

| Epic | Impact | New stories |
|------|--------|-------------|
| Epic 2 (Deck Surface) | 4 new stories — reset decks, EQ gesture/labels/icons, master knob, sync indicator | 2-27, 2-28, 2-29, 2-30 |
| Epic 3 (Auto-Mix) | 2 new stories — skip rearm bug fix, transport semantics rework | 3-11, 3-12 |

No new epics. No epics removed or re-sequenced.

### Artifact conflicts

- **UX DESIGN.md** — master-volume component (vertical fader → rotary knob + relocation), sync-indicator (add green/red circle + click-to-sync), transport-button (add icon specs: ▶ / >> / ■), mix-window-button (remove "BARS" suffix from label), new labels spec (LF/MF/HF, G, --||--), crossfader sizing (wider + taller). Multiple component token updates.
- **Architecture spine (AD-4)** — EQ double-tap bypasses the existing tap-to-set + resume-timer gesture contract. AD-4's "user wins, 3s resume" pattern is unaffected for the drag gesture; the double-tap is a user-only shortcut that sets the band to a fixed value (0.0f or 0.5f) and should fire its own resume timer identically.
- **Architecture spine (AD-21)** — master volume remains user-only (never automated, never wears automation glow). No change to AD-21's rule; only the control surface representation changes (fader → knob).
- **Architecture spine (AD-17)** — Android Auto skip/stop behavior: request 13 changes Skip to next-only and Stop to hold. AA skip currently routes through the same `onSkip()`; the new scoped behavior applies equally. AA stop=pause is preserved by the new "hold" semantics (AD-17's existing "stop = pause (resumable)" spec aligns with the new behavior).
- **Session schema (Story 3.7/4.1, AD-5)** — request 13 introduces a "held mix" state that must survive kill/restart. `DeckState` is `@Serializable`; a new transport state or hold flag must be added with backward-compatible defaults.
- **FR coverage** — FR-2.5 (tempo/speed-bump/jog unchanged), FR-3.5 (mix-window unchanged). FR-3.6 (skip override) — request 13 changes "skip discards the pick" to "skip discards the pick AND does nothing mid-mix"; a narrower, safer contract.

### Technical impact

- **sharedCore** — new `Command.ResetDecks` + reducer branch; new `Command.SyncToPlaying(deckId)` + reducer branch; `DeckTransportState` may gain a `HELD` state; `completeStopDeckCore` splits into `holdDeckCore` (user hold) and `completeStopDeckCore` (engine stop); EQ double-tap in reducer sets fixed value (0.0f or 0.5f); transport logic rework in `onSkip`/`onStop`/`onPlayPause`.
- **composeApp** — new `ResetDecksButton` chip; new `MasterVolumeKnob` composable (270° sweep, horizontal-drag rotate, double-press toggle); `EqFader` loses tap-to-set, gains double-tap toggle (0.0f ↔ 0.5f); `TransportButton` gains icon parameter (Drawables: ▶ / >> / ■); `MixWindowButtons` label drops "BARS" suffix; `SyncIndicator` gains green/red circle + clickable handler; `DeckColumn` gains LF/MF/HF labels, "G" label, "--||--" label; bottom bar layout reworked; `Crossfader` gains increased touch height; top bar gains Reset Decks button left of Scan Library.
- **MixerController** — `onSkip` guarded against mid-mix skip; `onStop` split into user-hold vs engine-stop; `disengageAutoDjIfBothStopped` no longer fires on user hold; skip rearm bug investigation and fix.
- **Parity (NFR-1)** — all changes land in shared `sharedCore` + shared `composeApp` commonMain; no platform branch.

---

## 3. Recommended Approach

**Selected: Option 1 — Direct Adjustment.** Six new stories filed across Epic 2 (4) and
Epic 3 (2). No rollback needed; all prior work is stable and complete. No MVP scope
reduction needed; the requests are polish, bug fixes, and behavioral refinements within
existing scope.

**Effort estimate:** Moderate overall.
- Stories 2-27, 2-30: Low-Medium (new UI components, no engine changes).
- Story 2-28: Medium (gesture rework on EqFader, icon additions, label additions).
- Story 2-29: Medium-High (new rotary knob composable with custom gesture, crossfader rework, bottom bar layout).
- Story 3-11: Medium (skip path investigation + fix, auto-DJ loop rearm).
- Story 3-12: High (transport semantics rework, hold state, session schema impact).

**Risk estimate:** Low-Medium.
- Stories 2-27, 2-28, 2-30: Low risk — additive UI, no engine interaction.
- Story 2-29: Medium risk — the rotary knob is a novel custom composable; crossfader height change affects bottom bar layout across fold states.
- Story 3-11: Medium risk — skip/loop interaction is timing-sensitive; fix must not break normal loop continuation.
- Story 3-12: High risk — transport stop/skip/play semantics are core to the auto-DJ loop; "held mix" state must survive kill/restart (AD-5) and interact correctly with `armCommittedTransition`, `interruptArmedTransition`, `disengageAutoDjIfBothStopped`, and the media notification transport (AD-17).

---

## 4. Detailed Change Proposals

### 4.1 Story 2-27: Reset Decks button (backlog)

**Request(s):** 1

**Scope:** A "Reset Decks" button in the top toolbar row (left of the Scan Library button),
plus a new `Command.ResetDecks` command that resets both decks to a clean state.

**ACs:**
- A "Reset Decks" chip (same `Surface` shell as `LibraryScanButton`, ≥48dp) is rendered in
  the top toolbar row, left-aligned (before Scan Library, `Arrangement.SpaceBetween` or
  `Arrangement.Start` + spacer). Folded view: not rendered (UX-DR20, no library controls).
- On tap: dispatches `Command.ResetDecks` which the reducer handles by:
  - Stopping both decks (same as `DeckStopped` — clears `nowPlayingTrackId`,
    `positionFrames`, `bpm`, `beatGrid`).
  - Resetting `tempo` to 1.0f (midpoint).
  - Resetting `eq` to `EqState()` (0.5f flat for all bands).
  - Resetting `gain` to 1.0f.
  - Clearing `gainEnvelope` to null.
  - Clearing all `automationEngaged` flags.
  - Clearing `statusMessage` to "".
  - Resetting `crossfader` to 0.5f (middle position).
  - NOT changing `masterVolume`, `mixWindowBars`, or `autoDjEngaged` (master volume is
    user-only; the mix window is a BARS preference that also survives; auto-DJ state is
    user-controlled via the separate engage/disengage).
- Controller-side: `onResetDecks()` cancels all load jobs, cancels all resume timers (EQ,
  tempo, phase, gain), calls `interruptArmedTransition()`, clears decoded track sources for
  both decks, then dispatches `ResetDecks`.
- The button is always enabled (unlike Scan Library which is disabled during playback).

**Files:**
- `sharedCore/.../core/Command.kt` — add `ResetDecks`.
- `sharedCore/.../core/MixerReducer.kt` — `ResetDecks` branch.
- `sharedCore/.../core/MixerController.kt` — `onResetDecks()` method.
- `composeApp/.../MixerScreen.kt` — `ResetDecksButton` chip in the top toolbar row.
- `composeApp/.../App.kt` — wire `onResetDecks`.

### 4.2 Story 2-28: Deck control surface relayout and iconography (backlog)

**Request(s):** 3, 4, 5, 6, 7

**Scope:** Transport icons, BARs number-only, EQ double-tap toggle, per-control labels,
remove "Master" label.

**ACs:**
- **Transport icons (request 3):** `TransportButton` gains an optional `icon` parameter.
  Play/Pause button renders a right-pointing triangle (▶) when idle and pause bars (||) when
  playing; Skip renders ">>"; Stop renders a filled square (■). Icons use `ink-primary` color.
  All three buttons remain the same 48dp size — same footprint, no size change.
- **BARs buttons (request 4):** `MixWindowButtons` labels change from "$bars BARS" to just
  "$bars" (e.g. "16", "32", "64"). Buttons are rendered as 48dp square (matching transport
  button footprint), same `Surface`/`AccentBrand`-selected token. Label uses `UiType.ControlLabel`.
- **EQ double-tap toggle (request 5):** `EqFader` loses its tap-to-set gesture (the
  awaitPointerEventScope tap-on-release path). In its place: `detectTapGestures` with
  `onDoubleTap` — a double-tap toggles the band between `0.0f` (−26dB, `EqCurve.MAX_CUT_DB`)
  and `0.5f` (flat, 0dB). A double-tap dispatches `Command.DeckEqChanged(deckId, band,
  newValue, isUserInitiated = true)` and starts the EQ resume timer (same as drag). Drag
  remains unchanged (relative-delta drag). Single tap with no second tap is ignored (no
  tap-to-set). A double-tap while at 0.0f resets to 0.5f; at 0.5f goes to 0.0f; at any other
  value goes to 0.0f (full cut is the double-tap action, toggle is the repeat action).
- **EQ labels (request 6):** Below each EQ fader's track, render a `Text` label in
  `ink-secondary` / `UiType.ControlLabel`: "LF" (bass), "MF" (mid), "HF" (treble). Layout:
  `Column(verticalArrangement = spacedBy(S1))` — fader + label.
- **Gain label:** Below the per-deck gain fader, render "G" in the same `ink-secondary` /
  `UiType.ControlLabel` style.
- **Crossfader label:** Below the crossfader in the bottom bar, render "--||--" in
  `ink-secondary` / `UiType.Meta` (smaller, informational).
- **Remove "Master" label (request 7):** Delete the `Text("Master", ...)` line from
  `MasterVolumeFader.kt:75`. The master volume control's identity is communicated via its
  position and TalkBack label only. (This story handles the removal; the master volume
  relocation to a knob is Story 2-29.)

**Files:**
- `composeApp/.../TransportButton` (in `MixerScreen.kt`) — add icon parameter, draw triangle/square/chevron.
- `composeApp/.../MixWindowButtons` (in `MixerScreen.kt`) — change label to "$bars" only.
- `composeApp/.../EqFader.kt` — replace tap-to-set with `detectTapGestures(onDoubleTap)`, keep drag.
- `composeApp/.../DeckColumn.kt` — add LF/MF/HF labels below EQ faders, "G" below gain, rearrange `EqFaderRow`.
- `composeApp/.../MixerScreen.kt` — add "--||--" label below crossfader in bottom bar.
- `composeApp/.../MasterVolumeFader.kt` — remove `Text("Master")`.

### 4.3 Story 2-29: Master volume knob relocation and crossfader resize (backlog)

**Request(s):** 8, 9

**Scope:** Relocate master volume from vertical fader (bottom bar left) to a rotary knob
(top toolbar row, left-aligned, above DECK 1 label). Crossfader takes the freed bottom-bar
space and gains increased touch height.

**ACs:**
- **Master volume knob (request 8):** A new `MasterVolumeKnob` composable replaces
  `MasterVolumeFader`. Visual: a circular knob with a tick/indicator line showing the current
  rotation position. Rotation range: 270° total sweep — 0 at 6 o'clock position (min,
  `masterVolume = 0.0f`) to 10 at 3 o'clock position (max, `masterVolume = 1.0f`). The sweep
  goes through 12 o'clock (midpoint = 5, `masterVolume = 0.5f`). Below the knob: a numeric
  readout showing the value from 0 to 10 (one decimal).
- **Gesture:** Horizontal drag (left = decrease, right = increase) rotates the knob — drag
  delta mapped to rotation angle proportionally across the 270° sweep. The drag gesture uses
  the same `TAP_TO_SET_TOUCH_SLOP` (8.dp) constant to distinguish tap vs drag.
- **Double-press toggle:** A double-press toggles between `0.0f` and the last non-zero value
  held in a `remember { mutableStateOf(1.0f) }`. The last value is updated on every
  non-zero change. Dispatches `Command.MasterVolumeChanged` on toggle.
- **Highlight brightness:** The knob's indicator line and ring glow intensity scale with the
  current value — `alpha = 0.3f + 0.7f * value.coerceIn(0f, 1f)`. At 0.0f the knob is dim;
  at 1.0f it is fully bright. Uses `ink-primary` for the indicator, with alpha scaling.
- **Placement:** The knob replaces the `MasterVolumeFader` call in the top toolbar row
  (line 148-166 of MixerScreen.kt), left-aligned (`Arrangement.Start`), within the existing
  `Row(horizontalArrangement = Arrangement.End)` — rework the row to `SpaceBetween` or add a
  leading slot. The "Master" label is removed (Story 2-28 handles this); the knob's visual
  identity is its position.
- **Bottom bar rework:** With `MasterVolumeFader` removed from the bottom bar
  (`MixerScreen.kt:216`), the bottom bar `Row` now contains only `Crossfader(weight(1f))`,
  `MixWindowButtons`, and `SharedTransportRow`. The crossfader occupies the freed left slot.
- **Crossfader sizing (request 9):** The crossfader's visual track height increases from
  12dp to 60dp (a visible horizontal band, not the full 120dp vertical-fader height). The
  touch target height matches the track. The crossfader remains horizontal; "touch area
  matching other sliders" means the visual track is thicker and easier to grab, matching the
  visual weight of the fader cluster.
- **Folded view:** Master volume is NOT rendered folded (UX-DR20 — folded content list
  excludes master). Crossfader swipe-up recall unchanged.

**Files:**
- `composeApp/.../MasterVolumeKnob.kt` — new file, rotary knob composable.
- `composeApp/.../MasterVolumeFader.kt` — retain (may be removed or kept as dead code per
  team preference).
- `composeApp/.../MixerScreen.kt` — top bar row reworked (knob left, Scan Library + Reset
  Decks right); bottom bar row reworked (Crossfader left, MixWindowButtons, TransportRow).
- `composeApp/.../Crossfader.kt` — track height increased, touch zone adjusted.
- `composeApp/.../App.kt` — no new wiring needed (same `onMasterVolumeChanged`).

### 4.4 Story 2-30: Sync accuracy indicator and manual click-to-sync (backlog)

**Request(s):** 11, 12

**Scope:** Replace the current `automationEngaged[TEMPO]` locked/unlocked color proxy with a
real BPM-accuracy indicator (green/red circle) and add a click-to-sync action on the freed
deck.

**ACs:**
- **Green/red circle:** A small filled circle (12dp diameter, `UiShapes.Full`) rendered
  immediately to the left of the "SYNC nnn" text in `SyncIndicator`. Color:
  - **Green (`accent-active`)**: the deck's effective BPM (`bpm * tempo`) is within ±0.5 BPM
    of the OTHER deck's effective BPM (when both decks have resolved BPM). If only one deck
    has a resolved BPM, the circle is green if the deck's own `automationEngaged[TEMPO]` is
    true (fallback to current behavior during single-deck play).
  - **Red (`failure`)**: the effective BPMs differ by more than ±0.5 BPM.
  - **Gray (`ink-disabled`)**: neither deck has a resolved BPM, or this deck has no BPM.
  The circle is purely visual (no separate automation flag); it reads BPM accuracy as a
  derived state from two `DeckState.bpm` values. The SyncIndicator's `contentDescription`
  includes the accuracy state ("accurate" / "inaccurate").
- **Click-to-sync (request 12):** When the circle is red (inaccurate), tapping the SYNC
  label dispatches `Command.SyncToPlaying(deckId)` where `deckId` is the NON-playing deck
  only (the freed/next deck). If the user taps the SYNC label on the playing deck, nothing
  happens (the playing deck is the reference; only the next deck syncs to it).
- **`Command.SyncToPlaying(deckId)` behavior:** Computes `lockedTempo = playingDeck.bpm *
  playingDeck.tempo / targetDeck.bpm` (same math as `armCommittedTransition`'s existing
  `lockedTempo` formula at `MixerController.kt:1650-1653`). Dispatches
  `Command.DeckTempoChanged(deckId, lockedTempo, isUserInitiated = false)` — this engages
  `automationEngaged[TEMPO]` and starts no resume timer (same as auto-lock). The command is a
  no-op if the target deck is the playing deck (guard), or if either deck has no resolved BPM.
- **MixerState addition:** No new state field needed; the sync accuracy is computed at
  read-time in the `SyncIndicator` composable by reading both decks' `bpm * tempo`.

**Files:**
- `composeApp/.../DeckColumn.kt` — `SyncIndicator` gains the green/red circle and
  click-to-sync handler. `syncBpmText` stays unchanged.
- `sharedCore/.../core/Command.kt` — add `SyncToPlaying(deckId)`.
- `sharedCore/.../core/MixerReducer.kt` — `SyncToPlaying` branch (dispatches
  `DeckTempoChanged(isUserInitiated = false)` after computing lockedTempo; no-op on playing
  deck or missing BPM).
- `sharedCore/.../core/MixerController.kt` — `onSyncToPlaying(deckId)` method (or reducer-only
  if the lockedTempo computation lives in the reducer).
- `composeApp/.../App.kt` — wire `onSyncToPlayingDeck1/2`.

**Design decision — sync accuracy threshold:** ±0.5 BPM is the proposed default. This is
loose enough to accommodate rounding (tempo-adjusted BPMs at different slider positions) but
tight enough to be musically meaningful. If the owner prefers a tighter threshold (e.g.
±0.1 BPM), this is configurable in the composable.

### 4.5 Story 3-11: Auto-mix rearm on user skip/override (backlog)

**Request(s):** 2, 10

**Scope:** Fix the auto-DJ loop failing to re-arm after the user presses Skip to override
the engine's pick.

**Root cause (suspected):**
- `onSkip` (`MixerController.kt:1133`) calls `interruptArmedTransition()`, then stops the
  freed deck via `completeStopDeckCore(freedDeckId)` (line 1140). `completeStopDeckCore`
  calls `disengageAutoDjIfBothStopped` (line 974). At this point the playing deck IS still
  playing, so this should be a no-op — but verify whether a timing window exists where the
  playing deck has not yet been dispatched as PLAYING from a prior `requestMixCycle`'s
  `armCommittedTransition`.
- Alternatively: after `onSkip` → `requestMixCycle` → `armCommittedTransition` completes, the
  incoming deck's transition runs to completion → `maybeContinueAutoDjLoop` fires. But if the
  skip happened mid-transition (the armed transition was already playing), the completion
  handler's role-swap may be incorrect (the `freedDeckId` in the completer is the deck that
  was freed at ARM time, not at SKIP time).
- Another suspect: `requestMixCycle` reassigns `mixCycleJob` (line 1557) but the old job's
  coroutine is not explicitly cancelled — `interruptArmedTransition` at line 1545 may cancel
  it, but the cancel+re-launch pattern could leave a race.

**ACs:**
- After the user presses Skip mid-set (auto-DJ engaged), the engine discards the current
  pick, re-picks, and arms the new pick on the freed deck — all within the existing `onSkip`
  path (no change to this step).
- When the newly-armed pick's transition completes, `maybeContinueAutoDjLoop` fires and
  re-arms the NEXT mix cycle on the opposite deck — the loop continues with no dead air.
- After Skip, the `autoDjEngaged` flag remains true (it is NOT disengaged by the skip path).
- `lastMixCycleFilter` is correctly re-stored by the skip's `requestMixCycle` call.
- A Skip pressed during the silent pre-roll (before the armed transition's boundary) also
  correctly continues the loop.
- Unit test: Skip mid-set → transition completes → next cycle fires → no dead air.
- On-device test: run auto-DJ, press Skip 3 times in succession, verify the loop continues
  without interruption.

**Files:**
- `sharedCore/.../core/MixerController.kt` — investigate and fix the skip path; likely changes
  to `onSkip`, possibly `completeStopDeckCore`, possibly `maybeContinueAutoDjLoop`.
- `sharedCore/src/jvmTest/.../MixerControllerTest.kt` — new test for skip-loop-continuation.

### 4.6 Story 3-12: Transport semantics rework (backlog)

**Request(s):** 13

**Scope:** Stop = hold (both decks pause without clearing track/position); Skip = next-track
only (no-op mid-mix, never skips the playing track); Play = resume or control the playing
deck; automation continues through stop.

**ACs:**
- **Stop (request 13a):** `onStop` stops both decks WITHOUT clearing `nowPlayingTrackId`,
  `positionFrames`, `bpm`, `beatGrid`, or decoded track source. The decks enter a `HELD`
  state (new transport state or repurposed `PAUSED` with a flag). The armed transition
  envelope and mix schedule are preserved (not revoked by `interruptArmedTransition` on
  user-stop). `disengageAutoDjIfBothStopped` does NOT fire when decks enter `HELD` — auto-DJ
  remains engaged so that Play can resume the mix.
- **Play (request 13b):** If both decks are `HELD` (stopped mid-mix), pressing Play resumes
  BOTH decks and the mix continues to completion. The master clock resumes from the held
  position; the armed transition envelope continues. If only one deck is playing and the user
  presses Play, nothing changes (already playing). If one deck is `HELD` and the other is
  `STOPPED` (empty), pressing Play resumes only the `HELD` deck.
- **Skip (request 13c):** Skip discards the next/armed track (if any) and re-picks — same
  as current behavior. Skip does NOTHING mid-mix (while a transition envelope is actively
  fading between two decks). Skip never affects the playing (outgoing) deck. When nothing is
  armed (both decks stopped/playing with no candidate), Skip is a no-op.
- **Automation survival:** The mix schedule, armed transition, and auto-DJ loop state are all
  preserved through a user Stop. When Play resumes, the transition continues from the held
  position. The master frame clock resumes; the envelope evaluates against the fresh frames.
  Any EQ/gain/tempo automation engaged before Stop remains engaged after Play resumes.
- **Engine stop vs user stop:** `completeStopDeckCore` (used by the engine's end-of-transition
  stop, `degradeAndContinueLoop`, and natural EOS) retains the current "full clear" behavior.
  A new `holdDeckCore` handles user Stop (pauses deck, preserves loaded state, does not clear
  source).
- **Session persistence (AD-5):** The `HELD` state and its mix schedule must survive
  kill/restart. `DeckState.transportState` serializes as-is (kotlinx.serialization). The mix
  timeline and armed transition must be serialized — verify that the existing
  `MixPlanRepository` snapshot captures the armed state at session save.
- **Media notification (AD-17):** Android Auto's stop button (which currently maps to
  `onStop`) now triggers hold, not full clear. The media notification play/pause transport
  is unchanged (pause/resume on a single deck).
- **AA skip (AD-17):** AA skip routes through the same `onSkip()` — the new "next-track
  only" behavior applies equally. Mid-transition AA skip is a no-op (same as on-device).

**Open design decisions (flag for owner resolution during story creation):**
1. Does the mix schedule (bar-position target) survive a long hold? If the user holds for
   5 minutes then resumes, the original bar-aligned target is stale — should the schedule
   snap to a new bar boundary on resume? Recommendation: snap to the nearest future bar
   boundary on resume (the schedule's `startFrame` is recomputed relative to the fresh clock
   position).
2. Should the media notification show "Paused" vs "Stopped" distinction? Currently both show
   the same play button. Recommendation: show "Paused" with resume (same as today).
3. The `HELD` state: introduce `DeckTransportState.HELD` or reuse `PAUSED` with a new
   `DeckState.isHeldMix: Boolean` flag? Recommendation: new `HELD` state — clearer semantics
   in the reducer and serializer, no ambiguity with a single-deck pause.

**Files:**
- `sharedCore/.../audio/DeckTransportState.kt` — add `HELD` enum value.
- `sharedCore/.../core/Command.kt` — add `DeckHeld(deckId)` command.
- `sharedCore/.../core/MixerReducer.kt` — `DeckHeld` branch (preserves loaded state, does
  not clear). `DeckPlaying` on resume from `HELD`. `disengageAutoDjIfBothStopped` excludes
  `HELD` decks.
- `sharedCore/.../core/MixerController.kt` — `onStop` split: user-stop calls `holdDeckCore`
  (pause + `DeckHeld`); engine-stop calls `completeStopDeckCore` (full clear). `onSkip`
  guarded: no-op when no armed candidate or when mid-transition envelope. `onPlayPause`
  extended: if both decks `HELD`, resume both; if one `HELD`, resume that one.
- `sharedCore/.../core/MixerState.kt` — verify `resolveSharedTransportDeck` handles `HELD`
  correctly (a `HELD` deck should be resumable by the transport).
- `sharedCore/.../core/MixerController.kt` — `armCommittedTransition` and
  `interruptArmedTransition`: user-stop does NOT call `interruptArmedTransition`; the armed
  envelope is preserved.
- `sharedCore/src/jvmTest/.../MixerControllerTest.kt` — tests for hold/resume, skip-no-op-
  mid-mix, play-resumes-both, automation-survives-stop.
- `composeApp/.../MixerScreen.kt` — `SharedTransportRow` labels: "Play" when held (resume),
  "Pause" when playing. No visual change to buttons (same shape).
- Session serialization: verify `HELD` state round-trips through kotlinx.serialization
  (backward-compatible default: unknown values deserialize as `STOPPED`).

---

## 5. Implementation Handoff

**Scope classification: Moderate** — 6 new stories, mostly UI polish (4 Epic 2) + two
behavioral changes (2 Epic 3). The transport semantics rework (3-12) is the highest-risk
item and should be implemented last.

**Recommended implementation order (lowest risk first, dependencies observed):**
1. **2-27** (Reset Decks) — Low risk, simplest: new command + button, no interaction with other stories.
2. **2-30** (Sync indicator) — Low-Med risk; self-contained. Touches `DeckColumn.kt`'s `SyncIndicator` composable, a function disjoint from 2-28's `EqFaderRow` edits, so order vs 2-28 is free.
3. **2-28** (Labels, icons, EQ double-tap) — Medium risk; UI-only refinements, no engine changes.
4. **3-11** (Skip rearm bug) — Medium risk; engine fix, independent of UI stories. Deliberately sequenced before 3-12 because 3-12 rewrites the same `onSkip` path.
5. **2-29** (Master knob + crossfader) — Medium-High risk; new composable + layout rework, no engine changes.
6. **3-12** (Transport semantics) — High risk, highest, last; depends on 3-11 (both touch `onSkip`).

**Handoff recipients:**
- **2-27, 2-28, 2-29, 2-30, 3-11:** Developer agent via `bmad-create-story` → `bmad-dev-story`.
- **3-12:** Developer agent via `bmad-create-story` → `bmad-dev-story`, but flagged for
  architect review before implementation (transport semantics rework intersects AD-4, AD-5,
  AD-17, AD-20).

**Success criteria:**
- All 6 stories created via `bmad-create-story` with proper ACs.
- `sprint-status.yaml` updated with 6 new `backlog` entries.
- Stories 2-27 through 2-30: compile, visual verification on both fold states.
- Story 3-11: skip-loop continuation unit test green; on-device auto-DJ loop survives 3 skips.
- Story 3-12: hold/resume round-trip test green; on-device: play → stop mid-mix → play
  resumes the transition; automation glow preserved through stop; session kill/restart
  restores held state.

---

## Appendix: Request-to-story traceability

| # | Request | Story |
|---|---------|-------|
| 1 | Reset Decks button | 2-27 |
| 2 | Auto-mix rearm after user skip | 3-11 |
| 3 | Play/Skip/Stop icons (▶, >>, ■) | 2-28 |
| 4 | BARs buttons — number only, smaller | 2-28 |
| 5 | EQ double-tap → -26dB / flat toggle | 2-28 |
| 6 | Labels: LF/MF/HF, G, --\|\|-- | 2-28 |
| 7 | Remove "Master" label | 2-28 |
| 8 | Master volume → knob (top row left) | 2-29 |
| 9 | Crossfader wider + taller touch area | 2-29 |
| 10 | Skip bug: no subsequent track loads | 3-11 |
| 11 | SYNC green/red accuracy circle | 2-30 |
| 12 | Click SYNC to manually sync next track | 2-30 |
| 13 | Stop=hold, Skip=next-only, Play=resume | 3-12 |
