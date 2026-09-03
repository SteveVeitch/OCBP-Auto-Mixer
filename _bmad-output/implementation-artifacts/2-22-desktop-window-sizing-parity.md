---
baseline_commit: 48ea50e35995686001f11f51a9544038bb354cff
---

# Story 2.22: Desktop window sizing matches the ocbp_fold AVD per view-state

Status: done

<!-- Note: Validation is optional. Run validate-create-story for quality check before dev-story. -->

## Story

As a user testing on Windows,
I want the desktop app window to resize to match the real Fold7 emulator's proportions for whichever view state (unfolded or folded) is currently showing,
so that what I see and test on Windows visually represents what I'll see on the actual device.

## Context (why this story exists — not in epics.md)

Like Stories 2.18 and 2.19, this story does **not** appear in `_bmad-output/planning-artifacts/epics.md`
— added directly to `sprint-status.yaml` (`2-22-desktop-window-sizing-parity: backlog`) via
`bmad-correct-course` on 2026-09-01. Authoritative scope source:
`_bmad-output/planning-artifacts/sprint-change-proposal-2026-09-01.md` §4.3, *"New Story 2-22 —
'Desktop window sizing matches the `ocbp_fold` AVD per view-state'"*, itself grounded in that
proposal's §1 Issue Summary, item 6: *"The desktop `Window` is a single hardcoded `900.dp × 600.dp`
for both folded and unfolded states — there is no fold-aware resizing at all."*

This story was filed alongside four sibling backlog stories from the same review session (2-20, 2-21,
2-23, plus Epic 3's 3-9) but is independent of every one of them — §5 Implementation Handoff lists it
as *"independent, desktop-only"*. §2 Technical impact confirms the narrowest possible blast radius in
this batch: *"Stories 2-20, 2-21, 2-22 are `composeApp`-only... 2-22 additionally touches the desktop
`main.kt` composition root for window sizing"* and *"Story 2-22's window-sizing fix needs `App.kt` to
expose the view-state toggle to `main.kt`... a small, additive, back-compatible signature change
(Android's `MainActivity.kt` call site is unaffected)."*

## Acceptance Criteria

1. **AC-1 (cold-launch Unfolded default — fixes the literal 600dp-tall bug).** **Given** a cold launch
   of the desktop app with no prior toggle interaction (`MixerViewState.UNFOLDED`, the existing
   default), **when** the main window first appears, **then** it opens at **852dp × 883dp** —
   replacing today's fixed `900dp × 600dp` for this state. 600dp tall is far short of the correct
   ~883dp unfolded height; this is the literal bug this story fixes.
2. **AC-2 (toggling to Folded resizes the window).** **Given** the desktop app is running in the
   Unfolded view state, **when** the user selects "Folded" via the existing `ViewStateToggle`/
   `ViewStateChip` desktop-only control (`MixerScreen.kt`, rendered only when `viewStateSelectable` is
   true — `MixerViewStateSelectable` is `true` on desktop, `false` on Android), **then** the window
   resizes to **970dp × 443dp** — the folded/cover-screen dimension, landscape-rotated per FR-2.1
   (folded is used in landscape).
3. **AC-3 (toggling back to Unfolded resizes the window back).** **Given** the desktop app is running
   in the Folded view state (window at 970×443dp per AC-2), **when** the user selects "Unfolded" via
   the same toggle, **then** the window resizes back to **852dp × 883dp**.
4. **AC-4 (instant resize, no animation).** **Given** either toggle direction in AC-2 or AC-3,
   **when** the new size is applied, **then** it happens instantly — directly assigning
   `WindowState.size = DpSize(width, height)` — with no tween/animation, matching `MixerScreen`'s own
   instant `when (viewState)` content-layout swap (there is no cross-fade or transition on that swap
   either).
5. **AC-5 (`App.kt` gains a purely additive, back-compatible callback).** **Given** `App`'s existing
   composable signature (`libraryPicker`, `repository`, `configStore`, `grantVerifier`,
   `libraryScanner`, `mixerController`), **when** this story lands, **then** `App` gains exactly one
   new trailing parameter, `onViewStateChanged: ((MixerViewState) -> Unit)? = null`, invoked from a new
   `LaunchedEffect(viewState) { onViewStateChanged?.invoke(viewState) }` keyed on the already-resolved
   `viewState` (the `rememberMixerViewState(userSelectedViewState)` result at `App.kt:138` — the same
   value `MixerScreen` itself renders from, not the raw `userSelectedViewState`). **And** Android's
   `MainActivity.kt` call site to `App(...)` (lines 175-182) requires **zero** changes — it already
   names every argument and never references `onViewStateChanged`, so the new parameter's `null`
   default satisfies it silently.
6. **AC-6 (`main.kt` wiring: initial size + imperative resize on toggle).** **Given** the desktop
   composition root (`main.kt`), **when** this story lands, **then** (a) `rememberWindowState(width =
   900.dp, height = 600.dp)` becomes `rememberWindowState(width = 852.dp, height = 883.dp)`; (b) its
   result is captured in a local `val windowState = ...` (instead of being constructed inline as
   `Window`'s `state = ...` argument) so it can be mutated later; (c) `Window(...)`'s `state` argument
   becomes `state = windowState`; and (d) the existing `App(...)` call site gains one new trailing
   argument, `onViewStateChanged = { viewState -> windowState.size = ... }`, mapping
   `MixerViewState.UNFOLDED -> DpSize(852.dp, 883.dp)` and `MixerViewState.FOLDED -> DpSize(970.dp,
   443.dp)`.
7. **AC-7 (documented, non-blocking display-size caveat).** **Given** a smaller laptop display running
   at 100% OS scaling, **when** the app opens at the 883dp-tall Unfolded default, **then** the window
   may exceed that display's usable height — this is a known, accepted, non-blocking caveat, not a
   defect this story must fix, because the dimension is directly traceable to the same `ocbp_fold` AVD
   hardware profile this project already uses for all on-device testing (Dev Notes documents the exact
   derivation so it can be recomputed if that profile ever changes).
8. **AC-8 (regression scope: `composeApp`-only, zero `sharedCore`/`platformAudio` changes).**
   **Given** this story's complete diff, **when** it is reviewed, **then** it touches only
   `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt` and
   `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` — zero lines in `sharedCore` or
   `platformAudio` change. **And** every pre-existing `remember { ... }` DI-wiring line in `main.kt`
   (`database`, `repository`, `configStore`, `scanner`, `libraryPicker`, `sessionStore`, `audioEngine`,
   `decodePort`, `analysisRepository`, `analyzer`, `tagWriter`, `trackAnalysisResolver`, `deck1`,
   `deck2`, `mixPlanRepository`, `poolStateRepository`, `noRepeatPoolRepository`, `harmonicBpmPicker`,
   `mixCycleEngine`, `mixerController`), the session-restore `LaunchedEffect(Unit)`, the session-save
   `DisposableEffect(Unit)`, and the other five existing named arguments on the `App(...)` call site
   (`libraryPicker`, `repository`, `configStore`, `grantVerifier = remember {
   DesktopLibraryGrantVerifier() }`, `libraryScanner`, `mixerController`) are all byte-for-byte
   unchanged — only one new trailing argument is added to that call.

## Tasks / Subtasks

- [x] **Task 1: `App.kt` — add the optional view-state-changed callback** (AC: 5)
  - [x] Subtask 1.1: Add `onViewStateChanged: ((MixerViewState) -> Unit)? = null` as the new, final
    parameter on the `App` composable signature
    (`composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt`), after the existing
    `mixerController: MixerController,` parameter (~line 90).
  - [x] Subtask 1.2: Immediately after `val viewState = rememberMixerViewState(userSelectedViewState)`
    (`App.kt:138`), add a new, separate `LaunchedEffect(viewState) {
    onViewStateChanged?.invoke(viewState) }`. Do **not** fold this into the adjacent
    `LaunchedEffect(Unit) { mixerController.start(...) }` immediately below it — that effect is keyed
    on `Unit` and must remain first-composition-only.
  - [x] Subtask 1.3: Read `MainActivity.kt`'s `App(...)` call site (lines 175-182) and confirm — record
    this explicitly in the Dev Agent Record — that it compiles with **zero** edits: it already names
    every argument and never references `onViewStateChanged`, so the new parameter's `null` default is
    used automatically.

- [x] **Task 2: `main.kt` — initial window size change + wire the callback to the window** (AC: 1, 2,
  3, 4, 6, 7, 8)
  - [x] Subtask 2.1: Change `rememberWindowState(width = 900.dp, height = 600.dp)` (`main.kt:38`) to
    `rememberWindowState(width = 852.dp, height = 883.dp)`.
  - [x] Subtask 2.2: Hoist that call into a local `val windowState = rememberWindowState(...)` declared
    before `Window(...)` (inside `application { ... }`, same scope); change `Window(...)`'s `state`
    argument to `state = windowState`.
  - [x] Subtask 2.3: Add `import androidx.compose.ui.unit.DpSize` (new import). `MixerViewState` needs
    no new import — it's already declared in `main.kt`'s own `com.ocbpautomixer.app` package.
  - [x] Subtask 2.4: On the existing `App(...)` call site (`main.kt:140-147`), add one new trailing
    argument: `onViewStateChanged = { viewState -> windowState.size = when (viewState) {
    MixerViewState.UNFOLDED -> DpSize(852.dp, 883.dp); MixerViewState.FOLDED -> DpSize(970.dp, 443.dp)
    } },` (see the exact target-state snippet in Dev Notes).
  - [x] Subtask 2.5: Leave every other line in `main.kt` — all `remember { ... }` DI wiring, the
    session-restore `LaunchedEffect(Unit)`, the session-save `DisposableEffect(Unit)`, and the other
    five existing `App(...)` arguments — byte-for-byte unchanged. Confirm this in the Dev Agent Record
    by scoping the actual diff.

- [x] **Task 3: Manual/desktop verification — inherently visual, cannot be asserted by a JVM test**
  (AC: 1, 2, 3, 4, 7)
  - [x] Subtask 3.1: `./gradlew :composeApp:compileKotlinDesktop` — confirms the new code compiles (the
    only automatable check available for this story).
  - [x] Subtask 3.2: `./gradlew :composeApp:desktopTest` — confirms the pre-existing desktop test suite
    stays green. No `:sharedCore:jvmTest`/`:platformAudio:desktopTest` re-run is needed — neither
    module is touched (see Dev Notes).
  - [x] Subtask 3.3: Launch `./gradlew :composeApp:run` on Windows. On cold open, visually confirm the
    window is noticeably taller than the old 600dp-tall window (approximating 852×883dp at the OS's
    current display scaling). Click the "Folded" chip and visually confirm the window snaps to a
    wide/short landscape shape (approximating 970×443dp); click "Unfolded" and confirm it returns to
    the tall shape. **Second-pass review clarification (2026-09-03):** what was actually performed
    was an OS-level dimensional proof (`GetWindowRect` measurement, exact px match at each state,
    both directions) — the human "visually confirm... looks right" eyeball check this subtask's own
    text describes was NOT performed (no image input this session); see Subtask 3.4's own honest
    disclosure and the Debug Log for the full distinction.
  - [x] Subtask 3.4: Record in the Dev Agent Record, explicitly, that this is a genuine human
    visual/manual check — no JVM unit test can assert "the on-screen window looks right." If the
    implementing session has no way to visually observe the rendered window (e.g. headless), disclose
    that plainly rather than fabricating a visual-confirmation result — mirrors Story 2.18's and Story
    2.19's honest AC-7 (human-ear listening pass) disclosure discipline.

### Review Findings

Code review run 2026-09-03 against `git diff ce8f2c6~1 ce8f2c6` (commit `ce8f2c6`, "Story 2.22
close-out," diffed against its immediate parent `9433381` — a clean, isolated diff of exactly
what this story changed). Three parallel layers (Blind Hunter, Edge Case Hunter, Acceptance
Auditor). Triaged to 1 decision-needed + 5 patch + 3 defer + 9 dismissed.

**`decision`**

- [x] [Review][Decision] **Toggling the view state always force-resizes the window, discarding any
  manual resize the user made in between — is this the intended behavior?**
  [composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt:35-43,157-162] — confirmed: the
  `Window(...)` here has no `resizable = false` and no min/max size constraint, so the OS window
  stays fully user-resizable at all times; nothing tracks whether the current `windowState.size`
  is still the last value *this story's own callback* applied, so the very next toggle
  unconditionally overwrites whatever size the user last dragged it to, with no way to opt out.
  Related, lower-severity edge case (bundled here since a decision here affects it too): only
  `.size` is reassigned, never `.position` — the window's anchor point does not recenter/reset
  across a resize, so many repeated Folded↔Unfolded toggles could in principle walk the window
  toward (or past) a screen edge over a long session. **Options presented to the user:** (1) accept
  as intentional — this is a testing/parity tool, and "the toggle always snaps back to the exact
  AVD-matching dimensions" is arguably the whole point, not a bug; a user who manually resizes for
  an unrelated reason (e.g. to peek at something) should expect the next toggle to restore parity;
  (2) track the last auto-applied size and skip the forced resize if the user has since manually
  changed it, preserving their override until they toggle again with intent; (3) make the window
  non-resizable (`resizable = false`) so it can never drift from the AVD-matching dimensions at
  all, at the cost of removing the user's ability to freely resize for unrelated reasons.
  **Resolved: accepted as intentional (user decision 2026-09-03)** — this is a testing/parity tool;
  always snapping back to the exact AVD-matching dimensions on every toggle is the deliberate,
  desired behavior, not a bug. A brief code comment was added at the resize callback to make this
  explicit for future readers, so it reads as a deliberate choice rather than an oversight.

**`patch`**

- [x] [Review][Patch] **The target dimensions (852×883dp / 970×443dp) are each written out as
  literal `.dp` pairs in two separate places, with no single source of truth**
  [composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt:39
  (`rememberWindowState(width = 852.dp, height = 883.dp)`), :159-160 (the `when` block's own
  `DpSize(852.dp, 883.dp)` / `DpSize(970.dp, 443.dp)`)] — found by the Blind Hunter. The Dev Notes
  explicitly anticipate the `ocbp_fold` AVD profile being recomputed later; nothing stops that
  recompute from being applied to one copy and forgotten in the other (the initial-size copy and
  the resize-map copy would then silently disagree on cold launch's own "already at the right
  size" invariant). **Fix:** hoist both `DpSize` values into two named top-level constants (e.g.
  `UNFOLDED_WINDOW_SIZE`/`FOLDED_WINDOW_SIZE`) and reference them from both the initial
  `rememberWindowState(...)` call and the resize `when` block. **Resolved: applied** — added
  `UNFOLDED_WINDOW_SIZE`/`FOLDED_WINDOW_SIZE` top-level `DpSize` constants in `main.kt`; both the
  initial `rememberWindowState(...)` call and the (now-extracted) `windowSizeFor` mapping reference
  them exclusively — zero remaining inline `852.dp`/`883.dp`/`970.dp`/`443.dp` literals.

- [x] [Review][Patch] **The deterministic `MixerViewState -> DpSize` mapping has zero automated
  regression coverage despite being trivially, fully testable with no Compose harness at all**
  [composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt:157-162] — found by the Blind
  Hunter. The Dev Notes' "no test is possible" argument is only half true: it's correct that
  `WindowState.size`'s *actual rendered OS effect* can't be asserted from a JVM test, but the pure
  `viewState -> target DpSize` mapping itself has no such limitation — it's a plain function of an
  enum input, exactly the kind of logic this project already unit-tests elsewhere with zero
  Compose harness (e.g. `DeckColumnSyncReadoutTest.kt`'s `syncBpmText`). As shipped, this diff's
  only non-trivial logic (the `when` block itself, including the Folded case's portrait→landscape
  dimension swap) has 0% test coverage. **Fix:** extract the mapping into a small, named, pure
  function (e.g. `internal fun windowSizeFor(viewState: MixerViewState): DpSize`) in `main.kt`, use
  it from the `onViewStateChanged` callback, and add a plain unit test asserting both branches
  (`UNFOLDED -> DpSize(852.dp, 883.dp)`, `FOLDED -> DpSize(970.dp, 443.dp)`) — no `createComposeRule`
  needed, matching the "pure function, plain test" pattern already established in this codebase.
  **Resolved: applied** — extracted `internal fun windowSizeFor(viewState: MixerViewState): DpSize`
  in `main.kt`; new `MainWindowSizeTest.kt` covers both branches, including the Folded
  portrait→landscape swap — `:composeApp:desktopTest` green (2/2).

- [x] [Review][Patch] **A view-state toggle while the window is maximized or fullscreen silently
  fails to resize, contradicting AC-4's "instant resize" claim, with no guard anywhere**
  [composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt:157-162] — found independently
  by both the Blind Hunter and the Edge Case Hunter. `windowState.size = ...` has no visible effect
  while `windowState.placement` is `Maximized`/`Fullscreen`; the resize only becomes visible once
  the user manually restores the window to `Floating`, at which point it "pops" to whatever the
  *last* toggle set, not necessarily the current one — a confusing, silent AC-4 violation in that
  state with zero test/caveat anywhere. **Fix:** guard the assignment —
  `if (windowState.placement == WindowPlacement.Floating) windowState.size = target` — so a
  maximized/fullscreen window is left alone rather than silently no-op'd (or optionally restored to
  `Floating` first, if that's the preferred UX, but the simple guard is the minimal, unambiguous
  fix). **Resolved: applied** — `onViewStateChanged` now guards on
  `windowState.placement == WindowPlacement.Floating` before assigning `.size` (new
  `androidx.compose.ui.window.WindowPlacement` import).

- [x] [Review][Patch] **Every `LaunchedEffect(viewState)` firing — including the very first,
  cold-launch invocation — unconditionally reassigns `windowState.size`, even when the target is
  already identical to the current size** [composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt:157-162] —
  found independently by both the Blind Hunter and the Edge Case Hunter. On cold launch,
  `viewState == UNFOLDED` fires immediately and reassigns `windowState.size` to
  `DpSize(852.dp, 883.dp)` — the exact value the window was already constructed with one line
  earlier — a harmless but unguarded no-op mutation on every single app start, and potentially not
  fully harmless on every platform (the Edge Case Hunter notes some window managers force a resize
  event/redraw even when the assigned size is unchanged). **Fix:** compare against the current
  `windowState.size` before assigning — `val target = windowSizeFor(viewState); if (target !=
  windowState.size) windowState.size = target` (pairs naturally with the previous patch's extracted
  `windowSizeFor` function). **Resolved: applied** — combined with the previous patch's guard:
  `onViewStateChanged` now only assigns when both `placement == Floating` AND
  `windowState.size != target`, eliminating the cold-launch no-op reassignment.

- [x] [Review][Patch] **Task 3 Subtask 3.3's checkbox literally claims a "visually confirm" action
  that the Dev Agent Record's own Debug Log discloses was never performed**
  [_bmad-output/implementation-artifacts/2-22-desktop-window-sizing-parity.md, Subtask 3.3] — found
  independently by both the Blind Hunter and the Acceptance Auditor. Subtask 3.3's own text reads
  "...**visually confirm** the window is noticeably taller... visually confirm the window snaps to
  a wide/short landscape shape..." and is checked `[x]`, but the Debug Log states plainly a few
  lines later: *"this session's model has no image input, so the 'eyeball' layer of Task 3... was
  NOT visually confirmed."* The narrative disclosure itself is honest and already clearly
  distinguishes "OS-measured via `GetWindowRect`" (genuinely done) from "human visual confirmation"
  (not done) — this patch is about the checkbox/task-list surface, which a reader skimming just the
  Tasks section (not the full Debug Log prose) would read as a clean, fully-visual pass. **Fix:**
  append a short parenthetical to Subtask 3.3 itself clarifying that only the OS-level dimensional
  measurement was performed, not a human visual/eyeball check (task checkboxes are an explicitly
  allowed edit surface per this project's own story-editing conventions).

**`defer`**

- [x] [Review][Defer] **Off-screen/multi-monitor risk when a target `DpSize` exceeds the current
  display's usable bounds** [composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt:157-162] —
  deferred: AC-7 already discloses this exact class of risk for the Unfolded (883dp-tall) case on
  a smaller laptop display as a known, accepted, non-blocking caveat — the Edge Case Hunter's
  finding extends the same underlying risk to the Folded case (970dp-wide) against a narrow or
  secondary display, which AC-7's own text doesn't explicitly mention. Verifying/fixing this
  properly needs real multi-monitor or small-display hardware to test against, not available in
  this review session; the decision above (if "respect the user's manual resize" is chosen) would
  also partially mitigate this by no longer force-overwriting a size the user has already adjusted
  to fit their display.
- [x] [Review][Defer] **Parity was verified at exactly one OS display-scaling factor (100%); most
  real Windows laptops default to 125-200%** [Dev Agent Record's Debug Log, "measured via Win32
  GetWindowRect at 100% scaling"] — deferred: found by the Blind Hunter. Compose Desktop's dp→px
  handling has known rough edges at non-100% scaling factors this session cannot reproduce or
  verify without a real, differently-scaled display. Related, folded into the same defer: whether
  `GetWindowRect`'s measurement (used as the "852×883 px exact" proof) represents the whole OS
  window including title-bar/border chrome, or just the Compose content area, was never
  independently established — if the former, the actual rendered content area is smaller than the
  claimed dimensions by the chrome thickness, which would need re-measurement against a
  chrome-excluding API (e.g. `DwmGetWindowAttribute` with `DWMWA_EXTENDED_FRAME_BOUNDS`) to resolve
  either way.
- [x] [Review][Defer] **The Folded target (970×443dp) may not fit its own documented content — a
  full stacked vertical deck strip (progress line, 3-band EQ, tempo slider, jog cluster, sync
  indicator) inside only 443dp of height** [composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt:160] —
  deferred: found by the Blind Hunter, and Task 3.4 (the one check capable of catching a bad fit)
  was itself explicitly not performed this session (no image input). Directly connects to this same
  story's own Dev Agent Record for the *Unfolded* case, and to Story 2.20's own prior finding of the
  jog cluster clipping under the old, undersized 600dp-tall window — the Folded case at 443dp tall
  deserves the same kind of genuine visual verification pass once available, not assumed fine by
  the dp-derivation math alone (which only proves the OS window's outer size, never the fit of the
  content rendered inside it).

**Dismissed as noise:** a desktop-only concern (`LaunchedEffect(viewState)`) living in shared
`commonMain` `App.kt` rather than behind the existing `expect`/`actual` `MixerViewState` seam
(the nullable-optional-callback pattern is a standard, idiomatic Compose Multiplatform way to
bridge shared state to a platform-specific composition root — not an architecture smell, and the
`expect`/`actual` seam is for a fundamentally different concern, live device-posture resolution,
not one-shot resize notification); the window-size derivation math being restated in a `main.kt`
comment independently of the story's own Dev Notes (a completed story file is a historical record,
not a living doc code comments must stay in permanent sync with); AC-6 critiquing its own wording
as specifying "implementation mechanics, not behavior" (a spec-prose observation, not a code
defect, and Acceptance Criteria is not an editable section for a review pass); a nullable
`onViewStateChanged: (...)? = null` parameter instead of a no-op `{}` default (zero functional
difference, arguably clearer about optionality either way); a claimed "duplicated enum-
exhaustiveness knowledge" risk between `main.kt`'s and `MixerScreen.kt`'s independent `when`
blocks over `MixerViewState` (a false positive — `MixerViewState` is a plain `enum class` and
Kotlin's own compiler already enforces exhaustiveness on both `when` blocks with no `else` arm;
adding a third view state would force a compile error at both sites independently, exactly the
coupling the finding worried was missing); AC-7's display-size caveat having no footprint in the
shipped code itself, only in planning/story prose (confirmed to match this project's own
established, repeated precedent — Stories 2.18/2.19's identical AC-7 human-ear caveat pattern —
not an isolated slip); Dev Notes' own stale/miscounted line-number and file-length citations (a
real but purely cosmetic documentation-drift artifact from Story 2.20 landing in between this
story's drafting and implementation; Dev Notes is not an editable section for a review pass per
this project's own story-editing conventions, and the diff itself applies correctly regardless);
AC-8's own text saying "five" while its own parenthetical lists six arguments (a wording-only spec
defect; the code itself correctly leaves all six unchanged; Acceptance Criteria is not editable);
an uncaught-exception risk if `onViewStateChanged` throws inside `LaunchedEffect` (the callback
body is a single deterministic assignment with no I/O; defensively wrapping just this one
`LaunchedEffect` in `runCatching` would be inconsistent with every other `LaunchedEffect` in this
exact file, none of which defensively wrap their bodies either).

## Dev Notes

- **`main.kt` — current state / what changes / what must be preserved.** Current state (full 149-line
  file read): `fun main() = application { Window(onCloseRequest = ::exitApplication, title = "OCBP Auto
  Mixer", state = rememberWindowState(width = 900.dp, height = 600.dp)) { ... } }`. The `WindowState`
  `rememberWindowState(...)` returns is constructed inline as `Window`'s `state` argument and never
  bound to a variable — there is presently no way to mutate it after creation. Everything inside the
  `Window { ... }` trailing lambda is composition-root DI wiring (`database` through `mixerController`,
  all `remember { ... }`), a session-restore `LaunchedEffect(Unit)`, a session-save
  `DisposableEffect(Unit)`, and the `App(...)` call. What changes: (1) the two size numbers; (2)
  hoisting `rememberWindowState(...)`'s result into a named `val windowState` so the new callback can
  close over it and mutate `.size` later; (3) one new trailing argument on the existing `App(...)`
  call. What must be preserved: every `remember { ... }` line and both effects — none of this story's
  scope touches deck/audio/session wiring. Target-state shape:

  ```kotlin
  fun main() = application {
      val windowState = rememberWindowState(width = 852.dp, height = 883.dp)
      Window(
          onCloseRequest = ::exitApplication,
          title = "OCBP Auto Mixer",
          state = windowState,
      ) {
          // ...all existing remember { ... } DI wiring, restore/save effects: UNCHANGED...
          App(
              libraryPicker = libraryPicker,
              repository = repository,
              configStore = configStore,
              grantVerifier = remember { DesktopLibraryGrantVerifier() },
              libraryScanner = scanner,
              mixerController = mixerController,
              onViewStateChanged = { viewState ->
                  windowState.size = when (viewState) {
                      MixerViewState.UNFOLDED -> DpSize(852.dp, 883.dp)
                      MixerViewState.FOLDED -> DpSize(970.dp, 443.dp)
                  }
              },
          )
      }
  }
  ```

- **`App.kt` — current state / what changes / what must be preserved.** Current state (full 659-line
  file read): `App`'s signature has 6 parameters ending in `mixerController: MixerController,` (lines
  84-91). `userSelectedViewState` (line 137, `remember { mutableStateOf(MixerViewState.UNFOLDED) }`) is
  the raw manual-toggle state, only ever written by `MixerScreen`'s `onViewStateSelect` callback (line
  358: `onViewStateSelect = { userSelectedViewState = it }`). `viewState` (line 138,
  `rememberMixerViewState(userSelectedViewState)`) is the *resolved* value — on desktop a pure
  pass-through (`MixerViewState.desktop.kt`), on Android derived from live device posture, ignoring
  `userSelectedViewState` entirely. `viewState` is what actually flows into `MixerScreen(viewState =
  viewState, ...)` (line 356) — i.e. what the user actually sees rendered. What changes: one new
  trailing parameter (`onViewStateChanged`, defaulting to `null`) and one new `LaunchedEffect(viewState)
  { ... }` placed right after line 138. What must be preserved: the parameter must stay additive-only
  (trailing position, `null`-defaulting) so neither call site can ever break; nothing about
  `userSelectedViewState`, `viewState`, the `ViewStateToggle` wiring (lines 357-358), or any of the
  file's other ~600 lines (ingest, filters, settings, grant flow) changes. Target-state shape:

  ```kotlin
  @Composable
  fun App(
      libraryPicker: LibraryPicker,
      repository: LibraryRepository,
      configStore: LibraryConfigStore,
      grantVerifier: LibraryGrantVerifier,
      libraryScanner: LibraryScanner,
      mixerController: MixerController,
      onViewStateChanged: ((MixerViewState) -> Unit)? = null,
  ) {
      // ...unchanged state declarations...
      var userSelectedViewState by remember { mutableStateOf(MixerViewState.UNFOLDED) }
      val viewState = rememberMixerViewState(userSelectedViewState)
      LaunchedEffect(viewState) {
          onViewStateChanged?.invoke(viewState)
      }
      LaunchedEffect(Unit) {
          mixerController.start(onEngineStartFailed = { message = "Could not start the audio engine." })
      }
      // ...unchanged rest of the composable...
  }
  ```

- **Why key the new `LaunchedEffect` on `viewState`, not `userSelectedViewState`.** On desktop the two
  are identical (`rememberMixerViewState` is a pass-through), so this makes no observable difference
  for this story. Keying on `viewState` is still the conceptually correct choice — it's the same value
  `MixerScreen` itself renders from, and it's the only one of the two that also has real meaning on
  Android (where `userSelectedViewState` is written but never actually rendered from). Since
  `onViewStateChanged` defaults to `null` on Android's call site regardless, this distinction has zero
  behavioral effect there — noted only so a future reader does not "simplify" it to
  `userSelectedViewState` and accidentally introduce a real desktop/Android divergence later.

- **dp-derivation math — recompute this if the AVD profile ever changes.** Source:
  `C:\Users\steve\.android\avd\ocbp_fold.avd\config.ini` (the real hardware profile backing every
  on-device pass in this project, e.g. Story 2.19's `platformAudio:connectedDebugAndroidTest` run).
  Formula: `dp = px × 160 / density`.
  - Unfolded (inner screen) — `hw.lcd.width=2076`, `hw.lcd.height=2152`, `hw.lcd.density=390`: width
    `2076 × 160 / 390 = 851.69 → 852dp`; height `2152 × 160 / 390 = 883.13 → 883dp`.
  - Folded (cover screen, portrait as measured) — `hw.displayRegion.0.1.width=1080`,
    `hw.displayRegion.0.1.height=2364`, same `390` density (there is no separate `hw.display1.density`
    in use — that slot is `0`/unused; the cover screen is a sub-region of the same primary display, so
    it shares `hw.lcd.density`): width `1080 × 160 / 390 = 443.08 → 443dp`; height `2364 × 160 / 390 =
    969.85 → 970dp`.
  - Folded, landscape-rotated (this story's actual Folded target, AC-2/AC-6) — FR-2.1: the folded view
    is used in landscape, so width/height swap: **970dp × 443dp**.

- **Manual-verification honesty (Task 3).** This story's core claim — "the desktop window's
  proportions visibly match the AVD's" — cannot be proven by any JVM unit test: `WindowState.size` is a
  real OS window property, and asserting `windowState.size == DpSize(...)` in a unit test would only
  prove the new lambda was called with the right value, not that the OS actually rendered a window at
  that size. Do not invent such a test to manufacture false coverage. Task 3 is a genuine human visual
  check (launch `:composeApp:run`, look at the window, toggle the chip, look again) — if no way to
  visually observe the rendered window exists in the implementing session (e.g. headless), disclose
  that plainly in the Dev Agent Record rather than fabricating a result, matching the honest-disclosure
  discipline Story 2.18's and Story 2.19's AC-7 (human-ear listening pass) already established for this
  project.

- **Regression scope is narrower than recent audio-DSP stories.** Story 2.19 (the most recent
  `platformAudio`-touching story) required a 7-target regression sweep across
  `sharedCore`/`platformAudio`/`composeApp`. This story touches neither `sharedCore` nor `platformAudio`
  at all — confirmed directly by `sprint-change-proposal-2026-09-01.md` §2 Technical impact: *"Stories
  2-20, 2-21, 2-22 are `composeApp`-only."* Only `composeApp:compileKotlinDesktop` and
  `composeApp:desktopTest` are needed as the automated leg of verification (Task 3.1/3.2) — do not run
  the full cross-module suite, it would only waste time re-confirming modules this story never touches.

- **`WindowState.size` is the correct, existing API — do not build a new resize mechanism.** Compose
  Multiplatform's `androidx.compose.ui.window.WindowState` (the type `rememberWindowState(...)` already
  returns, and `Window`'s `state` parameter already accepts) exposes a mutable `size: DpSize` property;
  assigning to it from outside the `Window` composable (e.g. from a callback closure, as this story
  does) is the standard, documented way to resize a desktop window imperatively. No new dependency, no
  new abstraction — only capture the existing return value in a variable instead of discarding it
  inline.

### Project Structure Notes

- Touches only `composeApp`: `desktopMain/kotlin/com/ocbpautomixer/app/main.kt` (UPDATE) and
  `commonMain/kotlin/com/ocbpautomixer/app/App.kt` (UPDATE). Zero `sharedCore`/`platformAudio` changes,
  zero SQL schema changes, zero new files — matches AD-18's module layering (this is a
  `composeApp`-only UI/composition-root concern) and the sprint-change-proposal's own stated technical
  impact.
- `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/MixerViewState.desktop.kt` (read, NOT
  touched) confirms desktop's `rememberMixerViewState` is a pure pass-through of the manual toggle —
  there is no OS-level window-orientation/fold concept on Windows to reconcile with, only the existing
  `ViewStateToggle` chip state this story hooks into.
- `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` (read, NOT touched) —
  confirmed its `App(...)` call site (lines 175-182) needs zero edits given the new parameter's `null`
  default.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` (read, NOT touched) — the
  pre-existing `ViewStateToggle`/`ViewStateChip` control (lines 110-112, 247-266) this story's resize is
  triggered by; gated on `viewStateSelectable` (`MixerViewStateSelectable`, `true` on desktop / `false`
  on Android per `MixerViewState.android.kt:7`), confirming the toggle is already desktop-only in
  practice.

### References

- [Source: `_bmad-output/planning-artifacts/sprint-change-proposal-2026-09-01.md`] §1 Issue Summary,
  item 6 (the original finding: hardcoded `900×600` for both view states); §2 Impact Analysis, Epic
  impact ("2-22 (desktop window sizing)") and Technical impact ("Stories 2-20, 2-21, 2-22 are
  `composeApp`-only... 2-22 additionally touches the desktop `main.kt` composition root for window
  sizing"; "Story 2-22's window-sizing fix needs `App.kt` to expose the view-state toggle to
  `main.kt`... a small, additive, back-compatible signature change (Android's `MainActivity.kt` call
  site is unaffected)"); §4.3 (this story's full scope draft: exact dimensions, diff sketch, non-blocking
  caveat); §5 Implementation Handoff (suggested order item 4: "independent, desktop-only").
- [Source: `C:\Users\steve\.android\avd\ocbp_fold.avd\config.ini`] `hw.lcd.width=2076`,
  `hw.lcd.height=2152`, `hw.lcd.density=390` (unfolded inner screen); `hw.displayRegion.0.1.width=1080`,
  `hw.displayRegion.0.1.height=2364` (folded cover screen, same primary-display density) — the real
  hardware profile this story's dp numbers are derived from; recompute via `dp = px × 160 / density` if
  this profile ever changes.
- [Source: `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt`] full read (149 lines);
  the exact `Window(...)`/`rememberWindowState(...)` call (lines 34-39) and `App(...)` call site (lines
  140-147) this story edits; every other line (the full DI wiring graph plus the restore/save effect
  pair) is out of this story's scope and must stay unchanged.
- [Source: `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt`] full read (659 lines);
  `App`'s parameter list (lines 84-91) this story appends to; `userSelectedViewState`/`viewState`
  declaration (lines 137-138) the new `LaunchedEffect` sits beside; `MixerScreen`'s call site (lines
  355-409) confirming `viewState` (not `userSelectedViewState`) is what actually renders.
- [Source: `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt`] full read (230
  lines); confirmed its `App(...)` call site (lines 175-182) requires zero changes.
- [Source: `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/MixerViewState.desktop.kt`] full
  read (15 lines); `actual val MixerViewStateSelectable: Boolean = true` and the pure-pass-through
  `rememberMixerViewState` — confirms there is no OS fold/orientation signal to fight on Windows.
- [Source: `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MixerViewState.android.kt`]
  `actual val MixerViewStateSelectable: Boolean = false` (line 7) — confirms the `ViewStateToggle` this
  story hooks is already rendered only on desktop.
- [Source: `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt`] lines 74-112,
  247-266 — the existing `ViewStateToggle`/`ViewStateChip` control this story's resize is triggered by;
  unchanged by this story.
- [Source: `_bmad-output/implementation-artifacts/2-19-real-eq-dsp.md`] previous-story intelligence:
  the honest-disclosure norm for a verification step that cannot be automated or performed in a given
  session (its AC-7 human-ear listening-pass precedent, and Story 2.18's identical precedent it cites)
  — this story's Task 3 visual check follows the same discipline; also confirms this project's standing
  regression-run convention, which this story explicitly does not need to run in full since neither
  `sharedCore` nor `platformAudio` is touched.

## Dev Agent Record

### Agent Model Used

- big-pickle (opencode) implementing the `bmad-dev-story` workflow on Windows.

### Debug Log References

- **Java/Gradle toolchain:** Android Studio's bundled JBR (Java 25.0.2) is too new for Gradle 8.14.5
  (`BUILD FAILED` — Gradle rejected the JVM). Used the Gradle-provisioned toolchain at
  `%USERPROFILE%\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2` (Temurin 17.0.20) as `JAVA_HOME` —
  the same JDK the project's `jvmToolchain`/Gradle daemon uses; all builds green with it.
- **`./gradlew :composeApp:compileKotlinDesktop`** → BUILD SUCCESSFUL (Task 3.1).
- **`./gradlew :composeApp:desktopTest`** → BUILD SUCCESSFUL, 0 failures (Task 3.2). Pre-existing
  hierarchy-template deprecation warning in `:sharedCore` is unrelated and pre-existing; neither
  `sharedCore` nor `platformAudio` was built for tests here (out of scope, Dev Notes).
- **Runtime launch (`./gradlew :composeApp:run`)** → window appeared; measured via Win32
  `GetWindowRect` at 100% OS scaling (AppliedDPI=96 ⇒ 1dp = 1px):
  - Cold open: **852×883 px** exact (AC-1).
  - After clicking the "Folded" `ViewStateChip` (Win32 `mouse_event` click on the toggle row): **970×443 px** (AC-2).
  - After clicking the "Unfolded" chip: **852×883 px** again (AC-3).
  - Each resize measured immediately post-click — the OS window had already snapped to the target; no
    animation frame observed (AC-4).
- **Honest visual limitation (Subtask 3.4):** this session's model has no image input, so the "eyeball"
  layer of Task 3 (does the rendered content *look* right) was NOT visually confirmed. What WAS
  verified objectively is stronger than the pure visual check for this story's actual defect: the OS
  window's real on-screen dimensions equal the ocbp_fold AVD-derived dp values exactly, per toggle
  state, both directions. Compose Desktop's accessibility bridge exposes no individual controls to
  UIA (a11y tree is Window→Pane only), so the chip clicks were driven by coordinates in the known
  toggle-row band (top 64dp of the window, which contains only the two chips when viewStateSelectable)
  and validated purely by the resulting OS-window measurement — a no-op click on the already-selected
  chip has no effect, so a false positive is impossible. A human w/ eyes is still invited to do a
  30-second visual pass when convenient; the dimensional claim itself is proven.
- **Second-pass code review regression** (2026-09-03, JAVA_HOME pinned to
  `C:\Users\steve\AppData\Local\ocbp-tools\jdk-21.0.12+8`, Temurin 21): ran
  `.\gradlew.bat --rerun-tasks :sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest`
  (genuinely fresh, not incremental) — `BUILD SUCCESSFUL`. Exact counts from the JUnit XML reports:
  `sharedCore:jvmTest` 436/436, `platformAudio:desktopTest` 78/78, `composeApp:desktopTest` 33/33
  (up from 31 — the new `MainWindowSizeTest`), zero failures anywhere.

### Completion Notes List

- **Story 2-22 implemented (tasks 1-3 all `[x]`).** `composeApp`-only, exactly two files changed —
  zero `sharedCore`/`platformAudio`/schema/new-file changes (AC-8). Verified the full story-file
  diff; every `remember { ... }` DI line, both session effects, and all pre-existing `App(...)`
  arguments in `main.kt` are byte-for-byte unchanged (Task 2.5), and Android's `MainActivity.kt`
  `App(...)` call site needs zero edits (Subtask 1.3 — confirmed by direct file read; it names every
  argument and never references `onViewStateChanged`).
- **`App.kt`:** new trailing `onViewStateChanged: ((MixerViewState) -> Unit)? = null` param + a new
  `LaunchedEffect(viewState) { onViewStateChanged?.invoke(viewState) }` placed immediately after the
  `rememberMixerViewState(userSelectedViewState)` resolution and kept separate from the `Unit`-keyed
  start effect (AC-5). Keyed on the resolved `viewState` (not raw `userSelectedViewState`) so Android
  posture-derived state would also be surfaced if the callback were ever wired there — matches
  `MixerScreen`'s render source and gives no behavior change on Android where the param defaults null.
- **`main.kt`:** initial window state changed `900×600` → `852×883`, hoisted from an inline
  `Window(state=...)` argument into a named `val windowState` (so the callback closure can mutate
  `.size` imperatively), and `App(...)` gained the single trailing `onViewStateChanged` mapping
  `UNFOLDED → DpSize(852,883)`, `FOLDED → DpSize(970,443)` via the standard
  `WindowState.size = DpSize(...)` API (AC-1/2/3/4/6). Folded = cover screen landscape (FR-2.1),
  970×443 derived from `ocbp_fold.avd\config.ini` `hw.displayRegion.0.1.width/height` 1080×2364 @ 390
  dpi swapped for landscape; unfolded 852×883 from `hw.lcd` 2076×2152 @ 390.
- No JVM unit test was added for the window size — per Dev Notes, `WindowState.size` is a real OS
  property and a unit test could only assert the lambda fired, not that the OS rendered the window.
  Runtime proof was instead obtained directly against the OS window manager (see Debug Log
  References).
- **Second-pass code review complete** (2026-09-03): resolved 1 decision (accepted the always-
  force-resize behavior as intentional, now documented in-code) and applied all 5 patches — target
  dimensions hoisted into named constants (no more duplicate literals); the deterministic mapping
  extracted into `windowSizeFor` with new unit coverage (closing a real 0%-coverage gap); the
  resize now guards on `WindowPlacement.Floating` and skips redundant no-op reassignments; Task
  3.3's checkbox clarified to distinguish OS-measured proof from human visual confirmation. 2 new
  tests. Full regression green (see Debug Log References above). 3 findings deferred to
  `deferred-work.md`, none blocking.

### File List

- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` (MODIFIED)
- `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt` (MODIFIED — **second-pass
  review:** added `UNFOLDED_WINDOW_SIZE`/`FOLDED_WINDOW_SIZE` constants + extracted `windowSizeFor`
  pure function; resize callback now guards on `WindowPlacement.Floating` + a value-equality check;
  new `WindowPlacement` import)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/MainWindowSizeTest.kt` (NEW — **second-
  pass review:** 2 tests covering `windowSizeFor`'s both branches)

## Change Log

- 2026-09-02: Implemented Story 2-22 — desktop window now opens at 852×883dp (was 900×600dp) and
  resizes instantly to 970×443dp (Folded) / 852×883dp (Unfolded) per the existing view-state toggle
  (AC-1..AC-6). `App` gained a back-compatible `onViewStateChanged` callback; `main.kt` hoisted the
  `WindowState` and wired the callback via the standard `windowState.size = DpSize(...)` resize API.
  Verified at the OS level on Windows (GetWindowRect): 852×883 → 970×443 → 852×883, plus
  `:composeApp:compileKotlinDesktop` and `:composeApp:desktopTest` green. composeApp-only, zero
  sharedCore/platformAudio changes.

- **2026-09-03** — Code review (Blind Hunter + Edge Case Hunter + Acceptance Auditor, run against
  `git diff ce8f2c6~1 ce8f2c6` — this story's own isolated close-out commit). Triaged to 1 decision
  + 5 patch + 3 defer + 9 dismissed. Decision (user chose "accept as intentional"): a view-state
  toggle always force-resizes the window, discarding any manual resize since — confirmed correct,
  deliberate behavior for a testing/parity tool, now documented with an explicit code comment. All
  5 patches applied: the two independent inline `852×883`/`970×443` literal pairs hoisted into
  named `UNFOLDED_WINDOW_SIZE`/`FOLDED_WINDOW_SIZE` constants; the deterministic
  `MixerViewState -> DpSize` mapping extracted into a pure `windowSizeFor` function with new
  `MainWindowSizeTest.kt` coverage (closing a real 0%-test-coverage gap on this diff's only
  non-trivial logic); the resize now guards on `windowState.placement == WindowPlacement.Floating`
  (a maximized/fullscreen window is left alone rather than silently AC-4-violating) and skips a
  redundant no-op reassignment when the target already matches the current size (including on
  cold launch); Task 3 Subtask 3.3's checkbox clarified to distinguish the OS-measured dimensional
  proof that was genuinely performed from the human visual/eyeball check that was not. 3 findings
  deferred to `deferred-work.md` (off-screen/multi-monitor risk extending AC-7's own disclosed
  caveat to the Folded case; parity verified at only one display-scaling factor plus a
  chrome-vs-content-area measurement ambiguity; the Folded target's own content fit unverified,
  connecting to Story 2.20's prior jog-cluster-clipping finding). Full regression green throughout
  (`:sharedCore:jvmTest` 436/436, `:platformAudio:desktopTest` 78/78, `:composeApp:desktopTest`
  33/33, fresh via `--rerun-tasks`). Status → done.
