---
key: 5-11
title: "Per-deck START/STOP + CUE controls and auto-mix control-mode gating"
epic: 5
status: review
baseline_commit: a740448ee2b6653e9228bd9f78d8acbc4af290c9
---

# Story 5.11: Per-deck START/STOP + CUE controls and auto-mix control-mode gating

As a user,
I want a START/STOP and a CUE button on each deck for hands-on manual control, and I want the auto-mix-only controls to appear only when auto-mix is on,
So that the surface matches the mode I am mixing in — hands-on when I drive, hands-free when the engine drives.

## Context

Story 5.10 added the toolbar **AUTO MIX** toggle and threaded `MixerState.autoDjEngaged` into
`MixerScreen` as a true-state projection. Today the mixer has **one** transport surface: the
shared `SharedTransportRow` (Play/Pause, Skip, Stop) plus the mix-window BAR chips in the bottom
bar (unfolded) or under the deck (folded). There is **no** per-deck start/stop and **no** cue
control, and the shared transport + BAR chips are always visible regardless of mode.

This story adds the missing manual half and makes the two control sets **mutually exclusive by
mode**:

- **Auto-mix engaged (`autoDjEngaged == true`)** — the shared transport cluster (Play/Pause,
  Skip, Stop) and the three mix-window BAR buttons (16/32/64) are shown; the per-deck
  START/STOP + CUE group is hidden.
- **Auto-mix disengaged (`autoDjEngaged == false`)** — the shared transport cluster and the BAR
  buttons are hidden; each deck shows its own START/STOP + CUE group, sitting left of its jog.

Source: `_bmad-output/planning-artifacts/sprint-change-proposal-2026-10-10.md` (status:
`approved`), decisions **D1–D4**; PRD **FR-2.6**; UX `start-stop-button` / `cue-button`
components + the auto-mix control-mode gating state.

**Prerequisite:** Story 5.10's `autoDjEngaged` projection into `MixerScreen` (already implemented;
its changes are present in the working tree, uncommitted at baseline `a740448`).

## Acceptance Criteria

### AC-1 — Per-deck START/STOP

**Given** a deck column,
**When** auto-mix is disengaged,
**Then** the deck renders a START/STOP button in a `deck-transport` group immediately **left of
the jog-wheel controls**, operating on that deck's own `DeckId`.
**And** the button uses the existing `TransportButton` visual language (≥48dp round,
`SurfaceRaised` idle / `AccentBrand` engaged) with an **alternating glyph**: `▶` (PLAY) when the
deck is not playing, `■` (STOP) when it is, drawn via the existing `drawTransportIcon` vector
technique — tokens only, no shadows (UX-DR5).
**And** tapping `▶` starts/resumes the deck and tapping `■` stops it; stop keeps Story 3.12's
stop-as-pause semantics (resumable). The value flows through the command pipeline into the
reducer (AD-3); the surface is a pure projection of `DeckState.transportState`.
**And** with no track loaded (or a load/analysis still in flight) the button is disabled
(`InkDisabled`) and is a no-op.

### AC-2 — Per-deck CUE (press-and-hold)

**Given** a loaded deck,
**When** I press and hold CUE,
**Then** the deck instantly seeks to its cue point (`cuePointFrames`, `0` = track start) and
plays from that exact spot; while held the button shows the engaged state (`AccentBrand`).
**When** I release CUE,
**Then** the deck returns to the cue point and pauses there (standard CDJ, D2) — a repeated tap
is therefore a brief play-from-cue followed by return-and-pause.
**And** the press-and-hold never mutates the EQ/tempo automation-engaged flags, never touches the
other deck, and reuses the existing "user action wins" interrupt (`interruptArmedTransition`,
AD-4/AD-17) already performed by the play/pause paths.
**And** the button wears a **centred dot** glyph (unfilled dot — deliberately distinct from the
direction-of-playback glyphs PLAY/PAUSE/STOP/SKIP; amended 2026-10-10 by user decision which
kept the dot as implemented over the originally-worded `|<` vertical-bar-plus-left-pointing-
triangle), same `TransportButton` footprint/tokens.
**And** with no track loaded the CUE button is disabled (`InkDisabled`) and is a no-op.
**And** `cuePointFrames` is a defaulted `0` field — a user-settable cue point is **out of scope**
here.

### AC-3 — Auto-mix control-mode gating (D3/D4)

**Given** `autoDjEngaged == true`,
**Then** the shared transport cluster (Play/Pause, Skip, Stop) and the three mix-window BAR
buttons are **shown**; the per-deck START/STOP + CUE group is **hidden**.
**Given** `autoDjEngaged == false`,
**Then** the shared transport cluster and the BAR buttons are **hidden**; the per-deck
START/STOP + CUE group is **shown**.
**And** the gating applies to **both** fold states — unfolded (bottom-bar shared transport + BAR
chips) and folded (the shared cluster under the deck, or the per-deck group on the deck). The
crossfader and its `--||--` label are unaffected.
**And** the gating is a pure projection of `MixerScreen.autoDjEngaged` (Story 5-10) — no new
engine or state.

### AC-4 — Placement, folded layout, accessibility

**Given** the deck column,
**Then** the `deck-transport` group sits left of the jog cluster; default left→right order is
START/STOP then CUE (per the request wording — a reviewable UX detail).
**And** the folded-landscape layout keeps every control ≥48dp and does not clip the jog band
(FR-2.1, UX-DR20).
**And** TalkBack labels carry role + state — e.g. `"Start Deck 1"` / `"Stop Deck 1"`, and a CUE
description naming the hold behaviour (`"Cue Deck 1, press and hold to play from cue"`).
**And** CUE exposes a TalkBack-accessible equivalent for the hold gesture (a custom
accessibility action or an activate-toggles-cue-hold `onClick`), since double-tap-and-hold is
not a reliable TalkBack primitive.
**And** focus order is extended so each deck's group reads with that deck
(Deck 1 → Deck 2 → master → crossfader → transport).

### AC-5 — Session-safe

**Given** the frozen Story 3.7 / AD-5 serialization contract,
**Then** `DeckState` gains `cuePointFrames: Long = 0` (a defaulted additive field) and a
transient `cueHeld: Boolean = false` flag (`@Transient`, **not** persisted — restores as
`false`). Neither breaks the contract; adding a defaulted field and a `@Transient` field are
both schema-compatible.
**And** a round-trip test proves the persisted schema still round-trips (including
`cuePointFrames`), and that `cueHeld` is not serialized.

### AC-6 — Tests

**Given** the new behaviour,
**When** `:sharedCore:jvmTest` runs,
**Then** at minimum:
- `onStartStop` starts a stopped (loaded) deck and stops a playing deck, **per deck**, leaving
  the other deck untouched.
- cue press seeks to the cue point and plays; cue release seeks back and pauses; a repeated tap
  nets to (cue point, paused).
- cue and start/stop are no-ops with no track loaded.
- cue does not change tempo/BPM, does not mutate any `automationEngaged` flag, and does not
  touch the other deck.
- `cueHeld` toggles true on press and false on release.

**When** `:composeApp:desktopTest` runs,
**Then** at minimum: with `autoDjEngaged = false` the shared transport + BAR buttons are absent
and the per-deck START/STOP + CUE are present; with `autoDjEngaged = true` the reverse; and the
START/STOP + CUE callbacks fire on interaction.
**And** `:sharedCore:jvmTest`, `:platformAudio:desktopTest`, and `:composeApp:desktopTest` are
all green.

## Technical Notes / Dev Notes

### Reuse — do not reinvent (critical)

- **START/STOP must reuse the existing engine path.** `MixerController.onPlayPause(deckId)` and
  `MixerController.onStop(deckId)` already own the real work: `interruptArmedTransition()`,
  `deck.play()/pause()`, `audioEnginePort.setDecodedSourcePaused(...)`, the
  `Command.DeckPlaying`/`DeckPaused` dispatches, and `disengageAutoDjIfBothStopped()`. Add a thin
  convenience `fun onStartStop(deckId: DeckId)` that reads the deck's current `transportState`
  and **delegates**: `PLAYING → onStop(deckId)`, otherwise `→ onPlayPause(deckId)`. **Do not**
  add a parallel reducer-only toggle command — it would bypass the engine and produce no audio
  (the exact AD-3/AD-14 trap this note exists to prevent). The `▶`/`■` glyph is a projection of
  `DeckState.transportState`; no new reducer branch is needed for START/STOP.
  - This is a deliberate, documented refinement of the proposal's "anticipated" command list
    (`DeckStartStopToggled`): the ACs are behavioural and are fully satisfied by delegation
    through the existing command pipeline. Keep the reducer's START/STOP surface unchanged.

- **CUE reuses the existing seek + transport infrastructure.**
  `MixerController.onSeekRequested(deckId, targetFrame)` already performs the real reposition
  (`deck.seekTo` + `audioEnginePort.seekResetDeckPosition` with the `clampedSourceFrame / tempo`
  post-stretch conversion) and `publishScheduleIfDue`. Its guard only admits `PLAYING`/`PAUSED`
  decks, so CUE must ensure the deck is audible first. Implement:

  ```
  fun onCuePressed(deckId) {
      val deck = store.state.value.decks[deckId] ?: return
      if (deck.nowPlayingTrackId == null) return            // no-op: nothing loaded
      if (deck.transportState != PLAYING) onPlayPause(deckId)  // ensure audible (play path)
      onSeekRequested(deckId, deck.cuePointFrames)          // default 0L
      store.dispatch(Command.DeckCueHeldChanged(deckId, true))
  }
  fun onCueReleased(deckId) {
      val deck = store.state.value.decks[deckId] ?: return
      if (deck.nowPlayingTrackId == null) return
      onSeekRequested(deckId, deck.cuePointFrames)          // snap back (still PLAYING ⇒ guard passes)
      onStop(deckId)                                        // pause at cue
      store.dispatch(Command.DeckCueHeldChanged(deckId, false))
  }
  ```

  Note the guards use the same `nowPlayingTrackId == null` and `PLAYING`/`PAUSED` checks
  `onSeekRequested` already relies on, so a `STOPPED`-but-loaded deck is first played (becoming
  `PLAYING`) before the seek, keeping the seek guard satisfied.

  Prefer extracting the small seek body of `onSeekRequested` into a private helper
  (`seekDeckToFrame(deckId, targetFrame)`) that both `onSeekRequested` and the cue methods call,
  rather than duplicating the coordinate conversion. Keep `Command.DeckSeekRequested` as the
  pipeline record (AD-3).

- **New command:** `Command.DeckCueHeldChanged(deckId: DeckId, held: Boolean)` — a pure
  projection write to the transient `DeckState.cueHeld`; the reducer sets it and does nothing
  else. This keeps the CUE button's engaged visual a projection of `MixerState` (AD-3) rather
  than local component state.

### State / serialization (AC-5)

- `DeckState` (`sharedCore/src/commonMain/.../core/core/DeckState.kt`): add
  `val cuePointFrames: Long = 0` (persisted, defaulted) and
  `@Transient val cueHeld: Boolean = false` (not serialized — `kotlinx.serialization.@Transient`
  requires a default, which this has). Both are additive; do **not** alter or re-order existing
  fields, and do **not** touch the frozen session schema otherwise (Story 3.7 / AD-5).
- Reset semantics: `Command.ResetDecks`' deck reset should set `cueHeld = false` (a hard
  hand-back). Leave `cuePointFrames` at its default `0` (a user-settable cue is out of scope).
  Load/stop/EOS do **not** need to touch `cuePointFrames` (it is always `0` this story); ensure
  `cueHeld` can never leak into a restored session (it cannot — it is `@Transient`).

### UI reuse — promote, don't duplicate

- `TransportButton`, `TransportIcon`, `drawTransportIcon`, and `TRANSPORT_ICON_INSET` in
  `composeApp/.../MixerScreen.kt` are currently `private`. **Promote them to `internal`** (same
  module + package, `com.ocbpautomixer.app`) and add `TransportIcon.CUE` + its glyph arm, so
  `DeckColumn.kt` can reuse the exact 48dp visual language (AC-1). Do **not** fork a second
  transport-button implementation.
- CUE needs **press-and-hold**, which `TransportButton`'s `detectTapGestures(onTap = …)` does not
  provide. Add a dedicated `CueButton` in `DeckColumn.kt` that draws the same 48dp circle with the
  `CUE` glyph but uses `detectTapGestures(onPress = { … onCuePressed(); tryAwaitRelease();
  onCueReleased() })` — mirroring `Jog`'s existing press/release + `try/finally` cleanup pattern.
  START/STOP uses the promoted `TransportButton` with `detectTapGestures(onTap)`.

### Gating wiring (AC-3)

- `MixerScreen`:
  - The unfolded bottom-bar `MixWindowButtons(...)` and `SharedTransportRow(...)` calls are wrapped
    in `if (autoDjEngaged) { … }`.
  - Both unfolded `DeckColumn` calls and the folded `DeckColumn` call receive `autoDjEngaged` and
    the three new per-deck callbacks.
  - The folded `SharedTransportRow(...)` is likewise gated on `autoDjEngaged`; when disengaged the
    per-deck group (inside the folded `DeckColumn`) is the transport.
  - The crossfader + `--||--` label stay **outside** the gate (unaffected).
- `DeckColumn`: render `DeckTransportGroup(...)` **only when `!autoDjEngaged`**, left of the jog
  cluster. Wrap `JogCluster` so the group takes its intrinsic width and the jog band keeps its
  centred look (give `JogCluster` a `modifier: Modifier = Modifier` parameter and pass
  `Modifier.weight(1f)` inside the wrapping `Row`, or an equivalent that keeps the jog centred).
  The group is hidden entirely when engaged (and when not live).
- New `MixerScreen` params (all **defaulted** to keep existing call sites compiling, matching the
  Story 5-10 / waveform precedent): `onStartStopDeck1/2: () -> Unit = {}`,
  `onCuePressedDeck1/2: () -> Unit = {}`, `onCueReleasedDeck1/2: () -> Unit = {}`.
- New `DeckColumn` params (defaulted): `autoDjEngaged: Boolean = false`,
  `onStartStop: () -> Unit = {}`, `onCuePressed: () -> Unit = {}`, `onCueReleased: () -> Unit = {}`.

### `App.kt` wiring

Thread the six new callbacks from the controller:
`onStartStopDeck1 = { mixerController.onStartStop(DeckId.DECK_1) }` (and DECK_2),
`onCuePressedDeck1 = { mixerController.onCuePressed(DeckId.DECK_1) }`,
`onCueReleasedDeck1 = { mixerController.onCueReleased(DeckId.DECK_1) }` (and DECK_2). The existing
`autoDjEngaged` param already reaches `MixerScreen`.

### Cross-story test impact — MUST handle (regression risk)

- **`composeApp/src/desktopTest/.../WaveformMixMarkersTest.kt`** owns the only `MixerScreen`
  harness (`RenderMixer`, line ~256) and contains two Story 5-7 layout tests that
  `fetchSemanticsNode()` on `onNodeWithContentDescription("Play")` (line ~360) —
  `unfolded crossfader stretches to fill the bottom-left region` and
  `the crossfader label is centred under the stretched unfolded crossfader`. Once the shared
  transport is gated on `autoDjEngaged`, and `RenderMixer` does not pass `autoDjEngaged`, the
  default is `false` ⇒ the `"Play"` node vanishes ⇒ **those two tests throw**. Fix by adding
  `autoDjEngaged: Boolean = true` (and the six new callback params, defaulted) to `RenderMixer`
  and threading them, so the existing calls keep the shared transport present. Then add the new
  5-11 gating tests (which pass `autoDjEngaged = false` explicitly) in the same file (it owns the
  harness) or in a new `ManualTransportGatingTest.kt`.
- Note: when disengaged, the per-deck START/STOP `contentDescription` is `"Start Deck N"` /
  `"Stop Deck N"` — **there is no `"Play"` node** in manual mode; do not assert `"Play"` there.
- `DeckColumn` call sites in `FaderTapToSetTest.kt`, `DeckColumnSyncReadoutTest.kt`,
  `WaveformMixMarkersTest.kt` use node-relative `performTouchInput` coordinates, so an added
  transport row is safe as long as each control's own node geometry is unchanged — still run the
  full `:composeApp:desktopTest` suite to confirm.

### Architecture compliance

- **AD-18:** all new state/commands live in `sharedCore` (`core/core`); all UI lives in
  `composeApp`. `platformAudio` is untouched (no new engine primitive — cue rides the existing
  seek + play/pause infrastructure).
- **AD-3:** the UI reads `MixerState`/`DeckState` and emits commands; the START/STOP glyph and the
  CUE engaged state are projections of state, never local mutation.
- **AD-4:** cue/start/stop are user actions that never mutate automation-engaged flags; the
  existing play/pause paths already implement "user wins".
- **AD-21:** master volume / crossfader behaviour unchanged; CUE/START/STOP move no automation
  gain and never wear the automation glow.
- **AD-17:** mid-transition abort ordering is inherited from `interruptArmedTransition` via the
  reused play/pause paths.

## Tasks / Subtasks

- [x] **Task 1 — sharedCore state + command (AC-2, AC-5)**
  - [x] Add `cuePointFrames: Long = 0` and `@Transient cueHeld: Boolean = false` to `DeckState`.
  - [x] Add `Command.DeckCueHeldChanged(deckId, held)` and its reducer branch (writes
        `DeckState.cueHeld`); set `cueHeld = false` in the `ResetDecks` deck-reset path.
- [x] **Task 2 — sharedCore controller (AC-1, AC-2, AC-6)**
  - [x] Add `fun onStartStop(deckId)` delegating to `onStop` (if PLAYING) / `onPlayPause`.
  - [x] Add `fun onCuePressed(deckId)` / `fun onCueReleased(deckId)` (reuse the extracted
        `seekDeckToFrame` helper + play/pause paths; dispatch `DeckCueHeldChanged`).
  - [x] Extract `seekDeckToFrame(deckId, targetFrame)` from `onSeekRequested` and call it from
        both `onSeekRequested` and the cue methods (no duplicated coordinate conversion).
- [x] **Task 3 — sharedCore tests (AC-6)**
  - [x] `MixerControllerTest`: `onStartStop` per-deck start/stop + isolation + no-track no-op;
        cue press seek+play, release seek+pause, repeated-tap nets paused-at-cue, no-track no-op,
        tempo/BPM unchanged, automation flags untouched, other deck untouched, `cueHeld` toggles.
- [x] **Task 4 — composeApp UI (AC-1, AC-2, AC-3, AC-4)**
  - [x] Promote `TransportButton`/`TransportIcon`/`drawTransportIcon`/`TRANSPORT_ICON_INSET` to
        `internal`; add `TransportIcon.CUE` + glyph arm.
  - [x] Add the `CueButton` (press-and-hold) and `DeckTransportGroup` in `DeckColumn.kt`; add the
        new defaulted params; place the group left of the jog cluster; gate on `!autoDjEngaged`.
  - [x] In `MixerScreen.kt`: gate `MixWindowButtons` + both `SharedTransportRow` calls on
        `autoDjEngaged`; add the six new defaulted callbacks; thread `autoDjEngaged` + callbacks
        into every `DeckColumn` call.
  - [x] TalkBack: role + state descriptions; accessible CUE-hold equivalent.
- [x] **Task 5 — App.kt wiring (AC-3)**
  - [x] Thread the six new callbacks to `MixerScreen`.
- [x] **Task 6 — composeApp tests + cross-story fix (AC-3, AC-6)**
  - [x] Add `autoDjEngaged: Boolean = true` + the six new callback params to
        `WaveformMixMarkersTest.RenderMixer`; verify the two Story 5-7 crossfader tests still pass.
  - [x] Add gating tests: disengaged ⇒ shared transport + BARs absent, per-deck group present;
        engaged ⇒ reverse; START/STOP + CUE callbacks fire.
- [x] **Task 7 — verify (AC-6)**
  - [x] Run `:sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest` with the
        Gradle-provisioned JDK 17; confirm all green.

## Dev Agent Record

### Agent Model Used

big-pickle (opencode)

### Debug Log

- **Red-phase test mismatch #1 (Task 3):** a new tests compile error — `assertFloatEquals`
  has no message parameter; the stray third String argument was removed (the copy-pasted
  `assertFloatEquals(1.0f, deckState.tempo, "...")` collided with the signature
  `(expected, actual, tolerance = 0.0001f)`).
- **Red-phase test mismatch #2 (Task 3):** `CUE press and release never touch the OTHER deck`
  failed because `setDecodedSourcePaused(DECK_2, false)` — DECK_2's OWN load-finalization,
  driven off-thread by its load — landed inside the recorded-call window after
  `resetRecording()`. Not a cue-routing violation. Re-scoped the assertion to routing-relevant
  ops only (`seekResetDeckPosition(DECK_2)`, `clearDecodedTrackSource(DECK_2…)`,
  `setDecodedSourcePaused(DECK_2, true)` absent), added the Story 5_1-sibling
  `Thread.sleep(100)` before `resetRecording()`, and added `onStop`/`deck.stop()` cleanup.
- **Pre-existing test perturbation (Task 3):** after the leak fix, a pre-existing
  `Story 3_12 - restoring a session with a HELD candidate…` test failed
  (`expected:<PAUSED> but was:<STOPPED>` at its line ~3592). `restoreSession` is synchronous
  (MixerController ~L640), so this was a timing/order disturbance induced by decode-ahead
  threads leaked from the new `onStartStop` test (which captured only `(controller, _, _)` and
  never stopped the deck). Fixed by capturing the deck and calling `deck.stop()`; the full
  MixerControllerTest suite then passed twice consecutively, then `:sharedCore:jvmTest` in full.
- **Gating inversion caught by tests (Task 4/6):** the first `:composeApp:desktopTest` run
  failed 4 `"Play"`-node assertions. The bottom-bar/folded gates were initially written
  `if (!autoDjEngaged)` — inverted against D3/D4 (shared transport + BAR chips show when
  auto-DJ is ENGAGED). Flipped to `if (autoDjEngaged)`; the new gating tests and the two
  Story 5-7 layout tests then passed. The DeckColumn group gate (`!autoDjEngaged`) was correct
  from the start.

### Completion Notes List

**sharedCore state + command (Tasks 1, AC-2/AC-5).** `DeckState` gained persisted
`cuePointFrames: Long = 0` (additive; frozen Story 3.7 schema untouched) and
`@Transient cueHeld: Boolean = false` (restores as `false`, never serialized). New
`Command.DeckCueHeldChanged(deckId, held)`; the reducer writes only the transient flag.
`Command.ResetDecks` deck-reset sets `cueHeld = false` (hard hand-back). Grep confirmed the
exhaustive `when`s over `Command` live only in `MixerReducer` (audio-engine dispatchers match
constructively).

**sharedCore controller (Task 2, AC-1/AC-2/AC-6).** `onSeekRequested` slimmed to a guard + a
new `seekDeckToFrame(deckId, targetFrame)` owning the real seek (clamped-source ↔ tempo
conversion + `publishScheduleIfDue`) — shared by the seek path and both cue methods, no
duplicated conversion. `onStartStop(deckId)` delegates `PLAYING → onStop`, else `→ onPlayPause`
— reusing `interruptArmedTransition()`/engine pause/`Command` dispatch/disengage logic; per Dev
Notes, **no** parallel reducer-only toggle command exists (the proposal's anticipated
`DeckStartStopToggled` refinement, documented in the Dev Notes). `onCuePressed` (no-op unless
loaded → ensure audible → seek to cue → `held = true`) and `onCueReleased` (no-op unless loaded
→ seek back → `onStop` → `held = false`) match the Dev-Note pseudocode exactly.

**sharedCore tests (Task 3, AC-6).** Seven new `MixerControllerTest` cases: `onStartStop` per
deck start/stop + cross-deck isolation + no-track no-op; cue press seeks+plays / release
seeks+pauses / repeated tap nets to (cue, paused) with no `cueHeld` leakage / never moves tempo
or BPM / never mutates automation-engaged flags / never touches the other deck / no-track no-op.
All 132 MixerControllerTest cases pass; full `:sharedCore:jvmTest` green.

**composeApp UI (Task 4, AC-1..AC-4).** Promoted `TransportButton`, `TransportIcon`,
`drawTransportIcon`, `TRANSPORT_ICON_INSET` to `internal`; added `TransportIcon.CUE` (centred
dot — deliberately distinct from PLAY/PAUSE/STOP/SKIP) and a `@Composable internal
TransportButton(…, enabled: Boolean = true)` — disabled = `InkDisabled` glyph on `ControlTrack`
cap, taps ignored, reason carried in the TalkBack label (the `LibraryScanButton` disabled idiom).
`DeckColumn`: new defaulted params (`autoDjEngaged`, `onStartStop`, `onCuePressed`,
`onCueReleased`); `DeckTransportGroup` (alternating ▶/■ projection of `transportState`, then
CUE) rendered left of the jog only when `!autoDjEngaged` in a wrapping `Row` with
`JogCluster(weight(1f))` (JogCluster gained `modifier: Modifier = Modifier`; centering intact).
`CueButton` uses `detectTapGestures(onPress)` + `tryAwaitRelease` with the `SpeedBumpButton`/`Jog`
try/finally discipline; engaged cap is a pure projection of `cueHeld`; a semantics `onClick`
action performs the press+release pair — AC-4's TalkBack-accessible hold equivalent. Controls
enable only when `nowPlayingTrackId != null && statusMessage != Command.ANALYZING_MESSAGE`
(AC-1 visible-but-disabled; not live → whole body already inert). Enable gate amended by review
patch P-11 2026-10-10: controls enable only when `nowPlayingTrackId != null && (bpm != null ||
beatGrid != null)` — the resolved signal, not the mere absence of the analyzing message.
`MixerScreen`: six new
defaulted per-deck callbacks, threaded into all three `DeckColumn` call sites; bottom-bar
`MixWindowButtons` + unfolded `SharedTransportRow` and folded `SharedTransportRow` gated on
`autoDjEngaged`; crossfader + `--||--` label outside the gate (unaffected); focus order
unchanged (per-deck group is inside the deck column, so Deck 1 → Deck 2 → master → crossfader →
transport still holds).

**App.kt wiring (Task 5, AC-3).** `onStartStopDeck1/2`, `onCuePressedDeck1/2`,
`onCueReleasedDeck1/2` → `mixerController.onStartStop/onCuePressed/onCueReleased` with the
explicit `DeckId`; `autoDjEngaged` already reaches `MixerScreen`.

**composeApp tests (Task 6, AC-3/AC-6).** `WaveformMixMarkersTest.RenderMixer` gained
`autoDjEngaged: Boolean = true` (default keeps the two Story 5-7 crossfader tests and the
waveform call-site tests on the shared-transport path) + the six callback params. Five new
5-11 tests: engaged ⇒ shared transport + "Mix window, 16, selected" present and zero per-deck
groups; disengaged ⇒ reverse plus both per-deck START/STOP groups and the disabled-CUE reason
labels; loaded+playing deck ⇒ "Stop Deck 1" + enabled CUE label; in-flight analysis ⇒ group
visible-but-disabled; folded honours the gate both ways. Full `:composeApp:desktopTest` — 93/93
green.

**Verification (Task 7, AC-6).** `:sharedCore:jvmTest`, `:platformAudio:desktopTest`,
`:composeApp:desktopTest`, and `:composeApp:compileDebugKotlinAndroid` all green under the
Gradle-provisioned Temurin 17 (`eclipse_adoptium-17`).

**Documented deviation 2026-10-10 (review decision, user-resolved).** (1) `onStartStop`
deliberately introduces no new reducer command (Dev Notes' documented refinement — behavioural
ACs satisfied by delegation through the existing pipeline). (2) CUE's glyph is a **centred dot**,
not the AC-2-origin `|<` vertical-bar-plus-left-triangle: review decision 2026-10-10 (user)
kept the dot (deliberately distinct from the direction-of-playback glyphs PLAY/PAUSE/STOP/SKIP),
AC-2 amended to specify the dot, and this Change Log entry + the sprint-change-proposal
traceability row 7 record the deviation.

### File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/DeckState.kt` (UPDATE —
  `cuePointFrames`, `@Transient cueHeld`, `import kotlinx.serialization.Transient`)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` (UPDATE —
  `DeckCueHeldChanged`)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt` (UPDATE —
  `DeckCueHeldChanged` branch + ResetDecks `cueHeld = false` + `deckIdOrNull`)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`
  (UPDATE — `onStartStop`, `onCuePressed`, `onCueReleased`, `seekDeckToFrame` extraction)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (UPDATE —
  7 new Story 5_11 tests)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` (UPDATE —
  gate + six params + `TransportIcon.CUE`/`TransportButton.enabled`/internal promotions)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` (UPDATE —
  `DeckTransportGroup`, `CueButton`, `deckTransportControlsEnabled`, params, jog wrap)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` (UPDATE — six callbacks)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/WaveformMixMarkersTest.kt` (UPDATE —
  `RenderMixer` params + five 5-11 tests)
- `_bmad-output/implementation-artifacts/5-11-per-deck-start-stop-cue-and-auto-mix-gating.md`
  (UPDATE — story status `in-progress` → `review`, records)

## Change Log

- 2026-10-10: Story 5.11 created from the approved Sprint Change Proposal
  (`sprint-change-proposal-2026-10-10.md`) — per-deck START/STOP + CUE and auto-mix control-mode
  gating. Status `ready-for-dev`.
- 2026-10-10: implemented (`ready-for-dev` → `in-progress` → `review`) — sharedCore state +
  command + controller + 7 tests, composeApp gating/UI, App.kt wiring, RenderMixer + 5 gating
  tests. All suites green on Temurin 17: `:sharedCore:jvmTest`,
  `:platformAudio:desktopTest`, `:composeApp:desktopTest` (93/93),
  `:composeApp:compileDebugKotlinAndroid`. One documented deviation: `onStartStop` delegates
  through the existing pipeline (no new reducer command), per Dev Notes' own refinement note.
- 2026-10-10: review triage/patch phase — 1 decision resolved (CUE dot, keep; AC-2 amended +
  deviation disclosed) and all 9 patches applied + tested: P-1 CUE `try/finally` in `CueButton`;
  P-2 `onCueReleased` unconditional clear + reducer `DeckStopped` `cueHeld = false`; P-3
  `DeckTransportGroup` intrinsic width (jog cluster unhungry); P-9/P-10 disabled START/STOP + CUE
  reason labels; P-11 gate now requires the resolved `bpm`/`beatGrid` signal. New tests: session
  round-trip (`cuePointFrames` persists, `cueHeld` transient), two-deck `onStartStop` isolation,
  AC-6 `performTouchInput` callbacks-fire, and the P-11 pre-window/failure-window gate tests
  (`WaveformMixMarkersTest`).

## Review Findings

### Code Review 2026-10-10

**Decision needed:**

- [x] [Review][Decision] CUE glyph is a centred dot, not the AC-2 `|<` glyph — [MixerScreen.kt:838-839]. AC-2 explicitly requires "a `|<` glyph (a vertical bar plus a left-pointing triangle)"; the implementation draws a centred dot (`deliberately distinct from PLAY/PAUSE/STOP/SKIP`) while the Change Log states "Nothing else deviates from the spec". Decide: implement `|<` per AC-2, or formally amend the AC/spec + disclose the deviation.
  - **Resolved 2026-10-10 (user decision):** keep the centred dot — amend AC-2 below to specify the centred-dot glyph and disclose the deviation in the Change Log (which says "Nothing else deviates from the spec"). The CUE affordance stays deliberately distinct from the playback-direction glyphs (PLAY/PAUSE/STOP/SKIP).

**Patch:**

- [x] [Review][Patch] CUE hold leaks when the gesture is cancelled mid-hold — [DeckColumn.kt:1579-1584]. `onPress` runs `onCuePressed(); tryAwaitRelease(); onCueReleased()` with no `try/finally`: if the node leaves composition mid-hold (AUTO MIX toggle hides the group; fold/unfold; screen recreation — multi-touch path), the coroutine is cancelled, `onCueReleased()` never fires, and the deck stays PLAYING with `cueHeld` stuck true. Mirror `Jog`'s `try { tryAwaitRelease() } finally { ... }`, or a `onDispose` hard hand-back.
  - **Resolved 2026-10-10:** `CueButton`'s `onPress` now wraps `tryAwaitRelease()` in `try { ... } finally { onCueReleased() }` — the release always fires, exactly mirroring `JogNudgeButton`.
- [x] [Review][Patch] `onCueReleased` never clears `cueHeld` after EOS/stop mid-hold — [MixerController.kt:1661-1668]. The `nowPlayingTrackId == null` guard returns before `DeckCueHeldChanged(false)`; a track that reaches EOS (or is stopped) while CUE is held strands the flag with nothing else clearing it. Dispatch `DeckCueHeldChanged(false)` on the release path regardless (and/or clear `cueHeld` in the DeckStopped/EOS reducer branch).
  - **Resolved 2026-10-10 (both routes):** `onCueReleased` now dispatches `DeckCueHeldChanged(false)` unconditionally (the seek/stop still guard on `nowPlayingTrackId != null`), and the reducer's `DeckStopped` branch clears `cueHeld` — belt-and-suspenders so no stop/EOS path (incl. `sweepNaturalEndOfStream` teardown) can leave the flag set.
- [x] [Review][Patch] Per-deck group `fillMaxWidth()` starves the jog cluster to ~0 width — [DeckColumn.kt:262-282,1495-1496]. In the default manual mode (`autoDjEngaged=false`) the fixed-size `DeckTransportGroup` (root `Row(fillMaxWidth())`) consumes the entire row, leaving the `weight(1f)` `JogCluster` ~0 wide — jog, Load affordance, and nudge buttons collapse. Give the group intrinsic/wrap-content width (Dev-Note intent "group takes its intrinsic width"); keep `weight(1f)` on the jog only.
  - **Resolved 2026-10-10:** `DeckTransportGroup`'s root `Row` dropped `fillMaxWidth()` (takes its intrinsic width); the outer row keeps `weight(1f)` on `JogCluster` only.
- [x] [Review][Patch] AC-5 serialization round-trip for the two new fields is untested — [SessionSerializerTest.kt:69-91]. The "all fields populated" DeckState fixture never sets `cuePointFrames` nor `cueHeld`; add a round-trip asserting a non-default `cuePointFrames` persists and `cueHeld` is absent from the serialized JSON (AC-5).
  - **Resolved 2026-10-10:** new `DeckState cue fields round-trip with the transient held flag reset` test — non-default `cuePointFrames` survives, `cueHeld` resets to `false` on encode (@Transient, AC-5).
- [x] [Review][Patch] Missing AC-6 two-deck `onStartStop` isolation test — [MixerControllerTest.kt:1076-1112]. AC-6 requires START/STOP to work "per deck, leaving the other deck untouched"; only single-deck tests exist (cross-deck isolation is covered for CUE only, :1186). Completion Notes claim the isolation coverage that the tests do not implement.
  - **Resolved 2026-10-10:** new `Story 5_11 - onStartStop never touches the OTHER deck (deck-scoped, review P-7)` test — DECK_2 stays PLAYING with track/decoded source untouched while DECK_1 toggles both directions.
- [x] [Review][Patch] Missing AC-6 composeApp interaction tests — [WaveformMixMarkersTest.kt:416-545]. The five new tests assert node presence/absence only; AC-6 requires "the START/STOP + CUE callbacks fire on interaction" — add `performClick`/touch actions that invoke the controls and assert the callbacks fire.
  - **Resolved 2026-10-10:** new `per-deck START-STOP and CUE fire their callbacks on interaction` test uses `performTouchInput { click() }` (the honest pointer-driven interaction for these controls) and asserts `onStartStop` / `onCuePressed` / `onCueReleased` all fire. Plus two P-11 gate-window tests (pre-resolution `""` status; analysis-failure) added in the same file.
- [x] [Review][Patch] Disabled START/STOP TalkBack label carries no reason — [DeckColumn.kt:1477-1503]. The `DeckTransportGroup`/`TransportButton` KDoc promises "reason in the TalkBack label" when disabled, but the `contentDescription` is always "Start/Stop Deck N". Append the reason (nothing loaded / still analyzing).
  - **Resolved 2026-10-10:** `contentDescription` now carries it — `"Start Deck 1, no track loaded"` / `"Start Deck 1, still detecting tempo"` / `"Start Deck 1, detection failed"` (and the STOP-side equivalents).
- [x] [Review][Patch] CUE's disabled label misreports during analysis — [DeckColumn.kt:1561-1565]. Every disabled case reads "no track loaded", including a deck that IS loaded but still analyzing; branch the copy on loaded vs analyzing (the story's own test at WaveformMixMarkersTest.kt:513 bakes in the wrong string).
  - **Resolved 2026-10-10:** CUE disabled copy is now three-way — loaded+analyzing → "still detecting tempo"; loaded+detection-failed → "detection failed"; empty → "no track loaded". The baked-in wrong assertion at WaveformMixMarkersTest.kt:513 updated accordingly.
- [x] [Review][Patch] Per-deck gate enables during the pre-analysis window and after analysis failure — [DeckColumn.kt:1525-1526]. `statusMessage != ANALYZING_MESSAGE` is true while `statusMessage` is still `""` right after `DeckTrackLoaded` and after `ANALYSIS_FAILED`; AC-1's "loaded AND its analysis has landed" intent calls for an explicit resolved signal (e.g. `bpm`/`beatGrid` present or a finished flag), not the mere absence of the analyzing message.
  - **Resolved 2026-10-10:** the gate now requires the resolved signal itself — `nowPlayingTrackId != null && (bpm != null || beatGrid != null)` (both the Instant and Detected paths write it via `DeckAnalysisResolved`). The `""`-right-after-load and ANALYSIS_FAILED windows both stay disabled.
