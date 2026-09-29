---
baseline_commit: dca0f63
---

# Story 5.7: Crossfader slim visual, stretched to fill unfolded, centred label

Status: done

## Story

As a user,
I want the crossfader to be a slim horizontal band that spans the space it has,
so that the mixer surface reads consistently with the other faders (project owner request 2026-09-27).

## Context (why this story exists — not in epics.md)

Direct project-owner request (2026-09-27), two parts:

1. **Halve the crossfader's height** so it reads like the EQ controls' *width* — i.e. a slim
   horizontal band, not a chunky 60dp slab.
2. **Stretch it to fill** the bottom-left region it occupies in the unfolded layout, with the
   `--||--` label **centred** under it rather than hugging the left edge.

This partially reverses Story 2.29 (`2-29-master-volume-knob-crossfader-resize.md`) AC-7, which
grew the crossfader 12dp → 60dp and made the *touch-target height match the visual track height*.
Part 1 of this story restores a slim visual. The touch-target half of 2-29's decision is
**deliberately retained** — see the disclosure in the Dev Agent Record.

Not in `epics.md`; no FR/NFR/AD change. This is a presentation-layer adjustment inside the
existing FR-2.4 crossfader surface.

## Acceptance Criteria

1. **Given** the unfolded bottom bar, **when** the crossfader renders, **then** its drawn
   track/cap band is **30dp** tall — half of Story 2.29's 60dp — placing it visually in line
   with `EqFader`'s 22dp visual track, per the owner's "read like the EQ controls' width".
2. **Given** the crossfader, **when** it is hit-tested, **then** its interactive band remains
   **48dp** tall — the UX-DR20/FR-2.1 `>=48dp` touch-target floor, the same value `EqFader` and
   `TempoSlider` use. AC-1 reduces the *visible* band only; the invisible touch band is not
   reduced with it.
3. **Given** the `Crossfader` composable, **when** it is laid out, **then** it carries **no
   intrinsic width** — the hardcoded `160.dp` is removed from the composable and width becomes
   call-site-owned.
4. **Given** the unfolded bottom bar, **when** the crossfader renders, **then** it **fills the
   full width** of the bottom-left region (`fillMaxWidth()`), consuming the space Story 2.29 AC-6
   vacated when the master fader moved to the toolbar.
5. **Given** the unfolded bottom bar, **when** the `--||--` label renders, **then** it is
   **horizontally centred** under the stretched crossfader, not left-aligned.
6. **Given** the folded view, **when** the swipe-up-recalled crossfader renders, **then** it keeps
   an explicit **160dp** width at its existing `BottomCenter` alignment and `S4` bottom padding —
   the stretch-to-fill is an unfolded-bottom-bar-only request, and the folded overlay's compact
   footprint (plus its swipe-up recall / generous auto-hide, FR-2.4/UX-DR14) is unchanged.
7. **Given** any crossfader gesture (tap-to-set, drag), **when** the value is computed, **then**
   the math is unchanged — it keys off `widthPx` only, never height, so neither AC-1 nor AC-3
   disturbs the gesture contract or `TAP_TO_SET_TOUCH_SLOP`.
8. **Given** the crossfader, **when** automation is active, **then** it still **never** wears the
   automation glow (AD-21/UX-DR14) — automation drives per-deck gain, not the crossfader.
   Unchanged by this story.

## Tasks / Subtasks

- [x] **Task 1: Split crossfader touch height from visual track height** (AC: 1, 2, 3, 7, 8)
  - [x] `Crossfader.kt` — add `CROSSFADER_TOUCH_HEIGHT = 48.dp` (interactive hit-test band) and
    `CROSSFADER_TRACK_HEIGHT = 30.dp` (drawn band), each with KDoc stating why the split exists.
  - [x] Outer `Box`: `.width(160.dp).height(60.dp)` → `.height(CROSSFADER_TOUCH_HEIGHT)`; drop
    the `width` import.
  - [x] Inner visual track `Box`: `.width(160.dp).height(60.dp)` → `.fillMaxWidth().height(CROSSFADER_TRACK_HEIGHT)`.
  - [x] Inner fill `Box`: `.height(60.dp)` → `.height(CROSSFADER_TRACK_HEIGHT)`.
  - [x] Update the composable's KDoc to record the call-site-owned-width contract.
- [x] **Task 2: Unfolded stretch + centred label** (AC: 4, 5)
  - [x] `MixerScreen.kt` unfolded bottom-bar `Column` — add `horizontalAlignment = Alignment.CenterHorizontally`;
    pass `modifier = Modifier.fillMaxWidth()` to the `Crossfader` call.
  - [x] `--||--` `Text` now centres under the stretched fader (no per-child change needed — the
    `Column`'s new `horizontalAlignment` does it).
- [x] **Task 3: Folded width pinned at the call site** (AC: 6)
  - [x] `MixerScreen.kt` folded overlay — add `.width(160.dp)` before the existing
    `.align(Alignment.BottomCenter).padding(bottom = UiSpacing.S4)`, with a comment recording that
    the width now lives here rather than inside the composable.
- [x] **Task 4: Update test call sites for the new width contract** (AC: 3, 7)
  - [x] `FaderTapToSetTest.kt` — both `Crossfader` call sites now pass `modifier = Modifier.width(160.dp)`.
    The tests' tap/drag coordinates are written against a 160dp fader, so the width must be
    pinned explicitly or `widthPx` would be 0 and the gesture math would not be exercised.
- [x] **Task 5: Verification**
  - [x] `.\gradlew.bat :composeApp:desktopTest :sharedCore:jvmTest :platformAudio:desktopTest --rerun-tasks`
    → **BUILD SUCCESSFUL in 2m, 23/23 actionable tasks executed** (all fresh, no UP-TO-DATE).
    - `composeApp:desktopTest` → **83 tests, 0 failures, 0 errors, 0 skipped** (15 classes)
    - `sharedCore:jvmTest` → **571 tests, 0 failures, 0 errors, 0 skipped** (38 classes)
    - `platformAudio:desktopTest` → **101 tests, 0 failures, 0 errors, 0 skipped** (10 classes)
    - **Total 755 tests, 0 failures, 0 errors, 0 skipped.** Result XML timestamps 23:50–23:52
      on 2026-09-28, i.e. genuinely re-executed rather than up-to-date cached.
- [x] **Task 6: Code review remediation (2026-09-29, added by `bmad-code-review`)**
  - [x] Owner resolved the single `decision-needed` (fixed 160dp drag range, matching
    `MasterVolumeKnob.KNOB_DRAG_RANGE`) and applied all 11 patches — see `### Review Findings`.
  - [x] 5 new tests added, each confirmed to fail when its invariant is deliberately broken:
    - [x] **AC-2** `crossfader_touchBandStaysAtThe48dpA11yFloor` — mutation-checked: setting
      `CROSSFADER_TOUCH_HEIGHT = 30.dp` turns exactly this one test red (18 tests, 1 failed), and
      nothing else. A test that cannot fail is not a guard, so this was verified rather than assumed.
    - [x] **AC-1 (structural)** `crossfader_touchBandExtendsBeyondTheDrawnTrack` — taps 3dp outside
      the centred 30dp track; proves the 30dp draw sits *inside* the 48dp band, not that it is
      exactly 30dp.
    - [x] **AC-4** `unfolded crossfader stretches to fill the bottom-left region`
    - [x] **AC-5** `the crossfader label is centred under the stretched unfolded crossfader`
    - [x] **Pre-existing gap** `crossfader_purelyVerticalDragPastSlop_doesNotFireTapToSet` — closes
      untested-`hypot`-slop from Story 2.21. First written as `values.isEmpty()` and it **failed**:
      crossing the 2D slop legitimately delivers `0f` (zero horizontal delta ⇒ value unchanged).
      Re-specified to the actual contract — the vertical press must never deliver the tap-to-set
      value `80/160 = 0.5`. The failure was a wrong assertion, not a wrong gesture gate.
  - [x] Re-verified after the review patches, `--rerun-tasks`, nothing UP-TO-DATE, JDK 17
    `eclipse_adoptium-17-amd64-windows.2`:
    - `composeApp:desktopTest` → **88 tests, 0 failures, 0 errors, 0 skipped** (15 classes)
      — 83 + the 5 new tests above
    - `sharedCore:jvmTest` → **571 tests, 0 failures, 0 errors, 0 skipped** (38 classes)
    - `platformAudio:desktopTest` → **101 tests, 0 failures, 0 errors, 0 skipped** (10 classes)
    - **Total 760 tests, 0 failures, 0 errors, 0 skipped.**
  - [x] **Flake ruled out, not waved away.** An earlier post-review run failed
    `MixerControllerTest` repeatedly in `sharedCore` — a *different* case each time
    (Story 3_12 HELD-candidate restore, natural end-of-stream, `onStop on DECK_1`,
    `onPlayPause on DECK_2`), all failing as `AssertionError: condition not met within 2000ms`,
    i.e. `waitUntil` timeouts. This is **not** a regression from this story: the diff touches
    zero `sharedCore` files, `sharedCore` has no reference to `composeApp`, and a varying
    culprit is the signature of a timing flake rather than a logic error. Confirmed by
    re-running on a fresh JVM after the daemon was stopped — 571/571 green, twice, with
    `sharedCore` untouched throughout. The suspected cause is the long-lived Gradle daemon
    (1h+ uptime across ~10 consecutive builds this session) accumulating under load; it is
    recorded here as a **watch item for the next agent who sees a stray `MixerControllerTest`
    timeout**, not as a clean bill of health for that suite.

### Review Findings

Code review `dca0f63..757604c` (4 layers: Blind Hunter, Edge Case Hunter, Acceptance Auditor,
Verification Gap Hunter). Triage as found: 1 `decision-needed`, 10 `patch`, 4 `defer`, 4
dismissed as noise. After the owner resolved the decision and it was converted to a patch:
**1 `decision-needed` (resolved) + 11 `patch` (all applied) + 4 `defer`** — 0 outstanding.

**Decision needed (resolved)**

- [x] [Review][Decision] Drag gain collapsed ~3x by the unfolded stretch — **RESOLVED
      2026-09-29, project owner chose the fixed-range option** (mirror the sibling
      `MasterVolumeKnob`). Converted to the first patch below.

**Patch**

- [x] [Review][Patch] Adopt a fixed 160dp drag range so unfolded and folded drag gain match —
      `Crossfader.kt:151,158`. Both conversions divide by `widthPx`, which AC-4 changed from a
      constant 160dp to the bottom-left region width (~460–490dp at the 852dp reference window),
      so a full 0→1 drag now needs ~480dp of finger travel instead of 160dp — the same control is
      ~3x less sensitive unfolded than folded. Fix: add `CROSSFADER_DRAG_RANGE = 160.dp` beside
      the two height constants and divide the two drag deltas by `dragRangePx`, mirroring
      `MasterVolumeKnob.KNOB_DRAG_RANGE` (`MasterVolumeKnob.kt:51`). **Tap-to-set keeps using
      `widthPx`** — the track genuinely is that wide, so tapping the far end must still reach
      1.0. Record why in the KDoc, since this is the second deviation from the "drag is
      proportional to track length" assumption and a future reader will otherwise "simplify" it
      back.
- [x] [Review][Patch] KDoc falsely certifies the gesture contract as untouched —
      `Crossfader.kt:90-91`. "Both value conversions still key off `widthPx` (never height), so
      the gesture contract is untouched by either change" is literally true of the formula and
      false of the effect: `widthPx` itself tripled. A future reader auditing this control would
      be told by the code's own docs that drag feel is unchanged. Must be corrected regardless of
      how the decision item above is resolved.
- [x] [Review][Patch] The story's stated reason for having no layout tests is factually wrong —
      `story:119-123,190`. "No test harness covers `MixerScreen`'s bottom bar" is false:
      `WaveformMixMarkersTest.kt:253-334` (`RenderMixer`) renders the full `MixerScreen` in both
      `UNFOLDED` and `FOLDED` states in the same test source set, on the same
      `compose.desktop.uiTestJUnit4` dependency, and the crossfader node
      (`"Crossfader, 50 percent"`) is present in its tree.
- [x] [Review][Patch] The story declares the coverage gap "closed" by a visual pass that
      structurally cannot close it — `story:116-119,187-191`. A human eye cannot distinguish
      30dp from 34dp, nor verify a 48dp band that is invisible by construction. The pass
      establishes "it looks slimmer", not "it is exactly 30dp" and not "the hit band is 48dp".
- [x] [Review][Patch] AC-1/2/4/5/6 have no automated assertion, and both "updated" tests would
      pass with this story fully reverted — `FaderTapToSetTest.kt:45,312`. The only test edit is
      `modifier = Modifier.width(160.dp)`, a compile fix for the signature change. Both tests
      inject at `center.y` (height-relative) and assert only x-derived values, so they are
      invariant to every height change; the drag math reads only `widthPx`, which the test's own
      modifier supplies. Revert `Crossfader.kt` + `MixerScreen.kt` to `dca0f63` and all 755 tests
      still pass. Concrete replacements are costed in the review record below.
- [x] [Review][Patch] Story Debug Log contradicts its own Completion Note on working-tree
      contents — `story:136-138` claims "exactly these three modified files ... nothing else in
      the working tree", while `story:192-195` states the tree also held the story file and
      `sprint-status.yaml`. The commit touches five files.
- [x] [Review][Patch] Stale present-tense KDoc now false — `Crossfader.kt:71-75`. The Story 2.21
      paragraph still asserts the "unchanged 12dp visual track" and "still 160dp" in the present
      tense; both are now false (30dp, and no width at all). The newer 2026-09-27 paragraph
      supersedes them narratively but the false sentences were not corrected or marked historical.
- [x] [Review][Patch] Stale cross-file precedent — `MasterVolumeKnob.kt:45-51`. `KNOB_DRAG_RANGE`'s
      KDoc justifies 160dp as matching "the fader cluster's own ~160dp horizontal scale, e.g.
      `[Crossfader]`'s width". The crossfader's unfolded width is now ~460–490dp, so the cited
      precedent no longer exists — and ironically the comment now argues for the fix the decision
      item above needs.
- [x] [Review][Patch] KDoc cites the sibling controls on the wrong axis — `Crossfader.kt:35-36,45-46`.
      `EqFader`'s 48dp is its **width** (its height is 120dp, `DeckColumn.kt:688-689`) and its
      22dp visual track is likewise a **width** (`DeckColumn.kt:798-799`). Only `TempoSlider`
      provides a genuine 48dp-height / 8dp-visual-height precedent. The "bigger invisible touch
      zone" technique claim is still true and idiomatic — just better evidenced by `TempoSlider`.
- [x] [Review][Patch] Undocumented `coerceIn(0.01f, 0.99f)` now yields a width-dependent artefact
      — `Crossfader.kt:196`. With no comment, and no same guard as `TempoSlider` (whose
      `weight()` clamp prevents a real crash that `fillMaxWidth` does not), the cap nub at
      `value = 0f` is 1.6dp folded but ~5dp unfolded, while `semantics` announces "0 percent".
- [x] [Review][Patch] `sprint-status.yaml` repair statistics are off by one — `story:225-233`.
      "10 key lines renormalised" is 9 re-indented plus 1 genuinely new (`5-7`), and "70/70 story
      and epic keys preserved" is 69 preserved plus 1 added. The repair itself is verified sound
      (old file fails `yaml.safe_load`; new file parses; 20 action items, 8 open, intact).

**Deferred (pre-existing, not caused by this change)**

- [x] [Review][Defer] Folded overlay exactly covers the folded transport row, killing
      Play/Skip/Stop for 5s after every swipe-up recall — `MixerScreen.kt:369-373` — deferred,
      pre-existing. See deferred-work.md.
- [x] [Review][Defer] Bottom-bar crossfader collapses to 0dp (inert *and* invisible) when the
      window is narrower than the Row's fixed children demand, ~383dp; the desktop `WindowState`
      sets no `minimumSize` — `main.kt:70` — deferred, pre-existing. Attribution verified
      empirically: `Modifier.width(160.dp)` measures 0px under an incoming `maxWidth = 0`, so the
      old hardcoded 160dp was never a floor in this configuration. See deferred-work.md.
- [x] [Review][Defer] Folded auto-hide is not interaction-aware: the `LaunchedEffect` is keyed on a
      Boolean, so a drag near the 5s deadline can have the crossfader removed mid-gesture —
      `MixerScreen.kt:295-300` — deferred, pre-existing. See deferred-work.md.
- [x] [Review][Defer] The 2D `hypot` tap-vs-drag slop gate has no test; reverting it to
      `abs(totalXDelta) > touchSlopPx` would leave the suite fully green because every move in both
      crossfader tests is purely horizontal — `Crossfader.kt:139` — deferred, pre-existing since
      Story 2.21's review mandated the fix but added no test for it. See deferred-work.md.

**Dismissed as noise / corrected attribution**

- "Tests were weakened by the width change" — disproved; no test was deleted, weakened or
  re-scoped, and the arithmetic in both is unchanged.
- "AC-3 removed a 160dp floor that the narrow-window collapse depended on" — **empirically
  disproved** during triage; `Modifier.width()` is coerced into the incoming constraint, so both
  the old and new forms measure 0px under `maxWidth = 0`. The issue is real but pre-existing, and
  is routed to `defer` above rather than charged against this story.
- "The `sprint-status.yaml` Change Log omits that 5-7 was registered as `review`" — immaterial;
  the File List and the file itself both cover it.
- Story 2.29's characterisation (12dp → 60dp, touch height matching track height) — verified
  accurate against `2-29-master-volume-knob-crossfader-resize.md`.

## Dev Notes

### Files

- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/Crossfader.kt` (UPDATE)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` (UPDATE)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/FaderTapToSetTest.kt` (UPDATE)

### Token/architecture guardrails

- No new state, no new command, no new token. `crossfader` stays in `MixerState` and routes
  through the existing `Command.CrossfaderChanged` → `MixerReducer` path. `App.kt` wiring is
  untouched.
- Touch-target floor (UX-DR20/FR-2.1, UX-DR23) is the reason the two heights are separate
  constants rather than one. A prior code review explicitly hardened this control's hit area; a
  single shared height would silently regress it.
- Focus order (UX-DR23: Deck 1 → Deck 2 → master → crossfader → transport) is unchanged — no
  reordering of declaration, only sizing.
- Automation glow (AD-21) never touches the crossfader; no `automationEngaged` flag involved.
- Matches the "bigger invisible touch zone around a smaller visual" technique `EqFader` and
  `TempoSlider` already use in this codebase.

### Coverage boundary (honest)

> **Corrected 2026-09-29 by code review.** The original text in this section claimed the human
> visual pass "closed" the outstanding coverage gap, and gave "no test harness covers
> `MixerScreen`'s bottom bar" as the reason there were no layout assertions. **Both statements were
> false.** A human eye cannot distinguish 30dp from 34dp, nor verify a hit band that is invisible by
> construction; and the harness plainly exists — `WaveformMixMarkersTest.RenderMixer` renders the
> full `MixerScreen` in both fold states, in this same test source set, on the same
> `compose.desktop.uiTestJUnit4` dependency. The gap is now closed by real assertions; the accurate
> record is below.

- **Human visual pass: CONFIRMED (2026-09-28).** The project owner visually verified the change is
  implemented — the slim 30dp band, the unfolded stretch, and the centred `--||--` label. This is
  real evidence of *appearance*; it is **not** evidence of the exact dp values, and it never claimed
  to close the measurement gap below.
- **Now covered by automated assertions (added 2026-09-29 by the code review):**
  - **AC-2** — `crossfader_touchBandStaysAtThe48dpA11yFloor` measures the laid-out semantics node
    and pins the interactive band at 48dp. Verified to go **red** under a deliberate mutation
    (`CROSSFADER_TOUCH_HEIGHT` → 30dp), so it is a real regression guard, not a tautology.
  - **AC-1 (structural)** — `crossfader_touchBandExtendsBeyondTheDrawnTrack` taps 3dp from the top
    and bottom of the 48dp band (outside the centred 30dp track) and requires both to be
    delivered, pinning the *structure* of the split. It deliberately cannot distinguish 30dp from
    22dp or 40dp; asserting that exactly would require adding a `testTag` to production code,
    which was judged not worth a production test-hook for an aesthetic pixel value.
  - **AC-4** — `unfolded crossfader stretches to fill the bottom-left region` compares the real
    laid-out crossfader width against the transport row's, so dropping `fillMaxWidth()` or the
    `weight(1f)` wrapper fails it.
  - **AC-5** — `the crossfader label is centred under the stretched unfolded crossfader` compares
    the `--||--` node's measured centre against the crossfader's, so dropping
    `CenterHorizontally` fails it.
  - **Pre-existing gap closed in passing** — `crossfader_purelyVerticalDragPastSlop_doesNotFireTapToSet`
    covers the 2D `hypot` slop gate that had been untested since Story 2.21.
- **Still uncovered: AC-6** (the folded overlay's explicit 160dp pin). The folded crossfader is
  only composed after the swipe-up reveal, which is gesture-gated; writing that test is
  disproportionately expensive and flake-prone. The folded footprint remains covered only by the
  owner's confirmation that it still renders. This is a genuine, deliberately accepted gap.
- Folded-view footprint (AC-6) was not re-exercised by hand beyond confirming it still renders;
  the swipe-up recall / auto-hide behaviour is unchanged code and remains covered by the
  pre-existing `desktopTest` suite.

## Dev Agent Record

### Agent Model Used

opencode (big-pickle) — create-story + dev pass, 2026-09-28.

### Debug Log References

Implemented against a clean `composeApp` tree. At story start `git status` showed the three code
files below modified against `HEAD dca0f63`, alongside this story file and `sprint-status.yaml`
(also modified, for the YAML repair described in the Change Log) — five files in total, no
carry-over conflict, and nothing else in the working tree.

**Design decision, disclosed (the touch-target/visual-height split).** The owner's request
("half the height of the crossfader control") and Story 2-29 AC-7's ruling that "the touch-target
height matches the track" pull in opposite directions once the floor is considered: halving 60dp to
30dp would also halve the touch target to 30dp, **below** the UX-DR20/FR-2.1 `>=48dp` floor and
below UX-DR23's accessibility floor. So this story splits the two, which is a deviation from
2-29 AC-7's literal "touch height matches track height" wording:

- Drawn band: 60dp → **30dp** (the owner's literal request).
- Hit-test band: stays **48dp** (2-29's intent — more grab surface — preserved, and the a11y
  floor not regressed).

The user's *perceived* grab area therefore shrinks by 12dp of visual band but the *actual* hit area
remains the full 48dp. This is the same invisible-touch-zone technique `EqFader`/`TempoSlider`
already use here, so it is idiomatic for this codebase rather than a novel workaround. Both
constants carry KDoc explaining the split, and the composable KDoc records the disclosed
divergence from 2-29 AC-7 so a future reader does not "fix" the 30dp/48dp mismatch by merging the
constants.

**Second disclosure — width became call-site-owned (AC-3).** Removing the composable's hardcoded
`160.dp` width is a real API change: any future call site that forgets to pass a width will lay
out at 0dp and silently break tap-to-set (the value math divides by `widthPx`). The two existing
call sites and both test call sites were updated in the same change, and the folded-site comment
records why the width is pinned there. No default width was added — a default would have masked
the AC-4/AC-6 asymmetry the owner actually asked for.

### Completion Notes List

- AC-1 (slim visual): implemented — `CROSSFADER_TRACK_HEIGHT = 30.dp` applied to both the track
  `Box` and the fill `Box`, so no 60dp remnant survives the drawn band. The split's *structure* is
  now asserted by `crossfader_touchBandExtendsBeyondTheDrawnTrack`; the exact 30dp figure is
  inspect-only (see Coverage boundary).
- AC-2 (touch floor): implemented and now **asserted** — `CROSSFADER_TOUCH_HEIGHT = 48.dp` on the
  outer hit-test `Box`, pinned by `crossfader_touchBandStaysAtThe48dpA11yFloor`, which was
  confirmed to fail under a deliberate mutation of the constant.
- AC-3 (no intrinsic width): implemented — the `.width(160.dp)` modifier and the
  `androidx.compose.foundation.layout.width` import are both gone from `Crossfader.kt`. Note this
  is a negative source claim, not a behavioural one; what IS behaviourally asserted is that the
  caller's width wins (AC-4) and that a pinned width reaches the gesture math (the two
  tap/drag tests).
- AC-4 (unfolded fill): implemented — `modifier = Modifier.fillMaxWidth()` at the unfolded call
  site; the enclosing `Column(modifier = Modifier.weight(1f))` is what supplies the full region.
  Now **asserted** by `unfolded crossfader stretches to fill the bottom-left region`.
- AC-5 (centred label): implemented — `horizontalAlignment = Alignment.CenterHorizontally` on the
  wrapping `Column` centres the `--||--` `Text`. Now **asserted** by `the crossfader label is
  centred under the stretched unfolded crossfader`.
- AC-6 (folded unchanged): implemented — `.width(160.dp)` added at the folded call site, with
  `BottomCenter` alignment and `S4` padding intact; swipe-up recall / auto-hide logic untouched.
  **Not** asserted (gesture-gated composition) — see Coverage boundary.
- AC-7 (gesture contract): implemented and now partly asserted. `widthPx` remains the input to
  tap-to-set and neither height constant is read by any gesture code. The 2D `hypot` slop gate,
  previously untested since Story 2.21, is now covered by
  `crossfader_purelyVerticalDragPastSlop_doesNotFireTapToSet`. **Corrected by code review:** the
  claim that "the gesture contract is untouched by either change" was false in effect — AC-4 made
  `widthPx` ~3x larger, so drag GAIN changed even though the formula did not. Resolved by the
  owner's 2026-09-29 decision to decouple drag from track width (see `CROSSFADER_DRAG_RANGE`).
- AC-8 (no automation glow): verified — no `AccentActive`/glow token touched in the diff; the
  crossfader's colours remain `ControlTrack`/`ControlCap`. Structurally unbreakable too: `ControlId`
  has no crossfader member, so no `automationEngaged` flag can exist for it.
- Verification (fresh `--rerun-tasks`, JDK 17 `eclipse_adoptium-17-amd64-windows.2`, app closed
  so the Gradle daemon was free and every task genuinely re-executed rather than served
  UP-TO-DATE): `:composeApp:desktopTest` **83/83**, `:sharedCore:jvmTest` **571/571**,
  `:platformAudio:desktopTest` **101/101** — **755 tests, 0 failures, 0 errors, 0 skipped**,
  `BUILD SUCCESSFUL in 2m`, 23/23 actionable tasks executed. Result-XML timestamps 23:50–23:52.
- Coverage boundary: human visual pass CONFIRMED by the project owner 2026-09-28 — real evidence
  of appearance (the 30dp band, the unfolded stretch, the centred label all look as specified), but
  **not** of the exact dp values, which is why the code review added real assertions rather than
  treating the visual pass as closure. See the corrected Coverage boundary section above for what
  is now asserted (AC-1 structural, AC-2, AC-4, AC-5) and what remains genuinely open (AC-6).
- No commit made this session (git policy: commit only on explicit request). The working tree held
  exactly this story's three code files, plus the story file and `sprint-status.yaml`. Committed
  and pushed on the project owner's instruction 2026-09-28, after the human visual pass was
  confirmed.

### File List

- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/Crossfader.kt` (UPDATE)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` (UPDATE)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MasterVolumeKnob.kt` (UPDATE — 2026-09-29
  code review; KDoc only, no behaviour change)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/FaderTapToSetTest.kt` (UPDATE)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/WaveformMixMarkersTest.kt` (UPDATE —
  2026-09-29 code review; the AC-4/AC-5 layout assertions. Pre-existing file, already the host
  of the `RenderMixer` full-`MixerScreen` harness, so it was not created by this review)
- `_bmad-output/implementation-artifacts/5-7-crossfader-slim-stretched-centred-label.md` (NEW)
- `_bmad-output/implementation-artifacts/deferred-work.md` (UPDATE — 2026-09-29 code review; four
  pre-existing findings appended)
- `_bmad-output/implementation-artifacts/sprint-status.yaml` (UPDATE)

## Change Log

- 2026-09-28: story created via `bmad-create-story` from a direct project-owner request
  (2026-09-27) not originating in `epics.md` — crossfader visual band halved to 30dp with the
  48dp touch floor preserved, width made call-site-owned, unfolded stretched to fill the
  bottom-left region, `--||--` label centred, folded width pinned at 160dp. Disclosed the
  deliberate deviation from Story 2-29 AC-7's "touch height matches track height" wording and the
  call-site-owned-width API change. Status → review.
- 2026-09-28: dev pass — all 5 tasks complete. `Crossfader.kt` splits
  `CROSSFADER_TOUCH_HEIGHT` (48dp) from `CROSSFADER_TRACK_HEIGHT` (30dp) and drops the hardcoded
  160dp width + its import; `MixerScreen.kt` unfolded call site passes `fillMaxWidth()` with the
  label centred via the wrapping `Column`, folded call site pins 160dp; both `FaderTapToSetTest`
  call sites pin 160dp. Full fresh `--rerun-tasks` verification with the app closed (daemon free,
  nothing UP-TO-DATE): `:composeApp:desktopTest` 83/83, `:sharedCore:jvmTest` 571/571,
  `:platformAudio:desktopTest` 101/101 — **755 tests, 0 failures, 0 errors, 0 skipped**,
  `BUILD SUCCESSFUL in 2m`. No human visual pass yet. No commit.
- 2026-09-28: human visual pass **confirmed by the project owner** — the slim 30dp band, the
  unfolded stretch-to-fill, and the centred `--||--` label all verified as implemented. The
  previously-open coverage gap is closed; status remains `review` pending `bmad-code-review`
  (this story has not been through an adversarial review pass yet). Committed and pushed.
- 2026-09-29: **code review completed** (4 layers: Blind Hunter, Edge Case Hunter, Acceptance
  Auditor, Verification Gap Hunter) over `dca0f63..757604c` — 1 decision, 11 patches, 4 deferrals,
  4 dismissed. The code itself was found correct on every literal AC; the failures were in the
  evidence layer plus one undisclosed side-effect of the stretch. Owner resolved the one decision
  (adopt a fixed 160dp drag range) and applied all 11 patches:
  - **Behaviour change:** added `CROSSFADER_DRAG_RANGE = 160.dp`; the two DRAG conversions now
    divide by it instead of `widthPx`, matching `MasterVolumeKnob.KNOB_DRAG_RANGE`, so unfolded and
    folded drag gain match again. Tap-to-set still divides by the real `widthPx`.
  - **New tests (5):** AC-2 48dp touch-floor guard (verified to fail under a deliberate mutation of
    the constant, so it is a real guard), AC-1 structural split guard, AC-4 unfolded-stretch
    assertion, AC-5 label-centring assertion, and — closing a gap open since Story 2.21 — a 2D
    `hypot` slop-gate test.
  - **Record corrections:** the "no test harness covers `MixerScreen`'s bottom bar" claim was false
    (`WaveformMixMarkersTest.RenderMixer` exists and the new layout tests live there); the claim
    that the human visual pass "closed" the coverage gap was false; the Debug Log's working-tree
    description contradicted the Completion Note; two KDoc paragraphs still asserted superseded
    numbers in the present tense; `MasterVolumeKnob`'s `[Crossfader]`-width precedent was
    invalidated by the width change; two sibling-control height citations were on the wrong axis;
    the fill clamp's purpose was undocumented; and the `sprint-status.yaml` repair statistics were
    off by one.
  - **Deferred (pre-existing, now in `deferred-work.md`):** the folded crossfader overlay exactly
    covers the folded transport row (Play/Skip/Stop dead for 5s after every swipe-up recall); the
    bottom-bar crossfader collapses to 0dp when the window is narrower than ~383dp with no
    `minimumSize` on the desktop `WindowState`; the folded auto-hide can remove the crossfader
    mid-drag; and the `hypot` slop gate — the last of which this review has now closed with a test.
  - The 0dp-collapse attribution was settled **empirically** during triage: a throwaway probe
    confirmed `Modifier.width(160.dp)` measures 0px under an incoming `maxWidth = 0`, so the old
    hardcoded width was never a floor in that configuration and the issue is pre-existing, not
    introduced by removing it.
- 2026-09-28: `sprint-status.yaml` repaired in the same session (UNREQUESTED, pre-existing, not
  introduced by this story): the committed file at `HEAD dca0f63` did **not** parse as YAML —
  (1) 177 lines of session prose appended into the `last_updated:` scalar, (2) story keys
  indented inconsistently at 0/2/3/4 spaces inside `development_status`, (3) two `action_items`
  entries dumped at column 0 outside the list. Prose demoted to comments (no history lost), 9
  key lines renormalised to 2 spaces (a 10th is this story's own new entry, not a re-indent), the
  2 stray list items re-indented. Verified 69 pre-existing story and epic keys preserved plus 1
  added (this story's `review` entry), 20 action items (8 open) intact, `last_updated: 2026-09-28`,
  file now
  parses. Backup of the pre-repair file kept outside the repo. Noted because the sprint tracker
  has likely been unreadable to YAML-parsing tooling since 2026-09-27.
