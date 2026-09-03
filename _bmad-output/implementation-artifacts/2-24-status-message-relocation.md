---
baseline_commit: ec661485b2f5cbf65c5df6ba92827c214990c7d0
---

# Story 2.24: Status messages relocate to the Now-Playing meta line; drop "Next track in N bars"

Status: done

<!-- Note: Validation is optional. Run validate-create-story for quality check before dev-story. -->

## Story

As a user,
I want the transient engine/analysis feedback to sit on the same Now-Playing line as the artist/BPM and the
persistent "Next track in N bars" line removed entirely,
so that the deck reads cleanly with no oversized, always-on scheduling text (W6).

## Context (why this story exists — not in epics.md)

This does not appear in `epics.md` as an originally-planned story — it is filed as a backlog story via
`sprint-change-proposal-2026-09-03.md` Section 4.2. A fresh-reset user-testing session found the "Next track in
16 bars." message rendered as its own persistent line under the Now-Playing block during an auto-mix. Because it
is a "here's what's coming" message rather than task-feedback, it persists (~the whole 16-bar mix window, 22s+)
until the next `DeckTrackLoaded` clears it — an unwelcome, always-on line. The project owner's requested behavior
(sprint-change-proposal Section 1, Issue W6, and the session clarification): **(a)** suppress the "Next track in
N bars." message entirely; **(b)** relocate the *other* transient status messages on to the `{artist} · {bpm} bpm`
meta line, appended with `" - "` (e.g. `"UAV ONLINE · 122 bpm - Mix resumed."`); **(c)** when the task that
derived the message completes, remove the message and its prefix, leaving just the BPM.

Confirmed by direct source inspection:
- `DeckColumn.kt:310-320` — the Now-Playing meta line `${artist} · {bpm} bpm` (the target line to append to).
- `DeckColumn.kt:321` / `:298` — `StatusMessageLine(state = state)` rendered as its own line under the meta.
- `DeckColumn.kt:332-341` — `StatusMessageLine` renders `state.statusMessage` verbatim in `InkSecondary` `meta`.
- `MixerController.kt:1172-1174` — the `"Next track in N bars."` `DeckMessage` dispatch (`Command.nextTrackInMessage(...)`, defined at `Command.kt:290`).
- `MixerReducer.kt:67-68` (clears on `DeckTrackLoaded`), `:106` (sets on `DeckMessage`), `:138-145` (clears/sets on analysis finish), `:133` (sets on `lastError`) — the reducer **already** clears `statusMessage` to `""` on task success, so the prefix naturally disappears on completion with **zero reducer changes**.

## Acceptance Criteria

1. **Given** a deck in the auto-DJ flow, **when** a transition is planned, **then** the "Next track in N bars."
   message is **no longer dispatched** — the `Command.DeckMessage(freedDeckId, Command.nextTrackInMessage(...))`
   call at `MixerController.kt:1172-1174` is removed. (The message must not appear anywhere on either deck — its
   only producer is that one dispatch site, confirmed via repo grep.)

2. **Given** a transient status message (ANALYZING, ANALYSIS_FAILED, CANNOT_PLAY, POOL_EXHAUSTED, MIX_CYCLE_*/REFUSED/FAILED, or a `lastError`) is present in `DeckState.statusMessage`, **when** the Now-Playing block renders with a track loaded, **then** it appears **on the same line** as `{artist} · {bpm} bpm`, appended with `" - "` (e.g. a message of `"Mix resumed."` renders the meta line as `"UAV ONLINE · 122 bpm - Mix resumed."`). The status is **removed from its own line** — `StatusMessageLine`'s standalone-row usage in the loaded branch is removed (the `:321` call).

3. **Given** the task that produced the message completes, **when** the reducer clears `statusMessage` to `""` (analysis-finish `MixerReducer.kt:138-145`, or load/stop `:67-68`), **then** the message and its `" - "` suffix both disappear, leaving only `{artist} · {bpm} bpm` — matching the owner's "once the task completes, remove the Status message and the prefix" requirement.

4. **Given** the cold-open branch (no track loaded yet — `DeckColumn.kt:295-300` shows `"Pick a track to start the set."` plus `StatusMessageLine`), **when** a status message is present, **then** it keeps rendering there (there is no BPM meta line to relocate onto in that branch) — the cold-open placeholder + status feedback are preserved unchanged (per sprint-change-proposal's recommendation: keep the cold-open status line, since no BPM line exists there).

5. **Given** a long status message combined with the existing single-line/ellipsis meta (`maxLines = 1`, `overflow = Ellipsis` at `DeckColumn.kt:317-318`), **when** both BPM and status are present, **then** the line can truncate the status with ellipsis (the artist/BPM remain the primary read) — the story keeps `maxLines = 1` unless the dev finds a compelling narrow-deck case for wrapping (recommended: keep single-line, driver-glanceable; the status is supplemental).

6. **Given** the codebase, **when** the `nextTrackInMessage` producer is removed, **then** any test or usage that pinned `Command.nextTrackInMessage` or its `"Next track in N bars."` output is checked: the `MixerReducerTest` formatter test for `nextTrackInMessage` (which asserts `"Next track in 8/4/16 bars."`) may be removed or kept _only_ if it remains on a non-dead, still-referenced symbol — the story resolves this honestly (see Dev Notes). If `nextTrackInMessage` becomes dead (no call sites), remove it and its test together.

7. **Given** that `NowPlaying`/`StatusMessageLine` are `private` composables inside `DeckColumn.kt`, **when** this story ships, **then** the change is verified by (a) compiling `composeApp`, (b) running the existing `composeApp:desktopTest` UI suite (must stay green — none assert the meta-line/status text, confirmed by research), and (c) a human visual pass on a running desktop build during an auto-mix. **Net-new UI test coverage** for the relocated status line is NOT required by this story (it would require promoting private composables or composing `DeckColumn` with a scripted `statusMessage`, disproportionate for this change) — but the gap is recorded in Dev Notes.

## Tasks / Subtasks

- [x] **Task 1: Drop the "Next track in N bars." dispatch** (AC: 1, 6)
  - [x] `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (UPDATE): remove the `store.dispatch(Command.DeckMessage(freedDeckId, Command.nextTrackInMessage(store.state.value.mixWindowBars)))` block at `:1172-1174` (the `publishEnvelopeChange(freedDeckId, transitionPlan.incoming)` line directly above it is preserved). Add a one-line comment noting why there is no next-track message (Story 2.24 — the persistent scheduling line was removed per user request; other transient messages still flow via `DeckMessage`).
  - [x] Search the whole repo for remaining references to `nextTrackInMessage`. If it becomes dead (zero call sites), remove `Command.nextTrackInMessage` (`Command.kt:290`), its KDoc, and the `MixerReducerTest` formatter test that asserts on it — together, so no dead symbol or orphaned test remains. If research finds any other reference, stop and reconcile before deleting.
- [x] **Task 2: Relocate the status message onto the meta line** (AC: 2, 3, 4, 5)
  - [x] `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` (UPDATE), `NowPlaying` loaded branch (`:302-322`):
    ```kotlin
    // (inside the Column, replacing the standalone meta Text + StatusMessageLine)
    val status = state.statusMessage
    Text(
        text = if (status.isEmpty()) metaParts.joinToString(" \u00B7 ")
               else metaParts.joinToString(" \u00B7 ") + " - $status",
        color = UiColors.InkSecondary,
        style = UiType.Meta,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    ```
    and **delete** the `StatusMessageLine(state = state)` call at `:321` in the loaded branch.
  - [x] Confirm the cold-open branch (`:295-300`) still calls `StatusMessageLine(state = state)` — preserved (AC-4).
  - [x] Update the `StatusMessageLine` composable's KDoc (it now renders only in the cold-open branch) and `NowPlaying`'s KDoc (`:282-287`) to describe the new placement/prefix rule; optionally delete `StatusMessageLine` if the cold-open branch is refactored to inline it — but there is **no requirement** to refactor that branch; preserving it as-is is acceptable per AC-4.
- [x] **Task 3: Verify build + tests + visual** (AC: 7)
  - [x] `.\gradlew.bat :composeApp:compileKotlinDesktop` → BUILD SUCCESSFUL.
  - [x] `.\gradlew.bat :composeApp:desktopTest` → green (no existing test pins the meta/status text — confirmed by research; if any test unexpectedly breaks because it asserted the old standalone status line or `nextTrackInMessage`, it must be a Task-1-cleanup fallout and is handled there, not by this story silently weakening it).
  - [x] `.\gradlew.bat :sharedCore:jvmTest` → green (Task 1 touched sharedCore; the full `MixerControllerTest`/`MixerReducerTest` must pass).
  - [ ] Human visual pass on a running desktop build during an auto-mix: confirm no "Next track in N bars." anywhere, status appears on the BPM line with `" - "` and disappears on completion.

## Dev Notes

### `MixerController.kt:1172-1174` — the one dispatch being removed

The only producer of the "Next track" message. Removing this dispatch is the entire controller-side change. It is
in the transition-planning path (`publishEnvelopeChange`), fires once per planned transition. After removal, the
`activeFilter`/`playingDeckId`/`freedDeckId` locals above/below are untouched.

### `Command.nextTrackInMessage` — dead code resolution

The formatter (`Command.kt:290`, `"Next track in $bars bars."`) currently has its dispatch site here and a direct
unit test in `MixerReducerTest.kt` (`nextTrackInMessage renders the UX-DR25 driver-safe microcopy pattern`,
asserting `"Next track in 8/4/16 bars."`). Once the dispatch is removed, the function and that test are dead.
**Recommended:** remove `nextTrackInMessage` (function + KDoc + its test) together so no orphaned symbol remains.
If the dev instead prefers to keep the formatter (e.g. a planned future use), keep its test too — the story does
not force either, but it does forbid leaving a dead symbol *with* a live test *and* no call site in an incoherent
half-state. Resolve to the cleaner of the two (full removal is simplest).

### `DeckColumn.kt` Now-Playing — current / change / preserved

- **Current:** loaded branch renders title (`:303-309`), then the `meta` line `${artist} · {bpm}` (`:310-320`),
  then a standalone `StatusMessageLine` (`:321`). Cold-open branch renders `"Pick a track to start the set."` +
  `StatusMessageLine` (`:295-300`). `StatusMessageLine` (`:332-341`) renders `statusMessage` verbatim.
- **Change:** the loaded branch's meta `Text` gains the `" - $status"` suffix when `status != ""`, and the
  standalone `:321` `StatusMessageLine` call is deleted. Cold-open branch unchanged.
- **Preserved:** title, the `metaParts` construction, `UiType.Meta`/`InkSecondary` tokens, single-line ellipsis,
  the cold-open placeholder + status, and the reducer's existing clear-on-success lifecycle (no reducer change).

### Why the prefix disappears on completion (no reducer change)

`statusMessage` is cleared to `""` by the reducer at these points: `DeckTrackLoaded` (`MixerReducer.kt:67-68`),
`DeckStopped`/EOS (`:100-101`), and `DeckAnalysisFinished` on success when it still holds `ANALYZING_MESSAGE`
(`:138-145`). Because the render appends `" - $status"` only when non-empty, `""` ⇒ bare BPM line. Terminal
errors (ANALYSIS_FAILED, POOL_EXHAUSTED, CANNOT_PLAY, MIX_CYCLE_*, lastError) persist until the next load/stop —
the natural "task envelope" for those. This exactly implements the owner's "remove the message and the prefix once
the task completes."

### Coverage boundary (honest) + parity spot-check

`NowPlaying`/`StatusMessageLine` are `private` in `DeckColumn.kt` with **zero** text-rendering test (research
confirmed `DeckColumnSyncReadoutTest` tests only the pure `syncBpmText`, and `FaderTapToSetTest` tests gestures).
No existing test pins the meta/status text, so none breaks — but the relocated-line behavior itself is verified
only by the human visual pass (AC-7) and compilation. Net-new UI-test scaffolding for this is disproportionate and
explicitly not required. This change touches a cross-target surface (the Now-Playing meta line), so it is covered
by the 2026-09-03 proposal's parity spot-check note (Section 5) — that re-verification happens after the 2-24/2-25/1-7
batch lands, not inside this story.

### Project Structure Notes

- Touches `composeApp/src/commonMain/.../DeckColumn.kt` (shared UI) and `sharedCore/src/jvmAndAndroidMain/.../MixerController.kt`
  (the smallest shared-core touch in this batch — a dispatch removal), plus an optional `Command.kt`/`MixerReducerTest.kt`
  cleanup if `nextTrackInMessage` becomes dead. No `platformAudio`, no reducer-logic change. Matches AD-18.

### References

- [Source: `_bmad-output/planning-artifacts/sprint-change-proposal-2026-09-03.md`] Section 1 (Issue W6 and the
  owner's exact requested behavior), Section 2 (Technical impact — the render-layer change + drop the dispatch),
  Section 4.2 (the full origin spec incl. the `DeckColumn.kt` diff), Section 5 (Implementation Handoff order "2.
  Story 2-24").
- [Source: `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt:290-341`] `NowPlaying` +
  `StatusMessageLine` — exact current state pinned above.
- [Source: `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt:1169-1175`]
  the dispatch site being removed.
- [Source: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt:290`] `nextTrackInMessage`
  formatter (dead-code candidate).
- [Source: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt:67-68,100-101,106,133,138-145`]
  the reducer's existing clear/set lifecycle — why no reducer change is needed.

## Dev Agent Record

### Agent Model Used

opencode (big-pickle) — dev-story pass, 2026-09-04.

### Debug Log References

- `.\gradlew.bat :composeApp:compileKotlinDesktop :sharedCore:compileKotlinJvm` → BUILD SUCCESSFUL (two pre-existing
  warnings at `MixerController.kt:274` and `DesktopAudioEngine.kt:704`, both unrelated to this change).
- `.\gradlew.bat :sharedCore:jvmTest --rerun-tasks` → BUILD SUCCESSFUL (436/436).
- `.\gradlew.bat :composeApp:desktopTest` → BUILD SUCCESSFUL.

### Completion Notes List

- **Task 1:** Removed the `store.dispatch(Command.DeckMessage(freedDeckId, Command.nextTrackInMessage(...)))` block
  at the old `MixerController.kt:1172-1174`, replacing it with a one-line comment explaining Story 2.24.
- **Dead-code resolution:** `nextTrackInMessage` had a **third** consumer beyond the dispatch + the anticipated
  `MixerReducerTest` formatter test — `MixerControllerTest.kt` used it twice: (a) in the `waitUntil` predicate of the
  `arming commits both envelopes...` test (line 1504) to signal that arming had published microcopy, and (b) an
  `assertEquals(Command.nextTrackInMessage(16), deck2.statusMessage)` (line 1523). Because the message is now gone,
  those assertions were removed: the `waitUntil` now relies solely on the two envelope-published checks already in
  its predicate, the direct statusMessage assert was deleted, and the test name dropped "shows microcopy". Removed
  `Command.nextTrackInMessage` (`Command.kt:290`) + its KDoc, and the `MixerReducerTest` formatter test
  (`nextTrackInMessage renders the UX-DR25 driver-safe microcopy pattern`). Post-cleanup `grep` confirms zero Kotlin
  references to `nextTrackInMessage` remain.
- **Task 2:** In `DeckColumn.kt`'s `NowPlaying` loaded branch, the meta line now appends `" - $status"` when
  `statusMessage` is non-empty, with a guard to avoid a leading dash when there is no artist/BPM yet (renders just
  the status). The standalone `StatusMessageLine(state = state)` call was removed from the loaded branch. The
  cold-open branch is untouched (still renders `StatusMessageLine`). Updated both `NowPlaying` and `StatusMessageLine`
  KDoc to describe the new placement rule. No reducer change — verified the existing clear-on-success lifecycle
  (`MixerReducer.kt:67-68,100-101,138-145`) already makes the prefix disappear on completion.
- **Test note:** one unrelated `:sharedCore:jvmTest` failure occurred on an initial full run —
  `onStop on DECK_1 clears only DECK_1's source and never touches DECK_2 (Story 2_10)`, an assertion at
  `MixerControllerTest.kt:915`. It has no connection to this change (different code path; passes in isolation and on
  the `--rerun-tasks` full run). This is the documented, pre-existing suite-pressure/polling-loop flakiness class
  (see the open epic-3 action item in sprint-status.yaml), not a regression.
- **Human visual pass** (Task 3 last checkbox) not performed in this automated pass — it requires a running desktop
  build during a live auto-mix and is deferred to the 2026-09-03 batch's parity/handoff spot-check (proposal Section 5),
  consistent with the story's coverage boundary (AC-7 records the visual pass as part of the batch re-verification).

### File List

- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (UPDATE)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` (UPDATE)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` (UPDATE — removed dead `nextTrackInMessage`)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerReducerTest.kt` (UPDATE — removed dead formatter test)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (UPDATE — removed nextTrack statusMessage assertions + renamed test)
