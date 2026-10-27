---
key: 5-15
title: "Android stretch path: real-time feed pacing, clean prime and a callback deadline the DSP can meet"
epic: 5
status: review
baseline_commit: 636b4c6b494030b4173029ee5821b192da9df46a
---

# Story 5.15: Android stretch path: real-time feed pacing, clean prime and a callback deadline the DSP can meet

As a user,
I want a deck playing under a committed non-unity tempo to run at the locked tempo, without a
click at the start and without crackling partway through,
So that the Fold7 hands-free set actually beat-matches instead of playing the source tempo slightly
fast with a broken attack and periodic dropouts.

## Context

The Fold7 reported three defects on the same path — Android's in-callback SoundTouch stretch
(`OboeEngine::stretchDeck` / `onAudioReady`). They were fixed together because each one masked or
amplified the next, and each was measured separately before being fixed:

1. **Wrong tempo (the functional bug).** A deck locked to 176 BPM played back at the *source* tempo.
   Measured on the Fold7 from the captured PCM: **169.97 BPM** under a **176 BPM** lock, i.e.
   +772 ms of drift per 16 bars. Critically, this showed up on a control run with **zero
   underruns** — the pacing was wrong while the engine believed everything was healthy.
2. **Crackle (sink xRuns).** Audible crackle with a **bit-clean** captured PCM — so it could not be
   content, it had to be the sink missing its deadline. Split counters proved it: `stubUnderruns = 0`
   (the engine never starved) while `streamXRuns = 217`.
3. **Click on the first beep only.** After the pacing fix the set was clean except the very first
   attack; the ~10 callbacks spent filling the ~100 ms FIFO each emitted a *partial* buffer followed
   by silence, chopping the attack.

### Root causes

**Feed pacing (defect 1).** `stretchDeck` received into the *same* one-callback buffer it fed from,
and fed at most one callback's worth of input. At committed tempo `T` the processor turns `1`
output frame per `T` input frames, so emitting `N` output frames needs `ceil(N * T)` input frames —
strictly more than one callback's worth whenever `T > 1`. The receive therefore came up legitimately
short at every `T > 1`, and `onAudioReady` silence-filled the difference. The content was stretched
correctly; playback was simply paced at the source tempo.

**Callback cost (defect 2).** Two contributors, in this order:
- The old feed repaid the entire ~100 ms lookahead in the callback that first noticed the shortfall:
  TDStretch costs ~1.3 µs per input frame, so that callback took **9.7 ms** against a **4 ms**
  deadline (AAudio opened with `framesPerBurst=96`, `192`-frame buffer).
- Even after pacing the feed every callback, TDStretch's overlap/seek work arrives in **bulk
  passes** measured at **6.5–8.6 ms, perfectly periodic every 32 callbacks** (3072 output frames
  ≈ 64 ms), at an identical steady state (`fed=99/100`, `produced=96`). That is the processor's own
  cost — this engine's per-callback work is **0.254 ms mean** — and no feed pacing can fit 6.5 ms
  into a 4 ms deadline.

**Prime (defect 3).** A fresh engagement has to fill `kStretchLookaheadFrames` (~100 ms) before it
can deliver full buffers. Spreading that across callbacks while emitting the partial results
produces exactly one chopped attack at the head of the track.

**Scope — Android only.** This is the in-callback path, which has no pacing clock to re-base (see
Story 5.14's parity note). The desktop engine runs SoundTouch on a dedicated producer thread feeding
a post-stretch ring and needs none of these changes. Moving Android to that architecture is the
long-term structural fix and stays **deferred** (below).

## Acceptance Criteria

### AC-1 — A committed non-unity tempo plays at the locked tempo, in real time

**Given** a deck whose committed (non-identity) tempo is `T`, fed from its decode-ahead ring,
**When** the render callback pulls audio,
**Then** the deck's `audiblePositionFrames` advances at **real-time pace** — the same rate as an
identity deck measured over the same window (previously it advanced at `1/T` of real time) —
**And** the audible content advances through the source at `T`× real time, so the audible BPM equals
the locked BPM.

### AC-2 — The feed is frame-space paced, with no wall clock

**Given** committed tempo `T` and `producedFrames` already emitted,
**When** the engaged path decides how much input to take,
**Then** it takes `owed = ceil(producedFrames * T) + kStretchLookaheadFrames - fedFrames` input
frames, capped at `steadyNeed + burst` per callback,
**And** the ledger is driftless and self-correcting (it repays exactly one ~100 ms lookahead on
engagement, then feeds exactly at the output rate — never draining the decode-ahead faster than
real time, never letting the FIFO grow unbounded),
**And** no wall clock is consulted anywhere on this path (AD-20), and `resetDeckStretcher` clears
the ledger.

### AC-3 — A feeding callback cannot exceed its deadline

**Given** a callback that must both feed and receive,
**When** it runs at steady state,
**Then** it takes at most `steadyNeed + kStretchFeedBurstFrames` (512) extra input frames, so its
render cost stays well inside a low-latency callback period,
**And** at exactly `1.0` tempo the stretcher stays bypassed (the identity path remains bit-exact) —
the prime is hidden by AC-5 instead of by engaging the processor.

### AC-4 — The output buffer is a fixed period the DSP can meet

**Given** AAudio's negotiated `framesPerBurst` and buffer capacity,
**When** the stream starts,
**Then** the engine requests a **fixed 768-frame (16 ms)** output buffer
(`kOutputBufferFrames`), clamped to at least two bursts and at most the stream's capacity (AD-15's
fixed-buffer strategy),
**And** the measured callback budget is the resulting period and **zero** callbacks run over it
across a full-length run,
**And** both sink-level counters stay at zero: `stubUnderruns = 0` and `streamXRuns = 0`.

### AC-5 — A fresh deck's prime is inaudible; an already-sounding deck never drops out

**Given** a deck being engaged into the stretcher,
**When** it has never produced an audible frame since its stretcher was reset (`mAudibleFramesConsumed
== 0`),
**Then** its output stays **muted** until the processor can deliver a complete buffer, so the first
audible sample is a clean onset (measured: the first beep's length, peak, RMS and attack match the
desktop reference exactly),
**And** its audible position still advances by what was produced, so the muted span is a ~10 ms trim
of the track's own head and **not** a beat-grid shift,
**And** a deck that is **already sounding** (a live tempo change from unity, or a re-engage
mid-set) is **never** muted — it repays the lookahead in one bounded burst instead, because a 16 ms
dropout mid-mix is worse than the prime.

### AC-6 — Starvation reporting is honest

**Given** the stretched path consumes from the decode-ahead ring,
**When** the ring runs short,
**Then** `ringDryOut` is only set when the ring actually ran short **and** the callback produced less
than a full buffer (previously any short receive flagged it — ~400 spurious flags per run),
**And** the two halves of the sink's underrun signal are separately observable:
`stubUnderrunCount()` (engine starvation, visible in a PCM capture) and `streamXRunCount()`
(the sink missed its deadline, audible while the capture stays clean).

### AC-7 — No regression

**Given** the existing Android, desktop and core suites,
**When** this story lands,
**Then** `OboeAudioEngineInstrumentedTest` passes on the Fold7, and `:sharedCore:jvmTest`,
`:platformAudio:desktopTest`, `:composeApp:desktopTest` stay green (JDK 17),
**And** the instrumented tempo test asserts **real-time pacing**, not the pre-fix "roughly half at
tempo 2.0" behavior (that assertion encoded the bug and was rewritten),
**And** no `sharedCore`, no desktop-engine and no UI change is included.

## Technical Notes / Dev Notes

### The fix, part 1 — per-deck staging buffer + frame-space ledger (`stretchRead`)

New private `stretchRead(deckIndex, output, maxFrames, rawFramesOut, ringDryOut, primingOut)`, called
from the engaged path, both jog paths, and the jog drain. It owns the whole feed/receive cycle:

```
owed = ceil(producedFrames * T) + kStretchLookaheadFrames - fedFrames      // no wall clock
feed each pass:  want = min(owed, stagingFrames, feedCap - fed)
receive into output, accumulate produced
```

- `kStretchLookaheadFrames = 4800` (~100 ms at 48 kHz) — deliberately the desktop parity value
  (`STRETCH_LOOKAHEAD_FRAMES`), and inside AD-16's ~100 ms budget.
- `kStretchStagingFrames = 4096 * 2` frames, sized once in the constructor — one pass can always
  satisfy a full callback's owed input up to tempo 2.0 (the widest committed tempo this engine has
  been driven at). A pass that could not would leave a permanent per-callback input deficit that
  slowly drains the FIFO into periodic starvation.
- `produced`/`fed` only ever grow → the ledger is driftless. `resetDeckStretcher` zeroes both plus
  the prime flags.
- `stretchDeck` became `(deckIndex, const float *input, framesIn, float *output, maxFrames)` — input
  and output must **not** alias now that a pass feeds more than one callback's worth.

### The fix, part 2 — paced feed with a bounded burst, and a mute-or-repay prime policy

`feedCap = steadyNeed + extraSlice`, where `extraSlice` is:

| State | `extraSlice` |
|---|---|
| steady state | `kStretchFeedBurstFrames` (512) |
| priming, deck **muted** (fresh load) | `kStretchPrimeBurstFrames` (1024) |
| priming, deck **audible** (re-engage / tempo change) | `kStretchLookaheadFrames` (4800) |

The distinction is decided **once per engagement** (`mStretchPrimeDecided`), from
`mAudibleFramesConsumed == 0` at the first stretched read. A muted prime may spread its ~1.4 ms of
extra DSP cost across callbacks because nobody can hear it; an audible deck must not be muted, so it
repays in one bounded burst and is steady on the next callback. `mStretchPrimed` latches on the first
callback that has **both** the lookahead in place and a complete buffer out.

The caller then stays silent while `priming && mStretchMuteUntilPrimed`, **but keeps
`tapeAdvance` = the produced frame count**, so `audiblePositionFrames` (and therefore every
beat-grid/scheduling read) stays truthful.

### The fix, part 3 — fixed 16 ms output buffer

`start()` requests `setBufferSizeInFrames(kOutputBufferFrames = 768)`, clamped to
`[max(768, 2 * framesPerBurst), bufferCapacity]`, and logs the negotiated result. Verified on the
Fold7:

```
Output buffer request: target 768 frames (16.00 ms) of capacity 3072, burst 96 -> actual 768 frames
```

This is AD-15's fixed-buffer strategy, and it is what makes the periodic 6.5–8.6 ms TDStretch bulk
pass fit. Cost: ~12 ms of extra output latency, negligible inside AD-16's ~100 ms SoundTouch budget.

### Diagnostics added (kept — they are how this was attributed)

All RT-safe: relaxed atomics, a `vDSO` clock read per callback at the **end** of `onAudioReady`,
no allocation, no locks, and never consulted for musical timing (AD-20 untouched).

- `recordCallbackDuration(startNanos, fedFrames, producedFrames)` → `CallbackStats{count,
  budgetNanos, overBudget, maxNanos, totalNanos}`.
- `kDiagSpikeSlots = 16` ring of the last over-budget callbacks: `{index, durationNanos, fedFrames,
  producedFrames}` — this is what proved the spike's **shape** (periodic, 32 callbacks apart, at
  identical steady-state feed) and separated "our DSP cost" from "the OS descheduled the thread".
- `mDiagFedCallbacks` / `mDiagOverBudgetFed` / `mDiagOverBudgetNoFeed`.
- JNI + Kotlin: `callbackStats()`, `diagSpikes()`, `stubUnderrunCount()`, `streamXRunCount()`.

### Measured before / after (Fold7, `RFCY71NTX8Y`, diagnostic control)

| Metric | Before | After |
|---|---|---|
| Audible BPM under a 176 BPM lock | 169.97 | **175.953** |
| Onset spacing (frames) | — | 16272–16416 (target 16364) |
| Callback budget | 4.0 ms | **16.0 ms** |
| Over-budget callbacks | 352 | **0** |
| Callback max | 8.599 ms | 8.336 ms |
| Callback mean | 0.268 ms | 0.254 ms |
| `stubUnderruns` | 0 | **0** |
| `streamXRuns` | 217 | **0** |
| `underruns` | 217 | **0** |
| Captured PCM | bit-clean (crackle was sink-only) | bit-clean |

Content invariants on the fixed run: stereo channels **identical**, peak **0.6997**, max inter-sample
step **0.2679** (exactly the desktop reference), 0 clipped samples, 0 flat plateaus, no gaps — the
15858-frame silent spans are the harness's intentional inter-beep silences. First beep
(`len=512 peak=0.6997 rms=0.3389 attack=0.0976`) is **identical** to the desktop capture, i.e. the
attack is no longer chopped.

### Deferred (filed here, not done)

- **Move Android's stretcher off the render callback** (producer thread + post-stretch ring, the
  desktop architecture). That removes the periodic 6.5–8.6 ms bulk pass from the real-time thread
  entirely and would let the output buffer return to a low-latency period. The 16 ms buffer is the
  correct fix *for the current architecture*, not the final one.
- Device-adaptive buffer sizing (already DEFERRED in the spine as device-adaptive latency tuning).

## Tasks / Subtasks

- [x] Task 1 — Real-time feed pacing (AC: #1, #2, #3)
  - [x] Add `stretchRead` with the per-deck staging buffer and the `owed` ledger
        (`kStretchLookaheadFrames = 4800`), no wall clock.
  - [x] Route the engaged path and both jog paths through it; make `stretchDeck` take a `const
        input` and a separate `output` (no aliasing).
  - [x] Reset the ledger and prime flags in `resetDeckStretcher`.
- [x] Task 2 — Bounded feed burst (AC: #3)
  - [x] Cap the per-callback feed at `steadyNeed + kStretchFeedBurstFrames` (512) instead of repaying
        the whole lookahead in one callback.
  - [x] Keep the exact-`1.0` bypass so the identity path stays bit-exact.
- [x] Task 3 — Prime policy (AC: #5)
  - [x] Decide mute-vs-repay once per engagement from `mAudibleFramesConsumed == 0`.
  - [x] Mute a fresh load until primed (`kStretchPrimeBurstFrames = 1024`), while still advancing
        `tapeAdvance` by produced frames.
  - [x] Never mute an already-sounding deck; let it repay the lookahead in one bounded burst.
- [x] Task 4 — Fixed output buffer (AC: #4)
  - [x] Request `setBufferSizeInFrames(768)` in `start()`, clamped to `[2 * burst, capacity]`, and
        log the negotiated result.
- [x] Task 5 — Diagnostics + honest starvation (AC: #6)
  - [x] `recordCallbackDuration` + `CallbackStats` + the 16-slot spike ring + fed/over-budget
        counters.
  - [x] JNI/Kotlin accessors; split `stubUnderrunCount()` from `streamXRunCount()`.
  - [x] Tighten `ringDryOut` to `ringShort && produced < maxFrames`.
- [x] Task 6 — Tests + evidence (AC: #7)
  - [x] Rewrite the instrumented tempo test as
        `aCommittedNonIdentityTempoAdvancesThatDeckAtRealTimePaceLikeTheIdentityDeck` (tempo 1.5,
        stretch advance within ±10% of identity, no starvation recorded).
  - [x] Run the full `OboeAudioEngineInstrumentedTest` on the Fold7 (10 tests OK).
  - [x] Run `:sharedCore:jvmTest`, `:platformAudio:desktopTest`, `:composeApp:desktopTest` under the
        provisioned JDK 17.
  - [x] Capture the before/after control runs and analyse the PCM (BPM, onsets, stereo, peak,
        max step, first-beep shape).
  - [x] Confirm by ear: "clean at the start", then "clean all the way this time" after the buffer
        fix.

## Dev Notes

- **Why the ledger is in frames, not seconds:** AD-20 forbids wall-clock musical timing. The desktop
  producer paces from `System.nanoTime()` because it runs off the render thread and must not outrun
  the decoder; on the render thread the callback *is* the clock, so `producedFrames * T` is the
  exact frame-space twin of the same budget — driftless, and no clock read.
- **Why not simply feed `ceil(maxFrames / (1/T))`-ish per callback:** the needed input depends on
  what has actually been *received*, not just what was requested — a pass can produce fewer frames
  than asked (FIFO latency). The ledger prices against `produced`, so a short receive is repaid by
  the next pass instead of accumulating.
- **Why `produced < maxFrames` in `ringDryOut`:** a short receive is normal FIFO latency (AD-16).
  Only when the callback also failed to fill its output is there real starvation. The old predicate
  flagged every short receive (~400 spurious flags per run), which is why the "zero underruns"
  control could not be trusted on its own.
- **Why muting a fresh deck is not a cheat:** the muted span is produced audio that is *consumed*
  but not emitted — `tapeAdvance` still advances — so the deck starts ~10 ms into the track's own
  head. That is a trim, not a grid shift, and it is why beat-grid scheduling stays correct.
- **Red→green:** the device is the only place this reproduces (a 4 ms AAudio deadline and TDStretch's
  real bulk-pass timing); there is no meaningful desktop unit test for the crackle. The instrumented
  tempo test is the deterministic regression guard for the pacing half, and it was rewritten
  precisely because the old assertion ("markedly slower, roughly half at tempo 2.0") encoded the bug.
- **User verdict is primary evidence:** each of the three fixes was accepted or rejected by ear on
  the Fold7 — the pre-buffer build was reported as "clean at the start, but started crackling mid
  way through, then went clean at the end again" *after* the pacing fix, which is what directed the
  work to the deadline rather than to the feed.

### Project Structure Notes

- `platformAudio` only: `androidMain/cpp` (engine + JNI), `androidMain/kotlin` (accessors),
  `androidInstrumentedTest`, `diagnosticTest`. No `sharedCore`, no desktop engine, no UI, no schema.

### References

- [Source: platformAudio/src/androidMain/cpp/OboeEngine.cpp] — `stretchRead` (feed ledger + prime
  policy), `stretchDeck`, `resetDeckStretcher`, `start()` (buffer request),
  `recordCallbackDuration`, `onAudioReady` (mute branch, diag counters).
- [Source: platformAudio/src/androidMain/cpp/OboeEngine.h] — `kStretchLookaheadFrames`,
  `kStretchStagingFrames`, `kStretchFeedBurstFrames`, `kStretchPrimeBurstFrames`,
  `kOutputBufferFrames` (in the .cpp), `CallbackStats`, `kDiagSpikeSlots`.
- [Source: platformAudio/src/androidMain/cpp/OboeEngineJni.cpp] — `nativeGetStubUnderrunCount`,
  `nativeGetStreamXRunCount`, `nativeGetCallbackStats`, `nativeGetDiagSpikes`.
- [Source: platformAudio/src/androidMain/kotlin/com/ocbpautomixer/audio/OboeAudioEngine.kt] —
  `stubUnderrunCount()`, `streamXRunCount()`, `callbackStats()`, `diagSpikes()`.
- [Source: platformAudio/src/diagnosticTest/kotlin/com/ocbpautomixer/audio/diagnostics/StretchControl.kt]
  — the control that produced every number above (`control.json` + `spikes.json`).
- [Source: platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/OboeAudioEngineInstrumentedTest.kt]
  — rewritten real-time pacing test.
- [Source: _bmad-output/implementation-artifacts/5-14-desktop-stretch-producer-midstream-tempo-rebase.md]
  — the desktop parity note this story relies on (no pacing clock on the in-callback path).
- [Source: ARCHITECTURE-SPINE.md AD-13 / AD-14 / AD-15 / AD-16 / AD-20] — underrun policy, RT rules,
  48 kHz anchor + fixed buffer, SoundTouch latency budget, frame clock ownership.
- [Source: _bmad-output/test-artifacts/auto-mix-timing-diagnostic-2026-10-25/] — harness + executed
  Fold7/desktop findings this story closes against.

## Dev Agent Record

### Agent Model Used

big-pickle (opencode)

### Debug Log References

- Pre-fix control (4 ms budget): `callbackOverBudget 352`, `streamXRuns 217`, `callbackMaxMs 8.599`,
  spike slots every 32 callbacks at 6.55–6.71 ms with `fed=99/100, produced=96`.
- Post-pacing / pre-buffer: crackle reproduced by ear with `stubUnderruns 0`, confirming a sink-only
  failure.
- Post-buffer control: `callbackBudgetMs 16.0`, `callbackOverBudget 0`, `callbackMaxMs 8.336`,
  `callbackMeanMs 0.254`, `stubUnderruns 0`, `streamXRuns 0`, `underruns 0`, `spikeCount 0`.
- Buffer negotiation log: `target 768 frames (16.00 ms) of capacity 3072, burst 96 -> actual 768
  frames`.
- PCM analysis: 175.953 BPM (median onset spacing 16368), stereo identical (`max|l-r| = 0`), peak
  0.6997, max step 0.2679, no clipping, no gaps.
- First-beep comparison vs desktop reference: identical `len/peak/rms/attack` on beep 0.

### Completion Notes List

- All three defects fixed and device-verified; the story is at `review` pending code review, not
  `done`.
- The functional fix (AC-1/AC-2/AC-3) is a *pacing* fix, not a DSP change: SoundTouch's applied
  tempo was always correct — the pacing/silence-fill was wrong.
- The crackle fix (AC-4) is an architectural accommodation, not a cure: the 6.5–8.6 ms bulk pass is
  still there, now inside a 16 ms budget. Moving the stretcher to a producer thread is filed as
  deferred work.
- The prime fix (AC-5) deliberately splits behavior by whether the deck has ever sounded; the
  "never mute an audible deck" rule is the important half (a mid-mix dropout is worse than a click).
- Diagnostics (AC-6) are retained in production code by design — they are allocation-free relaxed
  atomics on the RT thread and were the only way to attribute the crackle to the sink.

### File List

- `platformAudio/src/androidMain/cpp/OboeEngine.cpp` (modified)
- `platformAudio/src/androidMain/cpp/OboeEngine.h` (modified)
- `platformAudio/src/androidMain/cpp/OboeEngineJni.cpp` (modified)
- `platformAudio/src/androidMain/kotlin/com/ocbpautomixer/audio/OboeAudioEngine.kt` (modified)
- `platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/OboeAudioEngineInstrumentedTest.kt` (modified)
- `platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/AutoMixTimingDiagnosticTest.kt` (modified)
- `platformAudio/src/diagnosticTest/kotlin/com/ocbpautomixer/audio/diagnostics/StretchControl.kt` (modified)

## Change Log

- 2026-10-27: Filed and implemented from branch `feature/advanced-mixology` (baseline `636b4c6`).
  Fixed the Fold7 non-unity-tempo pacing bug (audible 169.97 BPM under a 176 BPM lock, measured on a
  zero-underrun control) with a frame-space feed ledger in `stretchRead`; fixed the resulting
  callback spikes with a bounded feed burst; fixed the first-beep chop with a mute-until-primed prime
  for a deck that has never sounded; fixed the mid-set crackle by requesting a fixed 16 ms output
  buffer so TDStretch's periodic 6.5–8.6 ms bulk pass fits. Added RT-safe callback/spike/starvation
  diagnostics and rewrote the instrumented tempo test to assert real-time pacing. Fold7
  instrumented suite OK (10 tests); desktop suites green; PCM verified at 175.953 BPM with a clean
  onset. Story moved to `review`.
