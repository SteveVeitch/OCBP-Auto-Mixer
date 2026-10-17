---
key: 5-12
title: "Track tap loads stopped — auto-mix or the user owns the start"
epic: 5
status: done
baseline_commit: 5c683fc980661af0282645e94bb87a15ebab3807
---

# Story 5.12: Track tap loads stopped — auto-mix or the user owns the start

As a user,
I want tapping a track on a deck to load it silently and hand the decision of when it plays to AUTO MIX (or to me),
So that the surface matches the mode I am in — the engine blends the next track in when it drives, and nothing plays behind my back when it doesn't.

## Context

Selecting a new track on either deck currently starts playback immediately, regardless of AUTO MIX
being engaged: `MixerController.onTrackTap` dispatches `DeckPlaying` and calls `deck.play()` after
every successful load, and an "idle mixer" bootstrap auto-engages AUTO MIX from that tap. This
collides with the Story 5.10/5.11 control-mode split — in manual mode a tap should never start
playback behind the user's back, and in auto-mix mode the engine (not the tap) should own *when* a
manually chosen track lands.

This story makes a new-track tap a pure **load-stopped** operation and moves the start decision to
whoever owns the mode:

- **AUTO MIX disengaged** — a tap only loads; the deck shows the track identity with transport
  STOPPED and plays **no** sound. The tap never engages auto-mix. The user starts the track with the
  per-deck START button (Story 5.11) or by re-tapping the same track (the existing same-track
  play/pause toggle is kept).
- **AUTO MIX engaged + the other deck PLAYING** — the tapped deck is primed as the next track
  (HELD), an override `MixPlan` is recorded, and it blends in at the next bar boundary with the
  normal volume envelope + tempo lock (never an immediate cut).
- **AUTO MIX engaged + nothing playing** — the engine starts the tapped track immediately and seeds
  the loop after the pick grace (toggle-on-then-load, or tapping the currently-playing deck mid-set).
- **AUTO MIX engaged + the other deck PAUSED** (the user is tending the set) — load stopped only;
  no arm, no start, no loop seeding.

The idle-mixer "tap auto-engages AUTO MIX" bootstrap is removed; engagement now happens **only**
through the Story 5.10 AUTO MIX toggle.

Source: `_bmad-output/implementation-artifacts/spec-track-tap-loads-stopped.md` (status: `done`,
fully implemented + self-reviewed; `baseline_commit 5c683fc`).

## Acceptance Criteria

### AC-1 — A tap loads stopped (AUTO MIX off)

**Given** AUTO MIX disengaged,
**When** a library track is tapped on either deck,
**Then** the deck shows the track with `transportState == STOPPED` and no audio plays; now-playing
identity (trackId/title/artist) and the loaded source are intact (Play icon shown).
**And** the tap never engages auto-DJ (`autoDjEngaged` stays `false`).
**And** the decoded source is engaged **paused** (`setDecodedSourcePaused(true)`) before
`useDecodedTrackSource`, so the render writer never counts a starving underrun on an empty ring.
**And** load/`canLoad` failures behave exactly as before (message, no state change).

### AC-2 — AUTO MIX engaged + a reference deck PLAYING ⇒ arm as the next blended track

**Given** AUTO MIX engaged with the other deck PLAYING,
**When** a new track is tapped,
**Then** the tapped deck is primed HELD and does not play immediately; it is armed as the next
track and blends in at the next bar boundary with the normal volume envelope and tempo lock
(FR-3.4), never an immediate cut.
**And** an override `MixPlan` (`MatchType.OVERRIDE`, the same construction/record as the force-track
path) is recorded (AD-6), the chosen + playing tracks are marked played in the no-repeat pool with
the same guards, and **no** pool-state upsert is written (the override carries no candidate-pool
knowledge).
**And** a missing playing-deck grid degrades through the existing path to an immediate start.

### AC-3 — AUTO MIX engaged + nothing playing ⇒ engine starts the tap

**Given** AUTO MIX engaged and no deck playing (toggle-on-then-load, or tapping the currently
playing deck mid-set),
**When** a new track is tapped,
**Then** the engine starts the tapped track immediately (unpause + `deck.play()` + `DeckPlaying`,
`autoDjSetHasStarted = true`) and the loop's first auto pick runs after the existing pick grace
(`autoDjPickGraceMs`) with the same live re-checks the old bootstrap used.
**And** a refused/failed cycle follows the existing retry/degrade paths.

### AC-4 — AUTO MIX engaged + other deck PAUSED ⇒ nothing else happens

**Given** AUTO MIX engaged with the other deck PAUSED (user tending the set),
**When** a new track is tapped,
**Then** the deck loads stopped only — no arm, no start, no loop seeding — and
`autoDjSetHasStarted` is reset to `false`.

### AC-5 — A loaded-stopped deck keeps auto-DJ engaged (no disengage flash)

**Given** AUTO MIX engaged and a loaded-stopped deck with nothing playing,
**When** the 200 ms transport sweeps run,
**Then** auto-DJ **stays engaged** until the user starts or stops a deck.
**And** a pending manual load/analysis job suppresses the both-stopped disengage sweep for the whole
load window (never-disengage guard).

### AC-6 — Force-track "plays now" preserved (FR-3.6)

**Given** `onForceTrack` with no deck playing,
**When** AUTO MIX is engaged,
**Then** the no-playing fallback routes through the tap path (engaged ownership); when disengaged it
loads-and-plays directly — so a forced track always plays now regardless of mode.

### AC-7 — Bootstrap seam removed

**Given** the removed idle-mixer bootstrap,
**Then** the `autoDjBootstrapEnabled` constructor seam and its production wiring in
`MainActivity.kt` and `main.kt` are gone (`autoDjPickGraceMs` is retained).
**And** re-tapping the same loaded track still toggles play/pause via `onPlayPause` (unchanged) —
the manual escape hatch for a deck the START button cannot start.

### AC-8 — Tests

**Given** the updated suites,
**When** `:sharedCore:jvmTest`, `:platformAudio:desktopTest`, and `:composeApp:desktopTest` run,
**Then** all pass, including new coverage: tap loads stopped (off), tap never engages (off),
engaged + reference arms/blends, engaged + no-reference engine-starts, engaged + other-PAUSED does
nothing, loaded-stopped stays engaged, the reducer STOPPED projection, and a paused source-engaged
desktop deck counts no underrun and never advances audible position.
**And** `:sharedCore:compileDebugKotlinAndroid` + `:composeApp:assembleDebug` compile.

## Technical Notes / Dev Notes

### Behaviour

- **`onTrackTap` → `loadTrack(..., startWhenLoaded = false)`.** The auto-play tail
  (`deck.play()`, `DeckPlaying`, `autoDjSetHasStarted = true`, `wasIdleMixer`) is removed from the
  tap path; the load always engages the decoded source **paused** before `useDecodedTrackSource`
  and the engaged ownership decision runs in the analysis child (`handleManualLoadWhileEngaged`).
  `startWhenLoaded = true` is reserved for the force-track "play now" fallback (AC-6).
- **`handleManualLoadWhileEngaged`** is the single engaged-only ownership decision:
  - other deck PLAYING → `armManualSelection` (prime HELD, record override plan, arm the transition).
  - nothing playing → `engineStartManualLoad` (unpause + play + `DeckPlaying`, mark started, seed
    the loop after the pick grace).
  - other deck PAUSED → load stopped; `autoDjSetHasStarted = false`.
  - a stale HELD projection is waited out (bounded by `transitionMaxStalledPolls`) and the
    classification re-run once before deciding.
- **`armManualSelection`** reuses `armCommittedTransition` directly on the already-loaded deck (the
  tempo re-anchor precedent) rather than re-running `runCycle(forceTrackId)`, which would
  pointlessly clear+reload the same track.
- **`manualOverrideOutcome`** (in `MixCycleEngine`) is the shared plan-construction/record for the
  manual and force override paths — it writes only `markPlayed` + the override `MixPlan`, no pool
  upsert.
- **Render safety:** `setDecodedSourcePaused(true)` at load is mandatory — the render writer gates
  only on `(usingDecodedTrackSource, decodedSourcePaused)` and has no transport knowledge; an
  engaged source with an empty ring and `paused = false` counts an underrun every chunk (the
  documented held-candidate bug, `sprint-change-proposal-2026-09-09.md`).

### State / scope boundaries

- **`DeckTrackLoaded` also sets `transportState = STOPPED`** in the reducer so store truth is
  immediate on a replaced deck (never a stale PLAYING for up to the 200 ms transport-mirror tick);
  identity is retained.
- **Never** touched: picker/commit logic, envelopes, scheduling, crossfader, skip, or the
  session-restore contracts (HELD / `SessionEpochMapper` untouched); no UI layout changes; no new
  user-facing setting/knob.
- Story 2.20's `deckTransportControlsEnabled` gate (requires bpm/beatGrid) is **not** relaxed — an
  analysis-failed track is startable only by re-tap (that is why the same-track toggle is kept).

### Architecture compliance

- **AD-18:** all state/commands/decisions live in `sharedCore` `core/core`; `composeApp` roots only
  drop wiring; `platformAudio` is untouched (no new engine primitive).
- **AD-3/AD-14:** the UI reads `MixerState` and emits commands; the render path consumes the
  committed snapshot and never originates a target.
- **AD-6:** a manual pick is a first-class recorded `MixPlan` (override), inspectable/serializable.
- **AD-7/FR-3.6:** a forced track still plays now; the current track is never the fallback.

## Tasks / Subtasks

- [x] **Task 1 — sharedCore state (AC-1)** — `MixerReducer.DeckTrackLoaded` sets
      `transportState = STOPPED` (identity retained).
- [x] **Task 2 — sharedCore controller (AC-1..AC-7)** — extract
      `loadTrack(..., startWhenLoaded)`; `onTrackTap` delegates with `false`; remove the
      `autoDjBootstrapEnabled` seam (keep `autoDjPickGraceMs`); replace `maybeEngageAutoDj` with
      engaged-only `handleManualLoadWhileEngaged`; add `armManualSelection` +
      `engineStartManualLoad` + `engineStartOrLeaveLoadedStopped`; route `onForceTrack`'s
      no-playing fallback by engagement; add the never-disengage load-job guard.
- [x] **Task 3 — sharedCore engine (AC-2/AC-6)** — extract `manualOverrideOutcome` (override
      `MixPlan` + `markPlayed`, no pool upsert) reused by the manual and force paths.
- [x] **Task 4 — roots (AC-7)** — drop `autoDjBootstrapEnabled` from `MainActivity.kt` and
      `main.kt`.
- [x] **Task 5 — sharedCore tests (AC-8)** — `MixerControllerTest`: `tapEngineStart` /
      `waitUntil` / `FakeDetectionPort.delayMs` harness; the tap-seeded suite updated (tap-then-play);
      the bootstrap tests rewritten to toggle-first semantics; new matrix tests. `MixerReducerTest`:
      STOPPED projection. `MixCycleEngineTest`: `manualOverrideOutcome`.
- [x] **Task 6 — platformAudio test (AC-8)** — `DesktopAudioEngineTest`: a loaded, source-engaged,
      paused deck with an empty ring counts no underrun and never advances `audiblePositionFrames`
      (pause-before-engage ordering mirrored).
- [x] **Task 7 — verify (AC-8)** — `:sharedCore:jvmTest`, `:platformAudio:desktopTest`,
      `:composeApp:desktopTest`, `:sharedCore:compileDebugKotlinAndroid` + `:composeApp:assembleDebug`
      all green under the Gradle-provisioned Temurin 17.

## Dev Agent Record

### Agent Model Used

big-pickle (opencode)

### Debug Log

- **Six `:sharedCore:jvmTest` failures root-caused to shared-dispatcher starvation (not a source
  defect).** The new regression test initially used the default 5,000,000-frame fixture; every
  detection decodes a 60 s sampling window *and* drains the whole stream, paced at
  `CHUNK_PACING_MS = 50L` per `CHUNK_FRAMES = 4_096` (`TrackAnalysisResolver`), i.e. ~60 s of work on
  the **module-level single-thread `ANALYSIS_DISPATCHER`** shared by every controller/test
  (`MixerController.kt:74`). That both overran the test's 8 s wait and starved the five detection
  tests that ran after it. `-i` tracing proved the source correct (`engaged=true`, other deck
  `STOPPED`, engine-start on `DECK_1`). Fixed by shrinking the fixture to `totalFrames = 48_000`,
  using `FakeDetectionPort(128f, "8A", delayMs = 800L)`, and widening waits to `20_000`; the five
  "starved" tests pass in isolation and were not regressions.
- **Temporary `DBG` instrumentation** added to `MixerController.kt` / `MixerControllerTest.kt`
  during diagnosis was fully reverted (grep-clean).

### Completion Notes List

**Load-stopped (AC-1/AC-7).** `onTrackTap` now delegates to a shared
`loadTrack(deckId, trackId, title, source, artist, startWhenLoaded = false)`; the load engages the
decoded source **paused** before `useDecodedTrackSource`, projects identity STOPPED, and only plays
when `startWhenLoaded`. The `autoDjBootstrapEnabled` seam and its `MainActivity.kt` / `main.kt`
wiring are removed; `autoDjPickGraceMs` is kept. `onForceTrack`'s no-playing fallback routes through
the tap path when engaged and load-and-play when not, preserving FR-3.6.

**AUTO MIX ownership (AC-2..AC-5).** `handleManualLoadWhileEngaged` is the single engaged-only
decision (arm-as-next / engine-start+grace-seed / nothing-if-other-PAUSED). `armManualSelection`
primes the loaded deck HELD, records the override `MixPlan` via `manualOverrideOutcome`, and arms the
boundary-aligned blend. A never-disengage guard (`disengageAutoDjIfBothStopped`) suppresses the
both-stopped sweep while a manual load/analysis job is pending, so a loaded-stopped deck keeps
auto-DJ engaged with no 200 ms flash.

**Engine (AC-2/AC-6).** `manualOverrideOutcome` (`MixCycleEngine`) is the shared override
plan-construction/record (override `MixPlan` + `markPlayed` for the chosen and playing tracks); it
deliberately writes **no** pool-state upsert (an earlier draft's `totalPoolSize = 1L` corrupted the
persisted pool projection).

**Tests (AC-8).** Reducer STOPPED-projection test; `manualOverrideOutcome` engine test; the
`DesktopAudioEngineTest` paused-empty-ring guard; and the rewritten/added `MixerControllerTest`
suite (tap loads stopped; tap never engages; engaged + reference arms; engaged + no-reference
engine-starts; engaged + other-PAUSED does nothing; loaded-stopped stays engaged) riding the
`tapEngineStart`/`waitUntil`/`FakeDetectionPort.delayMs` harness.

**Verification (AC-8).** `:sharedCore:jvmTest` (was 6 failing → BUILD SUCCESSFUL),
`:platformAudio:desktopTest` + `:composeApp:desktopTest` (both fresh, not cached),
`:sharedCore:compileDebugKotlinAndroid` + `:composeApp:assembleDebug` all green under the
Gradle-provisioned Temurin 17 (`eclipse_adoptium-17`).

### File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt` (UPDATE —
  `DeckTrackLoaded` sets `transportState = STOPPED`)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (UPDATE —
  `loadTrack(startWhenLoaded)`, `onTrackTap`, `handleManualLoadWhileEngaged`,
  `armManualSelection`, `engineStartManualLoad`, `engineStartOrLeaveLoadedStopped`,
  `onForceTrack` routing, never-disengage guard, `autoDjBootstrapEnabled` removal)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixCycleEngine.kt` (UPDATE —
  `manualOverrideOutcome`)
- `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` (UPDATE — drop
  `autoDjBootstrapEnabled` wiring)
- `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt` (UPDATE — drop
  `autoDjBootstrapEnabled` wiring)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (UPDATE —
  tap-then-play harness + rewritten/added spec tests)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixCycleEngineTest.kt` (UPDATE —
  `manualOverrideOutcome` coverage)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerReducerTest.kt` (UPDATE — STOPPED
  projection)
- `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/DesktopAudioEngineTest.kt` (UPDATE —
  loaded-paused no-underrun / no-advance test)
- `_bmad-output/implementation-artifacts/deferred-work.md` (UPDATE — 2 deferred findings)
- `_bmad-output/implementation-artifacts/spec-track-tap-loads-stopped.md` (NEW — the frozen spec this
  story records)

## Change Log

- 2026-10-15: Spec `track-tap-loads-stopped` (status `done`) implemented and self-reviewed via the
  quick-dev flow from `baseline_commit 5c683fc`: tap loads stopped; auto-mix owns the start when
  engaged; user owns it otherwise; idle-mixer bootstrap seam removed. All suites green; 2 findings
  deferred to `deferred-work.md`.
- 2026-10-17: Story 5.12 filed to record the delivered change; status `done`.

## Review Findings

Self-review 2026-10-15 (quick-dev flow; parallel adversarial layers against the working tree,
`baseline_commit 5c683fc`). Findings triaged: **patches applied**, **1 rejected** (non-actionable),
**2 deferred** (`deferred-work.md`). All patch findings were applied and re-verified with the full
suite before close.

### patch (applied)

- Ownership decision made **once per load**: a stale HELD projection is waited out (bounded by
  `transitionMaxStalledPolls`) and the classification re-run once before deciding
  (`handleManualLoadWhileEngaged`), so a tap landing mid-release is not miscategorized.
- AUTO MIX + other deck PAUSED branch resets `autoDjSetHasStarted = false`, so the retry budget is
  scoped to a single engagement.
- Never-disengage guard: a pending manual load/analysis job suppresses the both-stopped disengage
  sweep for the whole load window (no 200 ms engaged-flash on a loaded-stopped deck).
- `armManualSelection` gates on a genuine reference deck before arming a boundary-aligned blend.
- `manualOverrideOutcome` no longer writes a `poolStateRepository.upsert` — the override carries no
  candidate-pool knowledge, so the earlier `totalPoolSize = 1L` draft corrupted the persisted pool
  projection.
- `reconnectRestoredDecks` sets the restored deck's pause **before** engaging the decoded source
  (mirrors the production pause-before-engage ordering).
- `onForceTrack`'s no-playing fallback routes by engagement so FR-3.6 "force plays now" is preserved
  when disengaged.
- `DesktopAudioEngineTest` reordered to pause-then-engage; test seams (`FakeDetectionPort.delayMs`,
  `waitUntil`, `tapEngineStart`) added to make the load+analysis window deterministic.

### rejected (1)

- One finding rejected as non-actionable for this change (recorded in the session log; no code
  impact).

### defer (2, in `deferred-work.md`)

- **`interruptArmedTransition`'s HELD-candidate release is asynchronous (a launched
  `completeStopDeckCore`) while a manual load's `loadTrack` clears the freed deck's decoded source
  synchronously — the two can interleave with no ordering guarantee.** PRE-EXISTING (Story 3.12),
  not introduced by this spec; the load-stopped HELD branch tolerates the observable effect but the
  underlying race is untouched (a proper fix needs a single serialized owner of per-deck
  load/release transitions).
- **The force-track branch in `runCycle` still upserts the no-repeat pool for the forced track.**
  PRE-EXISTING sibling of the manual-override path this spec cleaned up; out of scope (the spec's
  Never list forbids picker/commit changes).
