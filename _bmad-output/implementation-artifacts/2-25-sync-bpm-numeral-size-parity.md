---
baseline_commit: ec661485b2f5cbf65c5df6ba92827c214990c7d0
---

# Story 2.25: SYNC BPM numeral size parity with the deck label

Status: done

<!-- Note: Validation is optional. Run validate-create-story for quality check before dev-story. -->

## Story

As a user,
I want the SYNC (tempo-adjusted) BPM readout in each deck header to sit at the same size as the deck-id label beside it,
so that the deck header reads cohesively and the oversized numeral does not dominate the row (W4).

## Context (why this story exists — not in epics.md)

This does not appear in `epics.md` as an originally-planned story — it is filed as a backlog story via
`sprint-change-proposal-2026-09-03.md` Section 4.3. A fresh-reset user-testing session found the `SyncIndicator`'s
"SYNC nnn" numeral rendered at `UiType.Display` (the large display scale, ≈24sp) while the adjacent deck-id label
(`DeckHeader`) renders at `UiType.ControlLabel` (the small control-label scale, ≈14sp) — the two read at
drastically different sizes in the same row, and the user wants them to match the smaller label size.

Confirmed by direct source inspection:
- `DeckColumn.kt:226` — `DeckHeader`'s deck-id label: `style = UiType.ControlLabel`.
- `DeckColumn.kt:260` — `SyncIndicator`'s "SYNC nnn" numeral: `style = UiType.Display`.

This is a **pure token change** on one `Text` call — no state, no reducer, no audio, no new file. The actual
`syncBpmText(...)` value logic and the accessibility `contentDescription` are unchanged (AC-2). UX-DR13 names the
component's readout role as `display` numerals, so the design doc's stated role is what this story tightens to
match the observed, cohesive deck header — a one-line doc note below, not a redesign.

## Acceptance Criteria

1. **Given** `DeckColumn.kt`'s `SyncIndicator` renders its `"SYNC {bpmText}"` `Text` with `style = UiType.Display`
   (`DeckColumn.kt:260`), **when** this story is implemented, **then** that `style` becomes `UiType.ControlLabel` —
   the same token the adjacent `DeckHeader` deck-id label uses (`DeckColumn.kt:226`). This is a one-line,
   verbatim change per sprint-change-proposal Section 4.3.

2. **Given** the `SyncIndicator`'s `contentDescription` (`DeckColumn.kt:261-267`: `"$deckLabel sync indicator, $spoken, " + if (locked) "locked" else "unlocked"`) and the pure `syncBpmText` function (`DeckColumn.kt:238-239`) and the `bpmText`/`locked` local values (`DeckColumn.kt:255-256`), **when** the style token changes, **then** none of those are touched — the change is style-only, preserving semantics and accessibility (matches sprint-change-proposal's "the change is only the numeral's style, not semantics").

3. **Given** the existing `DeckColumnSyncReadoutTest.kt` tests the pure `syncBpmText` function and the `FaderTapToSetTest.kt` drives the public `DeckColumn` surface for gestures, **when** this story ships, **then** no existing test asserts on the `SyncIndicator`'s *type scale token directly*, so **zero test files are expected to change** — but the story's own verification step must (a) compile `composeApp` and (b) run the `composeApp` desktop UI tests to confirm no render-time break (the change is inside a `@Composable` `Text`, which is not unit-tested here — see Dev Notes for the honest coverage boundary).

4. **Given** the change lives in shared `commonMain` (`composeApp/src/commonMain/.../DeckColumn.kt`), **when** the desktop and Android targets build, **then** both pick up the same style automatically — no platform-specific branch (NFR-1, AD-18). The stale-APK parity gap (A1) is a rebuild/reinstall concern owned by the 2026-09-03 proposal's action item, **not** this story's scope.

## Tasks / Subtasks

- [x] **Task 1: `DeckColumn.kt` one-line style change** (AC: 1, 2)
  - [x] `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` (UPDATE). Find the `SyncIndicator`'s `Text` for the `"SYNC $bpmText"` readout at `:260` and change `style = UiType.Display` → `style = UiType.ControlLabel`. Update the adjacent inline comment (the one describing the display-scale choice) to state it now matches the deck header's `ControlLabel` size (user-requested parity, Story 2.25).
  - [x] Do **not** touch: `syncBpmText` (`:238-239`), the `contentDescription` semantics block (`:261-267`), the `locked`/`bpmText` locals (`:255-256`), or the `DeckHeader` label (`:226`, already correct).
- [x] **Task 2: Verify build + UI tests** (AC: 3, 4)
  - [x] `.\gradlew.bat :composeApp:compileKotlinDesktop` → BUILD SUCCESSFUL.
  - [x] `.\gradlew.bat :composeApp:desktopTest` → green (the `DeckColumnSyncReadoutTest` / `FaderTapToSetTest` files must be unaffected since the token swap is render-only).
  - [x] `.\gradlew.bat :sharedCore:jvmTest` → green (no sharedCore change, but full-regression discipline per Story 3.8's precedent).

## Dev Notes

### `DeckColumn.kt` — current / change / preserved

- **Current:** `SyncIndicator` (`:254-268`) renders `Text(text = "SYNC $bpmText", color = if (locked) UiColors.AccentActive else UiColors.InkSecondary, style = UiType.Display, ...)` at `:257-260`. The adjacent `DeckHeader` deck-id label at `:226` uses `style = UiType.ControlLabel`.
- **Change:** `:260`'s `style = UiType.Display` → `style = UiType.ControlLabel`, plus the nearest inline comment reworded to name the parity intent (Story 2.25).
- **Preserved:** everything else — the value logic (`syncBpmText`), the lock-state color, the `contentDescription` (which is a semantics concern, independent of the visual `style` token), and the `DeckHeader` label.

### Coverage boundary (honest)

There is **no automated test** that renders the `SyncIndicator` composable and asserts its style (the skill-research
pass confirmed `DeckColumnSyncReadoutTest.kt` tests only the pure `syncBpmText` function, and `FaderTapToSetTest.kt`
drives gestures, not text styles). So the visual token change is verified by (a) compilation, (b) green existing UI
tests proving no render crash, and (c) the human visual pass on a running desktop build. This is consistent with the
project's existing coverage reality for this private composable — the story does **not** introduce net-new
`composeApp` test scaffolding for a one-token change (would be disproportionate scope), but this gap is recorded
here rather than claimed closed.

### Project Structure Notes

- Touches only one line in `composeApp/src/commonMain` (shared across Android + desktop), the smallest possible
  blast radius in the 2026-09-03 batch. No `sharedCore`, no `platformAudio`. Matches AD-18 trivially.
- The stale-Android-APK (A1) fix is a rebuild/reinstall, tracked as an action item in sprint-change-proposal
  2026-09-03 Section 5, not this story's scope — this story changes the *source*, and the rebuild happens after
  all three stories land.

### References

- [Source: `_bmad-output/planning-artifacts/sprint-change-proposal-2026-09-03.md`] Section 1 (Issue W4), Section
  2 (Technical impact — "2-25 (smallest, DeckColumn.kt only)"), Section 4.3 (the exact `style` diff), Section 5
  (Implementation Handoff — suggested order "1. Story 2-25 (SYNC BPM font) — smallest, independent, fastest
  green").
- [Source: `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt:226`] deck-id label already at
  `UiType.ControlLabel` (the target to match).
- [Source: `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt:238-268`] `syncBpmText` + full
  `SyncIndicator` — exact current state pinned above.
- [Source: `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/DeckColumnSyncReadoutTest.kt`] existing pure
  function test (style token not covered — the honest coverage boundary above).

## Dev Agent Record

### Agent Model Used

opencode (big-pickle) — dev-story pass, 2026-09-04.

### Debug Log References

- `.\gradlew.bat :composeApp:compileKotlinDesktop --rerun-tasks` → BUILD SUCCESSFUL (the one pre-existing warning in
  `platformAudio/DesktopAudioEngine.kt:704` is unrelated to this change).
- `.\gradlew.bat :composeApp:desktopTest :sharedCore:jvmTest` → BUILD SUCCESSFUL (both suites green).

### Completion Notes List

- Applied the single-line change at `DeckColumn.kt:260` (`SyncIndicator`'s `"SYNC $bpmText"` `Text`):
  `style = UiType.Display` → `style = UiType.ControlLabel`, matching the adjacent `DeckHeader` deck-id label
  (`DeckColumn.kt:226`). Added a one-line inline comment stating the parity intent (Story 2.25 / W4).
- Preserved verbatim: `syncBpmText` value logic, the lock-state color, the `contentDescription` semantics block,
  and the `DeckHeader` label itself.
- Verification: `compileKotlinDesktop` (rerun) BUILD SUCCESSFUL; `:composeApp:desktopTest` + `:sharedCore:jvmTest`
  green (both now include the render-only change).
- No test files changed — consistent with the recorded coverage boundary: no test asserts the `SyncIndicator`'s
  visual type-scale token directly (render-only, private composable). The human visual pass is deferred to the
  2026-09-03 batch's parity spot-check (Section 5), not this story's scope.

### File List

- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` (UPDATE)
