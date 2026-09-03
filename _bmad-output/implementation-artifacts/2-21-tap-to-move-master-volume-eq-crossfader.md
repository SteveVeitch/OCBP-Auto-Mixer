---
baseline_commit: 48ea50e35995686001f11f51a9544038bb354cff
---

# Story 2.21: Tap-to-move: Master Volume, EQ, Crossfader

Status: done

<!-- Note: Validation is optional. Run validate-create-story for quality check before dev-story. -->

## Story

As a user,
I want to tap directly on the Master Volume fader, an EQ band, or the crossfader to set its value immediately, in addition to being able to drag it,
so that I can make quick adjustments without needing to drag all the way from the control's current position.

## Context (why this story exists — not in epics.md)

Like Stories 2.18, 2.19, 2.20, and 2.22, this story does **not** appear in
`_bmad-output/planning-artifacts/epics.md` — added directly to `sprint-status.yaml`
(`2-21-tap-to-move-master-volume-eq-crossfader: backlog`) via `bmad-correct-course` on 2026-09-01.
Authoritative scope source: `_bmad-output/planning-artifacts/sprint-change-proposal-2026-09-01.md`
§4.2, *"New Story 2-21 — 'Tap-to-move: Master Volume, EQ, Crossfader'"*, itself grounded in that
proposal's §1 Issue Summary, item 8: *"Requested: tap-to-move on Master Volume, EQ, progress bar,
and the crossfader."*

This story deliberately **reverses** a documented, tested decision from Story 2.7 — it is not a
regression of it. Story 2.7's own code review found and fixed a real "tap-to-jump" bug on
`EqFader`/`MasterVolumeFader` (a tap was being absorbed as a zero-length drag that snapped the
value straight to the raw touch-down position, contradicting the fader's stated "continuous drag,
not tap-to-set" contract), and that corrected drag-only pattern was then copied verbatim into
`TempoSlider` and `Crossfader`. Per the proposal (§1, item 8): *"Confirmed this reverses a
deliberate, tested, documented bug fix... Reversing it for 3 of the 4 requested controls is a
conscious product-direction change (tempo is correctly excluded from the request, matching
`UX-DR22`'s explicit, narrower 'no drag-to-jump **tempo**' ban)."* The `rememberUpdatedState` +
relative-delta drag machinery Story 2.7 fixed is kept **unchanged** as the drag-continuation path
for the rest of any gesture that exceeds touch-slop; this story adds a new tap-under-slop path
alongside it — it does not undo the 2.7 fix.

`DESIGN.md` and `EXPERIENCE.md`
(`_bmad-output/planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/`) were **already
updated** on 2026-09-01, additive-only, to describe both gestures on these three components —
e.g. `EXPERIENCE.md`'s `eq-fader` row: *"Drag or tap-to-set (2026-09-01): a tap jumps to the tapped
position; a drag continues to move relative to the current value."*, and its Interaction Primitives
section: *"Tap-to-set (2026-09-01): Master Volume, EQ, and the crossfader also support tapping
directly to a position, in addition to dragging — tempo is unchanged (still drag/bump-only; still
banned below)."* This story implements what those already-approved documents now say — do not
propose further edits to either doc as part of this story.

This story was filed alongside four sibling backlog stories from the same review session (2-20,
2-22, 2-23, plus Epic 3's 3-9) but is independent of all of them — §5 Implementation Handoff lists
it as *"independent of 2-20, can proceed in parallel."* The 4th control from the same request, the
progress bar, is explicitly **out of scope** here: per §1 item 8 it *"was found during
investigation to require genuine seek infrastructure that does not exist in either audio engine
today (`MixerController.kt:412`: 'decode-seek infrastructure does not exist') — explicitly
descoped to a later story by the project owner this session"* and remains a separate, open,
unassigned action item (§4.6).

## Acceptance Criteria

1. **AC-1 (tap jumps directly to the tapped absolute position).** **Given** any of
   `MasterVolumeFader`, an `EqFader` band (bass/mid/treble), or `Crossfader` showing some current
   value, **when** the user presses down and releases without the pointer travelling past the
   touch-slop threshold (a plain tap) at an offset within the control's track, **then** the
   control's value jumps directly to the absolute position implied by that offset —
   `1f - (offset.y / heightPx)` for the two bottom-anchored vertical faders (Master Volume, each EQ
   band) or `offset.x / widthPx` for the left-anchored horizontal Crossfader — coerced to
   `[0f, 1f]` and delivered via the existing `onValueChange(Float)` callback exactly once for that
   tap.
2. **AC-2 (a press past touch-slop falls through to the existing, unchanged relative-delta drag).**
   **Given** the same three controls, **when** the pointer moves past the touch-slop threshold
   before release, **then** the rest of that gesture falls through to today's
   `rememberUpdatedState`-backed relative-delta drag behavior, completely unchanged — the value
   continues to move relative to wherever it already was at the moment slop was exceeded, and
   never re-snaps to the raw touch-down point.
3. **AC-3 (technique: one combined detector per component; no new dependency).** **Given** the
   implementation, **when** each component's gesture-handling code is reviewed, **then** it uses
   exactly one combined tap-or-drag detector per component, built from `awaitPointerEventScope` +
   `awaitFirstDown` plus an explicit touch-slop check inside a single `pointerInput` block — **not**
   two nested detectors (`detectTapGestures` alongside `detectDragGestures`), which conflict over
   the same pointer event stream. **And** no new Gradle dependency is introduced — only
   `androidx.compose.ui.input.pointer` / `androidx.compose.foundation.gestures` APIs already on the
   classpath are used.
4. **AC-4 (duplicated per-component, matching existing convention).** **Given** this codebase's
   established precedent for this exact drag machinery — already duplicated verbatim across
   `MasterVolumeFader`, `EqFader`, and `Crossfader` with cross-referencing KDoc rather than
   factored into one shared utility — **when** tap-to-set is added, **then** it is duplicated
   near-verbatim into all three components the same way; no new shared gesture-utility function or
   file is introduced opportunistically during this story.
5. **AC-5 (KDoc updated to state the new dual-gesture contract).** **Given** each component's
   existing KDoc — which documents Story 2.7's drag-only decision and, on `EqFader`, its "not
   tap-to-set" tap-to-jump-bug-fix history in detail — **when** this story lands, **then** each of
   the three KDocs is updated to state that both gestures, tap-to-set and relative-delta drag, are
   now the deliberate, intentional contract, explicitly noting that this supersedes Story 2.7's
   drag-only decision as a conscious product-direction change (per
   `sprint-change-proposal-2026-09-01.md` §4.2) — not a reintroduction of the bug that review found
   and fixed.
6. **AC-6 (Tempo explicitly out of scope, unchanged).** **Given** `TempoSlider`, **when** this
   story's diff is reviewed, **then** `TempoSlider` has zero gesture changes — it remains
   drag/speed-bump-only, matching `UX-DR22`'s explicit, narrower "no drag-to-jump tempo" ban and
   the sprint-change-proposal's explicit exclusion of tempo from this request.
7. **AC-7 (progress line explicitly out of scope).** **Given** the per-deck progress line, **when**
   this story's diff is reviewed, **then** it receives no tap-to-seek behavior of any kind — no
   decode-seek infrastructure exists in either audio engine today (`MixerController.kt:412`), and
   progress-bar tap-to-move remains a separate, open, unassigned action item (sprint-change-proposal
   §4.6), never part of this story's tasks.
8. **AC-8 (accessibility labels unchanged).** **Given** any of the three controls after either a
   tap-to-set or a drag, **when** its semantics/`contentDescription` is inspected (e.g. via
   TalkBack), **then** it continues to announce the current value/percentage exactly as today —
   `"Master volume, $valuePercent percent"`, `"$contentDescriptionLabel, $valuePercent percent"`
   (plus the existing `", automation engaged"` suffix on EQ bands when applicable), `"Crossfader,
   $valuePercent percent"` — with no wording, `Role`, or `mergeDescendants` changes.
9. **AC-9 (regression green + new tap/drag test coverage).** **Given** the existing test suites
   covering these three components, **when** this story's changes land, **then** all existing
   tests continue to pass (compiling against the new gesture code with no behavior regressions),
   **and** new tests are added proving: (a) a tap under touch-slop sets the value to the tapped
   absolute position on all three components; (b) a drag that exceeds touch-slop continues to move
   the value relative to its pre-drag value, never the tapped position; (c) `TempoSlider` has no
   tap-to-jump behavior — its existing drag-only gesture is unmodified and no new test contradicts
   that.

## Tasks / Subtasks

- [x] Task 1: Add the tap-or-drag gesture detector to `MasterVolumeFader.kt` (AC: 1, 2, 3, 8, 9)
  - [x] Subtask 1.1: Replace the `pointerInput(Unit) { detectDragGestures(...) }` block with a
        combined `awaitPointerEventScope`/`awaitFirstDown` + named touch-slop-constant detector.
  - [x] Subtask 1.2: On release-under-slop, compute the absolute value from the tap offset
        (`1f - offset.y / heightPx`, bottom-anchored), coerce to `[0f, 1f]`, and call
        `onValueChange` exactly once.
  - [x] Subtask 1.3: On slop-exceeded, fall through into the existing `currentValue`/
        `dragBaseValue` relative-delta loop, unmodified.
  - [x] Subtask 1.4: Add/extend tests: tap-to-set at multiple offsets; drag-after-tap remains
        relative; existing tests still pass.
- [x] Task 2: Add the same technique to `EqFader` in `DeckColumn.kt`, covering all 3 bands
      (AC: 1, 2, 3, 4, 8, 9)
  - [x] Subtask 2.1: Update the single private `EqFader` composable (already shared by the three
        bass/mid/treble call sites, e.g. the treble call site around `DeckColumn.kt:180`) with the
        same combined detector.
  - [x] Subtask 2.2: Preserve the `automationEngaged` conditional border and the
        `mergeDescendants = true` semantics block's content-description suffix unchanged.
  - [x] Subtask 2.3: Add/extend tests: tap-to-set + drag-after-tap on at least the bass band,
        confirming coverage of all three bands via the one shared composable.
- [x] Task 3: Add the same technique to `Crossfader.kt` (AC: 1, 2, 3, 8, 9)
  - [x] Subtask 3.1: Replace the `detectDragGestures` block with the combined detector;
        tap-to-set uses `offset.x / widthPx` (left-anchored, no inversion needed).
  - [x] Subtask 3.2: Preserve `role = Role.Button` and the existing content-description text
        unchanged.
  - [x] Subtask 3.3: Add/extend tests: tap-to-set + drag-after-tap remains relative.
- [x] Task 4: Update KDoc across all 3 files to state the new dual-gesture contract (AC: 5)
  - [x] Subtask 4.1: `MasterVolumeFader.kt` — note tap-to-set is now supported alongside drag;
        cite this story / `sprint-change-proposal-2026-09-01.md` §4.2.
  - [x] Subtask 4.2: `EqFader` in `DeckColumn.kt` — same update; explicitly supersede the existing
        "not tap-to-set" / Story 2.7 tap-to-jump-bug-fix language rather than deleting it silently.
  - [x] Subtask 4.3: `Crossfader.kt` — same update.
- [x] Task 5: Regression + on-device/desktop verification (AC: 6, 7, 9)
  - [x] Subtask 5.1: Run the full existing test suite; confirm zero regressions.
  - [x] Subtask 5.2: Confirm via diff/grep that `TempoSlider` and the progress line are untouched.
  - [ ] Subtask 5.3: Manual verification on Windows desktop and the `ocbp_fold` AVD/device: tap
        each of Master Volume, all 3 EQ bands, and Crossfader at several positions and confirm an
        immediate jump; drag starting from a tapped position and confirm relative continuation;
        confirm Tempo remains drag/bump-only with no tap-to-jump.

### Review Findings

Code review run 2026-09-03 against `git diff 9433381~1 9433381` (commit `9433381`, "Story 2.21
close-out," diffed against its immediate parent `cb18fa4` — a clean, isolated diff of exactly
what this story changed, unaffected by any later commits). Three parallel layers (Blind Hunter,
Edge Case Hunter, Acceptance Auditor). Triaged to 0 decision-needed + 7 patch + 3 defer + 7
dismissed.

**`patch`**

- [x] [Review][Patch] **`Crossfader.kt`'s new `pointerInput` block has a real indentation defect**
  [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/Crossfader.kt:69] — `.pointerInput(Unit)
  {` sits at column 0 while every sibling line in the same `Modifier` chain (`:64-68`, `:112`) is
  indented 12 spaces; the matching closing brace is one level shallower than its siblings.
  Confirmed independently by both the Blind Hunter and the Acceptance Auditor, and by direct
  inspection of the live file. Trivial formatting fix, no functional impact. **Resolved: applied**
  — subsumed into the full gesture-block rewrite below (patches 3/4/5), which reindents the whole
  block correctly throughout.

- [x] [Review][Patch] **Stale inline comments contradict the fresh AC-5 KDoc immediately above
  them** [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MasterVolumeFader.kt:63-64,
  composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt (EqFader's inline comment
  a few lines below its own class KDoc)] — `MasterVolumeFader.kt:63-64` reads "review, code review
  2026-08-16: ...same tap-to-jump fix as EqFader" (harmless, still accurate) but `EqFader`'s own
  equivalent inline comment still asserts, present-tense, "...contradicting this composable's own
  'continuous drag, not tap-to-set' contract" — a claim the class-level KDoc three lines above it
  (rewritten by this exact story for AC-5) just said no longer holds. Subtask 4.2 said to
  "explicitly supersede... rather than deleting it silently" — the class-level KDoc phrase was
  correctly superseded, but this second, adjacent occurrence of the same stale claim was left
  untouched and now reads as self-contradictory. **Resolved: applied** — `EqFader`'s inline comment
  in `DeckColumn.kt` reworded to describe the historical Story 2.7 fix without asserting a present
  drag-only contract, explicitly cross-referencing Story 2.21's dual-gesture KDoc above it.

- [x] [Review][Patch] **The pre-slop `continue` branch and the tap/cancel release branch never
  call `change.consume()`, in all three files** [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MasterVolumeFader.kt:95-97,109-112;
  Crossfader.kt:89-91,103-106; DeckColumn.kt (EqFader)'s equivalent lines] — confirmed by direct
  reading: the `if (!dragging) { ...; } else { continue }` branch jumps back to the top of the
  `while(true)` loop before ever reaching the shared `change.consume()` call below it, and the
  release/cancel `else` branch computes/dispatches the tapped value (or does nothing) without ever
  calling `consume()` either. The adjacent comment claims parity with "`detectTapGestures`'s
  `waitForUpOrCancellation`," but that reference implementation consumes both events; this
  reimplementation consumes neither. Currently harmless (no sibling/ancestor gesture handler
  shares these controls' hit-test region today), but a real, unambiguous gap versus the documented
  reference behavior and this codebase's own established defensive-consumption discipline
  elsewhere. **Fix:** add `change.consume()` in the pre-slop branch before `continue`, and in the
  release/cancel branch after computing (or declining) the tapped value. **Resolved: applied** —
  in all 3 files: the pre-slop branch now calls `change.consume()` immediately (before the
  slop-crossing check); the release/cancel branch now calls `change.consume()` after the
  cancellation/tap-to-set check (which still reads the ORIGINAL `isConsumed` first, so cancellation
  detection is unaffected).

- [x] [Review][Patch] **Slop-crossing math applies only the triggering event's own delta, not the
  accumulated pre-slop movement, on the frame where dragging begins — in all three files**
  [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MasterVolumeFader.kt:90-103;
  Crossfader.kt:84-97; DeckColumn.kt (EqFader)'s equivalent lines] — independently found by all 3
  review layers via different methods (adversarial reading, edge-case walking, and direct
  spec-matching against AC-2's "completely unchanged" framing). Confirmed by hand-tracing: when
  `totalYDelta`/`totalXDelta` first exceeds `touchSlopPx`, `dragBaseValue` resets to
  `currentValue.value` and is then adjusted by only *that frame's* `deltaY`/`deltaX` — not the full
  accumulated pre-slop `totalYDelta`/`totalXDelta`. Compose's own reference drag detectors instead
  apply the accumulated `overSlop` on the crossing frame. Net effect: a gradual drag spread across
  several small move events silently "loses" up to `touchSlopPx` (8dp) of the user's actual finger
  movement right at the start of every drag — a real, if subtle, divergence from "unchanged"
  behavior, never exercised by the current test suite (all 3 drag-past-slop tests cross the whole
  slop budget in one single `moveBy` call). **Fix:** on the frame where `dragging` transitions
  `false` → `true`, apply the accumulated `totalYDelta`/`totalXDelta` (not the frame's own
  `deltaY`/`deltaX`) to `dragBaseValue`; subsequent frames continue using their own per-frame delta
  as today. **Resolved: applied** — in all 3 files, the crossing-frame branch now applies
  `totalYDelta`/`totalXDelta` (not `deltaY`/`deltaX`) exactly once, on the same frame `dragging`
  flips to `true`; the `else` (already-dragging) branch continues using per-frame deltas unchanged,
  restructured as an explicit if/else (no `continue`) so the two paths can never double-apply a
  frame's movement.

- [x] [Review][Patch] **Touch-slop is measured on a single axis only — the orthogonal axis is
  never checked, in all three files** [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MasterVolumeFader.kt:88-98
  (`totalYDelta` only); Crossfader.kt:82-92 (`totalXDelta` only); DeckColumn.kt (EqFader)'s
  equivalent lines] — found by the Edge Case Hunter. A gesture that moves substantially along the
  orthogonal axis (e.g. a long horizontal swipe across a vertical EQ fader) while staying under
  slop on the *tracked* axis is never classified as a drag — `dragging` stays `false` all the way
  to release, and the release handler then fires tap-to-set based on the release position's
  in-axis coordinate, even though the user never intended to touch this control at all. Compose's
  own reference implementations (`detectDragGestures`/`awaitTouchSlopOrCancellation`) check
  accumulated 2D displacement for the slop decision, not a single axis. **Fix:** accumulate both
  `totalXDelta` and `totalYDelta` regardless of which axis the control cares about, and gate the
  slop-crossing check on `kotlin.math.hypot(totalXDelta, totalYDelta) > touchSlopPx`; the actual
  value-drag math stays single-axis as today once `dragging` is `true`. **Resolved: applied** — all
  3 files now accumulate both `totalXDelta`/`totalYDelta` regardless of the control's own axis, and
  gate the slop-crossing decision on `kotlin.math.hypot(totalXDelta, totalYDelta) > touchSlopPx`;
  the value-drag math itself remains single-axis, unchanged.

- [x] [Review][Patch] **`MasterVolumeFader` (12dp wide) and `Crossfader` (12dp tall) touch targets
  are below this project's own established ≥48dp floor** [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MasterVolumeFader.kt:71
  (`.width(12.dp)`), Crossfader.kt:66 (`.height(12.dp)`)] — confirmed by direct inspection of the
  live files. `DESIGN.md`: "Folded... controls stay ≥48dp... always finger-pressable (FR-2.1)";
  this codebase has no fold-aware sizing (established precedent), so the floor applies universally.
  Story 2.20's own second-pass review already found and fixed this *exact* class of gap for
  `EqFader`/`TempoSlider` in this same `DeckColumn.kt` file — `EqFader`'s track is consequently
  already safe (48dp invisible touch zone around a 22dp visual); `MasterVolumeFader`/`Crossfader`
  never received the equivalent treatment and remain exposed, and tap-to-set (this story) raises
  the stakes on precise placement in a way pure relative dragging never did (an overshoot no longer
  just nudges the value, it sets it outright). **Fix:** apply the identical, already-proven pattern
  from Story 2.20 — wrap each control's interactive `Box` in a `>=48dp` touch zone (48dp wide for
  `MasterVolumeFader`, 48dp tall for `Crossfader`) containing the existing narrower visual track,
  centered within it; the drag-value math keys off the unchanged dimension (height for
  `MasterVolumeFader`, width for `Crossfader`) so only the orthogonal dimension changes.
  **Resolved: applied** — `MasterVolumeFader`'s outer interactive `Box` widened to 48dp (containing
  the unchanged 12dp visual track, centered); `Crossfader`'s outer interactive `Box` heightened to
  48dp (containing the unchanged 12dp visual track, centered) — both use the exact same
  "bigger invisible touch zone around a smaller visual" technique already proven for `EqFader`.
  `heightPx`/`widthPx` still key off the outer `Box`'s unchanged dimension, so the drag-value math
  is untouched.

- [x] [Review][Patch] **EQ tap-to-set/drag-past-slop coverage tests only the bass band; mid/treble
  are independently wired at their own call sites and never exercised**
  [composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/FaderTapToSetTest.kt,
  composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt:361-378 (`EqFaderRow`'s
  three independently-parameterized `EqFader` call sites)] — the shared-composable justification
  ("all three bands share this single composable") is reasonable but unverified: each band's own
  call site independently wires its own `value`/`automationEngaged`/`onValueChange`/
  `contentDescriptionLabel`, so a copy-paste slip at the mid/treble call sites would not be caught
  by testing bass alone. **Fix:** add at least one more test (e.g. for the treble band) covering
  tap-to-set, closing the "one call site represents all three" assumption gap cheaply.
  **Resolved: applied** — new `eqFader_treble_tapUnderSlop_setsAbsolutePosition` test added to
  `FaderTapToSetTest.kt`, mirroring the existing bass test's pattern at a different tap offset —
  `:composeApp:desktopTest` green (8/8, up from 7/7).

**`defer`**

- [x] [Review][Defer] **Cross-target (Android) parity for this gesture code is unverified — only
  desktop Compose UI tests exist** [composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/FaderTapToSetTest.kt] —
  deferred, already tracked: Task 5 Subtask 5.3 (manual on-device verification) is honestly left
  unchecked in this story's own Tasks section, and `sprint-status.yaml` already carries an open
  action item for a future cross-target parity spot-check on this exact surface (filed via
  `sprint-change-proposal-2026-09-01.md`). Not silently dropped, appropriately out of this review's
  scope to force right now.
- [x] [Review][Defer] **No defense against, or test of, a second concurrent pointer touching the
  same control mid-gesture** [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MasterVolumeFader.kt:86,
  Crossfader.kt:80, DeckColumn.kt (EqFader)'s equivalent line — all use `changes.firstOrNull { it.id
  == pointerId } ?: break`, silently ignoring any other pointer] — deferred: a real gap (the
  replaced `detectDragGestures` had built-in, battle-tested multi-pointer robustness this hand-rolled
  state machine doesn't reproduce), but low real-world likelihood for a single-hand-operated DJ
  control, and properly designing/verifying a fix needs real multi-touch hardware, not just a blind
  code patch. Desktop's single-cursor test harness structurally cannot exercise or prove this path.
- [x] [Review][Defer] **The claimed "project owner's approval" for the new test-only Gradle
  dependency (AC-3 deviation) is not corroborated by any artifact** [composeApp/build.gradle.kts,
  `_bmad-output/implementation-artifacts/2-21-tap-to-move-master-volume-eq-crossfader.md`'s own
  Completion Notes] — deferred: `sprint-change-proposal-2026-09-01.md` (the story's own cited
  scope source) contains zero mention of this dependency or any pre-authorized AC-3 exception, so
  the "approval" claim rests solely on the dev agent's own self-report. Moot in practice: two
  subsequent stories (2.20, 2.23) have since built their own Compose UI tests on top of this exact
  dependency, making retroactive removal impractical regardless of the historical record.

**Dismissed as noise:** tap-to-set aborting EQ automation on any deliberate touch (this is the
correct, intended consequence of AD-4's own "user input wins over automation per control" — a tap
is genuine user input, not an accidental system event, not a bug); ~35 lines of gesture code
triplicated verbatim across 3 files (explicitly sanctioned by this story's own AC-4, a known,
deliberate, already-accepted tradeoff); self-attested test results having no CI artifact
(project-wide, already-explicitly-deferred infrastructure gap per the architecture docs, not
specific to this diff); exact-slop-boundary (`==`) behavior being unspecified/untested (a
vanishingly narrow edge case; the current strict `>` choice is reasonable and defensible); a
zero-size tap being silently swallowed when `heightPx`/`widthPx` isn't measured yet (matches this
exact codebase's own pre-existing convention for the drag path too; unreachable in practice for a
real human tap since layout measurement completes before any input is possible); a Completion
Notes wording overclaim ("multiple offsets" for EQ when only one was tested — the EQ coverage
patch above makes this accurate anyway); `kotlin.math.abs()` fully qualified inline instead of
imported once (cosmetic style nit, zero functional impact).

## Dev Notes

- This is a small, `composeApp`-only, UI-gesture-layer story — no `sharedCore`/`platformAudio`
  changes, matching the sprint-change-proposal's Technical Impact note: *"Stories 2-20, 2-21, 2-22
  are `composeApp`-only."*
- Relevant architecture/UX constraints: `UX-DR7`/`UX-DR10`/`UX-DR14` (eq-fader/master-volume/
  crossfader components) and `AD-21` (crossfader/master-volume never wear the automation glow;
  master volume is user-only) are all unaffected by this story and must not be touched.
- Testing standard for this codebase: locate and extend the existing composable tests for these
  three components rather than starting new suites from scratch; assert on the actual value
  delivered to `onValueChange` (not just that a pointer event registered).

### Current state / what changes / what must be preserved

**`MasterVolumeFader.kt`**
(`composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MasterVolumeFader.kt`, ~80 lines)
- Current: a single `pointerInput(Unit) { detectDragGestures(onDragStart = { dragBaseValue =
  currentValue.value }) { change, dragAmount -> ... } }`; vertical, bottom-anchored (0 at the
  bottom, 1 at the top, `120.dp`-tall track); `rememberUpdatedState(value)` feeds `dragBaseValue`
  on every `onDragStart` so a drag is always relative to the live authoritative value, never the
  raw touch point — this is the Story 2.7 fix, and it is kept as-is.
- Changes: the single `pointerInput(Unit) { ... }` block is replaced by a combined detector that
  first `awaitFirstDown()`s, tracks cumulative pointer movement against a named touch-slop
  constant, and either (a) on release-under-slop, calls `onValueChange` once with the absolute
  tapped value, or (b) on exceeding slop, continues into the existing relative-delta loop
  unchanged for the rest of that gesture.
- Must be preserved: the `heightPx`/`onSizeChanged` measurement, the `currentValue`
  `rememberUpdatedState` pattern for the drag-continuation path, the exact
  `"Master volume, $valuePercent percent"` content-description text, the visual track/cap
  rendering, and the fact that master volume never wears the automation glow (unrelated to this
  story — do not touch that absence of logic).

**`DeckColumn.kt`, `EqFader` composable** (private composable, ~lines 185-245)
- Current: an identical `detectDragGestures` pattern to Master Volume, plus the
  `automationEngaged` conditional border and `mergeDescendants = true` semantics with the extra
  `", automation engaged"` suffix; the KDoc (lines 185-190) explicitly states *"A continuous drag
  control, not tap-to-set"* and documents the Story 2.7 code-review history in detail (lines
  199-204) — this is the exact passage AC-5 requires be explicitly superseded, not silently
  dropped.
- Changes: the same combined-detector replacement as Master Volume. Because all three bands
  (bass/mid/treble — see the three existing call sites, e.g. the treble call site's
  `contentDescriptionLabel = "$deckLabel treble EQ"` around `DeckColumn.kt:180`) call this single
  private `EqFader` composable, updating it once covers all three bands with no per-band code.
- Must be preserved: the `automationEngaged` conditional border
  (`Modifier.border(BorderStroke(2.dp, UiColors.AccentActive), UiShapes.Full)`), the
  `mergeDescendants = true` semantics block and its exact content-description format/suffix, and
  the bottom-anchored fill direction (matches Story 2.6's placeholder fill direction).

**`Crossfader.kt`** (whole file, ~78 lines)
- Current: an identical `detectDragGestures` pattern, horizontal/left-anchored (0 at the left, 1
  at the right, `160.dp`-wide track); `role = Role.Button` semantics; KDoc states it copies
  *"`EqFader`/`TempoSlider`/`MasterVolumeFader`'s corrected `rememberUpdatedState` +
  relative-delta drag pattern verbatim."*
- Changes: the same combined-detector replacement; tap-to-set uses `offset.x / widthPx` (not
  `.y`/height, since this fader is horizontal).
- Must be preserved: `role = Role.Button`, the exact `"Crossfader, $valuePercent percent"`
  content-description text, and the "never wears the automation glow, no `automationEngaged`
  parameter exists" contract (unrelated to this story — no such parameter should be added).

### UX docs already updated — implement, don't re-propose

`DESIGN.md`'s `eq-fader`/`master-volume`/`crossfader` component descriptions and `EXPERIENCE.md`'s
Interaction Primitives section plus its own three component-table rows were already edited
2026-09-01 with additive "Drag or tap-to-set... a tap jumps to the tapped position; a drag
continues to move relative to the current value" language, explicitly citing
`sprint-change-proposal-2026-09-01.md`. This story is the code catching up to those
already-approved docs — do not edit `DESIGN.md`/`EXPERIENCE.md` as part of this story's tasks.

### Touch-slop: a clearly-named constant, not a magic number

Compose's own `detectDragGestures`/`detectTapGestures` resolve this exact tap-vs-drag ambiguity
internally via `viewConfiguration.touchSlop` (available inside `awaitPointerEventScope`) — the
sprint-change-proposal (§2 Technical impact) names this as *"the standard technique Material's own
sliders use internally."* However, the platform-supplied `ViewConfiguration.touchSlop` can differ
by platform/density, and `NFR-1` requires identical Android/Windows behavior, so prefer a single
project-owned named constant per component (following this codebase's existing precedent of naming
new gesture thresholds explicitly, e.g. Story 2.20's `JOG_HOLD_INITIAL_DELAY_MS`/
`JOG_HOLD_REPEAT_INTERVAL_MS`) rather than reading `viewConfiguration.touchSlop` directly inline —
for example:

```kotlin
/** Movement threshold below which a press-and-release counts as tap-to-set rather than a drag.
 *  A fixed, project-owned value (not the platform's own ViewConfiguration.touchSlop) so the
 *  tap/drag boundary is identical on Android and Windows (NFR-1) rather than drifting with
 *  platform/density defaults. */
private val TAP_TO_SET_TOUCH_SLOP = 8.dp
```

converted to px once at the top of the `pointerInput` block via `TAP_TO_SET_TOUCH_SLOP.toPx()`
(the `pointerInput` lambda's receiver, `PointerInputScope`, already extends `Density`, so no
`LocalDensity.current` lookup is needed). Whichever exact value is chosen, it must never appear as
a bare numeric literal inline in the gesture math — duplicate the named constant per file,
matching this story's AC-4/the codebase's existing per-component duplication convention, rather
than introducing a new shared constants file opportunistically.

### Project Structure Notes

- All three edited files stay in `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/` —
  consistent with the existing module layout (`composeApp`/`sharedCore`/`platformAudio`, AD-18);
  this story never crosses into `sharedCore` or `platformAudio`.
- No new files are added and no new Gradle dependency is introduced (AC-3).
- No conflicts with the unified project structure detected — this story only edits three already
  well-established composables in place.

### References

- [Source: `_bmad-output/planning-artifacts/sprint-change-proposal-2026-09-01.md`] §1 Issue
  Summary, item 8 (the original request and the tempo/progress-bar exclusions); §2 Impact
  Analysis, UX Design impact ("Needs additive edits for Story 2-21") and Technical impact (the
  `awaitPointerEventScope`/`awaitFirstDown` + touch-slop technique, "the standard technique
  Material's own sliders use internally"); §4.2 (this story's full scope draft: diff sketch,
  KDoc/duplication/testing requirements); §4.6 (the progress-bar action item); §5 Implementation
  Handoff ("independent of 2-20, can proceed in parallel").
- [Source: `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MasterVolumeFader.kt`] full
  read (80 lines) — current drag-only implementation and its Story 2.7 KDoc cross-reference.
- [Source: `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt`] `EqFader`
  composable and KDoc (lines 185-245) — current drag-only implementation and the detailed Story
  2.7 tap-to-jump-bug-fix history this story's KDoc update must explicitly supersede.
  Note: **File List should reference only the touched `EqFader` region**, not the whole
  566-line file, when this story reaches implementation.
- [Source: `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/Crossfader.kt`] full read (78
  lines) — current drag-only implementation, `Role.Button` semantics.
- [Source: `_bmad-output/planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/EXPERIENCE.md`]
  already-updated `eq-fader`/`master-volume`/`crossfader` rows and Interaction Primitives section
  — implement this language, do not re-propose changes to it.
- [Source: `_bmad-output/planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/DESIGN.md`]
  already-updated component descriptions for the same three components — same "implement, don't
  re-propose" note.
- [Source: `_bmad-output/planning-artifacts/epics.md`] `UX-DR22` (tempo's narrower drag-only ban,
  unaffected by this story), `UX-DR7`/`UX-DR10`/`UX-DR14` (the three components' baseline
  descriptions).
- [Source: `_bmad-output/implementation-artifacts/2-22-desktop-window-sizing-parity.md`] sibling
  backlog story from the same correct-course session — frontmatter/section-structure template
  followed by this story.

## Change Log

- **2026-09-02** — Implemented per `sprint-change-proposal-2026-09-01.md` §4.2. Added a combined
  `awaitPointerEventScope`/`awaitFirstDown` + named `TAP_TO_SET_TOUCH_SLOP` (8.dp) detector to
  `MasterVolumeFader`, `EqFader` (in `DeckColumn.kt`), and `Crossfader`: a press-and-release
  under slop calls `onValueChange` once with the tapped absolute position (bottom-anchored
  `1f - y/heightPx` for the vertical faders, left-anchored `x/widthPx` for the crossfader); a drag
  past slop re-anchors `dragBaseValue` to the live `currentValue` and continues the unmodified
  relative-delta loop (Story 2.7 fix preserved). The detector runs in an outer infinite loop so
  repeated taps keep working, and a cancelled release (`isConsumed` set during cancellation) is
  never interpreted as a tap-to-set. KDoc in all three files updated to the dual-gesture contract
  and to explicitly supersede `EqFader`'s prior Story 2.7 "not tap-to-set" language. New gesture
  suite `FaderTapToSetTest.kt` (7 tests, AC-9) added under `composeApp/src/desktopTest`; requires
  the test-only dependency `compose.desktop.uiTestJUnit4` (approved resolution to AC-9 — see
  Completion Note). Marks Story status `in-progress` → `review`. Subtask 5.3 (manual on-device
  verification) intentionally left unchecked for the human/AVD session.

- **2026-09-03** — Code review (Blind Hunter + Edge Case Hunter + Acceptance Auditor, run against
  `git diff 9433381~1 9433381` — this story's own isolated close-out commit). Triaged to 0
  decision + 7 patch + 3 defer + 7 dismissed; all 7 patches applied. `Crossfader.kt`'s regressed
  indentation fixed (subsumed into the gesture-block rewrite below); `EqFader`'s stale inline
  comment (still asserting a "continuous drag, not tap-to-set" contract Story 2.21's own KDoc
  three lines above it had just superseded) reworded to reference the historical fix without the
  contradiction; all three gesture blocks (`MasterVolumeFader`, `Crossfader`, `EqFader`) rewritten
  to: consume the pre-slop and release/cancel events (previously unconsumed, a real gap versus the
  replaced `detectDragGestures`' progressive consumption); apply the accumulated pre-slop movement
  (not just the crossing frame's own delta) when a drag begins, closing a subtle "silently drops
  up to 8dp of real finger movement" divergence from "unchanged" drag behavior independently found
  by all 3 review layers; gate the slop-crossing decision on 2D distance (`hypot`) instead of a
  single axis, closing a real misfire path where a large orthogonal-axis swipe could wrongly land
  as a tap-to-set at release. `MasterVolumeFader`/`Crossfader` touch targets widened to the project's
  own established ≥48dp floor (the exact gap Story 2.20's review already found and fixed for
  `EqFader`/`TempoSlider` in this same file) via the identical "invisible touch zone around an
  unchanged narrower visual" technique. New `eqFader_treble_tapUnderSlop_setsAbsolutePosition` test
  closes the "only bass band tested" coverage gap. 3 findings deferred to `deferred-work.md`
  (Android on-device parity still pending, already tracked; multi-pointer robustness; the AC-3
  test-dependency deviation's unconfirmed historical approval). Full regression green throughout
  (`:sharedCore:jvmTest` 436/436, `:platformAudio:desktopTest` 78/78, `:composeApp:desktopTest`
  31/31, fresh via `--rerun-tasks`). Status → done.

## Dev Agent Record

### Agent Model Used

`github-copilot/claude-sonnet-5`

### Debug Log References

- `composeApp/build/reports/tests/desktopTest/index.html` — full desktop test run report.
- `composeApp/build/test-results/desktopTest/TEST-com.ocbpautomixer.app.FaderTapToSetTest.xml` —
  7 tests, 0 failures (tap-to-set multi-offset + drag-after-tap + TempoSlider-no-tap).
- Failure-detour evidence during development: an earlier single-shot detector terminated its
  `pointerInput` coroutine after the first gesture, so a second tap delivered nothing — fixed by
  wrapping the gesture handling in an outer `while (true)` (mirrors `awaitEachGesture`'s restart
  semantics). Also: `PointerEventType.Cancel` does not exist in Compose (enum is only
  Press/Move/Release); cancellation is instead detected via the release change's `isConsumed`.
  Both were caught and fixed by the desktop UI-test injection, which drove real repeated pointer
  events through the Skiko renderer.
- **Second-pass code review regression** (2026-09-03, JAVA_HOME pinned to
  `C:\Users\steve\AppData\Local\ocbp-tools\jdk-21.0.12+8`, Temurin 21): ran
  `.\gradlew.bat --rerun-tasks :sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest`
  (genuinely fresh, not incremental) — `BUILD SUCCESSFUL`. Exact counts from the JUnit XML reports:
  `sharedCore:jvmTest` 436/436, `platformAudio:desktopTest` 78/78, `composeApp:desktopTest` 31/31
  (up from 30 — the new treble EQ test), zero failures anywhere. `FaderTapToSetTest` itself: 8/8,
  confirmed the new gesture-block rewrite (consume-everywhere + accumulated-delta + 2D-slop-check)
  preserves every existing tap/drag assertion exactly while adding the new treble coverage.

### Completion Notes List

- **Full suite green:** `:composeApp:desktopTest` 25 tests, 0 failures (7 new in
  `FaderTapToSetTest`); `:sharedCore:jvmTest` 421 tests, 0 failures;
  `:composeApp:compileDebugKotlinAndroid` builds clean. Run under JBR 17 (`JAVA_HOME` =
  `C:\Users\steve\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2`).
- **AC coverage:** (a) tap under slop sets absolute position on all three components — proven at
  multiple offsets (master volume 0.75/0.25, crossfader 0.25/0.75, bass EQ 1−(90/120)); (b) drag
  past slop stays relative to the pre-drag value and never delivers the touch-down position —
  proven for all three (asserts `values.none { == touchDownPosition }`); (c) `TempoSlider`
  delivers NO value on a plain tap (`tempoSlider_tapUnderSlop_deliversNoValue`). AC-6/AC-7
  verified via `git diff` on `DeckColumn.kt`: only imports, the `TAP_TO_SET_TOUCH_SLOP`
  constant, the `EqFader` KDoc, and the `EqFader` pointerInput block changed — no
  `TempoSlider`/progress-line hunks.
- **Approved deviation from Project Structure Notes** (AC-3): AC-9 required real gesture tests,
  and no composable gesture test infrastructure existed for these components. With the project
  owner's approval, a test-only dependency `implementation(compose.desktop.uiTestJUnit4)` was
  added to the `desktopTest` configuration in `composeApp/build.gradle.kts` and a new test file
  `FaderTapToSetTest.kt` created under `composeApp/src/desktopTest`. Production code remains
  dependency-free; no `sharedCore`/`platformAudio` changes.
- **Subtask 5.3 pending human/AVD verification:** organic pointer verification on Windows desktop
  and the `ocbp_fold` AVD/device is not runnable by the agent session. The desktop test-run
  harness exercises the identical Skiko renderer with real pointer-event injection, giving
  high-confidence coverage of the same tap/drag code paths.
- No `sprint-status.yaml` was edited beyond flipping `2-21` to `in-progress` during the session
  and to `review` at close-out (tracking statuses of sibling stories from the 2026-09-01 session
  were already present and are committed untouched).
- **Second-pass code review complete** (2026-09-03): resolved all 7 patch findings from a fresh,
  independent 3-layer review of this story's own isolated commit. Consume-everywhere discipline,
  accumulated-delta-on-crossing-frame, and 2D-distance slop gating are now identical across all
  three gesture blocks (`MasterVolumeFader`, `Crossfader`, `EqFader`); `MasterVolumeFader`/
  `Crossfader` touch targets now meet the same ≥48dp floor `EqFader`/`TempoSlider` already met via
  Story 2.20's own review. 1 new test (treble EQ tap-to-set). Full regression green (see Debug Log
  References above). 3 findings deferred to `deferred-work.md`, none blocking.

### File List

- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MasterVolumeFader.kt` (modified — full
  file). **Second-pass review:** gesture block rewritten (consume pre-slop/release events,
  accumulated-delta on the crossing frame, 2D-distance slop gating); interactive touch zone
  widened 12dp → 48dp around the unchanged 12dp visual track.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/Crossfader.kt` (modified — full file).
  **Second-pass review:** regressed indentation fixed; same gesture-block rewrite as
  `MasterVolumeFader`; interactive touch zone heightened 12dp → 48dp around the unchanged 12dp
  visual track.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` (modified — imports,
  `TAP_TO_SET_TOUCH_SLOP` constant, `EqFader` KDoc + pointerInput block only; `TempoSlider` and
  the progress line untouched per AC-6/AC-7). **Second-pass review:** `EqFader`'s stale inline
  comment reworded; same gesture-block rewrite as `MasterVolumeFader`/`Crossfader` (touch-zone
  width already correct since Story 2.20's own review).
- `composeApp/build.gradle.kts` (modified — `desktopTest` adds
  `implementation(compose.desktop.uiTestJUnit4)`, approved test-only dependency)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/FaderTapToSetTest.kt` (new — 7 AC-9
  gesture tests; **second-pass review** added 1 more — 8 total, including treble-band coverage)
