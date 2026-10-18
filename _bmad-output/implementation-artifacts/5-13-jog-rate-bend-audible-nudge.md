---
key: 5-13
title: "Jog nudge is audible — consumer-side per-deck rate-bend"
epic: 5
status: done
baseline_commit: e57f7f4e3b2d43ee045e2cc2aa8cac5e48ae2275
---

# Story 5.13: Jog nudge is audible — consumer-side per-deck rate-bend

As a user,
I want the deck's ± jog buttons to make an audible, smooth phase correction on the playing track,
So that nudging a deck into phase with the other deck works the way a real jog wheel does — without ever fighting the tempo/BPM-lock automation.

## Context

The jog controls are fully wired on the **control** side and dead on the **audio** side:

- `JogNudgeButton` / `Jog` (UI) call `onJogNudge(delta)` (`DeckColumn.kt:1367,1372,1442-1443`,
  `JOG_TAP_DELTA = 0.01f`, tap = one immediate nudge, tap-and-hold repeats every
  `JOG_HOLD_REPEAT_INTERVAL_MS = 120ms`).
- `MixerController.onJogNudge(deckId, delta)` (`MixerController.kt:1669`) dispatches
  `Command.DeckJogNudged` and restarts `ControlId.PHASE`'s 3 s resume timer
  (→ `Command.PhaseAutomationResumed`).
- `MixerReducer` writes `DeckState.jogPhaseOffset` (wraps `[0f, 1f)`, `MixerReducer.kt:317-324`) and
  clears the `PHASE` automation flag.

**Nothing in either audio engine ever reads `jogPhaseOffset`, `PHASE`, or the nudge** — the buttons
are silent. This story makes the nudge audible.

The audible mechanism is **frozen by AD-25** (`ARCHITECTURE-SPINE.md`, AD-25 "Jog audible effect =
consumer-side per-deck rate-bend", added 2026-10-17 on branch `feature/advanced-mixology`):
a per-deck **consumer-side fractional resampler** at the deck's output/read stage, driven by a
**frame-indexed bend schedule** the control thread commits on the render snapshot. This is
deliberately **not** SoundTouch tempo (AD-16): a mid-stream tempo change re-prices the desktop
producer's pacing and a pitch-preserving ~100 ms smear is the wrong feel for a jog.

Rationale for consumer-side resampling over the alternatives is recorded in the AD-25 decision
trail (`.memlog.md`, branch `feature/advanced-mixology`) and the round-3 review
(`reviews/review-adversarial-round3.md`). Do not re-litigate the mechanism — implement AD-25.

## Acceptance Criteria

### AC-1 — A jog nudge is audible as a smooth rate-bend (both targets)

**Given** a deck playing a decoded track,
**When** the jog ± button is pressed once,
**Then** the deck's playback rate bends away from unity and back to unity over a bounded window,
producing a **net position shift of ≈±1/8 beat** in the direction of the button (right/`+` = forward,
left/`−` = backward), and the playback BPM after the bend is unchanged (rate returns to `1f`
exactly at the window's end).

### AC-2 — Phase-only, never tempo (AD-4)

**Given** any jog nudge,
**When** it is applied,
**Then** `DeckState.tempo` is never written, `ControlId.TEMPO` is never touched, and an active
BPM-lock / tempo automation is not aborted — the bend is realized entirely in the render path,
independent of `RenderSnapshot.tempos`. (This is already true of the control path; this AC pins that
the new audio path does not change it.)

### AC-3 — Control thread owns the bend, engines evaluate only (AD-2/AD-14/AD-20)

**Given** the new committed-bend channel,
**When** the control thread commits a bend,
**Then** it is published as a frame-indexed entry on `RenderSnapshot` (start frame + bend profile +
signed net target), the render callback/thread only **evaluates** it (never originates or mutates a
bend), it is keyed in **master-audible frame space** (`AudioEnginePort.audiblePositionFrames`, never
`Deck.positionFrames`, never `currentFrame`), and it is never wall-clock. The bend window is
processed with **fixed scratch and a per-deck fractional-phase carry** — no allocation, no platform
calls, no locks on the audio thread.

### AC-4 — The audible counter stays in one space (no coordinate fracture)

**Given** a bend in flight,
**When** the render path advances the deck's audible position,
**Then** `audiblePositionFrames` advances as the **post-stretch tape position** — i.e. it advances at
the instantaneous resample rate (`∫rate·dt`), not at the raw output-frame count — so the bar/beat
schedule the control thread derives from it stays locked to the music across and after a bend. The
fractional resampler carries a per-deck phase so the count remains exact (no accumulated drift) and
**position is continuous across a bend start and across a re-anchor** (only the rate bends).

### AC-5 — No reference ⇒ no-op, never a crash or a guess

**Given** a deck with a now-playing track but **neither** a beat grid **nor** a BPM in `DeckState`,
**When** a jog nudge is dispatched,
**Then** the state command still runs (UI/`jogPhaseOffset` unchanged) but **no bend is committed**
(there is no beat reference to derive 1/8 of), and no exception is thrown. When a BPM is present
without a grid, the beat interval is derived via the single `BeatGrid.fromBpm` lane at 48 kHz.

### AC-6 — Bounded accumulated shift (survival / no runaway)

**Given** repeated nudges (tap-and-hold),
**When** the control thread accumulates the committed net shift for a deck within one
`ControlId.PHASE` engagement window,
**Then** the accumulated net shift is clamped so the deck is **never more than ±1 beat** net-shifted
before `Command.PhaseAutomationResumed` resets the ledger to zero; additional nudges beyond the cap
are clamped, not queued, and never produce an unbounded rate offset.

### AC-7 — Pause revokes, end-of-window expires

**Given** a committed jog bend,
**When** the deck is paused/stopped, or the bend's window has fully elapsed,
**Then** the entry is **revoked** from the snapshot (absent = identity, the same revoke-not-empty
rule as `schedule`/`tempos`/`envelopes`), so a paused deck can never carry a stale bend that resumes
on unpause; and a bend whose window has closed evaluates as identity even before it is reclaimed.
(Pause deliberately **does** revoke — unlike `publishScheduleIfDue`, which deliberately does nothing
on pause because its targets are absolute positions; a jog bend is a *relative rate* offset.)

### AC-8 — Preserved contracts

**Given** the change,
**Then** the frozen AD-5 session schema still round-trips (`jogPhaseOffset` is untouched and still
serializes), the `DeckJogNudged`/`PhaseAutomationResumed` reducer behavior is unchanged, and the
existing reducer tests pass.

### AC-9 — Tests

**Given** the updated suites,
**When** `:sharedCore:jvmTest`, `:platformAudio:desktopTest`, and `:composeApp:desktopTest` run,
**Then** all pass, including new coverage: `JogBendMath` net-shift/rate-law/expiry (pure), the
controller commit/clamp/revoke/ledger-reset path, and a desktop-engine test proving a committed bend
(a) shifts the deck's audible position by the requested net amount, (b) returns the rate to unity at
the window's end (BPM unchanged), and (c) leaves the position continuous across a mid-window
re-anchor.
**And** `:sharedCore:compileDebugKotlinAndroid` + `:platformAudio:assembleDebug` +
`:composeApp:assembleDebug` compile (native CMake rebuilds both ABIs).

## Technical Notes / Dev Notes

### The committed-bend contract (AD-25)

New value type — `sharedCore/src/commonMain/.../core/audio/JogBend.kt`:

```kotlin
data class JogBend(
    val startFrame: Long,       // master-audible frame space (audiblePositionFrames), at commit
    val durationFrames: Long,   // bend window length (> 0)
    val netShiftFrames: Long,   // signed; == ±(effectiveBeatIntervalFrames / 8)
)
```

Canonical math (the **only** place the bend law exists — single-lane discipline, same as
`BarPhaseMath`/`Biquad`/`EqCurve`) — `object JogBendMath` in the **same file**:

- `isActive(bend, frame) = frame >= bend.startFrame && frame < bend.startFrame + bend.durationFrames`
- `rateAt(bend, frame)`: half-sine bump. With `s = (frame − startFrame)/durationFrames ∈ [0,1]` and
  `A = netShiftFrames · π / (2 · durationFrames)`, `rate = 1 + A·sin(π·s)`. The integral of
  `(rate − 1)` over `[0, durationFrames]` equals `netShiftFrames` **exactly** and `rate → 1` at
  `s = 1`. Fail-closed to `1f` when `durationFrames <= 0`, `netShiftFrames == 0`, or any
  non-finite intermediate.
- `netShiftForBeat(tempo, bpm, grid)`: the magnitude — `effectiveBeatIntervalFrames(grid, tempo)/8`
  when a grid exists, else `BeatGrid.fromBpm(bpm, 48_000).intervalFrames/8`; `0` when neither is
  usable (AC-5 no-op).

Add to `RenderSnapshot` (`AudioEnginePort.kt`):
`val jogBends: Map<DeckId, JogBend> = emptyMap()` — absent = identity, same convention as every
other per-deck map. Never mutated after publish.

### Module placement (AD-18)

Canonical math lives in `sharedCore` `commonMain`. The desktop engine applies it directly; the
Android callback carries a **synced per-sample port** of the same kernel (exactly the `Biquad.kt` ↔
`OboeEngine.cpp::applyBiquad` precedent — keep both in sync). The committed bend crosses the JNI
boundary **as data** (start/duration/netShift per deck), never as behavior.

### Render-chain position (pinned — round-3 adversarial recommendation)

**Immediately after the read/stretch stage, before EQ** — all rate stages adjacent
(`reviews/review-adversarial-round3.md`). Concretely:

- **Desktop** (`DesktopAudioEngine.kt`): the resampler consumes the frames `routeThroughStretcher`
  just produced and emits a new frame count, before `applyEqBand`. It must therefore use its own
  fixed `jogScratch` + per-deck input history (`lastL/lastR`) + fractional phase, and hand the
  resulting count to the EQ/envelope loop. No allocation, no locks.
- **Android** (`OboeEngine.cpp`): a new `applyJogResample(deck, target, framesIn, maxFrames)`
  stage between `stretchDeck` (`:435`) and `applyBiquad` (`:402`), same RT-safe scratch/history
  discipline. Extend `OboeEngine.h` / `OboeEngineJni.cpp` / `OboeAudioEngine.kt` with the
  per-deck bend setter (data only).

### Coordinate-advance rule (pinned — resolves the round-3 HIGH finding)

`audiblePositionFrames` is the **post-stretch tape position**: each chunk it advances by the
resampler's **fractional input consumption** (≈ `outputFrames · rate`), not by the raw output
count. This keeps the bar/beat schedule (derived from the same counter) locked to the music across
and after a bend (AC-4). The fraction carry is per-deck and fixed-size (`Float`/`Double`), so the
count is exact. On a bend start or a mid-window re-anchor the **position is continuous** — only the
rate bends; the profile starts at `rate = 1` (`sin(0) = 0`), so a re-anchor never introduces a
position step.

### Controller behavior (control thread)

Mirror the existing single-publish-mechanism discipline (`MixerController.kt:389-499`):

- New `publishJogBend(deckId, bend: JogBend?)` under `publishLock`, copy-merging into
  `lastPublishedSnapshot.jogBends` (null = remove), exactly like `publishEnvelopeChange`.
- `onJogNudge(deckId, delta)` keeps its current dispatch + 3 s `PHASE` resume timer, and **adds**
  the bend commit: derive direction from `sign(delta)`, magnitude from
  `JogBendMath.netShiftForBeat(...)`, anchor `startFrame = audioEnginePort.audiblePositionFrames(deckId)`,
  clamp against the per-deck accumulation ledger (±1 beat), and publish. Keep `jogPhaseOffset`/
  `DeckJogNudged` semantics untouched (AC-2/AC-8) — the UI's `delta` magnitude is **not** the audible
  magnitude.
- Ledger: `ConcurrentHashMap<DeckId, Long>` reset to 0 on `PhaseAutomationResumed` (the resume
  timer) and on load/stop; clamp `|ledger + sign·net|` to `±oneBeatFrames`.
- Revoke the bend on pause/stop (the existing pause path) and after the window elapses (the resume
  timer covers this); a stale entry is harmless anyway because `isActive` is false past the window.
- Adding a field to `RenderSnapshot` does not change the AD-5 session schema (the snapshot is
  render-side only, AD-12/AD-5 untouched).

### Window / magnitude defaults (provisional — the story's tunables)

`durationFrames = effectiveBeatIntervalFrames(grid, tempo)` (one beat; ≈345 ms at 174 BPM) and
`netShiftFrames = ±intervalFrames/8`. Peak rate deviation ≈ `π/2 · 1/8` ≈ 20 %. Tap-and-hold
re-anchors a fresh bend per repeat (120 ms), each starting at unity → a sustained gentle bend.
These two constants are the intended "feel" knobs; if an on-device pass wants a snappier or gentler
jog, tune them here (and the Android port) without touching the law.

### Never touch

Picker/commit logic, `tempos`/`envelopes`/`schedule` semantics, crossfader, skip, transport,
session restore/serialization, the reducer's `DeckJogNudged`/`PhaseAutomationResumed` behavior, and
the AD-4 resume-timer machinery.

## Tasks / Subtasks

- [x] **Task 1 — sharedCore math + snapshot (AC-1,AC-3,AC-4,AC-5)** — `JogBend.kt`
      (`JogBend` + `JogBendMath` with `isActive`/`rateAt`/`netShiftForBeat`); add
      `RenderSnapshot.jogBends`.
- [x] **Task 2 — controller commit path (AC-2,AC-3,AC-5,AC-6,AC-7)** — `publishJogBend`;
      extend `onJogNudge`; the per-deck ledger + clamp + reset-on-resume/load/stop; revoke on
      pause/stop.
- [x] **Task 3 — desktop engine (AC-1,AC-3,AC-4)** — fractional resampler stage after
      `routeThroughStretcher`, before `applyEqBand`; per-deck history + phase; advance
      `audiblePositionFrames` by fractional input consumption.
- [x] **Task 4 — Android engine + JNI (AC-1,AC-3,AC-4)** — `applyJogResample` in `OboeEngine.cpp`
      between `stretchDeck` and `applyBiquad`; per-deck bend setters through `OboeEngine.h`
      /`OboeEngineJni.cpp`/`OboeAudioEngine.kt`; advance the audible counter on the fractional
      consumption.
- [x] **Task 5 — tests (AC-9)** — `JogBendMathTest` (pure: net-shift integral, rate endpoints,
      expiry, fail-closed/no-reference); controller tests (commit/clamp/revoke/ledger-reset);
      `DesktopAudioEngineTest` (net shift realized, rate returns to unity/BPM unchanged, continuity
      across re-anchor).
- [x] **Task 6 — verify (AC-9)** — `:sharedCore:jvmTest`, `:platformAudio:desktopTest`,
      `:composeApp:desktopTest`, `:sharedCore:compileDebugKotlinAndroid`,
      `:platformAudio:assembleDebug`, `:composeApp:assembleDebug` all green under the
      Gradle-provisioned Temurin 17.

## Dev Agent Record

### Agent Model Used

big-pickle (opencode)

### Debug Log References

- **Rate-key correction (Task 3/4):** the rate law is keyed on the deck's OUTPUT frames elapsed
  since the bend's onset (`s = jogOutPos / durationFrames`), NOT the tape/audible position. The
  tape-keyed form realizes only ~0.108·beat against a requested 0.125·beat (a ~13% systematic
  shortfall) and would fail AC-1/AC-9. Output-keying makes ∫(rate−1)d(output) = netShift exactly.
  Basis: `.memlog.md` line 65 ("integrated against the deck's audible output frames, not
  wall-clock, so a tap nets ~1/8 beat regardless of chunk size").
- **Re-anchor staging-preservation fix (Task 5 test → Task 3 fix):** the desktop `engageJog`
  unconditionally reset the staging tape (`jogTapeLen=0`/`jogReadPos=0`/`jogStartAbsFrame`), so a
  mid-window re-anchor (republished bend with different values) discarded the unconsumed pre-fetched
  tail (~247 frames, ~5 ms) and re-primed from the decode ring's cursor — an audible gap plus a
  permanent audible-position divergence. `DesktopAudioEngineTest`'s
  "a re-anchored bend restarts the rate at unity with no content gap" caught it (`last=9.0
  next=256.0`). Fixed by making `engageJog` reset only `jogOutPos`/`jogBendApplied` when already
  engaged, preserving the tape — which is what Android's `applyJogResample` already did (it resets
  only `mJogOutPos` on re-anchor), so the two engines are now structurally identical again.

### Completion Notes List

- Task 1–4 landed as designed; desktop (`:platformAudio:compileKotlinDesktop`) and Android
  (`:platformAudio:assembleDebug`, CMake for arm64-v8a + x86_64) both compile clean.
- Task 5 wrote 14 pure math tests (`JogBendMathTest`), 8 controller tests (net-shift commit,
  backward sign, ±1-beat clamp, pause revoke, PHASE-resume ledger reset + revoke, AC-5 no-reference
  and empty-deck no-ops), and 3 desktop engine tests (net shift realized, unity after expiry,
  re-anchor continuity). The re-anchor test is the one that exposed and now guards the
  staging-preservation bug.
- Task 6 verification: `:sharedCore:jvmTest`, `:platformAudio:desktopTest` (51 tests),
  `:composeApp:desktopTest` all green; `:platformAudio:assembleDebug` green.
- Dev Notes deviations recorded in the story body: (a) staging-buffer resampler vs. the story's
  literal "history" mechanism, (b) output-frame rate keying, (c) envelope/EQ loops stay
  OUTPUT-index-keyed (deviation from the story's literal "hand count to EQ/envelope").

### File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/JogBend.kt` (new)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/AudioEnginePort.kt` (modified)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (modified)
- `platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt` (modified)
- `platformAudio/src/androidMain/cpp/OboeEngine.h` (modified)
- `platformAudio/src/androidMain/cpp/OboeEngine.cpp` (modified)
- `platformAudio/src/androidMain/cpp/OboeEngineJni.cpp` (modified)
- `platformAudio/src/androidMain/kotlin/com/ocbpautomixer/audio/OboeAudioEngine.kt` (modified)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/audio/JogBendMathTest.kt` (new)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (modified)
- `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/DesktopAudioEngineTest.kt` (modified)

## Change Log

- 2026-10-17: Story 5.13 filed ready-for-dev from branch `feature/advanced-mixology` (baseline
  `e57f7f4`); implements AD-25 (frozen) — consumer-side per-deck rate-bend for the jog ± buttons.
- 2026-10-17: Implemented Tasks 1–6. Corrected the rate law to key on OUTPUT frames (not tape
  position); fixed the desktop `engageJog` mid-window re-anchor to preserve the staging tape
  (matching Android). All suites green; story moved to `review`.

## Review Findings

_Code review (full mode) 2026-10-17 — three adversarial layers (Blind Hunter, Edge Case Hunter,
Acceptance Auditor) over the uncommitted diff vs `e57f7f4`. 23 raw findings → 0 decision-needed
(1 resolved: re-anchor remainder → carry, Option 2), 8 patch, 0 defer, 15 dismissed as noise. All 9 ACs independently verified SATISFIED by the
Acceptance Auditor. Layer severities below are the reviewer workflow's own after reading the code
at each call site; call-site context is cited per finding._

_Resolution 2026-10-18 — all 8 PATCH findings applied and verified (user elected "apply every
patch"). Suites re-run green: `:sharedCore:jvmTest`, `:platformAudio:desktopTest`,
`:composeApp:desktopTest`, `:platformAudio:assembleDebug` (CMake arm64-v8a + x86_64),
`:platformAudio:compileDebugAndroidTestKotlin`. F6 (carry) carries a new `unrealizedRemainder`
helper + controller folding + updated clamp/PHASE-resume/carry tests (the two clamp tests now
advance the fake audible position so a prior window fully elapses between nudges). F3 gains two
desktop parity tests (short-refill-block priming vs genuine starvation) and F8 adds an
instrumented engage→play→revoke test on the real Oboe/JNI path. F2/F4 are guarded identically in
the desktop twin; the F2 desktop guard is unreachable in production (CHUNK_FRAMES 480 > tape 260)._

- [x] [Review][Patch] **Re-anchor must carry the prior bend's unrealized remainder (DECISION 2026-10-17: Option 2 — carry)** — On a repeat jog within an un-elapsed window, `commitJogBend` re-anchors a fresh bend at the deck's *current* audible position and debits the ledger by the full ±`netShiftForBeat`, but the previous bend's remaining (un-realized) window is dropped; a rapid tap-and-hold under-delivers (~27% of each replaced step realized, so a hold fades out) and the ±1-beat cap never corresponds to a real ±1 beat of audible shift. **Resolved to carry the remainder**: fold the prior bend's unrealized frames into the re-anchored bend's `netShift` so every repeat contributes its full step and holding nudges linearly/predictably (accepted trade-off: momentary peak rate on sustained holds rises to ~1.7× a single step, ~33% vs ~20%). [MixerController.kt:569-575] — **APPLIED 2026-10-18**: `JogBendMath.unrealizedRemainder` added; `commitJogBend` publishes `carry + step` while debiting the ledger by `step` only; tests updated + carry test added.
- [x] [Review][Patch] **Android `produceJogTape` double-applies the output offset** — `segment = out + outOffsetFrames*kChannels` is passed to `tryRead(segment, outOffsetFrames, maxFrames)`, which itself writes at `out[outOffsetFrames*channels+c]` → effective write index `2*outOffsetFrames`. Reached on every refill (`refillJogTape` passes `mJogTapeLen`, usually 0/1 → 1-frame misalignment) and every drain (`produceJogTape(deck, target, head, …)` with `head` up to ~260 → writes into `target[4*head …]`, past the `framesThisCallback` output buffer). Stale/garbage frames + memory corruption on Android. Desktop is correct (passes base `target` + offset). Fix: pass the base pointer with the offset (mirror desktop). [OboeEngine.cpp:509-510,628] — **APPLIED 2026-10-18**: `tryRead(out, outOffsetFrames, maxFrames)` (base pointer); `segment` kept for the in-place stretch.
- [x] [Review][Patch] **Android drain drops un-drained tape when `carried > frames`** — `drainAndDisengageJog` sets `head = min(carried, frames)`, copies `head`, then zeroes `mJogTapeLen` — any `carried - frames` remainder is discarded. `carried ≤ 260`; desktop's `CHUNK_FRAMES=480` guarantees a one-callback flush, but Android Oboe bursts can be < 260 (e.g. 192/240) → up to ~1.4k frames (~5 ms) dropped on revoke. Fix: stay engaged and finish draining over subsequent callbacks instead of zeroing. [OboeEngine.cpp:613-630] — **APPLIED 2026-10-18**: `carried > frames` emits a full callback and stays engaged; mirrored in the desktop twin (unreachable there).
- [x] [Review][Patch] **Jog-path underrun predicate inflates the underrun counter** — `produceJogTape` sets `mJogRingDry[deck] = read < maxFrames` (non-stretch) / `read == 0` (stretch); `deckPartialRead = mJogRingDry` then feeds `anyPartialRead → mStubUnderrunCount.fetch_add`. A short *refill block* during normal priming is not a starvation, so this over-counts — the exact counter Story 2.1 requires to be zero over a sustained run. Fix: mark dry only when the callback itself (not the refill block) comes up short. [OboeEngine.cpp:514,518,736,873-886] — **APPLIED 2026-10-18**: `produceJogTape` sets `read == 0` (both modes); `applyJogResample` clears on a full callback; drain tail uses the plain-path raw-read predicate; desktop twin gains `jogRingDry`/`lastReadStarved` + two parity tests.
- [x] [Review][Patch] **Android re-anchor payload can tear** — `setDeckJogBend` stores `mJogStartFrame`/`Duration`/`NetShift` relaxed then does `mJogActive.store(1, release)`. On a mid-window re-anchor `mJogActive` is *already* 1, so that release store gives no ordering to a reader that already observed 1; the render thread can read a new `mJogStartFrame` with an old `mJogNetShiftFrames`. Low impact (one mis-keyed frame, self-corrects next publish) but a real race. Fix: add a release/acquire version counter around the payload triple. [OboeEngine.cpp:487-490,570-584] — **APPLIED 2026-10-18**: `mJogSeq` seqlock (odd-before/even-after) + bounded-retry read (fail-closed to the last-good applied triple).
- [x] [Review][Patch] **`jogBendLedger` mutated outside `publishLock`** — `commitJogBend` reads/updates the ledger (read-modify-write, `:569-573`) and `revokeJogBend` removes from it (`:537`) with no shared lock; `publishJogBend` only locks for the snapshot swap. `commitJogBend` runs on the UI/command thread and `revokeJogBend` also runs from the PHASE-resume coroutine (`Dispatchers.Default`) → a lost update can leave a phantom ledger entry (subsequent nudges no-op until the next resume). Fix: guard the ledger map with `publishLock` (or a dedicated lock). [MixerController.kt:537,569-573] — **APPLIED 2026-10-18**: ledger RMW + publish share one `publishLock` section (`publishJogBendLocked`); the reset-path ledger remove is guarded too.
- [x] [Review][Patch] **BPM-fallback beat interval ignores committed tempo** — `beatIntervalFrames` returns `effectiveBeatIntervalFrames(grid, tempo)` (÷ tempo, audible space) for the grid lane but `BeatGrid.fromBpm(bpm, sr).intervalFrames` (source space, no ÷ tempo) for the fallback. Since `durationFrames`/`netShiftFrames` are consumed in OUTPUT-frame space (`jogOutPos`), the fallback is mis-scaled by the tempo factor whenever `grid == null && bpm != null && tempo ≠ 1` (a common auto-locked case). The `rateAt` KDoc's "already the deck's nominal beat" rationale conflicts with the audible-space requirement; the grid lane is authoritative. Fix: `round(fromBpm.intervalFrames / tempo)` to match the grid lane (and update the KDoc). [JogBend.kt:105-112] — **APPLIED 2026-10-18**: fallback routes through `effectiveBeatIntervalFrames`; KDoc rewritten; test asserts the tempo-scaled fallback.
- [x] [Review][Patch] **No Android-native test exercises the jog C++ path** — Task 5 covers the shared math, controller, and desktop engine; the C++ `applyJogResample`/`refillJogTape`/`drainAndDisengageJog`/`produceJogTape` path has no test. This is the gap through which the double-offset and drain-drop findings slipped. Fix: add a JNI-level or instrumented test for `produceJogTape` offset semantics + drain parity (may leverage the Story 2.17 instrumented harness). [OboeEngine.cpp] — **APPLIED 2026-10-18**: `publishingAndRevokingAJogBendDrivesTheNativeJogPathWithoutStallingOrUnderrunning` added to the Story 2.17 instrumented harness (compiles; runs on-device).

- [ ] [Review][Patch] **Re-anchor must carry the prior bend's unrealized remainder (DECISION 2026-10-17: Option 2 — carry)** — On a repeat jog within an un-elapsed window, `commitJogBend` re-anchors a fresh bend at the deck's *current* audible position and debits the ledger by the full ±`netShiftForBeat`, but the previous bend's remaining (un-realized) window is dropped; a rapid tap-and-hold under-delivers (~27% of each replaced step realized, so a hold fades out) and the ±1-beat cap never corresponds to a real ±1 beat of audible shift. **Resolved to carry the remainder**: fold the prior bend's unrealized frames into the re-anchored bend's `netShift` so every repeat contributes its full step and holding nudges linearly/predictably (accepted trade-off: momentary peak rate on sustained holds rises to ~1.7× a single step, ~33% vs ~20%). [MixerController.kt:569-575]
- [ ] [Review][Patch] **Android `produceJogTape` double-applies the output offset** — `segment = out + outOffsetFrames*kChannels` is passed to `tryRead(segment, outOffsetFrames, maxFrames)`, which itself writes at `out[outOffsetFrames*channels+c]` → effective write index `2*outOffsetFrames`. Reached on every refill (`refillJogTape` passes `mJogTapeLen`, usually 0/1 → 1-frame misalignment) and every drain (`produceJogTape(deck, target, head, …)` with `head` up to ~260 → writes into `target[4*head …]`, past the `framesThisCallback` output buffer). Stale/garbage frames + memory corruption on Android. Desktop is correct (passes base `target` + offset). Fix: pass the base pointer with the offset (mirror desktop). [OboeEngine.cpp:509-510,628]
- [ ] [Review][Patch] **Android drain drops un-drained tape when `carried > frames`** — `drainAndDisengageJog` sets `head = min(carried, frames)`, copies `head`, then zeroes `mJogTapeLen` — any `carried - frames` remainder is discarded. `carried ≤ 260`; desktop's `CHUNK_FRAMES=480` guarantees a one-callback flush, but Android Oboe bursts can be < 260 (e.g. 192/240) → up to ~1.4k frames (~5 ms) dropped on revoke. Fix: stay engaged and finish draining over subsequent callbacks instead of zeroing. [OboeEngine.cpp:613-630]
- [ ] [Review][Patch] **Jog-path underrun predicate inflates the underrun counter** — `produceJogTape` sets `mJogRingDry[deck] = read < maxFrames` (non-stretch) / `read == 0` (stretch); `deckPartialRead = mJogRingDry` then feeds `anyPartialRead → mStubUnderrunCount.fetch_add`. A short *refill block* during normal priming is not a starvation, so this over-counts — the exact counter Story 2.1 requires to be zero over a sustained run. Fix: mark dry only when the callback itself (not the refill block) comes up short. [OboeEngine.cpp:514,518,736,873-886]
- [ ] [Review][Patch] **Android re-anchor payload can tear** — `setDeckJogBend` stores `mJogStartFrame`/`Duration`/`NetShift` relaxed then does `mJogActive.store(1, release)`. On a mid-window re-anchor `mJogActive` is *already* 1, so that release store gives no ordering to a reader that already observed 1; the render thread can read a new `mJogStartFrame` with an old `mJogNetShiftFrames`. Low impact (one mis-keyed frame, self-corrects next publish) but a real race. Fix: add a release/acquire version counter around the payload triple. [OboeEngine.cpp:487-490,570-584]
- [ ] [Review][Patch] **`jogBendLedger` mutated outside `publishLock`** — `commitJogBend` reads/updates the ledger (read-modify-write, `:569-573`) and `revokeJogBend` removes from it (`:537`) with no shared lock; `publishJogBend` only locks for the snapshot swap. `commitJogBend` runs on the UI/command thread and `revokeJogBend` also runs from the PHASE-resume coroutine (`Dispatchers.Default`) → a lost update can leave a phantom ledger entry (subsequent nudges no-op until the next resume). Fix: guard the ledger map with `publishLock` (or a dedicated lock). [MixerController.kt:537,569-573]
- [ ] [Review][Patch] **BPM-fallback beat interval ignores committed tempo** — `beatIntervalFrames` returns `effectiveBeatIntervalFrames(grid, tempo)` (÷ tempo, audible space) for the grid lane but `BeatGrid.fromBpm(bpm, sr).intervalFrames` (source space, no ÷ tempo) for the fallback. Since `durationFrames`/`netShiftFrames` are consumed in OUTPUT-frame space (`jogOutPos`), the fallback is mis-scaled by the tempo factor whenever `grid == null && bpm != null && tempo ≠ 1` (a common auto-locked case). The `rateAt` KDoc's "already the deck's nominal beat" rationale conflicts with the audible-space requirement; the grid lane is authoritative. Fix: `round(fromBpm.intervalFrames / tempo)` to match the grid lane (and update the KDoc). [JogBend.kt:105-112]
- [ ] [Review][Patch] **No Android-native test exercises the jog C++ path** — Task 5 covers the shared math, controller, and desktop engine; the C++ `applyJogResample`/`refillJogTape`/`drainAndDisengageJog`/`produceJogTape` path has no test. This is the gap through which the double-offset and drain-drop findings slipped. Fix: add a JNI-level or instrumented test for `produceJogTape` offset semantics + drain parity (may leverage the Story 2.17 instrumented harness). [OboeEngine.cpp]

_Dismissed as noise/false-positive (verbatim from triage):_ Blind — unbounded `netShiftFrames` on the `JogBend` type (unreachable; the sole producer clamps to ±beat and `|netShift|=beat/8`, and `rateAt` fail-closes non-finite to 1f); Auditor — stale `mJogApplied*` after Android drain (harmless: `engageJog` resets `mJogOutPos` and the following `applyJogResample` re-compares) and the output-frame rate-keying advisory (blessed). Edge — `Long` overflow in `startFrame+durationFrames` (unreachable); `bpm<=0` into `fromBpm` (already fail-closed to `intervalFrames=0`); desktop interp `idx+1` past tape (guarded at `DesktopAudioEngine.kt:966`); refill `free<=0` stall (refill only runs at `idx+1≥len` ⇒ `free≈capacity`); `carried>0 && start≥len` arraycopy OOB (guarded by `head=0`); Android `int64` `start+outPos` overflow (unreachable); `consumed>mJogTapeLen` memmove OOB (read pos stays `<len` by the refill guard); `produceJogTape==0` vs resampler's ≥2 need (handled by the starvation `break`); drain `tapeAdvance` after reset (drain uses `outFrames`); controller `beatInterval==Long.MAX` overflow (unreachable); JNI `deckIndex` clamp (present); empty-tape drain (`head=0` path).
