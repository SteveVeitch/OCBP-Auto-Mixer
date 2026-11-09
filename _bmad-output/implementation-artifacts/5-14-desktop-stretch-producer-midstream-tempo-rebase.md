---
key: 5-14
title: "Desktop stretch producer re-bases pacing on a mid-stream tempo change"
epic: 5
status: done
baseline_commit: d5bf22eb940fd3755bb916c0defb263ddf5199d9
---

# Story 5.14: Desktop stretch producer re-bases pacing on a mid-stream tempo change

As a user,
I want the desktop engine's tempo-stretch pacing to survive a tempo change while a deck is already
playing,
So that dragging the tempo slider (or a speed-bump, or an automation tempo move) mid-track never
stalls the deck into silence or bursts its decode-ahead.

## Context

The desktop engine runs SoundTouch on a dedicated background **stretch producer** thread that
consumes the deck's decode-ahead ring and writes pre-stretched frames into a post-stretch ring
(Story 3.4's underrun-fix redesign). It is deliberately **paced by real time** so it can never
drain the decoder faster than real-time feeds it — the exact body is `stretchProducerStep`
(`DesktopAudioEngine.kt:831-871`):

```
inputOwedFrames = elapsedSec * SAMPLE_RATE * target + STRETCH_LOOKAHEAD_FRAMES
allowed         = (inputOwedFrames - stretchProducerConsumedInput).toInt().coerceIn(0, STRETCH_INPUT_CHUNK_FRAMES)
```

where `elapsedSec = (now - stretchProducerEngagedNanos)/1e9` and `target = stretchTargetTempo`.

The pacing clock (`stretchProducerEngagedNanos` + `stretchProducerConsumedInput`) is re-anchored
in exactly two places:
- **Rising edge of engagement** — `publish()` (`DesktopAudioEngine.kt:487-496`): `nonIdentity &&
  !wasEngaged` resets the clock so a freshly-engaged deck repays exactly one `STRETCH_LOOKAHEAD_FRAMES`
  FIFO fill, never the whole track.
- **Pause release** — `setDecodedSourcePaused(..., paused=false)` (`DesktopAudioEngine.kt:573-589`,
  the 2026-09-27 "freeze-hardening" fix): a held/armed deck anchors the clock at publish time while
  pre-rolling, so the hold's wall-clock debt would otherwise be repaid as an over-rate drain on
  release; the pause transition re-bases the clock so the budget only measures genuinely sounding
  time.

**Neither covers a committed-tempo change while the deck is already engaged.** In `publish()`, the
guard is `nonIdentity && !wasEngaged` (`:490`). When a deck is already engaged and only the
*committed tempo value* changes (a user tempo-slider drag, a speed-bump, or an automation tempo
move), `stretchTargetTempo` is updated (`:488`) but `stretchProducerEngagedNanos` /
`stretchProducerConsumedInput` are **left untouched**. The next `stretchProducerStep` therefore
re-prices `owed = elapsed × SAMPLE_RATE × target + LOOKAHEAD` against the **whole elapsed budget**
using the new `target` while `consumed` still reflects the old rate:

- **Tempo moved up** (e.g. 1.00 → 1.06): `owed` jumps up by `elapsed × SAMPLE_RATE × Δtempo`, so
  `allowed` balloons → the producer **bursts** consumption of the decode-ahead (`allowed` is only
  clamped to `STRETCH_INPUT_CHUNK_FRAMES = 2400` per step, but it re-fires every step until the
  budget is repaid) → the decode ring drains → the writer underruns.
- **Tempo moved down** (e.g. 1.06 → 0.94): `owed` drops below `consumed` → `allowed ≤ 0` → the
  producer **stalls entirely** even though real time keeps advancing and the decode ring has data
  → the post-stretch ring drains → the deck goes silent while its clock keeps advancing (AD-13
  "silence while the clock advances" is tolerable on a genuine underrun, but here it is
  self-inflicted and lasts until wall-clock debt re-accrues at the lower rate).

This is the same bug *class* the 2026-09-27 pause re-base patched, on the third interaction the
producer has with a moving input. It was found during the Story 5.13 (jog rate-bend) architecture
review and deliberately **not** coupled to that story (adding a third interaction to the fragile
producer inside the jog story was judged too risky) — recorded as a Deferred row in
`ARCHITECTURE-SPINE.md` and a `(gap)` entry in `.memlog.md`. This story closes that row.

**Scope — desktop only.** The Android engine has **no analogous bug**: SoundTouch runs *inside the
audio callback* (`OboeEngine::stretchDeck`, `OboeEngine.cpp:448`), pulling from an input buffer and
applying `setTempo` immediately (`:452-453`) with **no separate owed-input budget** and therefore no
pacing clock to mis-re-base. Do not add a matching change to the C++ path; add a parity note
instead.

## Acceptance Criteria

### AC-1 — A committed tempo change while engaged keeps the owed budget continuous

**Given** a desktop deck whose stretch producer is already engaged at committed tempo `T_old`,
**When** a new committed tempo `T_new` (still non-identity) arrives via `publish()`,
**Then** the pacing clock is re-anchored at that instant such that the producer's current
owed-input **backlog is preserved exactly** (no burst, no stall) — expressed against the new
anchor,
**And** subsequent `stretchProducerStep` calls consume decode input at ≈
`elapsed_since_change × SAMPLE_RATE × T_new`, not at a rate priced against the pre-change elapsed
budget.

### AC-2 — Rising-edge engagement is unchanged

**Given** a deck crossing from identity (or no committed tempo) into non-identity,
**When** `publish()` engages the producer,
**Then** the clock is reset to `consumed = 0` so the deck still repays exactly one
`STRETCH_LOOKAHEAD_FRAMES` FIFO pre-fill — the existing rising-edge behavior is preserved
verbatim.

### AC-3 — Pause-release re-base is unchanged

**Given** the 2026-09-27 freeze-hardening path (`setDecodedSourcePaused(deck, false)` on a released
hold),
**When** the producer re-bases there,
**Then** that behavior is preserved verbatim (this story does not touch the pause path).

### AC-4 — No Android change; parity documented

**Given** the Android engine applies SoundTouch in-callback with no owed-budget accumulator,
**When** this story lands,
**Then** `OboeEngine.cpp` / `OboeEngine.h` carry **no** pacing-rebase change, and a code comment or
the story's Dev Notes states why (Android has no equivalent pacing clock to mis-re-base).

### AC-5 — Deterministic unit test proves no burst and no stall

**Given** an injectable nano-time source (a clock seam) so the pacing budget is controllable in a
unit test,
**When** a deck is engaged and paced to a steady state, then the committed tempo changes
mid-stream,
**Then** a test asserts (a) a **sub-unity** change does not stall the producer (it still consumes
as the clock advances) and (b) a **super-unity** change does not burst (consumption tracks
`elapsed × SAMPLE_RATE × T_new` within a small tolerance), observable via
`decodeRingFramesForTest` (consumed = pushed − available).

### AC-6 — No regression

**Given** the existing producer/pacing/priming/underrun tests,
**When** the change lands,
**Then** `:platformAudio:desktopTest` and `:sharedCore:jvmTest` (and `:composeApp:desktopTest`)
stay green, with no change to `mixDeckChunk` output, `audiblePositionFrames`, or the underrun
counter semantics for the identity and steady-tempo cases.

### AC-7 — Threading contract preserved

**Given** AD-2 / AD-14 / AD-20,
**When** the re-anchor runs,
**Then** it happens only on the control thread inside `publish()` (never on the producer or writer
thread), stays RT-safe (two scalar writes, no allocation), and the frame clock remains owned by the
render callback — the re-anchor is wall-clock *only* for the producer's pacing budget, never for
audible positioning or scheduling.

## Technical Notes / Dev Notes

### The fix (backlog-preserving re-anchor — pinned)

Re-anchor on a **mid-stream target change**, not only on the rising edge. Detect it in `publish()`
before overwriting `stretchTargetTempo`:

```kotlin
val wasEngaged = source.stretchProducerEngaged
val prevTarget = source.stretchTargetTempo
val targetChanged = nonIdentity && wasEngaged && prevTarget.isFinite() && prevTarget != tempo
source.stretchTargetTempo = if (nonIdentity) tempo else Float.NaN
source.stretchProducerEngaged = nonIdentity
if (nonIdentity && !wasEngaged) {
    // AC-2: rising edge — one-time pre-fill (unchanged).
    source.stretchProducerEngagedNanos = nanoTime()
    source.stretchProducerConsumedInput = 0L
} else if (targetChanged) {
    // AC-1: mid-stream change — preserve the current backlog against the new anchor.
    val elapsedOldSec = (nanoTime() - source.stretchProducerEngagedNanos) / 1_000_000_000.0
    val consumedAtNewAnchor = (source.stretchProducerConsumedInput - elapsedOldSec * SAMPLE_RATE * prevTarget)
        .coerceAtLeast(0.0)
    source.stretchProducerEngagedNanos = nanoTime()
    source.stretchProducerConsumedInput = consumedAtNewAnchor.toLong()
}
```

**Why `consumed_new = consumed_old − elapsedOld × SAMPLE_RATE × T_old`:** the producer's instant
backlog is `backlog = elapsedOld × SAMPLE_RATE × T_old + LOOKAHEAD − consumed_old`. We want the
backlog to be *unchanged* after the re-anchor against the new anchor (elapsed 0), i.e.
`LOOKAHEAD − consumed_new = backlog` → `consumed_new = consumed_old − elapsedOld × SAMPLE_RATE ×
T_old`. In the normal steady state (`backlog ≈ 0`) this gives `consumed_new ≈ LOOKAHEAD`, so the
producer resumes pacing at `T_new` from a zero backlog with **no** extra LOOKAHEAD burst. The
`.coerceAtLeast(0.0)` only bites when the producer was badly behind (`backlog > LOOKAHEAD`), where
a bounded catch-up burst is in fact the correct behavior. Do **not** simply set `consumed = 0` here
(that is the *rising-edge/pause* semantics and would re-inject a LOOKAHEAD burst on every publish —
during a slider drag, which fires `publish()` per frame, that would repeatedly over-consume and
starve the ring).

> Edge cases the dev must handle: `nanoTime()` is read once and reused for both the `elapsedOldSec`
> term and the new anchor (never call it twice — a mid-expression tick would fold its own delta into
> the budget); `prevTarget` may be `Float.NaN` on a deck that only just engaged (the
> `prevTarget.isFinite()` guard makes `targetChanged` false, falling through to the rising-edge
> branch); keep `Float.NaN` as the "no committed tempo" sentinel exactly as today.

### Injectable clock seam (AC-5)

The pacing budget is derived from `System.nanoTime()`, which in a unit test is ~microseconds — too
small to observe the bug. Introduce a defaulted constructor seam and use it at the three pacing
sites only:

```kotlin
class DesktopAudioEngine(
    private val soundTouchFactory: () -> SoundTouchPort? = { DesktopSoundTouchBridge() },
    private val nanoTime: () -> Long = System::nanoTime,   // NEW — pacing budget only
) : AudioEnginePort
```

- Use `nanoTime()` at `publish()` rising-edge (`:493`), `publish()` mid-stream re-anchor (new),
  `setDecodedSourcePaused` (`:585`), and `stretchProducerStep` (`:845`).
- **Do NOT** route the master frame clock (`mixDeckChunk`/`currentFrame`, `:1394`) through this
  seam — that clock is the render-side authority (AD-20) and must stay on real `System.nanoTime()`.
- Keep the parameter defaulted so production callers and existing tests are unaffected.

### Testing seams already present

- `stretchProducerPass()` / `stretchProducerStep()` — `internal`, drivable on the test thread
  (`DesktopAudioEngineTest.kt:487,525,534,658`).
- `yieldDecodeRingForTest(deck)` hands the decode-ring read cursor to the producer (`:817`).
- `decodeRingFramesForTest(deck)` returns `availableToRead` (`:810`) → **consumed = pushed −
  remaining** gives the observability AC-5 needs.
- `FakeSoundTouchPort(outputRatio, emitEnabled)` (`:422`) — `outputRatio` = output/input ratio
  (tempo 2.0 ⇒ 0.5, tempo 0.5 ⇒ 2.0); `appliedTempo` records the last `setTempo`.
- `engineWithFake(fake)` (`:453`) — extend it to accept the new `nanoTime` seam.

### Reference implementation shape for the test

Use a mutable `var fakeNow` and `nanoTime = { fakeNow }`. Engage at `fakeNow = 0`, advance
`fakeNow += 1_000_000_000` (1 s), push ~60 000 frames, `yieldDecodeRingForTest`, then run
`stretchProducerPass()` until it returns `false` (paced steady state) — record `decodeRingFramesForTest`.
Then `publish()` a **sub-unity** tempo at the same `fakeNow`; advance `fakeNow` by, say, 10 ms and
run one pass — assert the producer **consumed** (remaining dropped) rather than stalling. Mirror for
**super-unity**: assert the first post-change pass consumes ≈ `10ms × 48000 × T_new` (clamped to
`STRETCH_INPUT_CHUNK_FRAMES`), i.e. **not** a `LOOKAHEAD`-sized burst. Add a pristine
(pre-fix) sanity is unnecessary — the assertions above fail on the current code (sub-unity:
`allowed ≤ 0` → no consumption; super-unity: burst).

### Never touch

- `AF-16`/SoundTouch internals; `stretchProducerStep`'s formula or the `STRETCH_*` constants
  (`STRETCH_LOOKAHEAD_FRAMES = 4800`, `STRETCH_INPUT_CHUNK_FRAMES = 2400`, `STRETCH_SCRATCH_FRAMES
  = 1920`) — this is a *re-basing* fix, not a pacing-math change.
- The identity-bypass path (`IDENTITY_TEMPO_EPSILON`), the rising-edge pre-fill, and the pause
  re-base.
- `mixDeckChunk`, `audiblePositionFrames`, the underrun counter, the EQ/gain/jog stages.
- Any `sharedCore` file, any Android/C++ file.

### Module placement (AD-18)

Desktop-only, single file: `platformAudio/src/desktopMain/.../DesktopAudioEngine.kt` (+ its test).
No `sharedCore` change (no pure-core logic here), no architecture decision change.

## Tasks / Subtasks

- [x] Task 1 — Add the injectable nano-time seam (AC: #5, #7)
  - [x] Add `private val nanoTime: () -> Long = System::nanoTime` to the `DesktopAudioEngine`
        constructor (after `soundTouchFactory`, defaulted).
  - [x] Route the three pacing sites through `nanoTime()`: `publish()` rising edge,
        `publish()` mid-stream re-anchor (new), `setDecodedSourcePaused`, `stretchProducerStep`.
  - [x] Leave the master frame clock on `System.nanoTime()` (do not route it through the seam).
- [x] Task 2 — Implement the mid-stream re-anchor in `publish()` (AC: #1, #2, #3, #7)
  - [x] Capture `prevTarget` before overwriting `stretchTargetTempo`; compute `targetChanged`.
  - [x] Keep the rising-edge branch (`!wasEngaged`) as-is; add the `else if (targetChanged)`
        backlog-preserving branch with the pinned formula.
  - [x] Read `nanoTime()` once per branch and reuse it for the elapsed term and the new anchor.
- [x] Task 3 — Deterministic tests (AC: #5, #6)
  - [x] Extend `engineWithFake` (or add an overload) to inject the fake clock.
  - [x] Add the sub-unity no-stall test and the super-unity no-burst test, asserting via
        `decodeRingFramesForTest`.
  - [x] Confirm the existing producer/pacing/priming/underrun tests still pass unchanged.
- [x] Task 4 — Parity note + verify (AC: #4, #6)
  - [x] Add a brief comment (near the re-anchor or in test KDoc) stating Android has no analogous
        pacing clock — SoundTouch runs in-callback.
  - [x] Run `:platformAudio:desktopTest`, `:sharedCore:jvmTest`, `:composeApp:desktopTest`.
  - [x] Remove the resolved Deferred row from `ARCHITECTURE-SPINE.md` and note the closure in
        `.memlog.md` (this closes the filed gap).

## Dev Notes

- **Pre-existing story of this bug (do not re-derive):** the gap was diagnosed during Story 5.13's
  architecture review — `ARCHITECTURE-SPINE.md` Deferred table row "Producer pacing re-base on a
  mid-stream committed-tempo change"; `.memlog.md` `(gap)` entry (2026-10-17); and
  `reviews/review-adversarial-round3.md`. The decision then: *file and fix as its own story with its
  own test; do NOT couple to the jog rate-bend story.*
- **Why the pause path is the precedent, not a template:** the 2026-09-27 fix
  (`setDecodedSourcePaused`, `:573-589`) re-bases with `consumed = 0` because it wants a fresh
  one-time LOOKAHEAD pre-fill on a real playback resume. A mid-stream *tempo* change wants
  *continuity* of the running producer, so it re-bases with the backlog-preserving formula instead
  (AC-1). Three re-anchor sites, two different reset values — that distinction is the crux.
- **Why not fold a jog or the tempo into SoundTouch differently:** out of scope — see AD-25 (jog is
  a separate consumer-side rate-bend, deliberately not `tempos`). This story only fixes the
  `tempos`-driven producer's re-basing.
- **Observability without new accessors:** consumed input = pushed − `decodeRingFramesForTest`;
  the applied tempo = `FakeSoundTouchPort.appliedTempo`. Prefer these over adding test-only getters.
- **Git intelligence:** HEAD `d5bf22e` (Story 5.13) already wired the jog rate-bend through
  `publish()` and `stretchProducerStep`; the desktop producer now also calls `refillJogTape`
  (`:1017`) and `applyJogResample` (`:968`) alongside the stretch path — keep the jog stages
  untouched.
- **Red-green-refactor:** the two new tests should be **red** on the current code and **green** once
  Task 2 lands. Record that in the Dev Agent Record.

### Project Structure Notes

- Single module (`platformAudio`), `desktopMain` + `desktopTest`. No new files required (the clock
  seam is a constructor param; tests extend the existing file). No SQLDelight/schema, no UI, no
  `sharedCore`.

### References

- [Source: platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt:470-497]
  — `publish()` engagement edge + the missing mid-stream re-anchor.
- [Source: DesktopAudioEngine.kt:831-871] — `stretchProducerStep`, the owed formula.
- [Source: DesktopAudioEngine.kt:573-589] — pause re-base (2026-09-27), the precedent.
- [Source: DesktopAudioEngine.kt:34-54] — `STRETCH_*` constants.
- [Source: DesktopAudioEngine.kt:348] — constructor (`soundTouchFactory`), where the seam goes.
- [Source: platformAudio/src/desktopTest/.../DesktopAudioEngineTest.kt:422,453,487,515-537]
  — `FakeSoundTouchPort`, `engineWithFake`, producer/priming test patterns.
- [Source: platformAudio/src/androidMain/cpp/OboeEngine.cpp:448-467] — Android in-callback
  `stretchDeck` (no owed-budget) → parity rationale.
- [Source: _bmad-output/planning-artifacts/architecture/.../ARCHITECTURE-SPINE.md — Deferred row
  "Producer pacing re-base ..."] and [`.memlog.md` `(gap)` 2026-10-17] — the filed gap.
- [Source: _bmad-output/implementation-artifacts/5-13-jog-rate-bend-audible-nudge.md] — how the
  producer was touched most recently.

## Dev Agent Record

### Agent Model Used

big-pickle (opencode)

### Debug Log References

- **Red→green proof (AC-5):** both new tests were verified RED on the pre-fix code by temporarily
  disabling the branch (`} else if (false && targetChanged) {`) — `:platformAudio:desktopTest`
  failed with `AssertionError` at `DesktopAudioEngineTest.kt:544` (sub-unity no-stall) and `:572`
  (super-unity no-burst); the branch was then restored and both pass. `--rerun-tasks` used to defeat
  Gradle's build cache so the green run was genuine (not a cached result).
- **Exact-arithmetic fixtures:** the tests use exact-binary tempos (`1.5f`, `0.5f`, `2.0f`) and an
  exact `0.5 s` anchor so the pacing math is exact and the assertions are unambiguous (no float
  fuzz). Steady-state consumed at 0.5 s × 48000 × 1.5 + 4800 = 40800 frames, verified by
  `decodeRingFramesForTest` (60000 pushed − 19200 remaining).

### Completion Notes List

- Task 1–4 landed as designed. Single desktop file changed
  (`DesktopAudioEngine.kt`) plus its test; no `sharedCore`, no C++/Android change (AC-4).
- Added the defaulted `nanoTime: () -> Long = System::nanoTime` constructor seam (pacing budget
  only) and routed the three pacing sites (`publish()` rising edge, `publish()` new mid-stream
  re-anchor, `setDecodedSourcePaused`, `stretchProducerStep`) through it. The AD-20 master frame
  clock (`mixDeckChunk`/`currentFrame`) is deliberately left on real `System.nanoTime()` (AC-7).
- Task 2: `publish()` captures `prevTarget`, computes
  `targetChanged = nonIdentity && wasEngaged && prevTarget.isFinite() && prevTarget != tempo`, and
  re-anchors with the pinned backlog-preserving formula
  `consumed_new = (consumed_old − elapsedOldSec × SAMPLE_RATE × prevTarget).coerceAtLeast(0.0)`,
  reading `nanoTime()` once and reusing it for the elapsed term and the new anchor. Rising-edge and
  pause-release behavior are unchanged (AC-2/AC-3).
- Task 3: `engineWithFake` extended with an optional `nanoTime` param; two tests added
  (sub-unity no-stall, super-unity no-burst) asserting via `decodeRingFramesForTest`. 55
  `DesktopAudioEngineTest` tests green, 0 failures.
- Task 4: Android parity comment added in `publish()` (in-callback `OboeEngine::stretchDeck` has no
  owed-budget); resolved Deferred row removed from `ARCHITECTURE-SPINE.md`; `(gap)` closed in
  `.memlog.md`. Suites green: `:platformAudio:desktopTest`, `:sharedCore:jvmTest`,
  `:composeApp:desktopTest` (AC-6).

### File List

- `platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt` (modified)
- `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/DesktopAudioEngineTest.kt` (modified)
- `_bmad-output/planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md` (modified — resolved Deferred row removed)
- `_bmad-output/planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/.memlog.md` (modified — gap closure)

## Change Log

- 2026-10-18: Story 5.14 filed ready-for-dev from branch `feature/advanced-mixology` (baseline
  `d5bf22e`); closes the filed producer-pacing gap (spine Deferred row + memlog `(gap)`).
- 2026-10-18: Implemented Tasks 1–4. Added the injectable `nanoTime` pacing seam and the
  mid-stream backlog-preserving re-anchor in `publish()`; two deterministic tests (red pre-fix,
  green post-fix); Android parity noted; spine/memlog gap closed. All suites green; story moved to
  `review`.
- 2026-11-09: closed review → done by owner decision — the 2026-10-28 batch-review patch
  (producer-side pending-rebase for the mid-stream re-anchor race) is dismissed as no longer an
  issue; the control-thread re-anchor is accepted as-is. The pause-release defer stands.

### Review Findings (2026-10-28)

- [x] [Review][Patch] Mid-stream re-anchor races the producer thread: `publish()` (control thread) rewrites `stretchProducerConsumedInput`/`stretchProducerEngagedNanos` while `stretchProducerStep` does a non-atomic `consumedInput += got` after `tryRead`; a step in flight during a tempo change overwrites the rebased value (new anchor + old large consumed) and re-creates the exact stall-into-silence this story fixes (also: producer may pair the new target with the old anchor for one chunk). Hand the re-base to the producer thread (pending-rebase flag/sequence applied at the top of the step) and fix the now-false "Producer-thread-owned" KDoc [platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt:536] RESOLVED 2026-11-09 (owner): dismissed as no longer an issue — accepted as-is, no producer-side re-base change.
- [x] [Review][Defer] Pause-release re-base in `setDecodedSourcePaused` has the same cross-thread write vs. producer `+=` race [platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt:631] — deferred, pre-existing (2026-09-27), resolve with the same producer-side re-base mechanism
