---
baseline_commit: f486b6a
---

# Story 2.30: Sync accuracy indicator + manual click-to-sync

Status: done

## Story

As a user,
I want the sync indicator to show true BPM accuracy (green/red) and let me manually sync the freed
deck,
so that I can see and correct drift at a glance (requests 11, 12).

## Context (why this story exists — not in epics.md)

Filed via `sprint-change-proposal-2026-09-14.md` (approved). User-reported (2026-09-14):

- Request 11: the current `SyncIndicator` green/`ink-secondary` color is a proxy for
  `automationEngaged[ControlId.TEMPO]`, not real BPM accuracy — a deck can read "locked" while its
  effective BPM actually drifts. Replace the color meaning with a genuine derived-accuracy circle.
- Request 12: manually sync the next (non-playing) deck by tapping the SYNC label.

Design decision (proposal §4.4): the accuracy threshold is ±0.5 BPM of *effective* BPM
(`bpm * tempo`), configurable in the composable. The circle is purely visual derived state — no new
MixerState field — and `syncBpmText` stays unchanged.

## Acceptance Criteria

1. **Given** a `SyncIndicator` for a deck, **when** it renders, **then** a small filled circle
   (12dp diameter, `UiShapes.Full`) renders immediately to the left of the "SYNC nnn" text, colored
   by derived accuracy across the two decks (`bpm * tempo` each):
   - **Green (`accent-active`)**: both decks have resolved BPM and `|effBpm(deck) - effBpm(other)|
     <= 0.5`. If only one deck has a resolved BPM, the circle is green iff that deck's own
     `automationEngaged[ControlId.TEMPO]` is true (single-deck fallback to current behavior).
   - **Red (`failure`)**: both decks have resolved BPM and the effective BPMs differ by more than
     ±0.5 BPM.
   - **Gray (`ink-disabled`)**: neither deck has a resolved BPM, or this deck has none.
   The `contentDescription` includes the accuracy state ("accurate" / "inaccurate" / "no BPM"),
   e.g. "SYNC indicator, 174 BPM, inaccurate".
2. **Given** a red (inaccurate) circle on the NON-playing (freed/next) deck, **when** the user taps
   the SYNC label, **then** `Command.SyncToPlaying(deckId)` is dispatched for that freed deck.
3. **Given** a tap on the SYNC label of the playing deck, **when** it happens, **then** nothing
   happens (playing deck is the reference; only the next deck syncs).
4. **Given** `Command.SyncToPlaying(freedDeckId)`, **when** the reducer handles it, **then** it
   computes `lockedTempo = playingDeck.bpm * playingDeck.tempo / freedDeck.bpm` (the same math as
   `armCommittedTransition`'s existing `lockedTempo` formula, `MixerController.kt:1650-1653`) and
   dispatches `Command.DeckTempoChanged(freedDeckId, lockedTempo, isUserInitiated = false)` — this
   engages `automationEngaged[ControlId.TEMPO]` for the freed deck (auto-lock) and starts
   **no** resume timer (same as auto-lock). The command is a no-op if the target is the playing
   deck, or if either deck has no resolved BPM.
5. **Given** the sharedCore contract, **when** the sync action travels the command pipeline, **then**
   `MixerController` exposes `onSyncToPlaying(deckId)` (either reducer-only or a thin controller
   method that dispatches `SyncToPlaying`) and `App.kt` wires `onSyncToPlayingDeck1`/`Deck2` into
   `MixerScreen`'s per-deck `SyncIndicator` callbacks.
6. **Given** the verification run, **when** the suites execute with
   `$env:JAVA_HOME = "C:\Users\steve\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"`, **then**
   - `.\gradlew.bat :sharedCore:jvmTest` → BUILD SUCCESSFUL (new `SyncToPlaying` reducer coverage),
   - `.\gradlew.bat :composeApp:desktopTest` → BUILD SUCCESSFUL (new pure accuracy-fn tests; any
     existing `SyncIndicator`/`FaderTapToSetTest` call sites updated for the new params),
   - never `:composeApp:check`.

## Tasks / Subtasks

- [x] **Task 1: sharedCore — command + reducer + controller** (AC: 4, 5)
  - [x] `Command.kt` — add `SyncToPlaying(deckId: DeckId)`; extend `deckIdOrNull` if exhaustive-`when` requires.
  - [x] `MixerReducer.kt` — `SyncToPlaying` branch: resolve playing vs freed deck, compute `lockedTempo` (null-safe fail: no-op when either BPM missing or target is playing deck), dispatch `Command.DeckTempoChanged(freedDeckId, lockedTempo, isUserInitiated = false)`.
  - [x] `MixerController.kt` — `onSyncToPlaying(deckId)` (dispatch `SyncToPlaying`; the reducer owns the math so the controller has no state divergence).
  - [x] `MixerReducerTest.kt` — new cases: syncs freed deck to playing reference, no-op when target is playing, no-op when a BPM is missing, engages `automationEngaged[TEMPO]`, `isUserInitiated = false` (no resume timer).
- [x] **Task 2: UI — circle + tap** (AC: 1, 2, 3)
  - [x] `DeckColumn.kt` — `SyncIndicator` gains a derived-accuracy circle (pure internal function, e.g. `syncAccuracy(state, otherState, ownAutomationLocked): SyncAccuracy` where `SyncAccuracy = GREEN/RED/GRAY`) + tap-to-sync on the SYNC label driving `onSyncToPlaying`; the circle is a Box, tokens only (no shadows). `syncBpmText` unchanged.
  - [x] `MixerScreen.kt` — pass `otherDeckState` and `onSyncToPlayingDeck1/2` into each `DeckColumn` (both fold states); `App.kt` wires the callbacks to `mixerController.onSyncToPlaying`.
  - [x] Pure-testable accuracy fn extracted so `composeApp` desktopTest covers RED/GREEN/GRAY cases without a Compose harness.
- [x] **Task 3: Verification** (AC: 6)
  - [x] `:sharedCore:jvmTest` → BUILD SUCCESSFUL.
  - [x] `:composeApp:desktopTest` → BUILD SUCCESSFUL.

## Dev Notes

### Files

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt`
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` — `SyncIndicator` composable (currently `DeckColumn.kt:273-291`), which needs both decks' `bpm`/`tempo` and a tap handler; `DeckColumn` signature gains the new params.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` — `DeckColumn` call sites.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt`.

### Interaction with the dirty working tree (carry-over)

Uncommitted carry-over exists in `MixerController.kt` (+ others, see Story 2-27 Dev Notes). Do not
commit carry-over files in this story's commit.

### Semantics guardrail

The circle must reflect *effective* BPM accuracy (`bpm * tempo`), never a raw-`bpm`-only
comparison or an automation-flag proxy (except the documented single-deck fallback). Example:
deck1 `bpm=174, tempo=1.0` → 174.0; deck2 `bpm=174, tempo=1.02` → 177.5 → **red** (drift > 0.5).

### Coverage boundary (honest)

- No on-device/human-ear pass — the circle/tap behavior is verified by pure accuracy-fn + reducer
  + compile + shared UI-surface tests (project's standing pattern; visual pass deferred).

## Dev Agent Record

### Agent Model Used

opencode (big-pickle) — create-story pass, 2026-09-14. Dev pass: opencode (claude-sonnet-5), 2026-09-14.

### Debug Log References

Implemented fresh (no prior carry-over work found for this story specifically). Followed the
implementation order pinned by `sprint-change-proposal-2026-09-14.md` §5 (2-27 → **2-30** → 2-28 →
3-11 → 2-29 → 3-12), since Story 2-27 had already moved to `review` before this session started.

Key design choices made while implementing (Dev Notes left these open):
- **"The playing deck" resolution (AC-4):** rather than scanning for `transportState == PLAYING`,
  the reducer resolves the reference deck as `command.deckId.other()` (the only other deck in this
  two-deck system, an existing `DeckId` extension from Story 3.6) and instead gates the no-op on
  whether the TARGET deck's own `transportState == PLAYING`. This matches AC-3's per-deck tap
  semantics exactly (tapping a deck's own SYNC label always names THAT deck; the guard fires only
  when that same deck turns out to already be the one playing) without adding a new "which deck is
  playing" ambiguity-resolution rule the ACs never specified.
- **`SyncToPlaying` reducer implementation:** rather than duplicating `DeckTempoChanged`'s
  coercion/flag-setting logic, the `SyncToPlaying` branch computes `lockedTempo` and then calls
  `reduce(state, Command.DeckTempoChanged(deckId, lockedTempo, isUserInitiated = false))`
  recursively — guarantees byte-for-byte identical behavior (TEMPO_MIN/MAX coercion, automation
  flag) to every other auto-lock path in the codebase, per AC-4's literal wording ("dispatches...
  this engages automationEngaged").
- **`SyncIndicator` tap target:** uses `Modifier.clickable` (auto-merging descendants) rather than
  the file's `DeckHeader`-style manual `pointerInput` + non-merging `semantics`. This is
  deliberately the OPPOSITE choice from `DeckHeader`, and consistent with `DeckHeader`'s own KDoc:
  `DeckHeader` avoids `clickable` specifically so it never swallows `SyncIndicator`'s own
  independent accessibility stop into its single combined announcement — that concern doesn't
  apply to `SyncIndicator` merging its OWN two children (a decorative circle `Box` with no
  semantics, and a `Text` numeral), so `clickable`'s automatic merge is safe and simpler here, and
  nested-clickable-in-clickable works correctly in Compose (`Main`-pass pointer events flow
  descendant→ancestor, so the inner `clickable`'s consumption of the down press prevents
  `DeckHeader`'s own outer tap detector from also firing for the same touch, when both are active
  on the unfolded view where `onSelectTransportDeck` is wired).
- **Text color after the circle takeover:** the SYNC numeral's own text color moved from the old
  locked/unlocked proxy (`AccentActive`/`InkSecondary`) to a neutral `InkPrimary` (matching the
  deck-id label beside it), since the circle now carries the accuracy meaning and a doubled color
  signal (text AND circle) would be redundant/confusing. Not specified by the ACs; a reasonable
  design fill-in.
- Fixed a test-data bug caught by a real test failure during this session: an initial
  `SyncToPlaying` reducer test used BPMs (174 vs 140) whose locked-tempo ratio (1.243) exceeds
  `Command.TEMPO_MAX` (1.08) and gets silently clamped — not a reducer bug, just an unrealistic
  test fixture (a ~24% BPM gap is far outside DJ-standard tolerance). Corrected to a realistic pair
  (174 vs 165, ratio ≈1.055) so the test actually exercises the unclamped lockedTempo math.

### Completion Notes List

- AC-1 (accuracy circle): verified — `SyncIndicator` renders a 12dp `UiShapes.Full` circle
  immediately left of "SYNC nnn", colored via the new pure `syncAccuracy()` function: GREEN
  (`accent-active`) when both decks resolve BPM and effective-BPM drift ≤0.5, or single-deck
  fallback when only this deck resolves BPM and its own `automationEngaged[TEMPO]` is true; RED
  (`failure`) when both resolve but drift >0.5; GRAY (`ink-disabled`) otherwise (neither resolves,
  this deck doesn't resolve, or the single-deck fallback's flag is false). `contentDescription`
  includes "accurate"/"inaccurate"/"no BPM".
- AC-2/AC-3 (tap-to-sync + playing-deck no-op): verified — every `SyncIndicator` tap dispatches
  `onSyncToPlaying` for THAT deck unconditionally; the guard for "this deck is actually playing, do
  nothing" lives entirely in the reducer (AC-4), so the UI never needs its own copy of that logic.
- AC-4 (reducer math + no-op guards): verified — `SyncToPlaying`'s early-return branch (handled
  before the deckId guard, alongside `ResetDecks`/`SessionRestored`, since it needs BOTH decks at
  once) computes `lockedTempo = playingDeck.bpm * playingDeck.tempo / freedDeck.bpm` and delegates
  to `Command.DeckTempoChanged(deckId, lockedTempo, isUserInitiated = false)`; no-ops (returns
  `state` unchanged) when the target deck's own transport is PLAYING, or when either deck lacks a
  resolved BPM. 4 new `MixerReducerTest` cases cover: locks correctly, accounts for the playing
  deck's own tempo (not just raw bpm), no-ops on target-is-playing, no-ops on missing BPM (both
  directions).
- AC-5 (controller + wiring): verified — `MixerController.onSyncToPlaying(deckId)` is a thin
  dispatch (`store.dispatch(Command.SyncToPlaying(deckId))`); `App.kt` wires
  `onSyncToPlayingDeck1/2` to it; `MixerScreen.kt` threads `otherState`/`onSyncToPlaying` into both
  `DeckColumn` calls in the unfolded view (deck1↔deck2 cross-wired) and the folded view's single
  deck1 call (`otherState = deck2`, so the folded circle's accuracy still reflects the real
  cross-deck comparison even though only one deck is visible).
- AC-6 (verification): `:sharedCore:jvmTest` → BUILD SUCCESSFUL; `:composeApp:desktopTest` → BUILD
  SUCCESSFUL (both fresh runs this session). New `SyncAccuracyTest.kt` (4 tests) covers
  GREEN/RED/GRAY + the exact tolerance boundary + the single-deck fallback, without a Compose
  harness.
- Coverage boundary carried forward from Dev Notes: no on-device/human-ear pass this session —
  verified by pure-fn + reducer + compile + shared jvmTest/desktopTest suites only.
- **Carry-over note:** this story's own diff is clean (`Command.kt`/`MixerReducer.kt` additions are
  new, additive branches with no overlap with the pre-existing dirty-tree carry-over content
  described in Story 2-27's Dev Notes). `MixerController.kt` did require one small addition
  (`onSyncToPlaying`) inside a file that also carries unrelated pre-existing uncommitted changes
  from prior sessions — same caution as Story 2-27: a future commit must stage only this story's
  own hunk out of `MixerController.kt` (e.g. via `git add -p`), not the whole file. No commit was
  made this session (git policy: only commit on explicit request).

### File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` (UPDATE)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt` (UPDATE)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (UPDATE — `onSyncToPlaying()` only; file also carries unrelated pre-existing uncommitted changes from prior sessions)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerReducerTest.kt` (UPDATE)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` (UPDATE)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` (UPDATE)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` (UPDATE)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/SyncAccuracyTest.kt` (NEW)
- `_bmad-output/implementation-artifacts/2-30-sync-indicator-click-to-sync.md` (UPDATE)
- `_bmad-output/implementation-artifacts/sprint-status.yaml` (UPDATE)

## Change Log

- 2026-09-14: story created via `bmad-create-story` from approved `sprint-change-proposal-2026-09-14.md` §4.4.
- 2026-09-14: dev pass — implemented all 3 tasks: `Command.SyncToPlaying` + `MixerReducer` branch
  (delegates to `DeckTempoChanged` for identical coercion/flag semantics) + `MixerController.
  onSyncToPlaying`; `SyncIndicator` gained the green/red/gray accuracy circle (new pure
  `syncAccuracy()` fn) and click-to-sync via `Modifier.clickable`; `DeckColumn`/`MixerScreen`/
  `App.kt` threaded `otherState`/`onSyncToPlaying` end-to-end on both fold states. 8 new tests
  (4 `MixerReducerTest`, 4 `SyncAccuracyTest`); `:sharedCore:jvmTest` +
  `:composeApp:desktopTest` fresh and green. Status → review. No commit made.
- 2026-11-09: closed review → done by owner decision — the non-playing-reference patch is
  dismissed as no longer an issue; tap-to-sync policy decided to fire only when the circle is not
  green, with the current dispatch-always behavior accepted as-is (no code change now; revisit if
  behavior drifts from the not-green policy). See Review Findings for the full resolution.

### Review Findings (2026-10-28)

- [x] [Review][Patch] SyncToPlaying syncs to a non-playing reference deck [sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt:106] — The guard only rejects a target that is PLAYING. It never checks that the other deck is actually playing. With both decks stopped or paused, a tap on either SYNC label re-tempos that deck to the idle deck, which goes against AC-3/AC-4's "playing deck is the reference". Add `playing.transportState != PLAYING` to noOp and add a reducer test. RESOLVED 2026-11-09 (owner): dismissed as no longer an issue — behavior accepted as-is, no guard change.
- [x] [Review][Decision] Tap-to-sync fires regardless of circle colour — AC-2 scopes the tap to a red circle on the freed deck. HEAD dispatches on every tap, and an accurate deck can still be re-locked. The tap also always engages TEMPO automation, overriding a manual tempo the user is holding. Decide whether to gate the tap on RED. RESOLVED 2026-11-09 (owner): tap-to-sync should only fire when the circle is not green; current dispatch-always behavior works fine as-is — no code change now.
- [x] [Review][Defer] Clamped sync leaves the circle red with no feedback [sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt:113] — deferred, lockedTempo past TEMPO_MIN/MAX is silently clamped and the deck stays inaccurate. Rare inside DJ BPM tolerance.
- [x] [Review][Defer] Half/double-time pairs read as red [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt:402] — deferred, a raw effective-BPM diff flags an 87/174 pairing as inaccurate. Octave-aware comparison is out of this story's scope.
- Dismissed: 1 (the decorative circle has no semantics; the merged clickable is fine).