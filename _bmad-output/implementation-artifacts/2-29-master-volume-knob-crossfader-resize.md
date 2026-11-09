---
baseline_commit: f486b6a
---

# Story 2.29: Master volume knob + crossfader resize

Status: done

> **Architect review recommended before implementation** — the master knob is a novel custom
> composable; the bottom-bar rework changes focus order semantics (UX-DR23) and the crossfader's
> touch area. Flagged in `sprint-change-proposal-2026-09-14.md` §4.3.

## Story

As a user,
I want master volume as a rotary knob in the top toolbar and a beefier crossfader,
so that the surface is easier to read and grab (requests 8, 9).

## Context (why this story exists — not in epics.md)

Filed via `sprint-change-proposal-2026-09-14.md` (approved). User-reported (2026-09-14):

- Request 8: move master volume from the bottom bar (beside the crossfader) to a rotary knob on
  the left side of the top toolbar row (the row containing the Scan Library button).
- Request 9: make the crossfader taller (more grab surface) and visually weighty.

Master volume remains **user-only** (AD-21, UX-DR10) — the knob never wears the automation glow.
The knob is not rendered folded (UX-DR20 folded content excludes master volume).

## Acceptance Criteria

1. **Given** the top toolbar row (the unfolded `Row` containing `LibraryScanButton`), **when** it
   renders, **then** a new `MasterVolumeKnob` composable appears left-aligned (before the Scan
   Library button). The knob replaces the `MasterVolumeFader` call entirely: the bottom-bar
   `Row` (which now holds `Crossfader`, `MixWindowButtons`, `SharedTransportRow` only) drops
   `MasterVolumeFader` from `MixerScreen.kt:216`.
2. **Given** the knob, **when** it renders, **then** it is a circular knob with a tick/indicator
   line showing the current rotation. Rotation sweep is 270°: 0 at 6 o'clock (minimum,
   `masterVolume = 0.0f`) → 10 at 3 o'clock (maximum, `masterVolume = 1.0f`), passing through 12
   o'clock as midpoint (= 5, `masterVolume = 0.5f`). Below the knob a numeric readout shows the
   value 0–10 at one decimal (e.g. "0.0", "5.0", "10.0").
3. **Given** the knob gesture, **when** the user drags horizontally, **then** the knob rotates:
   drag-left decreases, drag-right increases, drag delta mapped proportionally across the full
   270° sweep. Drag uses the same `TAP_TO_SET_TOUCH_SLOP` (8.dp) convention to distinguish tap
   vs drag. A vertical drag does nothing (horizontal-drag semantics only).
4. **Given** the knob, **when** the user double-taps it, **then** it toggles between `0.0f` and the
   last non-zero value (remembered as `1.0f` initially, updated on every non-zero change). On
   toggle, `Command.MasterVolumeChanged(newValue)` is dispatched (the existing wired command).
5. **Given** the knob, **when** masterVolume changes (by user, or by restore), **then** the
   indicator/ring glow intensity scales with the current value — `alpha = 0.3f + 0.7f *
   value.coerceIn(0f, 1f)` (dim at 0f, full brightness at 1f). Indicator uses `ink-primary`; at
   0.0f the knob is dim, at 1.0f fully bright. Flat tonal layering only — no shadow.
6. **Given** the bottom bar, **when** `MasterVolumeFader` is removed, **then** the bottom-bar
   `Row` contains only `Crossfader(weight(1f))`, `MixWindowButtons`, and `SharedTransportRow`.
   The crossfader occupies the freed left slot (takes the width vacated by the master fader).
7. **Given** the crossfader, **when** it renders, **then** the visual track height increases from
   the current 12dp to **60dp** (a visible horizontal band). The touch-target height matches the
   track (the `Box` wrapping the track grows to 60dp tall). The crossfader stays horizontal; the
   touch area is now comparable to the fader cluster's weight (request 9). Folded view unchanged —
   swipe-up recall + generous auto-hide.
8. **Given** the keyboard/accessibility surface, **when** the knob is focused, **then** TalkBack
   announces the role + value (e.g. "Master volume, 5.0") and the knob remains operable.

## Tasks / Subtasks

- [x] **Task 1: New `MasterVolumeKnob` composable** (AC: 1-5, 8)
  - [x] `composeApp/.../app/MasterVolumeKnob.kt` (new file) — `@Composable fun
    MasterVolumeKnob(value: Float, onValueChange: (Float) -> Unit, modifier: Modifier = Modifier)`.
  - [x] Circular 48dp-visual knob inside a 48dp touch target: `drawBehind` for the 270° radius+tick
    (using degrees→radians math: angle = -90f + value * 270f from 6 o'clock baseline), glow alpha
    scaling per AC-5.
  - [x] Horizontal drag: `pointerInput` with `detectDragGestures` on the horizontal axis; convert
    accumulated horizontal px to a 0–1 value over the 270° sweep; dispatch `onValueChange`.
  - [x] Double-tap: `detectTapGestures(onDoubleTap = { ... })` toggling 0.0f ↔ last non-zero
    (remembered via `remember { mutableStateOf(1.0f) }`, updated in the drag path when non-zero).
  - [x] `contentDescription = "Master volume, ${value * 10f}"` (one decimal). `ModelRole`: Button.
  - [x] Pure helper `fn` for the readout text (e.g. `volumeReadoutText(value: Float): String` →
    "0.0".."10.0") so `composeApp` desktopTest can test it without a Compose harness; helper
    `fn` for glow alpha too.
- [x] **Task 2: MixerScreen rework** (AC: 1, 6)
  - [x] `MixerScreen.kt` — top toolbar `Row` (currently `Arrangement.End`): rework to
    `Arrangement.SpaceBetween` (knob leading, Scan Library trailing), render `MasterVolumeKnob`
    in the leading slot.
  - [x] Remove `MasterVolumeFader(value = masterVolume, ...)` from the bottom bar (`MixerScreen.kt:216`).
  - [x] Keep the remaining bottom-bar declaration order: `Crossfader(weight(1f))`, `MixWindowButtons`,
    `SharedTransportRow` — and note that `MasterVolumeFader` was cleaned of its `Text("Master")`
    label in Story 2-28 (the fader is now deleted entirely here).
- [x] **Task 3: Crossfader height** (AC: 7)
  - [x] `composeApp/.../app/Crossfader.kt` — change the visual track height 12dp → 60dp (lines
    ~158-166) and the touch-height container to match (currently 48dp `Box` at ~72-73 → 60dp).
    Keep `TAP_TO_SET_TOUCH_SLOP` and tap-to-set semantics unchanged.
- [x] **Task 4: Verification**
  - [x] `.\gradlew.bat :composeApp:desktopTest` → BUILD SUCCESSFUL (new pure-helper tests; any
    `FaderTapToSetTest`/UI-surface call sites updated for the removed `MasterVolumeFader`).
  - [x] `.\gradlew.bat :sharedCore:jvmTest` → BUILD SUCCESSFUL (no sharedCore change expected; run
    for regression).

## Dev Notes

### Files

- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MasterVolumeKnob.kt` (NEW)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` (UPDATE — top toolbar
  `Arrangement` + knob call; remove bottom-bar `MasterVolumeFader` line at ~216)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/Crossfader.kt` (UPDATE — track/touch height)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/` (NEW pure tests — e.g.
  `MasterVolumeKnobTest.kt` for readout/alpha helpers)

### Token/architecture guardrails

- Master volume **never** wears the automation glow (AD-21/UX-DR10). The knob's glow is the value
  brightness only — never `AccentActive`.
- No new state field: `masterVolume` stays in `MixerState` and routes through the existing
  `Command.MasterVolumeChanged` → `MixerReducer` path used by the old fader. `App.kt` wiring for
  `onMasterVolumeChanged` is unchanged (still passed from `MixerScreen` → `App` → `MixerController`).
- Focus order stays Deck 1 → Deck 2 → master → crossfader → transport (UX-DR23): the knob must be
  declared before `Crossfader` in the composition when it's part of the unfolded layout. Since the
  knob is now in the top toolbar, this order is satisfied by declaration order (top toolbar precedes
  the bottom bar). Note this in the code review so a future reorder doesn't silently break the
  TalkBack order.

### Interaction with the dirty working tree (carry-over)

No `composeApp` files are dirty in the carry-over tree (only `sharedCore` + `MainActivity.kt`).
`MainActivity.kt` is dirty but unrelated to this story's files.

### Coverage boundary (honest)

- No on-device/human-ear pass this session — knob geometry and crossfader height are verified by
  pure-helper math tests + compile + UI-surface tests (project standing pattern; human visual pass
  deferred to the next batch parity spot-check).

## Dev Agent Record

### Agent Model Used

opencode (big-pickle) — create-story pass, 2026-09-14. Dev pass: opencode (claude-sonnet-5), 2026-09-14.

### Debug Log References

Implemented fresh — confirmed no `composeApp` carry-over conflict existed at session start
(matching this story's own Dev Notes), and none was introduced.

**Design deviation, disclosed (AC-2's "12 o'clock exact midpoint" claim):** a UNIFORM 270°
rotary sweep cannot literally place all three named clock positions where AC-2 asks — 6 o'clock
to 12 o'clock is inherently 180° of arc and 12 o'clock to 3 o'clock is inherently 90° of arc
(fixed geometric facts about a circle), which sum to the correct 270° total but are NOT a
135°/135° split. A single linear angle-to-value relationship (`knobAngleDegrees`) therefore
reaches 12 o'clock at `value ≈ 0.667`, not `0.5`. I prioritized the literal, mutually consistent
endpoints (0f → 6 o'clock, 1.0f → 3 o'clock, exactly 270° total, one continuous clockwise sweep)
and a UNIFORM rotation rate (matching how every real physical rotary knob behaves — a piecewise
mapping that forces 12 o'clock to land at the exact numeric midpoint would make the knob rotate
at two different rates across the drag, a worse feel) over the imprecise "midpoint" wording. The
sweep still genuinely passes through 12 o'clock along the way (at `value ≈ 0.667`), just not at
the numeric halfway point. Fully disclosed in `knobAngleDegrees`' own KDoc and covered by a
dedicated test (`knobAngleDegrees passes through 12 o'clock (270 deg) partway through the sweep`).

**Also deviated from the Dev Notes' own suggested implementation techniques** (not the ACs
themselves) in two places, matching this project's own established precedent (Story 2.28's
`EqFader` double-tap made an identical class of deviation for an identical reason):
- Used a hand-rolled `awaitPointerEventScope` drag+double-tap loop (this file's own established
  convention, matching `EqFader`/`Crossfader`/the old `MasterVolumeFader`) instead of
  `detectDragGestures`/`detectTapGestures` as separate composed gesture detectors — consistent
  with every other custom control in this codebase, and avoids the exact multi-`pointerInput`-
  block interference risk `EqFader`'s own Story 2.28 KDoc documents.
- The double-tap timing state (`lastTapUpTimeMs: Long?`, `null`-sentinel) is the identical fix
  `EqFader` needed after a real bug was found in that story's own dev pass (a `0L` sentinel
  collides with a fresh gesture-clock's own near-zero start) — applied here proactively from the
  start rather than discovered via a failing test again.

### Completion Notes List

- AC-1 (knob placement): verified — `MasterVolumeKnob` renders in the top toolbar row, left side,
  directly after `ResetDecksButton` (Story 2.27's own leading-slot chip) and before the
  Scan-Library cluster; the bottom-bar `MasterVolumeFader` call is removed entirely (the
  component itself was deleted — `MasterVolumeFader.kt` no longer exists).
- AC-2 (knob geometry + readout): verified with the disclosed deviation above — `volumeReadoutText`
  renders "0.0".."10.0" one-decimal readouts; `knobAngleDegrees` implements the literal
  0f→6oclock/1.0f→3oclock/270°-total contract.
- AC-3 (drag gesture): verified — horizontal-only accumulated delta drives both the slop-crossing
  test (`abs`, never `hypot`) and the value math; a purely vertical drag delivers nothing
  (new `masterVolumeKnob_verticalDrag_doesNothing` test).
- AC-4 (double-tap toggle): verified — toggles `0.0f` ↔ the last non-zero value (tracked via a
  `LaunchedEffect(value)` updating `lastNonZero` whenever the incoming value is non-zero); a
  single tap with no follow-up delivers nothing (no tap-to-set contract, matching `EqFader`'s
  post-Story-2.28 gesture, not the old fader's).
- AC-5 (glow): verified — `knobGlowAlpha` linearly scales `0.3..1.0`; the indicator line's color is
  `UiColors.InkPrimary` at that alpha — never `AccentActive`/any automation-glow token, since
  master volume has no `automationEngaged` flag at all by design (AD-21).
- AC-6 (bottom bar): verified — the bottom-bar `Row` now contains only the `Crossfader`+"--||--"
  `Column`, `MixWindowButtons`, and `SharedTransportRow`.
- AC-7 (crossfader height): verified — both the outer touch-target `Box` and the inner visual
  track/fill grew from 48dp/12dp to a uniform 60dp; `widthPx`/drag-value math untouched (keyed
  off width only).
- AC-8 (accessibility): verified — `contentDescription = "Master volume, $readout"` (e.g. "Master
  volume, 5.0"), `role = Role.Button`, plus a `semantics { onClick { ... } }` handler so a
  TalkBack double-tap while focused genuinely toggles the value (TalkBack does not replay raw
  touch coordinates — this project's own established pattern for custom-gesture controls, e.g.
  `DeckColumn.kt`'s `Jog`).
- Verification: `:composeApp:desktopTest` and `:sharedCore:jvmTest` both BUILD SUCCESSFUL, fresh
  (`--rerun-tasks`). `FaderTapToSetTest.kt`'s 2 `MasterVolumeFader` tests (tap-to-set, drag) were
  removed (the component no longer exists) and 4 new `MasterVolumeKnob` gesture tests added
  (drag-right, vertical-drag-no-op, double-tap-toggle, single-tap-no-op); new
  `MasterVolumeKnobTest.kt` (6 tests) covers the 3 pure helper functions including the disclosed
  geometry deviation.
- Coverage boundary carried forward from Dev Notes: no on-device/human-ear or human-visual pass
  this session — verified by construction + compile + the shared desktopTest/jvmTest suites only.
- No commit made this session (git policy: only commit on explicit request). This story's own
  Dev Notes confirmed no `composeApp` carry-over conflict existed at session start; that remains
  true — every file this story touched (including the deletion of `MasterVolumeFader.kt`) is a
  clean, story-scoped diff.

### File List

- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MasterVolumeKnob.kt` (NEW)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MasterVolumeFader.kt` (DELETE — superseded entirely by `MasterVolumeKnob`)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` (UPDATE)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/Crossfader.kt` (UPDATE)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/MasterVolumeKnobTest.kt` (NEW)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/FaderTapToSetTest.kt` (UPDATE — removed 2 `MasterVolumeFader` tests, added 4 `MasterVolumeKnob` gesture tests)
- `_bmad-output/implementation-artifacts/2-29-master-volume-knob-crossfader-resize.md` (UPDATE)
- `_bmad-output/implementation-artifacts/sprint-status.yaml` (UPDATE)

## Change Log

- 2026-09-14: story created via `bmad-create-story` from approved
  `sprint-change-proposal-2026-09-14.md` §4.3. Corrected note: `MasterVolumeFader` lives in the
  bottom bar (`MixerScreen.kt:216`), not the top toolbar — the knob is added to the top toolbar row
  and the fader is removed from the bottom bar.
- 2026-09-14: dev pass — implemented all 3 tasks: new `MasterVolumeKnob` composable (rotary
  drag + double-tap-toggle + value-brightness glow), relocated into the top toolbar row beside
  Reset Decks, `MasterVolumeFader.kt` deleted entirely (superseded), `Crossfader` track/touch
  height grown 12dp/48dp → 60dp uniform. Disclosed a geometric deviation from AC-2's literal
  "12 o'clock exact midpoint" wording (mathematically impossible under a uniform 270° sweep;
  prioritized consistent endpoints + uniform rotation feel instead — see Dev Agent Record). 10 new
  tests (`MasterVolumeKnobTest.kt` ×6, `FaderTapToSetTest.kt` +4/-2). `:composeApp:desktopTest` +
  `:sharedCore:jvmTest` fresh (`--rerun-tasks`) and green. Status → review. No commit made.
- 2026-11-09: closed review → done by owner decision — the AC-2 12-o'clock midpoint deviation is
  ACCEPTED as disclosed (uniform 270° sweep kept; no piecewise mapping requested). See Review
  Findings for the full resolution record.

### Review Findings (2026-10-28)

- [x] [Review][Decision] AC-2 12 o'clock midpoint is not met — The uniform 270° sweep reaches 12 o'clock at value ≈0.667, not 0.5 as AC-2 states (this deviation is disclosed). The owner needs to accept the deviation and amend the AC, or ask for a piecewise mapping. RESOLVED 2026-11-09 (owner): accepted the disclosed deviation — uniform sweep kept, no piecewise mapping.
- [x] [Review][Defer] Double-tap after a restored 0 volume jumps to full volume [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MasterVolumeKnob.kt:151] — deferred, matches AC-4 as written ("1.0f initially"). lastNonZero is not persisted, so after a restore at 0 the first toggle goes to 10.0 at full volume.
- Dismissed: AC-7 crossfader 60dp height was later superseded by Story 5.7 (30dp drawn band); AC-1/3/4/5/6/8 were verified at HEAD.