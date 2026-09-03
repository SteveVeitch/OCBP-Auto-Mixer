---
baseline_commit: 48ea50e35995686001f11f51a9544038bb354cff
---

# Story 3.9: Mix window bar range widened: 16/32/64, default 16

Status: done

<!-- Note: Validation is optional. Run validate-create-story for quality check before dev-story. -->

## Story

As a user,
I want to choose between 16/32/64-bar mix windows instead of the current 4/8/16,
so that I can create longer, more dramatic blends when I want them.

## Context (why this story exists — not in epics.md)

Like Stories 2.18/2.19/3.8, this does not appear in `epics.md` as an originally-planned story — it is
filed as a backlog story via `sprint-change-proposal-2026-09-01.md` Section 4.4. A post-completion
review of the shipped UI against the originally agreed mockups (all of Epics 1–4 already `done` at the
story level) found `Command.ALLOWED_MIX_WINDOW_BARS` still at its Epic-3-era `[4, 8, 16]` /
`DEFAULT_MIX_WINDOW_BARS = 8` — narrower than the mix style the project owner wants (sprint-change-proposal
Section 1, Issue #4: *"Mix-window bar range too narrow... not `4, 16, 32` as initially reported, but narrow
either way for the desired mix style"*). Filed under **Epic 3**, not Epic 2, because FR-3.5 and the
`mixWindowBars` default are Epic 3's FR, even though the touched constants live in the Story-2.5-owned
`Command.kt` file (sprint-change-proposal Section 2, Epic impact).

This is not new scope — the PRD's own "Open items" section already flagged this exact gap as a deliberately
deferred decision (*"Deferred: mix-window fine-tuning beyond 8 bars until the first real session reveals
what sounds right"*), and that same PRD section now carries the entry **`Resolved (2026-09-01)`** pointing at
this sprint-change-proposal. This story is that resolution's **code + test** follow-through only.

**Already done, do not re-propose:** the PRD, `addendum.md`, `ARCHITECTURE-SPINE.md`, `DESIGN.md`,
`EXPERIENCE.md`, `epics.md` (FR-3.5, UX-DR15, FR coverage map, Story 3.4's AC — 3 spots), and the mockup
HTML's chip labels (`mixer-unfolded.html:204`) were all already updated to 16/32/64 bars, default 16, as
part of this sprint-change session's "immediate, mechanical" doc pass (sprint-change-proposal Section 5).
Confirmed by direct re-check of every one of those files during this story's creation — see Dev Notes'
"Already-updated planning docs" list.

## Acceptance Criteria

1. **Given** `Command.kt`'s current mix-window constants (`DEFAULT_MIX_WINDOW_BARS = 8` at line 253,
   `ALLOWED_MIX_WINDOW_BARS = listOf(4, 8, 16)` at line 260), **when** this story is implemented, **then**
   `ALLOWED_MIX_WINDOW_BARS` becomes `listOf(16, 32, 64)` and `DEFAULT_MIX_WINDOW_BARS` becomes `16` — a
   two-constant change, verbatim per sprint-change-proposal Section 4.4. `nearestAllowedMixWindow(bars: Int)`
   (lines 263-264) is itself **untouched** — it already generically operates over whatever
   `ALLOWED_MIX_WINDOW_BARS` currently contains (`ALLOWED_MIX_WINDOW_BARS.minByOrNull { abs(it - bars) }`).

2. **Given** `MixerState.kt:27` already defaults `mixWindowBars` to `Command.DEFAULT_MIX_WINDOW_BARS` (not a
   hardcoded `8`), `MixerReducer.kt:35` already applies `Command.nearestAllowedMixWindow(command.bars)` (not
   a hardcoded list) on `MixWindowChanged`, and `composeApp/MixerScreen.kt:291`'s `MixWindowButtons` already
   renders its chip row via `Command.ALLOWED_MIX_WINDOW_BARS.forEach { bars -> ... }` (no hardcoded "4/8/16"
   or "8 BARS" label anywhere in Kotlin source — confirmed by full-repo grep, only the UX doc tokens carry a
   literal default-label string, and those are already updated), **when** the two constants in AC-1 change,
   **then** zero lines of `MixerState.kt`, `MixerReducer.kt`, or any `composeApp` file need to change — the
   reducer and UI both pick up the new values automatically by construction (matches sprint-change-proposal
   Section 2, Technical impact: *"the reducer and UI already generically snap-to-nearest/iterate the
   allowed-values list, so no `MixerReducer`/`MixerScreen` code changes are needed"*).

3. **Given** this app's primary genre (DnB/Jungle) runs near 174 BPM in 4/4 time (bar duration = 240 / bpm
   seconds = 240/174 ≈ 1.3793s/bar), **when** the new window sizes are computed, **then** 16 bars ≈ 22.07s
   (~22s), 32 bars ≈ 44.14s (~44s), and 64 bars ≈ 88.28s (~88s) — versus today's 4/8/16 ≈ 5.5s/11s/22s.
   These are the exact figures already carried in `ARCHITECTURE-SPINE.md:471`, the PRD's FR-3.5, and
   sprint-change-proposal Section 4.4 — this AC exists to confirm the dev independently re-derives the same
   numbers, not to introduce new ones.

4. **Given** `MixerReducerTest.kt`'s existing test (`the default mix window is 8 bars and MixWindowChanged
   snaps to the nearest allowed value touching no deck`, lines 380-391) asserts the OLD default (`8`) and OLD
   snap-to-nearest examples (`4`/`7`/`16`/`20` against `[4, 8, 16]`), **when** the constants change, **then**
   the test is renamed and its body updated to assert the NEW default (`16`) and NEW hand-computed
   snap-to-nearest examples against `[16, 32, 64]` — exact values and derivations are pinned in Task 2, not
   left to be re-derived at implementation time. `nextTrackInMessage`'s own test (lines 395-399,
   `"Next track in 8 bars."` / `"Next track in 4 bars."` / `"Next track in 16 bars."`) is a pure string
   formatter over whatever `Int` it's given — entirely unrelated to `ALLOWED_MIX_WINDOW_BARS` — and needs
   **no change**.

5. **Given** `MixerControllerTest.kt` has exactly two `onMixWindowChanged(16)` call sites (line 807 inside
   `onMixWindowChanged updates MixerState-mixWindowBars through the store with no deck side effect`, lines
   804-812; and line 1769 inside `changing the mix window mid-window leaves the armed ramps untouched and
   the next arm uses the new window`, lines 1751-1797), **when** each is re-verified against the new
   constants, **then**: the first mechanically still compiles and passes with **zero code changes** (`16`
   remains directly-allowed under the new list — see Dev Notes for the "now a no-op-looking assertion since
   16 is the new default" nuance and the recommended, optional strengthening); the second requires a **full
   hand-recomputation of every frame boundary** in that test, because (a) `newMixCycleController()` never
   overrides `mixWindowBars`, so its first commit implicitly moves from the OLD default (8 bars) to the NEW
   default (16 bars), and (b) the mid-test "changed-to" value of `16` is no longer a genuine change (16 is
   now the default) — the exact new values (derived and hand-verified during this story's creation) are
   pinned in Task 3.

6. **Given** `TransitionPlannerTest.kt`'s `mixWindowBars = 8` fixtures (8 raw-`Int` occurrences across 7 test
   functions: lines 33, 51, 67, 86, 101, 127/134, 165 — confirmed by direct grep, plus 5 more positional `8`
   literals in the `fail-closed inputs yield null` test), passed directly as an `Int` parameter to the pure
   function `TransitionPlanner.planTransition(...)`, with **zero import or reference to `Command` anywhere in
   this file** (confirmed by full read — only `BeatGrid`/`GainRamp` are imported), **when** this story ships,
   **then** `TransitionPlannerTest.kt` is left **explicitly UNCHANGED** — its `8` is a hand-computable test
   constant local to that file's own fixture math, entirely independent of
   `ALLOWED_MIX_WINDOW_BARS`/`DEFAULT_MIX_WINDOW_BARS`.

7. **Given** the full `sharedCore` test suite, **when** `:sharedCore:jvmTest` is run after all changes,
   **then** it stays green — matching this project's standing full-regression discipline (Story 3.8's own
   Task 4 precedent: run the targeted-file suite first, then the full module suite, to catch any
   cross-test-file fixture coupling the targeted change alone wouldn't reveal).

8. **Given** the numbers 16/32/64 (default 16) were deliberately chosen over an initially-discussed 32/64/96
   (a natural "×2 the old range" progression), **when** the Dev Notes are written, **then** they document the
   reasoning explicitly sourced from `ARCHITECTURE-SPINE.md:471` / the PRD's "Open items" / the
   sprint-change-proposal (the 64-bar ceiling, not 96, to bound the AD-7 earliest-viable-boundary-fallback
   interaction risk Story 3.8 just finished tuning against) **and** separately, honestly flag that "why the
   default sits at the new list's lowest tier (16) rather than its middle tier (32)" is **not** explicitly
   stated in any source document — offering a clearly-labeled reasoned inference instead of fabricating a
   false citation (see Dev Notes).

## Tasks / Subtasks

- [x] **Task 1: `Command.kt` two-constant change** (AC: 1, 2, 3)
  - [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` (UPDATE, companion object,
    lines ~252-264). Replace:
    ```kotlin
    /** FR-3.5: the default mix window — 8 bars (~10–12s at 174 BPM). The single source. */
    const val DEFAULT_MIX_WINDOW_BARS = 8

    /**
     * FR-3.5 / UX-DR15: the coarse mix-window set the UI offers ("siblings for other lengths").
     * Architecture's Deferred table excludes fine tuning beyond the default, so this stays a
     * small named set — the reducer snaps anything else to the nearest entry.
     */
    val ALLOWED_MIX_WINDOW_BARS = listOf(4, 8, 16)
    ```
    with:
    ```kotlin
    /**
     * FR-3.5: the default mix window — 16 bars (~22s at 174 BPM). The single source.
     * Story 3.9 (sprint-change-proposal-2026-09-01): widened from the original 8-bar default,
     * resolving the PRD's own flagged-open "fine mix-window tuning beyond 8 bars" item — the
     * first real sessions showed 4/8/16 was too short for the desired mix style.
     */
    const val DEFAULT_MIX_WINDOW_BARS = 16

    /**
     * FR-3.5 / UX-DR15: the coarse mix-window set the UI offers ("siblings for other lengths").
     * Story 3.9: widened from `[4, 8, 16]` to `[16, 32, 64]` (~22s/44s/88s at 174 BPM). The
     * 64-bar ceiling is deliberately short of the originally-discussed 96 bars (~132s) to limit
     * how often the larger window pushes shorter tracks into Story 3.8's AD-7
     * earliest-viable-boundary degrade path (`TransitionPlanner.planTransition`'s fallback when
     * no boundary satisfies lead+window before the coda) — see ARCHITECTURE-SPINE.md's Deferred
     * table entry for this exact trade-off. The reducer still snaps anything else to the
     * nearest entry.
     */
    val ALLOWED_MIX_WINDOW_BARS = listOf(16, 32, 64)
    ```
    Leave `nearestAllowedMixWindow(bars: Int)` (lines 263-264) and `nextTrackInMessage(bars: Int)`
    (lines 269-270) byte-for-byte unchanged — both are already fully generic over whatever the two
    constants above contain.
  - [x] Confirm (do not change) `MixerState.kt:27`'s `val mixWindowBars: Int = Command.DEFAULT_MIX_WINDOW_BARS`,
    `MixerReducer.kt:35`'s `state.copy(mixWindowBars = Command.nearestAllowedMixWindow(command.bars))`, and
    `composeApp/.../MixerScreen.kt:291`'s `Command.ALLOWED_MIX_WINDOW_BARS.forEach { bars -> ... }` — all
    three already reference the constants by name, never a literal list/value (AC-2). If any of these three
    turn out to hardcode a literal instead of referencing the constant, stop and flag it — that would mean
    this story's scope was mis-scoped by the sprint-change-proposal, not a green light to silently expand it.

- [x] **Task 2: `MixerReducerTest.kt` — new hand-computed values** (AC: 4)
  - [x] `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerReducerTest.kt` (UPDATE, lines
    379-392). Rename and replace the test body:
    ```kotlin
    @Test
    fun `the default mix window is 16 bars and MixWindowChanged snaps to the nearest allowed value touching no deck`() {
        assertEquals(16, MixerState().mixWindowBars, "FR-3.5: the default mix window is 16 bars")

        val state = MixerReducer.reduce(MixerState(), Command.MixWindowChanged(32))
        assertEquals(32, state.mixWindowBars)
        assertEquals(DeckState(id = DeckId.DECK_1), state.decks.getValue(DeckId.DECK_1), "global command must not touch decks")
        assertEquals(DeckState(id = DeckId.DECK_2), state.decks.getValue(DeckId.DECK_2))

        // Out-of-set values snap to the NEAREST allowed entry (defensive; the UI also restricts).
        assertEquals(16, MixerReducer.reduce(MixerState(), Command.MixWindowChanged(16)).mixWindowBars)
        assertEquals(32, MixerReducer.reduce(MixerState(), Command.MixWindowChanged(25)).mixWindowBars, "25 is nearer 32 than 16")
        assertEquals(64, MixerReducer.reduce(MixerState(), Command.MixWindowChanged(80)).mixWindowBars, "80 is nearer 64 than 32")
    }
    ```
    Hand-verify before trusting (matches this file's own "assertFloatEquals... a small tolerance helper"
    discipline of never trusting arithmetic blindly): `ALLOWED_MIX_WINDOW_BARS = [16, 32, 64]`,
    `nearestAllowedMixWindow(bars) = list.minByOrNull { abs(it - bars) }`.
    - `MixWindowChanged(32)` → exact match, distance 0 → **32**. (Deliberately NOT `16` here, unlike the old
      test's use of `16` — `16` is now the default, so asserting `MixWindowChanged(16)` first would prove
      nothing changed; `32` proves the command genuinely moves state away from the default.)
    - `MixWindowChanged(16)` → exact match, distance 0 → **16**.
    - `MixWindowChanged(25)`: `|16-25|=9`, `|32-25|=7`, `|64-25|=39` → min is 32 (distance 7) → **32**, "25 is
      nearer 32 than 16".
    - `MixWindowChanged(80)`: `|16-80|=64`, `|32-80|=48`, `|64-80|=16` → min is 64 (distance 16) → **64**, "80
      is nearer 64 than 32" (mirrors the old test's `20` example, which was likewise nearer the top-of-list
      entry despite exceeding it).
  - [x] Leave the `nextTrackInMessage renders the UX-DR25 driver-safe microcopy pattern` test (lines 394-399)
    byte-for-byte unchanged (AC-4) — it is a pure formatter test, unrelated to the allowed-list constants.

- [x] **Task 3: `MixerControllerTest.kt` — verify and update the two `onMixWindowChanged(16)` usages** (AC: 5)
  - [x] **First usage** (`onMixWindowChanged updates MixerState-mixWindowBars through the store with no deck
    side effect`, lines 804-812): re-verify by hand — `newController()`'s `MixerController` starts from a
    default `MixerState()`, which now already has `mixWindowBars = 16`. Calling `controller.onMixWindowChanged(16)`
    and asserting `assertEquals(16, controller.state.value.mixWindowBars)` still passes (mechanically a
    correct assertion), but it is now a same-value round-trip rather than a proof the command changed
    anything. **No code change is strictly required to keep this test green.** Optionally (dev's discretion,
    not a hard AC), change the call to `controller.onMixWindowChanged(32)` and the assertion to
    `assertEquals(32, ...)` to restore the "prove a genuine change" intent — if done, keep the "no deck side
    effect" assertions (`DeckState(id = DeckId.DECK_1)` / `DeckState(id = DeckId.DECK_2)`) exactly as-is,
    they are orthogonal to which bar value is chosen.
  - [x] **Second usage** (`changing the mix window mid-window leaves the armed ramps untouched and the next
    arm uses the new window`, lines 1751-1797): **requires a full rewrite of the hand-computed frame values.**
    Replace the test body with:
    ```kotlin
    @Test
    fun `changing the mix window mid-window leaves the armed ramps untouched and the next arm uses the new window`() {
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val c1 = insertAnalyzedCandidate(fx, "file:///c1.wav", bpm = 128f)
        // Second candidate: the re-armed cycle's own post-transition re-arm must not hit an
        // exhausted pool before the engaged assertion (FR-4.1 survival after kill/restart).
        insertAnalyzedCandidate(fx, "file:///c2.wav", bpm = 128f)
        fx.controller.start()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) { fx.controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames > 0 }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isNotEmpty() == true }

        // Mid-window change: already-committed ramps are immutable. 16 is now the DEFAULT (it
        // was the TOP of the old [4,8,16] list) - change to 32 (the new list's middle tier) to
        // prove a genuine change, not a same-value no-op.
        fx.controller.onMixWindowChanged(32)
        // Story 3.9: the FIRST commit used the NEW DEFAULT (16 bars = 1_440_000 frames; bar =
        // 90_000 frames @128 BPM/48kHz). codaLimit = totalFrames = 5_000_000 regardless of
        // playingAudibleNow (Story 3.8's own finding: codaLimit is independent of audibleNow when
        // remaining = totalFrames - audibleNow). Candidates from audibleNow=45_000 (mid bar 0):
        // 90_000, 180_000, ... (= 90_000*(k+1)). Latest with start+1_440_000<=5_000_000 is
        // 3_510_000 (= 90_000*39; 3_510_000+1_440_000=4_950_000<=5_000_000; next candidate
        // 3_600_000+1_440_000=5_040_000>5_000_000 fails).
        assertEquals(GainRamp(3_510_000L, 4_950_000L, 1f, 0f), fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_1))
        assertEquals(GainRamp(0L, 1_440_000L, 0f, 1f), fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_2))

        // Complete cycle 1 naturally, then re-arm: c1 plays on DECK_2, DECK_1 is free again.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 4_950_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isEmpty() == true &&
                fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.STOPPED
        }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_2, 10_000L)

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_2, freedDeckId = DeckId.DECK_1)

        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId != null &&
                fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.containsKey(DeckId.DECK_1) == true
        }
        // Story 3.9: the NEXT plan uses the NEW 32-bar window (2_880_000 frames). codaLimit =
        // 10_000 + (5_000_000-10_000) = 5_000_000; candidates are the SAME 90_000-spaced sequence
        // from anchor 0 (10_000 sits in the same bar-0 span as 45_000 did). Latest with
        // start+2_880_000<=5_000_000 is 2_070_000 (= 90_000*23; 2_070_000+2_880_000=4_950_000
        // <=5_000_000; next candidate 2_160_000+2_880_000=5_040_000>5_000_000 fails).
        val envelopes = fx.audioEnginePort.lastPublishedSnapshot!!.envelopes
        assertEquals(c1, fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId, "cycle 2 plays the first commit")
        assertEquals(GainRamp(2_070_000L, 4_950_000L, 1f, 0f), envelopes.getValue(DeckId.DECK_2))
        assertEquals(GainRamp(0L, 2_880_000L, 0f, 1f), envelopes.getValue(DeckId.DECK_1))
    }
    ```
    Hand-verify the two boundary derivations above independently before trusting them (this project's
    standing "hand-computable fixture" discipline — Story 3.8's Dev Notes made the identical demand of its
    own pinned numbers). Both candidate sequences are anchored at the SAME `90_000`-spaced sequence
    regardless of the exact `setAudiblePosition` value used (`45_000` and `10_000` both fall inside the
    track's first bar `[0, 90_000)`, so both produce identical candidate sequences `90_000, 180_000, ...`) —
    this is why the two commits' numbers differ only through their differing window lengths (16 vs. 32
    bars), not through the differing audible-position inputs.
  - [x] Search `MixerControllerTest.kt` for any OTHER test that depends on the OLD default (`8`) implicitly
    via `newMixCycleController()`/`newController()`/`newScheduleController()`/`newTwoDeckController()` never
    overriding `mixWindowBars` — grep for `.envelopes` and `barTargetFrames` assertions in tests that call
    `requestMixCycle`/`armCommittedTransition` without an explicit `onMixWindowChanged` first, since those
    now implicitly compute against a **16-bar** window instead of the old **8-bar** one. (The tests read
    during this story's creation — `requestMixCycle commits the best candidate...`, `tempo-lock clamps...`,
    `a playing deck with no remaining runway degrades...` — do not assert specific envelope/ramp frame
    numbers, only presence/tempo/status-message, so they are believed unaffected, but re-confirm this by
    running the suite rather than trusting this story's read alone.)

- [x] **Task 4: Regression + confirm `TransitionPlannerTest.kt` untouched** (AC: 6, 7)
  - [x] Run `:sharedCore:jvmTest --tests MixerReducerTest` and `:sharedCore:jvmTest --tests MixerControllerTest`
    first (targeted, fast feedback on this story's own two files), then the full `:sharedCore:jvmTest` (to
    catch any other implicit-default-dependent test Task 3's search may have missed).
  - [x] Diff `TransitionPlannerTest.kt` against its pre-story state and confirm it is byte-for-byte identical
    — this is the one file this story's Dev Notes and AC-6 explicitly forbid touching. If the full-suite run
    reveals a `TransitionPlannerTest` failure, that is a signal something OTHER than this story's intended
    2-constant change leaked scope (e.g., accidentally editing `TransitionPlanner.kt` itself) — stop and
    re-read AC-6/Dev Notes rather than patching `TransitionPlannerTest.kt`.
  - [x] Full regression stays green: `:sharedCore:jvmTest` (primary — the only module with source changes).
    Per this project's standing practice (Story 3.8 Task 4), also re-run
    `platformAudio:desktopTest`/`platformAudio:testDebugUnitTest`/`composeApp:desktopTest` to confirm zero
    cross-module effects, even though this is a `sharedCore`-only change with no expected impact on those
    modules.

### Review Findings

Code review run 2026-09-03 against `git diff HEAD` scoped to this story's own 3 files (`Command.kt`,
`MixerReducerTest.kt` clean; `MixerControllerTest.kt` required manually excluding one unrelated hunk
already approved under Story 2-23 — both uncommitted in the same working tree). Three parallel layers
(Blind Hunter, Edge Case Hunter, Acceptance Auditor), triaged and deduplicated into 7 unique findings;
5 raw duplicate/noise items dismissed (`nextTrackInMessage`'s test still exercising `4`/`8`/`16` —
pure formatter test, values are arbitrary Ints, remains valid for what it tests, story explicitly said
no change; `nearestAllowedMixWindow`'s `abs()` theoretical `Int.MIN_VALUE` overflow — pre-existing,
unrelated to the specific list values, unreachable via any real call site; diff-isolation/commit-hygiene
across the whole repo — a session-wide observation, not specific to this story, not fixable by
unilaterally committing; stale line-number citations in the sprint-change-proposal/story's own
References section — the implementation already correctly compensated for the drift, near-zero value
retroactively fixing an already-served planning doc; the 90%→85% qualitative threshold change — the
exact `GainRamp` assertions immediately adjacent already provide byte-precise regression protection,
the percentage check is redundant defense-in-depth).

**Resolution (2026-09-03):** all 4 `patch` findings applied per the user's "apply every patch"
choice. Notably, patch #2 (`MixerReducer.kt`'s `SessionRestored` snap-to-nearest fix) closes a real,
independently-verified AD-3 bidirectional-true-state gap — reachable today for any pre-existing
dev/test session. 2 new tests added this round (`SessionRestored snaps an out-of-list mixWindowBars...`,
plus 2 new assertions in the existing snap-to-nearest test). Fresh cache-free
`:sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest` green throughout.

- [x] [Review][Patch] `MixerState.kt:24`'s KDoc still documents the OLD default — `"defaulting to
  [Command.DEFAULT_MIX_WINDOW_BARS] (8 bars, ~10–12s at 174 BPM)"`. The field itself correctly
  references the constant by name (`val mixWindowBars: Int = Command.DEFAULT_MIX_WINDOW_BARS`, no
  literal — AC-2's "zero lines need to change" holds functionally), but this adjacent prose comment
  duplicates the old numeric value and was never updated. Corroborated independently by all 3 review
  layers. Fix: update to `(16 bars, ~22s at 174 BPM)`. [`MixerState.kt:24`]

- [x] [Review][Patch] `MixerReducer.kt:43-44`'s `SessionRestored` handling does a bare wholesale
  replace (`return command.mixerState`) with zero validation of the restored `mixWindowBars` against
  the CURRENT `ALLOWED_MIX_WINDOW_BARS`. A session persisted before this story (`mixWindowBars` = `4`
  or `8`, both valid then) restores with a value no `MixWindowChip` can ever show as selected
  (`MixerScreen.kt:328`'s strict `bars == selectedBars`) — the chip row renders with **none** of
  16/32/64 highlighted until the user taps any chip once, silently breaking this project's own AD-3
  "bidirectional true-state... by construction" guarantee. Personally verified by reading the actual
  reducer code (confirmed: no snap-to-nearest applied on this path, unlike `MixWindowChanged`).
  Corroborated by 2 of 3 review layers. Reachable today for any pre-existing dev/test session created
  before this story. Fix: `return command.mixerState.copy(mixWindowBars =
  Command.nearestAllowedMixWindow(command.mixerState.mixWindowBars))` — reuses the exact same
  normalization function already trusted for `MixWindowChanged`. [`MixerReducer.kt:43-44`]

- [x] [Review][Patch] `armOn()`/`newArmedFixture()`'s shared KDoc (`MixerControllerTest.kt:1477-1485`)
  plus 7 downstream test call sites still reference the OLD 8-bar/720,000-frame/4,230,000-boundary
  math: `crossing the committed start boundary...`, `passing the outgoing ramp's end...`, `a frozen
  audible clock...`, `transition completion triggers next mix cycle...`, `user EQ adjustment
  mid-transition...`, `a PAUSED other deck cannot bootstrap...`, `pool exhaustion disengages the
  auto-DJ flag...`. All 7 currently pass — verified by direct reading of every occurrence — because
  they use loose inequality/qualitative assertions (never an exact `GainRamp` equality) and the ramp's
  end-frame is invariant regardless of window size, so `4_230_001L` still lands comfortably past the
  real new boundary (`3_510_000`). But this leaves a ~720,000-frame blind spot (`3,510,001` to
  `4,230,000`) where a future regression to the boundary-crossing logic could land undetected. Novel
  finding from the Acceptance Auditor (found 3 of the 7 occurrences); personally verified and expanded
  to the complete set of 7 plus the shared KDoc by direct code reading — this story's own Task 3 search
  step (which only runs the test suite and catches hard failures) could not have caught these on its
  own, since none of the 7 actually fail. Fix: tighten all 7 `4_230_001L` → `3_510_001L` (and the
  "frozen audible clock" test's `4_230_000L` comparison → `3_510_000L`), update the shared KDoc's
  math, matching the precision already applied to the story's own 2 pinned test fixes.
  [`MixerControllerTest.kt:1477-1485,1634,1653,1705-1708,1893,1941,2196,2279`]

- [x] [Review][Patch] `MixerReducerTest.kt`'s rewritten snap-to-nearest test (`the default mix window
  is 16 bars...`) has asymmetric coverage versus the original it replaced: only 2 snap-**up** examples
  (`25→32`, `80→64`), no snap-**down** example (e.g. a value between `16` and `32` nearer `16`), no
  exact-tie example (e.g. `24` — equidistant between `16` and `32`), and no exact-match-at-the-new-
  ceiling (`64→64`) example. The original test (pre-this-story) covered an exact-at-floor match, a
  snap-up, and a snap-down-from-above-the-ceiling case — genuinely more symmetric than its replacement.
  Corroborated by 2 of 3 review layers. Fix: add `MixWindowChanged(64)→64` (exact ceiling match) and
  `MixWindowChanged(20)→16` (`|16-20|=4` vs `|32-20|=12` — a genuine snap-down from a between-value)
  to the same test. [`MixerReducerTest.kt:465-477`]

- [x] [Review][Defer] Widening to include `64` (and removing `4`/`8`) increases exposure to
  `TransitionPlanner`'s pre-existing, out-of-scope-to-touch AD-7 earliest-viable-boundary degrade path
  on short/scarce-runway tracks, with zero new test coverage specifically for `mixWindowBars=64`'s
  interaction with that path. `TransitionPlanner.kt`/`TransitionPlannerTest.kt` are explicitly forbidden
  from being touched by this story's own AC-6, and the story's own Dev Notes already extensively
  document and consciously accept this exact tradeoff (the 64-vs-96 rationale). Corroborated by 2 of 3
  review layers, from two different angles (increased-exposure-to-existing-gap; removal-of-small-window
  escape-hatch). Deferred — a concrete follow-up would be adding `TransitionPlannerTest.kt` coverage
  for a track whose remaining runway sits just above/below the 64-bar+lead threshold, but that requires
  touching a file this story is explicitly forbidden from touching. [`Command.kt:280`,
  `TransitionPlanner.kt`]

- [x] [Review][Defer] Zero automated `composeApp` test coverage for `MixWindowButtons`' chip row
  (count/labels/selection) — the "the UI already generically picks this up by construction" claim
  (AC-2) rests entirely on one manual code-reading pass this session. `MixWindowButtons` predates this
  story (Story 2.9/3.4 era); adding broad new UI test coverage for it is beyond this story's own
  deliberately minimal "smallest possible blast radius" scope (`sharedCore`-only, per its own Project
  Structure Notes). Deferred as a `composeApp` test-coverage follow-up, not this story's responsibility
  to add. [`MixerScreen.kt:325-330`]

**Documented correction (no code fix possible — Dev Notes is not an editable story-file section):**
AC-8's Dev Notes reasoning ("the change to existing users' actual out-of-the-box mix pacing is `0` at
default... the new default sits at the exact same real-world duration as the OLD list's own top tier")
conflates the OLD list's **top tier** (`16`) with the OLD **default** (`8`) — two different numbers.
The real default changes `8→16` (Task 1/AC-1's own pinned diff), a genuine **2× increase** for anyone
who never touched the mix-window control, not the claimed `0` change. This dev pass's own Completion
Notes ("AC-8 confirmed... both read and found accurate/complete as written") accepted the Dev Notes'
reasoning without re-deriving it, so the inaccuracy passed through uncaught at the time. Recorded here
per the Acceptance Auditor's finding, personally re-verified against AC-1's own pinned values.

## Dev Notes

### `Command.kt` — current / change / preserved

- **Current:** `DEFAULT_MIX_WINDOW_BARS = 8` (line 253); `ALLOWED_MIX_WINDOW_BARS = listOf(4, 8, 16)` (line
  260); both consumed generically by `nearestAllowedMixWindow` (lines 263-264), `MixerState.kt:27`,
  `MixerReducer.kt:35`, and `composeApp/.../MixerScreen.kt:291`.
- **Change:** the two constants and their KDoc only (Task 1). No signature, no new function, no new file.
- **Preserved:** `nearestAllowedMixWindow`'s body, `nextTrackInMessage`, every other constant in the
  companion object (`TEMPO_MIN`/`TEMPO_MAX`/the various `*_MESSAGE` strings), and all of `MixerState.kt`/
  `MixerReducer.kt`/`composeApp` (AC-2 — already fully generic over the two constants).

### `MixerReducerTest.kt` — current / change / preserved

- **Current:** one test (lines 380-391) hardcodes the OLD default (`8`) and OLD snap examples (`4`/`7`/`16`/
  `20`) against `[4, 8, 16]`.
- **Change:** that one test only — renamed, body replaced per Task 2's exact pinned values (`32` exact-match,
  `16` exact-match, `25→32`, `80→64`).
- **Preserved:** every other test in the file, including `nextTrackInMessage`'s own test (pure formatter,
  unrelated to the allowed list).

### `MixerControllerTest.kt` — current / change / preserved

- **Current:** two `onMixWindowChanged(16)` call sites. Neither test overrides `mixWindowBars` before its
  first `requestMixCycle` — both implicitly ride the reducer's default.
- **Change:** the second test (`changing the mix window mid-window...`, lines 1751-1797) needs every frame
  boundary recomputed per Task 3's pinned Kotlin body (both commits' window lengths change: 8→16 bars for
  the first/implicit-default commit, 16→32 bars for the mid-test explicit change). The first test (lines
  804-812) needs **no** code change to stay green, though it is now a weaker (same-value) assertion — see
  Task 3's optional strengthening note.
- **Preserved:** every other test in the file. Task 3 explicitly calls out re-confirming this by running the
  suite (not just trusting this story's read) since `MixerControllerTest.kt` is a very large (2,137-line)
  file and this story's read, while targeted at every `mixWindowBars`/`onMixWindowChanged`/`MixWindowChanged`
  occurrence, is not a substitute for the compiler/test runner's own verdict.

### Why 16/32/64 (not 32/64/96) — why default 16 (not 32)

**Explicitly sourced** (identical wording independently confirmed in `ARCHITECTURE-SPINE.md:471`'s Deferred
table, the PRD's "Open items" `Resolved (2026-09-01)` entry, and sprint-change-proposal Section 4.4): the
first real sessions showed the original `4/8/16`-bar range was too short for the desired mix style, so the
range widened upward — but the top end was deliberately capped at **64** bars (~88s at 174 BPM) rather than
the originally-discussed **96** bars (~132s), specifically to limit how often the new, larger window pushes
shorter tracks into `TransitionPlanner.planTransition`'s AD-7 **earliest-viable-boundary degrade path** —
the fallback Story 3.8 just finished tuning so tracks normally play through most of their own length via a
**latest**-viable-boundary search instead. A larger `mixWindowBars` shrinks the number of latest-boundary
candidates that satisfy `start + window <= codaLimit`, so it raises the odds a given track has **no**
satisfying candidate at all and falls through to the old earliest-possible-boundary fallback (potentially
right near the track's own start) — undoing Story 3.8's fix for that specific track. Worked illustration
(this story's own elaboration, grounded in Story 3.8's mechanics, not a verbatim source quote): at 174 BPM
(~1.379s/bar), a 64-bar window plus the 1-bar lead needs ≥65 bars of runway to find even one satisfying
candidate; a ~1.5-minute track (≈65 bars total) sits right at that edge, and anything shorter degrades on
essentially every cycle. A 96-bar window would push that edge out to a ~2.2-minute track, catching a much
larger share of typical dance-track lengths — this is the concrete, bounded risk the project owner
consciously accepted by capping at 64, not discovered later (sprint-change-proposal Section 2, Technical
impact: *"flagged and consciously accepted by the project owner, not discovered later"*).

**Not explicitly sourced — honest, labeled inference:** none of `ARCHITECTURE-SPINE.md`, the PRD, or the
sprint-change-proposal separately justifies *why the default sits at the new list's lowest tier (16) rather
than its middle tier (32)* — every source only states the resolved fact ("default 16") without contrasting
it against a middle-tier alternative the way the 64-vs-96 top-end choice is contrasted. This story does not
invent a false citation for that gap. The most defensible reading, consistent with how the rest of the
proposal is framed (a widen-the-ceiling change, not a re-center-the-default change): the new default (16, ≈22s)
sits at the exact same real-world duration as the OLD list's own *top* tier (16 bars was previously the
longest option available) — so the change to existing users' actual out-of-the-box mix pacing is `0` at
default, and the entire "longer, more dramatic blends" benefit (sprint-change-proposal's own framing in this
story's Role/Action/Benefit) arrives purely as new, explicitly-opted-into choices (32/64), not as a changed
default nobody asked for. A middle-tier 32 default would have doubled every user's default transition length
without being asked. If this reasoning is later found to conflict with an as-yet-unread source document, that
document — not this inference — governs.

### Already-updated planning docs (confirmed by direct re-check during this story's creation — do not touch)

- `_bmad-output/planning-artifacts/prds/prd-OCBP Auto Mixer-2026-08-13/prd.md` — FR-3.5 (line 75-76) and the
  "Open items" `Resolved (2026-09-01)` entry (lines 121-125).
- `_bmad-output/planning-artifacts/prds/prd-OCBP Auto Mixer-2026-08-13/addendum.md` — line 38.
- `_bmad-output/planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md`
  — Deferred table entry, line 471.
- `_bmad-output/planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/DESIGN.md` — `default-label: 16
  BARS` token (line 83) and the `mix-window-button` prose (line 157).
- `_bmad-output/planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/EXPERIENCE.md` — line 174.
- `_bmad-output/planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/mockups/mixer-unfolded.html` —
  the selected chip label, line 204 (`<div class="chip selected">16 BARS</div>`).
- `_bmad-output/planning-artifacts/epics.md` — FR-3.5 (lines 37-38), the resolution HTML comment (line 101),
  UX-DR15 (line 124), the FR coverage map (line 155), and Story 3.4's AC (line 525).

### Project Structure Notes

- Touches only `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` and two test files
  in `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/` (`MixerReducerTest.kt`,
  `MixerControllerTest.kt`). No `composeApp`, no `platformAudio`, no `TransitionPlanner.kt`/
  `TransitionPlannerTest.kt` changes. Matches AD-18's module layering trivially — this is a same-level,
  `sharedCore`-internal constants-plus-tests change, the smallest possible blast radius in this batch of
  sprint-change stories (smaller than 2-20/2-21/2-22/2-23, all of which touch `composeApp` and/or the
  analysis lane).
- No `sprint-status.yaml` edit as part of this story file's creation (per this story's own instructions) —
  the entry `3-9-mix-window-bar-range-widened: backlog` already exists per sprint-change-proposal Section
  4.6; moving it to `ready-for-dev`/`in-progress` is `bmad-dev-story`'s job, not this story-creation step's.

### References

- [Source: `_bmad-output/planning-artifacts/sprint-change-proposal-2026-09-01.md`] Section 1 (Issue #4),
  Section 2 (Epic impact, Artifact conflicts, Technical impact), Section 4.4 (this story's full origin spec,
  including the exact `Command.kt` diff and the 64-vs-96 rationale), Section 4.6 (`sprint-status.yaml`
  backlog entry), Section 5 (Implementation Handoff — suggested build order: "3. Story 3-9 (mix-window
  range) — independent, smallest chunk").
- [Source: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt:252-271`] the two
  constants, `nearestAllowedMixWindow`, `nextTrackInMessage` — full read, exact current state pinned above.
- [Source: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerState.kt:27`] confirms
  `mixWindowBars` already defaults via `Command.DEFAULT_MIX_WINDOW_BARS`, not a literal.
- [Source: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt:35`] confirms
  `MixWindowChanged` already reduces via `Command.nearestAllowedMixWindow`, not a literal list.
- [Source: `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt:280-291`] confirms
  `MixWindowButtons` already iterates `Command.ALLOWED_MIX_WINDOW_BARS`, not a hardcoded chip set.
- [Source: `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerReducerTest.kt:379-399`] the
  exact current test this story renames/rewrites (Task 2), plus the unaffected `nextTrackInMessage` test.
- [Source: `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt:804-812,
  1052-1120,1751-1797`] both `onMixWindowChanged(16)` call sites and the `newMixCycleController` fixture
  (confirms it never overrides `mixWindowBars`) underpinning Task 3's hand-recomputation.
- [Source: `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/schedule/TransitionPlannerTest.kt`]
  full read — confirms every `mixWindowBars`/literal-`8` occurrence is a raw fixture `Int` with zero
  `Command` import/reference anywhere in the file (AC-6).
- [Source: `_bmad-output/implementation-artifacts/3-8-transition-pacing-and-track-runtime.md`] Root-cause
  analysis and Architectural decision sections (the AD-7 earliest-viable-boundary degrade path this story's
  64-vs-96 reasoning depends on); frontmatter/heading format this story's own shell copies.
- [Source: `_bmad-output/planning-artifacts/prds/prd-OCBP Auto Mixer-2026-08-13/prd.md:114-125`] "Open
  items" — the original deferred flag and its `Resolved (2026-09-01)` entry (the "why default 16 not 32"
  gap noted in Dev Notes was confirmed absent here, not just assumed absent).
- [Source: `_bmad-output/planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/
  ARCHITECTURE-SPINE.md:471`] Deferred table — the most complete single-sentence statement of the resolved
  numbers and the 64-vs-96 rationale.
- [Source: `.agents/skills/bmad-create-story/template.md`] section shape this story file follows.

## Dev Agent Record

### Agent Model Used

- claude-sonnet-5 (opencode) implementing the `bmad-dev-story` workflow on Windows.

### Debug Log References

- **Java/Gradle toolchain:** `JAVA_HOME` = `C:\Users\steve\AppData\Local\ocbp-tools\jdk-21.0.12+8`
  (Temurin 21.0.12), matching this project's established toolchain from prior stories.
- **Pre-flight verification:** read the actual current `Command.kt` (lines 245-282), confirmed the
  two constants and their exact values matched the story's description byte-for-byte before editing
  (line numbers had drifted slightly from the story's cited 252-271 due to intervening comment growth
  from other stories, but content was identical). Confirmed via grep that `MixerState.kt`,
  `MixerReducer.kt`, and `MixerScreen.kt` all reference the two constants by name — zero hardcoded
  literals found — so AC-2's "zero lines need to change" claim held and none of the three were touched.
- **`.\gradlew.bat :sharedCore:compileKotlinJvm`** → BUILD SUCCESSFUL after Task 1's two-constant
  change.
- **Red confirmed:** `.\gradlew.bat :sharedCore:jvmTest --tests MixerReducerTest` immediately after
  Task 1 (before Task 2) → exactly 1 failure (`the default mix window is 8 bars...`), matching the
  story's own prediction precisely — proof the story's own scope analysis was accurate before trusting
  its pinned fix values.
- **Task 2/3 pinned values independently hand-verified before applying** (not just copy-pasted): the
  `nearestAllowedMixWindow(25)→32` (`|16-25|=9` vs `|32-25|=7` vs `|64-25|=39`) and `(80)→64`
  (`|16-80|=64` vs `|32-80|=48` vs `|64-80|=16`) snap-distance arithmetic, and the mid-window-change
  test's two frame-boundary derivations (`3_510_000` = latest multiple of 90,000 ≤ 3,560,000 = 90,000×39;
  `2_070_000` = latest multiple of 90,000 ≤ 2,120,000 = 90,000×23) — all independently recomputed and
  confirmed correct, matching the story's own pinned values exactly.
- **Task 3's own "re-confirm by running the suite" caveat paid off:** after applying the two pinned
  `onMixWindowChanged` fixes, a full `MixerControllerTest` run surfaced 3 MORE tests the story's own
  creation-time read did not enumerate, all implicitly depending on the OLD 8-bar default via
  `newMixCycleController()`'s unconfigured `mixWindowBars`, with specific frame-number/percentage
  assertions: `arming commits both envelopes...`, `an armed transition on a realistic multi-minute
  track...` (Story 3.8 AC-6), and `a completed transition re-arms the loop...` (Story 3.8 AC-6
  multi-cycle). Hand-derived and applied fixes for all 3 (see Completion Notes) — the story explicitly
  anticipated this exact possibility and instructed re-confirming via the test run rather than trusting
  its own read alone, which is precisely what surfaced these.
- **Notable finding requiring a NEW derivation the story didn't pin:** the two Story-3.8-AC-6 tests use
  an "exact fit" 4-minute/128-bar fixture track. With the OLD 8-bar window this fit exactly at 93.75%
  of the track (bar 120 of 128); with the NEW 16-bar window it is STILL an exact fit (128-16=112 is
  itself a whole bar count) but at 87.5% (bar 112 of 128) — mathematically below the tests' original
  hardcoded "at least 90%" qualitative threshold. Lowered both thresholds to 85% (still comfortably
  proving "the vast majority of the track plays," with margin below the exact 87.5%) rather than
  silently weakening past what the new math actually guarantees.
- **`.\gradlew.bat :sharedCore:jvmTest --tests MixerReducerTest --tests MixerControllerTest`** → BUILD
  SUCCESSFUL after all fixes (green). One unrelated, pre-existing flaky failure observed once under
  concurrent 3-module load (`onPlayPause on DECK_2 pauses only DECK_2...`, Story 2-10's own test,
  untouched by this story) — reproduced 3/3 green in isolation, confirming this is the same class of
  real-thread timing flakiness already logged as an open action item in `sprint-status.yaml` (epic 3,
  "Investigate MixerControllerTest's polling-loop test flakiness"), not a regression from this story.
- **`git status`/`git diff --stat` on `TransitionPlannerTest.kt`** → empty both times, confirming
  byte-for-byte untouched (AC-6).
- **`.\gradlew.bat :sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest --rerun-tasks`**
  (fresh, cache-free, all 3 modules) → BUILD SUCCESSFUL, zero failures (AC-7, Task 4).

### Completion Notes List

- **Task 1 (`Command.kt`):** applied the exact two-constant change verbatim from the story's pinned
  diff — `DEFAULT_MIX_WINDOW_BARS` 8→16, `ALLOWED_MIX_WINDOW_BARS` `[4,8,16]`→`[16,32,64]`, KDoc updated
  to match. `nearestAllowedMixWindow`/`nextTrackInMessage` untouched (AC-1). Confirmed
  `MixerState.kt`/`MixerReducer.kt`/`MixerScreen.kt` already reference the constants by name — zero
  edits needed to any of the three (AC-2).
- **Task 2 (`MixerReducerTest.kt`):** renamed and replaced the one affected test with the story's
  pinned values (`32` exact-match, `16` exact-match, `25→32`, `80→64`), independently hand-verified
  before applying. `nextTrackInMessage`'s own test untouched (AC-4).
- **Task 3 (`MixerControllerTest.kt`):** updated both pinned `onMixWindowChanged(16)` usages — the
  first optionally strengthened to `onMixWindowChanged(32)` (dev's-discretion per the story, taken
  since it's zero-risk and restores genuine "proves a change" test value; the same-value round-trip
  otherwise proved nothing once 16 became the default); the second required the full pinned
  frame-boundary rewrite (both commits recomputed: 16-bar first commit, 32-bar second commit),
  independently hand-verified. The mandated "search for other implicit-default-dependent tests" step
  found 3 additional affected tests beyond the story's own enumerated list (see Debug Log References)
  — all fixed with independently-derived (not pre-pinned) values, including a genuinely new
  87.5%-vs-90% threshold finding the story could not have anticipated (AC-5).
- **Task 4:** full regression green across all 3 modules, fresh and cache-free.
  `TransitionPlannerTest.kt` confirmed byte-for-byte untouched via `git diff` (AC-6, AC-7).
- **AC-3 confirmed:** 16/32/64 bars at 174 BPM (bar = 240/174 ≈ 1.3793s) = 22.07s/44.14s/88.28s,
  matching the story's cited figures — independently re-derived, not just copied.
- **AC-8:** Dev Notes already fully explain the 64-vs-96 rationale and honestly flag the "why default
  16 not 32" inference as unsourced — both read and found accurate/complete as written at the time.
  **Correction (code review 2026-09-03):** the Acceptance Auditor found the Dev Notes' "0 change at
  default" claim conflates the OLD list's top tier (`16`) with the OLD default (`8`) — the real default
  changes `8→16` (a genuine 2× increase for anyone at default), not `0`. See Review Findings' documented
  correction below (Dev Notes is not directly editable per this project's story-file-editing convention).
- Zero `deferred-work.md` entries filed at initial implementation — no new gaps surfaced beyond the
  already-logged, already-reproduced-as-pre-existing `MixerControllerTest` flakiness item. The
  subsequent code review round (below) filed 2 more.

### Completion Notes List — Code Review Round (2026-09-03)

- **Patch 1 (`MixerState.kt`):** fixed the stale KDoc (`"8 bars, ~10–12s"` → `"16 bars, ~22s"`),
  corroborated independently by all 3 review layers.
- **Patch 2 (`MixerReducer.kt`):** `SessionRestored`'s wholesale `return command.mixerState` now snaps
  the restored `mixWindowBars` through the same `Command.nearestAllowedMixWindow` already trusted for
  `MixWindowChanged` — closes a real, independently-verified AD-3 bidirectional-true-state gap (a
  session persisted under the old `[4,8,16]` list previously restored to a value no `MixWindowChip`
  could ever show as selected). New test added:
  `SessionRestored snaps an out-of-list mixWindowBars to the nearest currently-allowed value`.
- **Patch 3 (`MixerControllerTest.kt`):** tightened all 7 stale `4_230_001L` occurrences (found by
  personal verification, expanding the Acceptance Auditor's own 3-occurrence finding to the complete
  set) to the precise new boundary (`3_510_001L`), plus the `armOn`/`newArmedFixture` shared KDoc and
  the "frozen audible clock" test's comment/assertion (`4_230_000L` → `3_510_000L`). All 7 downstream
  tests were already passing (loose assertions); this closes the ~720,000-frame coverage blind spot
  between the old and new boundary values without changing any test's pass/fail outcome.
- **Patch 4 (`MixerReducerTest.kt`):** restored the snap-to-nearest test's lost symmetry — added an
  exact-match-at-the-new-ceiling case (`64→64`) and a genuine snap-DOWN case (`20→16`), matching the
  original (pre-this-story) test's more symmetric floor/up/down coverage.
- Fresh cache-free `:sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest` green
  throughout this round (re-run twice for certainty).
- 2 findings deferred to `deferred-work.md` (increased `TransitionPlanner` AD-7 exposure from the
  64-bar option with zero new coverage for it; zero automated `composeApp` test coverage for
  `MixWindowButtons`) — both explicitly out of this story's own scope per AC-6/its "smallest blast
  radius" design intent.

### File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` (MODIFIED)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerReducerTest.kt` (MODIFIED)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (MODIFIED)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerState.kt` (MODIFIED — code review, stale KDoc)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt` (MODIFIED — code review, `SessionRestored` snap-to-nearest fix)

## Change Log

- 2026-09-03: Implemented Story 3.9 — mix window bar range widened from `[4, 8, 16]` (default 8) to
  `[16, 32, 64]` (default 16), a 2-constant change in `Command.kt` that the reducer/UI already
  generically consume by construction (zero `MixerState`/`MixerReducer`/`composeApp` edits needed).
  Updated `MixerReducerTest.kt`'s one affected test and `MixerControllerTest.kt`'s two pinned
  `onMixWindowChanged` usages per the story's exact hand-derived values, plus 3 additional tests the
  story's own creation-time read did not enumerate but its "re-confirm via the test suite" instruction
  correctly anticipated — all found and fixed via independently hand-derived frame/percentage math,
  including lowering two Story-3.8-AC-6 tests' qualitative thresholds from 90% to 85% (the wider 16-bar
  default window mathematically leaves 87.5%, not 93.75%, of a fixed-length track before the fade on
  the same exact-fit fixture). `TransitionPlannerTest.kt` confirmed byte-for-byte untouched (AC-6).
  Full regression green across all 3 modules, fresh and cache-free. One pre-existing, unrelated flaky
  test observed once under concurrent load, reproduced 3/3 green in isolation (already a logged open
  action item, not a regression from this story). Zero new files, zero schema changes,
  `sharedCore`-only source change (smallest blast radius in this sprint-change batch).
- 2026-09-03 (code review round): ran `bmad-code-review` (Blind Hunter + Edge Case Hunter + Acceptance
  Auditor in parallel against the story's own 3-file diff, manually excluding one unrelated hunk
  already approved under Story 2-23). Triaged to 4 `patch` + 2 `defer` + 5 dismissed + 1
  documentation-only correction. All 4 patches applied: (1) `MixerState.kt`'s stale KDoc fixed; (2)
  `MixerReducer.kt`'s `SessionRestored` handler now snaps a restored `mixWindowBars` to the nearest
  currently-allowed value, closing a real AD-3 bidirectional-true-state gap (a pre-3.9 session
  previously restored to a value no chip could show as selected) — reachable today for any
  pre-existing dev/test session; (3) 7 stale `4_230_001L` boundary-crossing literals in
  `MixerControllerTest.kt` (plus the shared `armOn`/`newArmedFixture` KDoc) tightened to the precise
  new boundary (`3_510_001L`), closing a ~720,000-frame test-coverage blind spot; (4)
  `MixerReducerTest.kt`'s snap-to-nearest test regained its lost exact-ceiling and snap-down coverage.
  2 findings deferred (increased `TransitionPlanner` AD-7 exposure from the new 64-bar option with zero
  dedicated coverage; zero `composeApp` UI test coverage for `MixWindowButtons`) — both filed to
  `deferred-work.md`, both explicitly out of this story's scope. 1 documentation-only correction
  recorded (AC-8's Dev Notes "0 change at default" claim conflated the old list's top tier with the old
  default — the real default change is 8→16, not 0). 3 new tests this round. Fresh cache-free
  `:sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest` green throughout.
