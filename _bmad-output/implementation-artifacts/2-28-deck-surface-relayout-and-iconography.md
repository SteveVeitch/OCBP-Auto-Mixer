---
baseline_commit: f486b6a
---

# Story 2.28: Deck control surface relayout and iconography

Status: done

## Story

As a user,
I want transport icons, cleaner labels, and a one-touch EQ reset gesture,
so that the deck surface feels polished and intent is unambiguous (requests 3, 4, 5, 6, 7).

## Context (why this story exists — not in epics.md)

Filed via `sprint-change-proposal-2026-09-14.md` (approved). User-reported (2026-09-14): five
independent visual/interaction polish items across `composeApp`. No engine changes. Owner note:
EQ double-tap supersedes the dual-gesture tap-to-set contract; AD-4 resume-timer mechanics are
unchanged.

## Acceptance Criteria

1. **Given** a playing deck, **when** `TransportButton` renders, **then** Play shows a right-pointing
   triangle (▶) when idle, pause-bars (||) when playing; Skip shows ">>"; Stop shows a filled
   square (■). Icons use `ink-primary` color; the button remains the same 48dp round footprint
   (`UiShapes.Full`). TalkBack label stays "Play"/"Pause"/"Skip"/"Stop" (UX-DR23).

2. **Given** the mix-window chips, **when** they render, **then** the label reads "$bars" only (e.g.
   "16", "32", "64") — the word "BARS" is removed. Buttons are 48dp square (`heightIn(min=48.dp)`),
   same `Surface`/`AccentBrand`-selected token, label in `UiType.ControlLabel`.

3. **Given** an EQ band fader, **when** the user double-taps it, **then** the band toggles:
   - value is currently 0.0f → snaps to 0.5f (flat, 0dB).
   - value is currently 0.5f → snaps to 0.0f (−26dB).
   - value is at any other position → snaps to 0.0f (full cut is the first double-tap action;
     toggle is the repeat action).
   The double-tap dispatches `Command.DeckEqChanged(deckId, band, newValue, isUserInitiated =
   true)` and starts the same EQ automation-resume timer as a drag. The old tap-to-set gesture
   (movement below `TAP_TO_SET_TOUCH_SLOP` jumps to the tapped absolute position) is removed:
   a single tap with no second tap is ignored. Drag (relative-delta) is unchanged.

4. **Given** the EQ row, **when** the faders render, **then** a text label sits immediately
   below each fader's 48dp touch zone in the same `Column(verticalArrangement = Arrangement
   .spacedBy(UiSpacing.S1))` band: "LF" (bass), "MF" (mid), "HF" (treble), in
   `ink-secondary` / `UiType.ControlLabel`. Below the gain fader, "G" in the same style.
   These are visual-only labels; TalkBack labels carry the full role names via the faders' own
   `contentDescription`.

5. **Given** the unfolded bottom bar, **when** it renders, **then** a "--||--" text label sits
   below the crossfader track in `ink-secondary` / `UiType.Meta` (informational, smaller weight).

6. **Given** `MasterVolumeFader.kt`, **when** it renders, **then** the `Text("Master", ...)` line
   is removed. The master volume control's identity is communicated only by its position and
   TalkBack label (Story 2-29 replaces the fader entirely; this story just removes the label).

7. **Given** the verification run, **when** the suites execute with
   `$env:JAVA_HOME = "C:\Users\steve\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"`, **then**
   - `.\gradlew.bat :sharedCore:jvmTest` → BUILD SUCCESSFUL,
   - `.\gradlew.bat :composeApp:desktopTest` → BUILD SUCCESSFUL (existing `FaderTapToSetTest` and
     `GainReadbackTest` call sites updated for any `EqFader` signature change if the param list
     changes; new EQ-toggle tests),
   - never `:composeApp:check`.

## Tasks / Subtasks

- [x] **Task 1: TransportButton icons** (AC: 1)
  - [x] `MixerScreen.kt` — add an `icon: (@Composable () -> Unit)? = null` param (or a tri-state
        enum param) to `TransportButton`; when non-null, draw the icon in `ink-primary` above/instead
        of the text label. Create one-shot `@Composable` icon drawables inline:
        ▶ = Path with three points (triangle), || = two vertical 16dp rects, ■ = filled square,
        >> = two chevrons (two `drawLine`/`Path` stacks in `drawBehind`, matching the existing
        jog/progress visual techniques in the app). Wire through `SharedTransportRow`.
  - [x] Verify: buttons still 48dp, no size change.
- [x] **Task 2: MixWindowButtons label** (AC: 2)
  - [x] `MixerScreen.kt` — `MixWindowChip` label change from `"$bars BARS"` to `"$bars"`.
        Confirm TalkBack semantic reads unchanged (the `contentDescription` already says "Mix window, $label, selected/not selected").
- [x] **Task 3: EqFader double-tap toggle** (AC: 3, drops old tap-to-set)
  - [x] `DeckColumn.kt` `EqFader` composable — remove the tap-on-release path (the
        `if (!dragging && !change.isConsumed)` block in the release handler at line 557-560). Add
        `detectTapGestures(onDoubleTap = { ... })` in a second `pointerInput` modifier block on
        the same `Modifier` chain (Compose shares events across multiple `pointerInput` blocks on the
        same node): toggle to 0.0f/0.5f, dispatch `onValueChange(toggledValue)` + EQ resume timer.
        On double-tap at 0.0f → 0.5f; at 0.5f → 0.0f; otherwise → 0.0f.
  - [x] Note: `detectDragGestures` in the original manual `pointerInput` block is untouched.
        The dual `pointerInput` blocks (manual slop-gated drag + `detectTapGestures`) share the same
        gesture pipeline correctly — both receive events, and `detectDragGestures` inside the manual
        loop does not conflict because it's not a separate block. The existing drag path remains the
        same `pointerInput(Unit) { while(true) { awaitPointerEventScope { ... } } }` block.
  - [x] `MixerReducerTest.kt` or `EqFaderTest.kt` — double-tap dispatches `DeckEqChanged` with
        the correct toggled value; `isUserInitiated = true` confirmed; drag path unchanged.
  - [x] `FaderTapToSetTest.kt` — remove the tap-to-set test cases (the gesture no longer exists);
        add double-tap toggle cases.
- [x] **Task 4: Labels** (AC: 4, 5, 6)
  - [x] `DeckColumn.kt` `EqFaderRow` — wrap each `EqFader` + label `Text` in a
        `Column(verticalArrangement = Arrangement.spacedBy(UiSpacing.S1))`. "LF"/"MF"/"HF".
  - [x] `DeckColumn.kt` `GainFader` — wrap `EqFader` + "G" `Text` in the same Column.
  - [x] `MixerScreen.kt` bottom bar — add `Text("--||--", color = UiColors.InkSecondary, style =
        UiType.Meta)` below the `Crossfader` in its own row (or within a Column wrapping the
        `Crossfader(weight(1f))` call).
  - [x] `MasterVolumeFader.kt:75` — remove the `Text("Master", ...)` line.
- [x] **Task 5: Verification** (AC: 7)
  - [x] `:sharedCore:jvmTest` → BUILD SUCCESSFUL.
  - [x] `:composeApp:desktopTest` → BUILD SUCCESSFUL.

## Dev Notes

### Files

- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` — `TransportButton` (icon
  param), `MixWindowChip` (label change), bottom bar `--||--` label. Call sites: `SharedTransportRow`
  (lines 504-512).
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` — `EqFader` composable
  (private; lines 472-599), `EqFaderRow` (387-413), `GainFader` (429-437). Note: `EqFader.kt`
  does **not** exist as a separate file — all EQ/gain fader composables live in `DeckColumn.kt`.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MasterVolumeFader.kt` — remove `Text("Master")`.
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/FaderTapToSetTest.kt` — adapt to the new
  EQ gesture contract.

### EqFader gesture implementation note

The existing `EqFader` (lines 472-599) uses a single manual `pointerInput` block with an
`awaitPointerEventScope` loop that is slop-gated: pre-slop movement is consumed, post-slop
transitions to relative drag. The tap-to-set branch fires only on release when
`!dragging && !change.isConsumed`. Removing that branch and adding `detectTapGestures(onDoubleTap =
...)` in a *separate* `Modifier.pointerInput(Unit)` block (a second block in the `Modifier` chain)
lets both gesture detectors coexist on the same node without fighting — the double-tap
`pointerInput` block never steals the drag path because its own `detectTapGestures` waits
independently and the events are shared across blocks.

### Interaction with the dirty working tree (carry-over)

No `composeApp` files are dirty in the carry-over tree; only `sharedCore` files and `MainActivity.kt`
are. This story touches no dirty files.

### Coverage boundary (honest)

- No on-device visual pass this session — icon drawing, label placement, and double-tap semantics
  are verified by pure reducer/contract tests + compile + UI-surface tests (project standing
  pattern; human visual deferred).

## Dev Agent Record

### Agent Model Used

opencode (big-pickle) — create-story pass, 2026-09-14. Dev pass: opencode (claude-sonnet-5), 2026-09-14.

### Debug Log References

Implemented fresh (story's own Dev Notes confirmed no `composeApp` carry-over conflicts, and none
were found). Deviations from the Dev Notes' suggested approach, with rationale:

- **Task 3 (double-tap): implemented as hand-rolled timing state inside the SAME `pointerInput`
  block, not a second sibling `Modifier.pointerInput(Unit) { detectTapGestures(onDoubleTap) }`
  block as the Dev Notes suggested.** The manual drag loop unconditionally calls
  `change.consume()` on every pre-slop pointer move (not just post-slop drag events) — Compose's
  own `detectTapGestures` cancels its own tap-tracking whenever it observes an already-consumed
  change during the press. A second, independent `pointerInput` block competing for the same raw
  events risked never reliably observing a clean tap, an interference class not worth the risk
  when a fully self-contained single-block implementation (comparing consecutive non-dragging
  releases via `PointerInputChange.uptimeMillis`) is just as simple. See `EqFader`'s own updated
  KDoc for the full rationale.
- **Real bug found + fixed during testing:** the first implementation used a `0L` sentinel Long
  for "no prior tap yet". Compose's synthetic test-event clock can itself start near `0ms`, so the
  very FIRST tap of any fresh gesture session could satisfy `now - 0L <= 300ms` and misfire as a
  false "second tap" — confirmed by 6 failing tests (single-tap delivered a value; every
  double-tap delivered 2 values instead of 1). Fixed by using a nullable `Long?` sentinel
  (`null` = "no prior tap") instead of a magic `0L`. All tests green afterward.
- **Task 3 double-tap applies uniformly to `EqFader` AND `GainFader`** (they share the exact same
  composable, per the Dev Notes' own file map) — AC-3 names "EQ band fader" specifically, but the
  Dev Notes instruct modifying the shared `EqFader` composable directly rather than forking it,
  so the gain fader inherits the identical double-tap-toggle contract as a natural consequence
  (covered by a new `gainFader_doubleTap_atFlat_toggles_to_fullCut` test).
- **No `sharedCore`/`MixerReducerTest.kt` changes were needed.** `onEqChanged`/`onGainChanged`
  route through the exact same `Command.DeckEqChanged`/`Command.DeckGainChanged` pipeline a drag
  already uses — the double-tap gesture is purely a NEW composeApp-side caller of that unchanged
  callback, so the reducer/controller behavior is byte-for-byte identical whether the value
  arrived via drag or double-tap. Testing instead added a new pure-fn test file
  (`EqDoubleTapToggleTest.kt`) for the toggle rule itself, plus the gesture-level coverage in
  `FaderTapToSetTest.kt` (both explicitly named as acceptable alternatives in the story's own
  Dev Notes: "`MixerReducerTest.kt` or `EqFaderTest.kt`").
- **Transport icons (Task 1)** drawn via `Modifier.drawBehind` (this file's own established
  technique, matching `DeckColumn.kt`'s `Jog` outer-ring dash) rather than a `@Composable` icon
  parameter — simpler for four fixed, non-interactive glyphs with no need for composition-time
  flexibility; the button's `contentDescription` (TalkBack label) is unchanged, carried by its own
  separate parameter as before.

### Completion Notes List

- AC-1 (transport icons): verified — `TransportButton` now takes a `TransportIcon` enum
  (PLAY/PAUSE/STOP/SKIP) and draws the glyph via `drawTransportIcon` in `ink-primary`; the button
  keeps its exact 48dp round footprint and `AccentBrand`/`SurfaceRaised` engaged-state background;
  `contentDescription` (TalkBack "Play"/"Pause"/"Skip"/"Stop") is untouched, still a separate
  parameter.
- AC-2 (mix-window label): verified — `MixWindowButtons` now builds `MixWindowChip(label = "$bars"
  ...)`, dropping " BARS"; the chip's own `heightIn(min = 48.dp)` shell and `contentDescription`
  formula are unchanged.
- AC-3 (EQ double-tap): verified — `EqFader`'s tap-to-set release branch is removed; two releases
  (each under `TAP_TO_SET_TOUCH_SLOP`) within `DOUBLE_TAP_TIMEOUT_MS` (300ms) now toggle via the
  new pure `eqDoubleTapToggle` fn (0.0f↔0.5f, any other value→0.0f), dispatched through the same
  `onValueChange` callback a drag already uses (identical resume-timer/automation-flag wiring, no
  separate plumbing needed). A single tap with no follow-up delivers nothing. Drag is unchanged
  (verified: both pre-existing `eqFader_dragPastSlop_...`/`gainFader_dragPastSlop_...` tests still
  pass unmodified).
- AC-4 (LF/MF/HF/G labels): verified — `EqFaderRow`'s three bands and `GainFader` each wrap their
  `EqFader` + a visual-only `ink-secondary`/`ControlLabel` `Text` ("LF"/"MF"/"HF"/"G") in a
  `Column(spacedBy(S1))`; the faders' own `contentDescription` (full role names) is untouched, so
  TalkBack is unaffected.
- AC-5 (crossfader `--||--` label): verified — the unfolded bottom bar's `Crossfader` is now
  wrapped in a `Column` (carrying the `weight(1f)` that used to sit directly on `Crossfader`,
  since `weight` is `RowScope`-only and `Crossfader` is no longer a direct `Row` child) with a
  `"--||--"` `ink-secondary`/`Meta` label below it. The FOLDED view's separate swipe-up-recalled
  crossfader overlay is untouched (AC-5 names only "the unfolded bottom bar").
- AC-6 (remove "Master" label): verified — `MasterVolumeFader.kt`'s `Text("Master", ...)` line is
  deleted (plus its now-unused `Text`/`UiType` imports removed).
- AC-7 (verification): `:sharedCore:jvmTest` → BUILD SUCCESSFUL; `:composeApp:desktopTest` → BUILD
  SUCCESSFUL (both fresh `--rerun-tasks` runs this session). `FaderTapToSetTest.kt`'s 3 EQ/gain
  tap-to-set tests replaced with 6 new tests (single-tap-no-op, 2 toggle-direction cases, 1
  any-other-value case, 1 beyond-timeout case, 1 gain-fader case); new `EqDoubleTapToggleTest.kt`
  (3 tests) covers the pure toggle rule directly.
- Coverage boundary carried forward from Dev Notes: no on-device/human-ear or human-visual pass
  this session — verified by construction + compile + the shared jvmTest/desktopTest suites only
  (icon shapes/label placement/pixel layout are not visually confirmed).
- No commit made this session (git policy: only commit on explicit request). This story's own
  Dev Notes confirmed no `composeApp` carry-over conflict existed at session start; that remains
  true — every file this story touched is a clean, story-scoped diff.

### File List

- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` (UPDATE)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` (UPDATE)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MasterVolumeFader.kt` (UPDATE)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/FaderTapToSetTest.kt` (UPDATE)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/EqDoubleTapToggleTest.kt` (NEW)
- `_bmad-output/implementation-artifacts/2-28-deck-surface-relayout-and-iconography.md` (UPDATE)
- `_bmad-output/implementation-artifacts/sprint-status.yaml` (UPDATE)

## Change Log

- 2026-09-14: story created via `bmad-create-story` from approved `sprint-change-proposal-2026-09-14.md` §4.2.
- 2026-09-14: dev pass — all 5 tasks implemented: transport icons (drawBehind glyphs), mix-window
  label suffix dropped, EqFader tap-to-set replaced with double-tap-toggle (self-contained timing
  state, no sibling pointerInput block — see Debug Log for the interference rationale and a real
  0L-sentinel bug found+fixed during testing), LF/MF/HF/G labels, crossfader "--||--" label,
  Master label removed. New tests: `EqDoubleTapToggleTest.kt` (3), `FaderTapToSetTest.kt` (+6
  double-tap cases, -3 removed tap-to-set cases). `:sharedCore:jvmTest` +
  `:composeApp:desktopTest` fresh (`--rerun-tasks`) and green. Status → review. No commit made.
- 2026-11-09: closed review → done by sprint-status reconciliation against the 2026-10-28 batch code
  review (no actionable findings at HEAD; 1 dismissed).

### Review Findings (2026-10-28)

No actionable findings at HEAD. Transport glyphs, "$bars" chip labels, EQ/gain double-tap toggle (with pure-fn + gesture tests), LF/MF/HF/G labels, the "--||--" crossfader label and the Master-label removal (file since deleted by 2.29) all verified. Dismissed: 1 (the double-tap applying to the gain fader too is disclosed and tested).