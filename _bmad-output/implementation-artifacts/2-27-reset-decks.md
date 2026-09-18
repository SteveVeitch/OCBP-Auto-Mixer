---
baseline_commit: f486b6a
---

# Story 2.27: Reset Decks action

Status: done

## Story

As a user,
I want a one-touch "Reset Decks" action that returns both decks and the crossfader to a clean
state,
so that I can clear a stale/experimented-on surface without restarting the app (request 1).

## Context (why this story exists — not in epics.md)

Filed via `sprint-change-proposal-2026-09-14.md` (approved). User-reported (2026-09-14), request 1:
a single reset affordance on the mixer surface. Owner-edited during approval:

- The crossfader **is** reset to its middle position (0.5f).
- `masterVolume` and the mix window (BARS selection) are **not** touched — master is user-only
  (AD-21) and the mix window is a BARS preference that survives (owner decision 2026-09-14).
- `autoDjEngaged` is **not** changed by the reset (auto-DJ engagement stays user-controlled via the
  separate engage/disengage).

> **Amended 2026-09-15 (BMad code review, decision-needed D1/D2):** the reset now
> deterministically disengages `autoDjEngaged` (reducer-owned, so every interrupt/arm-release
> ordering converges) and resets each deck's `totalFrames` to a fresh `-1`. See Review Findings.

## Acceptance Criteria

1. **Given** the unfolded two-deck view, **when** the top toolbar row renders, **then** a "Reset
   Decks" chip (same `Surface`/`clickable`/`heightIn(min = 48.dp)` shell as `LibraryScanButton`)
   appears left-aligned in the top toolbar row, before the Scan Library button (row reworked from
   `Arrangement.End` to `Arrangement.End` with the chip prepended, or `SpaceBetween` with the chip
   in the leading slot). The folded view renders no such chip (UX-DR20 — folded has no
   library-adjacent controls).

2. **Given** the chip, **when** tapped, **then** `Command.ResetDecks` is dispatched and the reducer
   resets **both** decks plus the crossfader:
   - Each deck stops exactly like `DeckStopped` (`transportState = STOPPED`, clears
     `nowPlayingTrackId`, `positionFrames`, `bpm`, `beatGrid`) plus `totalFrames` → `-1` (a fresh
     deck's value) — no decoded track survives, no stale duration/"hasTrack" read survives.
   - `tempo` → `1.0f` (midpoint; `Command.TEMPO_MIN = 0.92f`, `TEMPO_MAX = 1.08f`).
   - `eq` → `EqState()` (0.5f flat, all three bands).
   - `gain` → `1f`, `gainEnvelope` → `null`.
   - Every `automationEngaged` flag → `false`.
   - `statusMessage` → `""`.
   - `crossfader` → `0.5f` (middle).
   - `autoDjEngaged` → `false` (review decision 2026-09-15: the reducer owns a deterministic
     disengage so every interrupt/arm-release ordering converges — see AC-3).
   - **NOT** changed: `masterVolume`, `mixWindowBars`.

3. **Given** `MixerController`, **when** it receives the reset request, **then** `onResetDecks()`
   cancels all four per-deck resume timers (EQ/tempo/phase/gain) and both load jobs, calls
   `interruptArmedTransition()`, clears both decoded track sources
   (`audioEnginePort.clearDecodedTrackSource(DECK_1/DECK_2)`), and only then dispatches
   `ResetDecks`. This side never calls `disengageAutoDjIfBothStopped` and never dispatches
   per-deck `DeckStopped`; the deterministic `autoDjEngaged → false` lives in the reducer so a
   HELD-deck release completing after the dispatch converges on the same disengaged state instead
   of racing it. Additionally (review patch) the recentered crossfader + both decks' flat EQ are
   republished to the render snapshot, and an in-flight reset guards reentry (a second tap is
   dropped, never a concurrent second teardown).

4. **Given** a playing or stopped set, **when** the chip is visible, **then** it is always enabled
   (unlike `LibraryScanButton`, which is `enabled = false` while either deck is PLAYING).

5. **Given** the verification run, **when** the suites execute with
   `$env:JAVA_HOME = "C:\Users\steve\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"`, **then**
   - `.\gradlew.bat :sharedCore:jvmTest` → BUILD SUCCESSFUL (new reducer + controller coverage),
   - `.\gradlew.bat :composeApp:desktopTest` → BUILD SUCCESSFUL,
   - never `:composeApp:check`.

## Tasks / Subtasks

- [x] **Task 1: Command + reducer branch** (AC: 2)
  - [x] `sharedCore/.../core/Command.kt` — add `ResetDecks` (deck-agnostic; extend `deckIdOrNull` if its `when` is exhaustive on the sealed type — the reducer's `deckIdOrNull` guard must treat it like `AutoDjEngagedChanged`, i.e. not require a deck id).
  - [x] `sharedCore/.../core/MixerReducer.kt` — `ResetDecks` branch: reset both decks (DeckStopped-equivalent field clears + tempo/eq/gain/envelope/automationEngaged/statusMessage/totalFrames=-1) and `crossfader = 0.5f`, `autoDjEngaged = false` (reducer-owned deterministic disengage, review decision 2026-09-15); leave `masterVolume`, `mixWindowBars` untouched.
  - [x] `MixerReducerTest.kt` — new coverage: full reset each deck, crossfader to 0.5f, autoDjEngaged disengaged + totalFrames → -1, masterVolume/mixWindowBars preserved, other-state isolation.
- [x] **Task 2: Controller** (AC: 3)
  - [x] `MixerController.kt` — `onResetDecks()`: cancel load jobs + all resume timers (`cancelEqResumeJobs`/`cancelTempoResumeJobs`/`cancelPhaseResumeJobs`/`cancelGainResumeJobs` for both decks), `interruptArmedTransition()`, clear both decoded sources, dispatch `ResetDecks`.
  - [x] `MixerControllerTest.kt` — reset-from-playing and reset-from-idle coverage (armed transition revoked, sources cleared, state reset, autoDjEngaged disengaged in state, crossfader/EQ republished to the render snapshot).
- [x] **Task 3: UI** (AC: 1, 4)
  - [x] `MixerScreen.kt` — `ResetDecksButton` chip in the top toolbar row (before `LibraryScanButton`, same shell/tokens as that button, always enabled); folded view renders none.
  - [x] `App.kt` — wire `onResetDecks` → `mixerController.onResetDecks()`.
- [x] **Task 4: Verification** (AC: 5)
  - [x] `:sharedCore:jvmTest` → BUILD SUCCESSFUL.
  - [x] `:composeApp:desktopTest` → BUILD SUCCESSFUL.

## Dev Notes

### Files

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` — `ResetDecks`.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt` — branch.
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — `onResetDecks()`; model it on `onStop`'s existing teardown ordering (cancel jobs/timers → interrupt armed → clear sources → dispatch).
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` — top toolbar row (`MixerScreen.kt:148-166` scan row), `ResetDecksButton` composable beside the existing `LibraryScanButton`.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` — wiring.

### Interaction with the dirty working tree (carry-over)

`MixerController.kt`, `MixCycleEngine.kt`, `MixerControllerTest.kt`, `HarmonicBpmPicker.kt`,
`HarmonicBpmPickerTest.kt`, `MainActivity.kt`, `main.kt` carry uncommitted changes from the
previous season (`git status` at baseline `f486b6a`). The project convention (Story 2-26
precedent) is that carry-over changes are never part of a new story's diff — **do not commit
carry-over files in this story's commit**. If `MixerController.kt` carry-over content overlaps
the exact lines this story edits, surface it in the Dev Agent Record rather than silently
committing it.

### Coverage boundary (honest)

- No on-device/human-ear pass this session — the chip placement and reset behavior are verified
  by construction + compile + shared UI-surface tests, following the project's standing pattern
  (human visual pass deferred to the next batch parity spot-check).

## Dev Agent Record

### Agent Model Used

opencode (big-pickle) — create-story pass, 2026-09-14. Dev pass: opencode (claude-sonnet-5), 2026-09-14.

### Debug Log References

Story arrived already `in-progress` with all four tasks' production code and tests already
authored in a prior, uncommitted session (dirty working tree at baseline `f486b6a`) — but the
story file itself still showed every task unchecked and an empty Dev Agent Record (the exact
"checkbox discipline" gap the still-open Epic 2 action item warns about), and
`MixerReducerTest.kt` had a real syntax error (a missing `}` — the prior session's insertion of
the `ResetDecks` tests had deleted the tail of the preceding
`SessionRestored defaults a missing GAIN automation flag...` test, including its closing brace,
without replacing it), which made `:sharedCore:compileTestKotlinJvm` fail outright. This session:
1. found the syntax error via a compile-first check, 2. restored the deleted `deck2` assertion +
closing brace for the `SessionRestored` test, re-attached the `ResetDecks` tests as proper
sibling `@Test` functions, 3. re-verified every AC against the already-written implementation
(Command/reducer/controller/UI), and 4. ran both required suites green before marking the story
`review`.

### Completion Notes List

- AC-1 (chip placement/folded exclusion): verified — `ResetDecksButton` sits in the leading slot
  of the unfolded top toolbar row (`MixerScreen.kt`), before the library-scan cluster (a
  `Spacer(weight=1f)` pushes that cluster to the trailing edge); the row only exists inside the
  `MixerViewState.UNFOLDED` branch, so the folded view renders no chip.
- AC-2 (reducer): verified — `Command.ResetDecks` is a new deck-agnostic `data object`;
  `MixerReducer`'s early-return branch resets both decks to the exact fresh-state fields specified
  (transport/now-playing/status/bpm/beatGrid cleared like `DeckStopped`, plus
  tempo→1.0f/eq→`EqState()`/gain→1f/gainEnvelope→null/every `automationEngaged`→false) and
  `crossfader`→0.5f, while `masterVolume`/`mixWindowBars` are never referenced (byte-for-byte
  preserved). **Post-review amendment (2026-09-15):** per Decision 1/Decision 2, the branch now ALSO
  sets `autoDjEngaged`→false and both decks' `totalFrames`→-1 (see Review Findings).
  `transportTargetDeckId` is additionally cleared (not an AC requirement, but a necessary
  consequence of both decks stopping — no stale transport target may survive with nothing left to
  target).
- AC-3 (controller): verified — `MixerController.onResetDecks()` cancels both decks' load jobs and
  all four resume-timer families (EQ/tempo/phase/gain), calls `interruptArmedTransition()`, clears
  both decoded sources via `audioEnginePort.clearDecodedTrackSource`, and only then dispatches the
  single `Command.ResetDecks` — it never calls `disengageAutoDjIfBothStopped()` and never touches
  `autoDjEngaged` (auto-DJ disengage happens deterministically INSIDE the reducer, per Decision 1 —
  the controller stays passive).
- AC-4 (always enabled): verified — `ResetDecksButton` uses a bare
  `.clickable(onClick = onClick)` (no `enabled` gate), unlike `LibraryScanButton`'s
  `enabled = false` guard while a deck plays.
- AC-5 (verification): `:sharedCore:jvmTest` → BUILD SUCCESSFUL; `:composeApp:desktopTest` →
  BUILD SUCCESSFUL (both fresh runs this session, `$env:JAVA_HOME` pinned per the AC). Confirmed
  via `git diff --stat`/manual read that `MixerControllerTest.kt`'s two new `onResetDecks` tests
  and `MixerReducerTest.kt`'s two new `ResetDecks` tests are genuinely present and passing, not
  just compiling.
- Coverage boundary carried forward from Dev Notes: no on-device/human-ear pass this session —
  verified by construction + compile + the shared jvmTest/desktopTest suites only.
- **Carry-over note (per this story's own Dev Notes instruction):** the working tree at session
  start already had substantial uncommitted changes to `MixerController.kt`,
  `MixCycleEngine.kt`, `HarmonicBpmPicker.kt`, `HarmonicBpmPickerTest.kt`, `MainActivity.kt`, and
  `main.kt` unrelated to this story (carried from a previous, uncommitted season — most visibly
  touching auto-mix/transport-semantics territory that looks like early work toward the still
  `ready-for-dev` Stories 3-11/3-12). `MixerController.kt` and `MixerControllerTest.kt` in
  particular mix this story's own hunks (the `onResetDecks()` method and its two tests) together
  with that carry-over content in the same files. No commit was made this session (git policy:
  only commit when explicitly requested), so this is surfaced here rather than resolved — a future
  commit of this story's work must stage only the `ResetDecks`-related hunks out of
  `MixerController.kt`/`MixerControllerTest.kt` (e.g. via `git add -p`), not the whole file.

### File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` (UPDATE)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt` (UPDATE)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (UPDATE — `onResetDecks()` only; file also carries unrelated pre-existing uncommitted changes, see Debug Log References)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerReducerTest.kt` (UPDATE — also fixed a pre-existing syntax error unrelated to this story's own test additions)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (UPDATE — new `onResetDecks` tests only; file also carries unrelated pre-existing uncommitted changes, see Debug Log References)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` (UPDATE)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` (UPDATE)
- `_bmad-output/implementation-artifacts/2-27-reset-decks.md` (UPDATE)
- `_bmad-output/implementation-artifacts/sprint-status.yaml` (UPDATE)

## Change Log

- 2026-09-15: BMad code review (`review` → `done`). 2 decision-needed (disengage auto-DJ on reset; totalFrames → -1) resolved by owner; 4 patches applied; 1 finding superseded by Decision 1; remaining findings dismissed/not-actionable (see Review Findings list). ACs/Context amended to the decided semantics; `:sharedCore:jvmTest` + `:composeApp:desktopTest` re-run green after every patch. No commit made (git policy: commit only on explicit request). See Review Findings.
- 2026-09-14: story created via `bmad-create-story` from approved `sprint-change-proposal-2026-09-14.md` §4.1 (owner edits applied: crossfader resets to 0.5f; master volume + mix window + auto-DJ state untouched).
- 2026-09-14: dev pass — all 4 tasks' implementation was already present in the working tree from a
  prior uncommitted session; this session fixed a real compile-blocking syntax error in
  `MixerReducerTest.kt` (a deleted test tail/closing brace), then verified all 5 ACs against the
  Command/reducer/controller/UI code and re-ran both required suites (`:sharedCore:jvmTest`,
  `:composeApp:desktopTest`) fresh and green. Status → review. No commit made (git policy: commit
  only on explicit request); the carry-over-file caution is recorded in Dev Agent Record for
  whoever commits next.

## Review Findings

Review pass: `bmad-code-review` full, working tree vs `f486b6a` (baseline), 2026-09-15. Carry-over
hunks (Stories 2-28/2-29/2-30/3-11/3-12) excluded from judgment.

- [x] [Review][Decision] After a reset while auto-DJ is engaged, `autoDjEngaged` stays `true` but the loop is inert (both decks stopped, no re-arm seam fires from a both-stopped state; pressing Play next silently disengages it via `onPlayPause`'s trailing `disengageAutoDjIfBothStopped`). Owner decision (2026-09-14) keeps the flag untouched — is that the intended UX, or should reset either disengage or visibly mark engagement as suspended? [MixerController.kt:1021-1037,1062-1070] → **RESOLVED 2026-09-15 (user): disengage auto-DJ on reset.** Propagated: reducer `ResetDecks` sets `autoDjEngaged = false` (deterministic, so the HELD-release race below converges correctly in both orderings); AC-2/AC-3 wording, Command/reducer/controller KDocs, `disengageAutoDjIfBothStopped` interplay notes, and both tests updated accordingly.
- [x] [Review][Decision] `totalFrames` survives a reset (reducer leaves it stale; the new test codifies 480k/200k survival) — a just-reset deck then shows `0:00 / 4:00` instead of a fresh deck's `--:--`, and matches the `totalFrames > 0` "hasTrack" predicate. Set to `-1` (fresh `DeckState` default) or keep? [MixerReducer.kt:50-73, MixerReducerTest.kt:784-785] → **RESOLVED 2026-09-15 (user): reset to `-1`.** Reducer `ResetDecks` now sets `totalFrames = -1`; reducer test's surviving-duration assertions updated to fresh-parity `-1`.
- [x] [Review][Patch] HELD-deck release can race the reset and silently flip `autoDjEngaged` off: `interruptArmedTransition` launches `completeStopDeckCore` for any HELD deck, whose trailing `disengageAutoDjIfBothStopped` can dispatch `AutoDjEngagedChanged(false)` after the reset's own dispatch — nondeterministic AC-3 violation in exactly the reset-mid-armed-transition scenario. Guard `disengage` during reset-originated teardown (reset-in-flight flag/generation). [MixerController.kt:1022,2332-2363,994] → **SUPERSEDED by Decision 1 (2026-09-15):** reset now disengages deterministically via the reducer, so both orderings converge to `engaged = false`; the race is no longer a violation and needs no separate guard.
- [x] [Review][Patch] In-flight load can resurrect a deck after the reset dispatch: `loadJobs` cancel is cooperative; the load coroutine's tail (`useDecodedTrackSource` → `DeckTrackLoaded`/`DeckPlaying` → `deck.play`) has no `ensureActive()` between `deck.load()` and the dispatches, so it can land after the reset's stop/clear/dispatch and re-claim a deck as PLAYING with a dead decoder. Add `coroutineContext.ensureActive()` after `deck.load()`. [MixerController.kt:821-840] → **FIXED 2026-09-15:** checkpoint added after the blocking `deck.load()`, before `useDecodedTrackSource`.
- [x] [Review][Patch] Reset rewrites `crossfader`/`eq` in state but never republishes them to the render snapshot (`publishMixerLevels`/`publishEqCoefficients` not called); the next manual load plays through the stale crossfader/EQ while the UI shows centered/flat — AD-3 true-state broken at the control→render boundary. Call both after the dispatch (same pattern as `restoreSession`). [MixerController.kt:1031-1036, MixerReducer.kt:50-73] → **FIXED 2026-09-15:** reset dispatches then calls `publishMixerLevels()` + `publishEqCoefficients` for both decks; controller test 2 asserts recentered `crossfaderGains` + both decks' `eqCoefficients` in the published snapshot.
- [x] [Review][Patch] `onResetDecks` is unsynchronized and the chip is always enabled (AC-4): two rapid taps run two concurrent teardown coroutines (`Deck.stop()` reads/closes `decoder` outside `loadLock` → possible double-close), and user commands landing in the async stop/clear/dispatch window can be clobbered by the late dispatch. Add a reentrancy/generation guard. [MixerController.kt:1031-1036, MixerScreen.kt:496] → **FIXED 2026-09-15:** `resetInFlight` reentrancy guard — a second tap during an in-flight reset is dropped, cleared in the same coroutine's `finally`.
- [x] [Review][Patch] Resume timers can still dispatch after the reset's cancel window: timer bodies are `delay(...)` → `store.dispatch(...)` with no post-delay `ensureActive`, so a timer already past its delay (or queued) re-lights the automation-engaged flag on a just-reset deck. Add `coroutineContext.ensureActive()` before each resume dispatch. [MixerController.kt:1124-1127,1334-1337,1361-1364] → **FIXED 2026-09-15:** EQ/tempo/phase resume bodies and `resumeGainAutomation` entry all checkpoint; full regression green (`:sharedCore:jvmTest` 2m52s, `:composeApp:desktopTest`) after the fixes.

Dismissed this pass (10 items listed): reset-vs-library-scan/analysis race (handled), reducer NON-touch trio (confirmed byte-for-byte), poller `DeckTransportSynced` post-reset (reinforces fresh state), `transportTargetDeckId` clearing (correct), KDoc "stops exactly like DeckStopped" (KDoc itself adds the "in addition" divergence), envelope-cleanup double bookkeeping (idempotent), AC-3 ordering (interrupt-before-cancels is equivalent), no per-deck `DeckStopped` dispatch (required by the owner's no-disengage decision), controller test not asserting `mixWindowBars` (reducer covers), controller-map-vs-state-decks breadth (unreachable today).