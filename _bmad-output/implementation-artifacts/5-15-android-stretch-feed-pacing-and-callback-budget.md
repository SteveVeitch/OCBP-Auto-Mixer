---
key: 5-15
title: "Android stretch path: real-time feed pacing, clean prime and a callback deadline the DSP can meet"
epic: 5
status: done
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
- Repaying the entire ~100 ms lookahead on a short receive concentrated the input work in one
  callback. The selected pre-buffer control recorded **8.599 ms** maximum, **352 of 13,102**
  callbacks over its **4 ms** buffer budget, and **217 xRuns** (AAudio opened with
  `framesPerBurst=96`, `192`-frame buffer). These are the before figures used throughout this record.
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

**Given** committed tempo `T` and the ledger's `producedFrames` coordinate,
**When** the engaged path decides how much input to take,
**Then** it takes `owed = ceil(producedFrames * T) + lookahead - fedFrames` input
frames, capped at `steadyNeed + burst` per `stretchRead` call (the multi-read jog callback cap is
deferred as 5.15-W1),
**And** `lookahead` is the larger of the nominal 4800-frame reserve and SoundTouch's reported initial
input requirement at that tempo,
**And** this ledger applies at a constant `T`; on a tempo change its produced coordinate re-anchors
to `round((fedFrames - bufferedInput - bufferedOutput * T_new) / T_new)`, without changing the
audible-position counter (the virtual ledger coordinate may be negative; audible progress is not),
**And** after priming it feeds at `T` times the output-frame rate without re-pricing historical
output as new input debt,
**And** no wall clock is consulted anywhere on this path (AD-20), and `resetDeckStretcher` clears
the ledger.

### AC-3 — Feed work is bounded

**Given** a callback that must both feed and receive,
**When** it runs at steady state,
**Then** each `stretchRead` takes at most `steadyNeed + kStretchFeedBurstFrames` (512 extra) input
frames; SoundTouch's bulk-pass cost is separately accommodated by AC-4's fixed buffer,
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

This is the verified Fold7/AAudio configuration. On API 23–26's OpenSL ES fallback, buffer sizing
can return `ErrorUnimplemented`; the engine logs the failure and reports the actual buffer budget
(or explicitly unknown). A capacity/negotiation shortfall is also logged. Those backends have no
device evidence for a 16 ms period or zero xRuns here.

### AC-5 — A fresh deck's prime is inaudible; an already-sounding deck never drops out

**Given** a deck being engaged into the stretcher,
**When** it has never emitted a frame since track load (`mStretchEverSounded == false`),
**Then** its output stays **muted** until the processor can deliver a complete buffer,
**And** its audible position still advances by what was produced: the mute discards a variable
amount of the track's head (the Android/desktop difference is deferred as 5.15-W2),
**And** a deck that is **already sounding** (a live tempo change from unity, or a re-engage
mid-set) is **never deliberately prime-muted** — it may repay the lookahead in one bounded burst.
The ever-sounded flag survives seeks; output at unity revokes any earlier muted-prime decision.

**Evidence limit (review P18):** the recorded first beep matches the desktop reference in length,
peak, RMS and attack, and the owner heard a clean start and full run. The fixture's first beep
begins at source frame 11,123 (~232 ms), after priming, so this is evidence for the combined fix;
it does **not independently demonstrate the mute's effect** or prove uninterrupted re-engagement.
Neither the old ~10 ms head-trim claim nor the review's ~45–50 ms estimate was measured. The
768-frame sink buffer is not the callback size, so neither duration follows from that buffer size.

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
lookahead = max(kStretchLookaheadFrames, SoundTouch initial input requirement)
on tempo change: producedFrames = round((fedFrames - bufferedInput - bufferedOutput * T) / T)
owed = ceil(producedFrames * T) + lookahead - fedFrames                  // no wall clock
feed each pass:  want = min(owed, stagingFrames, feedCap - fed)
receive into output, accumulate produced
```

- `kStretchLookaheadFrames = 4800` (~100 ms at 48 kHz) is the nominal floor, matching desktop's
  `STRETCH_LOOKAHEAD_FRAMES`. SoundTouch's tempo-dependent input requirement may raise it; at 0.75
  the time-stretcher alone requires 4848 frames, so a hard 4800-frame cap can deadlock feed/receive.
- `kStretchStagingFrames = 4096 * 2` frames, sized once in the constructor. A 4096-frame read at
  the core's ~1.1112 maximum plus the 1024-frame fresh-prime slice needs at most 5576 frames;
  the test's 1.5 ratio needs 7168. Larger native ratios/live primes reuse staging over bounded
  passes. The defensive native range is 0.25–4.0; non-finite values revoke to identity.
- `fed` grows; `produced` grows between tempo changes and is re-anchored at each applied change.
  `resetDeckStretcher` zeroes both, the tempo anchor and the prime flags. One validated tempo
  snapshot supplies the whole read's ledger and all SoundTouch feed/drain passes.
- `stretchDeck` became `(deckIndex, const float *input, framesIn, float *output, maxFrames)` — input
  and output must **not** alias now that a pass feeds more than one callback's worth.

### The fix, part 2 — paced feed with a bounded burst, and a mute-or-repay prime policy

`feedCap = steadyNeed + extraSlice`, where `extraSlice` is:

| State | `extraSlice` |
|---|---|
| steady state | `kStretchFeedBurstFrames` (512) |
| priming, deck **muted** (fresh load) | `kStretchPrimeBurstFrames` (1024) |
| priming, deck **audible** (re-engage / tempo change) | current `lookahead` (at least 4800) |

The initial distinction is decided **once per stretcher reset** (`mStretchPrimeDecided`) from
`mStretchEverSounded`, independently of the seek-adjusted position. Any actual output, including
at unity before a later re-engagement, revokes the mute decision. A fresh deck spreads its prime
over reads; a sounding deck gets the larger bounded slice. `mStretchPrimed` latches on the first
read that has **both** the lookahead in place and a complete buffer out.

The caller then stays silent while `priming && mStretchMuteUntilPrimed`, **but keeps
`tapeAdvance` = the produced frame count**. This advances the tape coordinate through discarded
prime audio; it is the explicit parity limitation recorded as 5.15-W2.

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
| Over-budget callbacks (configuration-specific threshold) | 352 / 13,102 against **4 ms** | **0** against **16 ms** |
| Callback max | 8.599 ms | 8.336 ms |
| Callback mean | 0.268 ms | 0.254 ms |
| `stubUnderruns` | 0 | **0** |
| `streamXRuns` | 217 | **0** |
| `underruns` | 217 | **0** |
| Captured PCM | bit-clean (crackle was sink-only) | bit-clean |

The over-budget counts use different thresholds because this change raises the sink-buffer budget;
they do not demonstrate that the DSP became faster. The similar maximum durations show the bulk
pass remains. These are the original pre-review measurements; review verification is recorded below.

Content invariants on the fixed run: stereo channels **identical**, peak **0.6997**, max inter-sample
step **0.2679** (exactly the desktop reference), 0 clipped samples, 0 flat plateaus, no gaps — the
15858-frame silent spans are the harness's intentional inter-beep silences. First beep
(`len=512 peak=0.6997 rms=0.3389 attack=0.0976`) is **identical** to the desktop capture. This
confirms a clean attack on that combined-fix run, subject to AC-5's mute-isolation limit.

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
  - [x] Reset the ledger, tempo anchor and prime flags in `resetDeckStretcher`.
- [x] Task 2 — Bounded feed burst (AC: #3)
  - [x] Cap each stretched read at `steadyNeed + kStretchFeedBurstFrames` (512 extra) instead of
        repaying the whole lookahead at once; multi-read jog callback cap is deferred as 5.15-W1.
  - [x] Keep the exact-`1.0` bypass so the identity path stays bit-exact.
- [x] Task 3 — Prime policy (AC: #5)
  - [x] Decide initial mute-vs-repay per reset from `mStretchEverSounded`; revoke the mute decision
        when output first sounds, including at unity before a later re-engagement.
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
        `aCommittedNonIdentityTempoAdvancesThatDeckAtRealTimePaceLikeTheIdentityDeck` (real-time
        output, non-unity input consumption and mid-stream 1.5 → 0.75 → 1.5 changes; review
        verification recorded in Dev Agent Record).
  - [x] Run the full `OboeAudioEngineInstrumentedTest` on the Fold7 (10 tests OK).
  - [x] Run `:sharedCore:jvmTest`, `:platformAudio:desktopTest`, `:composeApp:desktopTest` under the
        provisioned JDK 17.
  - [x] Capture the before/after control runs and analyse the PCM (BPM, onsets, stereo, peak,
        max step, first-beep shape).
  - [x] Confirm by ear: "clean at the start", then "clean all the way this time" after the buffer
        fix.

### Review Findings

Three parallel layers (Blind Hunter, Edge Case Hunter, Acceptance Auditor) over
`636b4c6..b91e78d` (`platformAudio` only). Triage: 0 `decision-needed`, 18 `patch`, 6 `defer`,
5 dismissed as noise.

- [x] [Review][Patch] **Ledger never re-anchors on a mid-stream tempo change** — `earned` prices the whole accumulated `mStretchProducedFrames + produced` against the *current* tempo, so a change `T0→T1` after `P` produced frames retroactively re-prices history by `P×(T1−T0)`. Tempo up balloons the FIFO (latency drift, plus a `FIFOSampleBuffer::ensureCapacity` `new[]` on the RT thread); tempo down makes `owed ≤ 0` forever → permanent silence with `ringDry` false, so nothing is counted. `setDeckTempo` only stores tempo; the counters are zeroed solely in `resetDeckStretcher`. Fix: at the applied-tempo change re-anchor in frame space (`mStretchProducedFrames = llround((fed − lookahead) / Tempo)`), the twin of desktop's `consumed_new = consumed_old − elapsedOld*SR*prevTarget`, and reset the tracker in `resetDeckStretcher`; add a device regression test that a tempo change while engaged keeps the deck advancing. [platformAudio/src/androidMain/cpp/OboeEngine.cpp:587-591, :393-400]
- [x] [Review][Patch] **Tempo sanity is only `> 0`** — `+inf` (and any absurd finite value) passes the engage gate and reaches `ceil(produced * tempo)` → undefined int64 conversion, a negative `feedCap`, and `inf` into `SoundTouch::setTempo`. Gate on `std::isfinite(tempo)` with the committed tempo range. [platformAudio/src/androidMain/cpp/OboeEngine.cpp:397]
- [x] [Review][Patch] **`mStretchActive`/`mDeckTempo` are two atomics whose disagreement is unhandled** — the write order (tempo 0 first, then active) lets a reader observe `active=1` with `tempo=0`, so `stretchRead` returns 0 for a full 16 ms callback of unaccounted silence instead of falling back to an identity `tryRead`, and `stretchDeck` can call `setTempo(0)`, which `SoundTouch.cpp:168` divides by. Read the tempo once per read and fail safe to identity when it is `<= 0`. [platformAudio/src/androidMain/cpp/OboeEngine.cpp:393-400, :515-519, :994]
- [x] [Review][Patch] **Diagnostic counters are reset after `requestStart()`** — callbacks dispatched during start/prime increment the counters and are then wiped, and anything that overran before the budget store compares against `budget == 0` and is skipped, so the most expensive callbacks are exactly the ones excluded from the "0 over budget" figure. Reset the counters and store `mDiagCallbackBudgetNanos` before `requestStart()`. [platformAudio/src/androidMain/cpp/OboeEngine.cpp:236-261]
- [x] [Review][Patch] **`mDiagSpikes` is a plain `int64_t` array written on the audio thread** — a data race with tearable 64-bit stores on 32-bit ABIs (formally UB), read from the control thread through the unbounded `diagSpikeValue(slot, field)`; every neighbouring counter in the same function is atomic, which makes this look accidental. Use per-slot atomics (or a seqlock), bounds-check the accessor, and move the diagnostic members out of the public section. [platformAudio/src/androidMain/cpp/OboeEngine.h:112-125]
- [x] [Review][Patch] **The spike ring is never cleared on restart** — only `mDiagSpikeCount` is zeroed, so a fresh run reports the previous run's spike rows as current and corrupts the control comparison. Clear `mDiagSpikes` and emit slots only while `slot < spikeCount`. [platformAudio/src/androidMain/cpp/OboeEngine.cpp:246]
- [x] [Review][Patch] **`mDiagSpikeCount` can wrap negative** — `count % kDiagSpikeSlots` then yields a negative slot index and the RT thread writes out of bounds. Compute the slot via `uint32_t` modulo. [platformAudio/src/androidMain/cpp/OboeEngine.cpp:1249-1251]
- [x] [Review][Patch] **`setBufferSizeInFrames` result is never acted on** — Oboe returns `ErrorUnimplemented` on the OpenSL ES backend (API 23–26, the AD-24 fallback), so those devices silently keep their default period while still running the 16 ms-tuned burst constants and the 4800-frame priming burst, i.e. the headroom is missing where RT margins are worst. Branch on the negotiated result, log the shortfall, and document the API-23–26 behaviour. [platformAudio/src/androidMain/cpp/OboeEngine.cpp:223-234]
- [x] [Review][Patch] **The rewritten tempo test cannot tell a working stretcher from a dead one** — asserting only that the stretched deck advances within 0.90–1.10× of the identity deck passes for a bypassed/unlinked SoundTouch (position advances ~1 frame per frame either way); the deleted assertion was the only evidence that a committed tempo changed anything. Assert the proving observable instead: at tempo 1.5 the deck must drain its decode ring ~1.5× faster (fed/produced ratio). [platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/OboeAudioEngineInstrumentedTest.kt:199-243]
- [x] [Review][Patch] **The tempo test's window is over-subscribed** — warm-up plus the 1.2 s measurement can exceed the ~1.9 s of output that 2.9 s of pushed audio sustains, so a slow device drains deck 2 mid-window and fails spuriously. Push more silence and assert the ring is still fed at the measure point. [platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/OboeAudioEngineInstrumentedTest.kt:207-232]
- [x] [Review][Patch] **The tempo test folds AAudio xRuns into the starvation assertion** — `underrunCount()` includes OS-descheduling xRuns, so environment jitter fails the same way the stretcher bug would. Assert on `stubUnderrunCount()` against a baseline (xRuns are a separate signal). [platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/OboeAudioEngineInstrumentedTest.kt:239-242]
- [x] [Review][Patch] **The mute-vs-repay decision is latched once per *reset*, not once per engagement** — `mStretchPrimeDecided` snapshots `mAudibleFramesConsumed == 0` on the first stretched read and is only re-armed by `resetDeckStretcher`, so a deck that sounded at unity after an un-primed first engagement is muted again on a later re-engagement; and `seekResetDeckPosition` zeroes `mAudibleFramesConsumed`, so a seek-to-zero is misread as "fresh" (10 ms dropout) while a mid-track seek emits an un-muted prime. Track "has ever sounded since load" separately from the seek-adjusted counter. [platformAudio/src/androidMain/cpp/OboeEngine.cpp:555-559]
- [x] [Review][Patch] **The header's central claim about the ledger is false** — `OboeEngine.h:332-336` asserts `produced`/`fed` "only ever grow, so the ledger is driftless and self-correcting … never letting the FIFO grow unbounded", which both the tempo-change case and the priming case contradict. It is the only specification of the mechanism, so it documents a design that is not implemented. Rewrite it to state the constant-tempo precondition and the re-anchor rule. [platformAudio/src/androidMain/cpp/OboeEngine.h:332-336]
- [x] [Review][Patch] **Stated numbers and justifications no longer match the code** — the staging buffer is justified as "sized for one pass per callback up to tempo 2.0 (the instrumented tempo test drives 2.0)" but the test drives 1.5 and the widest committed tempo is 1.1112 (real peak ~5.7 k vs 8192); the mute is documented as "~10 ms" but at a 768-frame period it is `ceil(4800/1024) ≈ 5` callbacks, ~45–50 ms; and "once per engagement" is really once per reset. [platformAudio/src/androidMain/cpp/OboeEngine.h:339-345, :354-359, :363-364; OboeEngine.cpp:1018]
- [x] [Review][Patch] **Evidence integrity in the story record** — the "Before" figures disagree across three places (spec table 8.599 ms / 352 / 217 xRuns, diff comment 9.68 ms / 379 / 511, Context 9.7 ms) and the over-budget claim is no longer like-for-like once `mDiagCallbackBudgetNanos` follows the buffer this same change raised from ~4 ms to ~16 ms; separately the Kotlin accessors are resolved by reflection under `runCatching { … }.getOrDefault(-1L)`, so a renamed or broken binding reports `"streamXRuns":-1` in a green run. Pick one measurement per configuration, label the budget change, and make a missing binding fail loudly. [platformAudio/src/androidMain/cpp/OboeEngine.cpp:28, :223-234, :250-261, :563-565; platformAudio/src/diagnosticTest/kotlin/com/ocbpautomixer/audio/diagnostics/StretchControl.kt:15-29]
- [x] [Review][Patch] **Diagnostic reads race stream teardown** — `nativeGetStreamXRunCount` (and the sibling getters) touch `mStream` while the control thread can run `nativeStop`, which closes and resets it → data race on the `shared_ptr`, potentially use-after-free inside a diagnostic call. Snapshot the stream under the lifecycle lock. [platformAudio/src/androidMain/cpp/OboeEngineJni.cpp:103-117]
- [x] [Review][Patch] **Formatting regression in the hottest function** — the loop header and its body are collapsed onto one line, breaking the file's convention mid-review-region. [platformAudio/src/androidMain/cpp/OboeEngine.cpp:961]
- [x] [Review][Patch] **AC-5's cited evidence cannot show the mute worked** — the mute window is ~480 produced frames (~10 ms at prime-burst sizing) but the harness's first beep starts at frame 11123 (232 ms), so the clean attack is equally explained by the corrected pacing and prime alone; nothing in the diff isolates the mute, and no test covers re-engagement on a sounding deck or silence-during-mute. Add the isolating assertion or downgrade the AC-5 claim to what is actually evidenced. [_bmad-output/implementation-artifacts/5-15-android-stretch-feed-pacing-and-callback-budget.md:105-118; commonMain/.../TimingFixtures.kt (Manifest(170, 11123, 96, 3000))]

- [x] [Review][Defer] **Feed cap is per `stretchRead` call, not per callback** — `kStretchFeedBurstFrames` is documented as a per-callback ceiling, but the jog path (`refillJogTape`, the drain tail) calls `stretchRead` ~3× per callback with `maxFrames = 256`, so the real per-callback ceiling is 2–3× and nothing bounds the refill count. [platformAudio/src/androidMain/cpp/OboeEngine.cpp:580-586, :686, :854; OboeEngine.h:346-354] — deferred, pre-existing jog-path shape
- [x] [Review][Defer] **Prime mute trims the deck's head on Android only, and advances audible position over unheard frames** — the mute keeps `tapeAdvance = produced` while emitting zeros, which the story justifies as a trim but which `AudioEnginePort` ("real silence is not simulated track progress") reads as position advancing through discarded audio; there is no desktop counterpart because desktop stretches off-thread into a post-stretch ring. Folds into the deferred producer-thread move (post-stretch ring on Android), which removes the mute entirely. [platformAudio/src/androidMain/cpp/OboeEngine.cpp:1011-1023; OboeEngine.h:354-359] — deferred, needs the producer-thread rework
- [x] [Review][Defer] **`resetDeckStretcher` writes six plain RT fields from the control thread on a live deck** — reached from `seekResetDeckPosition` on a sounding deck, so the pre-existing TOCTOU now yields a torn ledger (`fed = 0` with `produced = 5 000 000`) whose effect is an instantly silenced or ballooned deck. Needs a render-thread-owned reset-pending flag. [platformAudio/src/androidMain/cpp/OboeEngine.cpp:494-510, :287, :330, :350] — deferred, pre-existing TOCTOU class
- [x] [Review][Defer] **A jog inside the prime window can emit the un-primed tail** — both jog paths pass "never hidden here" and `stretchRead` never consults it for the mute decision, so the first-beep click this story fixes returns whenever a jog beats the prime. [platformAudio/src/androidMain/cpp/OboeEngine.cpp:683-688, :851-856] — deferred, narrow race
- [x] [Review][Defer] **The "decoder falling behind" early warning was removed** — `ringDryOut = ringShort && produced < maxFrames` is the honest audible-gap count (AC-6, intentional), but the raw short-read signal now surfaces nowhere, so a starved decoder is invisible until the lookahead is fully burned. [platformAudio/src/androidMain/cpp/OboeEngine.cpp:616-621] — deferred, observability follow-up
- [x] [Review][Defer] **`stub` naming and the triplicated xRun query** — `mStubUnderrunCount` is an engine-side starvation count, not a stub, and the name is now propagated into two public APIs and the harness JSON; the stream xRun query body is repeated three times. [platformAudio/src/androidMain/cpp/OboeEngine.cpp:873-896] — deferred, naming/cleanup

**Dismissed as noise:** always-on diagnostic cost (0.254 ms mean callback, and it is the attribution evidence); the identity control being an identity soak rather than a stripped stretch path (that is the intended contrast — the wording is fixed by the evidence-integrity patch); the 64 KB/deck staging buffer being over-sized (~5.7 k peak need — cheap and permanent, sized once in the constructor); the cloned capture-and-write pipeline in the diagnostic test (test-only, deliberately self-contained); `NewLongArray` null-on-OOM (would fail the same call in every path and the accessor already reports `-1`).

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
- **Prime accounting limit:** the muted span is produced audio that is consumed but not emitted;
  `tapeAdvance` still advances. The discarded-head duration is variable and was not isolated by the
  delayed-beep fixture. This is the documented 5.15-W2 parity deferral, not evidence of full parity.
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

Original implementation: big-pickle (opencode).
Review-patch continuation: GPT-6 Astra (`github-copilot/gpt-6-astra`).

### Debug Log References

- Android's independent zero-underrun control measured near-native 170 BPM output despite requested
  176 BPM lock. That baseline is preserved in the diagnostic report; it is distinct from the
  pre-buffer crackle run with 217 sink xRuns.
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

- All 18 review patches resolved and verified; story and sprint entry are `done`. Six agreed
  deferrals remain recorded under 5.15-W1–W6; five findings were dismissed during triage.
- The functional fix (AC-1/AC-2/AC-3) is a *pacing* fix, not a DSP change: SoundTouch's applied
  tempo was always correct — the pacing/silence-fill was wrong.
- The crackle fix (AC-4) is an architectural accommodation, not a cure: the 6.5–8.6 ms bulk pass is
  still there, now inside a 16 ms budget. Moving the stretcher to a producer thread is filed as
  deferred work.
- The prime fix (AC-5) deliberately splits behavior by whether the deck has ever sounded; the
  "never mute an audible deck" rule is the important half (a mid-mix dropout is worse than a click).
- Diagnostics (AC-6) are retained in production code by design — they are allocation-free relaxed
  atomics on the RT thread and were the only way to attribute the crackle to the sink.

### Review Patch Resolution (2026-10-27)

- **P1–P3:** frame-space re-anchor on each applied tempo change; finite/range guard; one captured
  tempo throughout each read; identity read when the separate engage gate observes a revoked
  payload. The audible-position counter is never re-priced.
  The first implementation of the review's nominal-reserve formula failed on the Fold7: only
  **2160 frames advanced in 700 ms** after 1.5 → 0.75. The corrected re-anchor prices actual pending
  input plus queued output at the new tempo, and the reserve covers SoundTouch's reported input
  requirement. This closes the observed stall while preserving the bounded per-read feed policy.
- **P4–P8, P16:** counters/budget published before stream start; private atomic spike storage,
  unsigned wrap-safe indexing, cleared rows on restart and only populated rows returned; buffer
  failures/shortfalls logged against the preferred period; stream-backed JNI diagnostic reads
  share the existing lifecycle lock.
- **P9–P11:** regression observes actual input feeding and output progress, exercises
  1.5 → 0.75 → 1.5 mid-stream, keeps both rings supplied throughout the windows and asserts only
  engine-side starvation (sink xRuns remain a separate diagnostic).
- **P12:** an atomic ever-sounded flag survives seeks and is cleared only at new-track/stop
  boundaries; actual output at unity also revokes an earlier mute decision.
- **P13–P15, P17–P18:** corrected ledger/staging/prime comments, restored callback formatting,
  unified before figures and labelled the changed budget, and narrowed AC-5 to supported evidence.
  Reflection treats missing diagnostics as optional only for the known desktop engine; missing
  Android methods, invocation/JNI failures, wrong types and malformed arrays now fail the run.
  The review's fixed prime-duration estimate was not retained: it equated sink buffering with
  callback size, so the corrected contract states a variable, unmeasured discarded head.
- **Verification complete:** `:sharedCore:jvmTest` **685/685**, `:platformAudio:desktopTest`
  **130/130**, `:composeApp:desktopTest` **97/97** (all executed with `--rerun-tasks --no-build-cache`
  under provisioned JDK 17). After correcting the discovered reserve/FIFO stall,
  `:platformAudio:connectedDebugAndroidTest` **10/10** on Fold7 `RFCY71NTX8Y`; arm64-v8a and x86_64
  native builds both passed. The initial failing tempo regression is retained as red-phase evidence,
  not hidden by a retry or relaxed threshold.
- **Fresh positive control:** `AutoMixTimingDiagnosticTest#nativeStretchPositiveControl` **1/1**;
  26 master-clock seconds, run `story-5-15-review-20261027-a1`. Independent PCM validation reports
  **175.953079 BPM**, 76 markers per channel, stereo maximum difference **0**, 16-bar drift
  **−0.181818 ms** (estimator uncertainty ±2 ms), no clipping/capture overflow. Startup-inclusive
  telemetry: **13,111 callbacks**, **16.0 ms** budget, **0 over budget**, max **13.952135 ms**, mean
  **0.303562 ms**, **0 engine underruns**, **0 stream xRuns**, empty spike rows/count 0.
- Evidence: `_bmad-output/test-artifacts/story-5-15-review-2026-10-27/README.md` and the five
  `stretch-control/*.json` files. Full local build logs: `%LOCALAPPDATA%/Temp/opencode/`
  `story-5-15-review-verification.log` (initial red), `story-5-15-review-native-reanchor.log` (green),
  `story-5-15-review-control.txt` (positive control). Original owner listening verdict remains the
  human evidence; the review continuation adds automated evidence, with AC-5's stated limitation.

### File List

- `platformAudio/src/androidMain/cpp/OboeEngine.cpp` (modified)
- `platformAudio/src/androidMain/cpp/OboeEngine.h` (modified)
- `platformAudio/src/androidMain/cpp/OboeEngineJni.cpp` (modified)
- `platformAudio/src/androidMain/kotlin/com/ocbpautomixer/audio/OboeAudioEngine.kt` (modified)
- `platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/OboeAudioEngineInstrumentedTest.kt` (modified)
- `platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/AutoMixTimingDiagnosticTest.kt` (modified)
- `platformAudio/src/diagnosticTest/kotlin/com/ocbpautomixer/audio/diagnostics/StretchControl.kt` (modified)
- `_bmad-output/implementation-artifacts/deferred-work.md` (review deferrals)
- `_bmad-output/implementation-artifacts/sprint-status.yaml` (status sync)
- `_bmad-output/test-artifacts/story-5-15-review-2026-10-27/README.md` (added)
- `_bmad-output/test-artifacts/story-5-15-review-2026-10-27/stretch-control/identity.json` (added)
- `_bmad-output/test-artifacts/story-5-15-review-2026-10-27/stretch-control/control.json` (added)
- `_bmad-output/test-artifacts/story-5-15-review-2026-10-27/stretch-control/capture.json` (added)
- `_bmad-output/test-artifacts/story-5-15-review-2026-10-27/stretch-control/spikes.json` (added)
- `_bmad-output/test-artifacts/story-5-15-review-2026-10-27/stretch-control/validation.json` (added)
- `_bmad-output/routines/logs/story-5-15-review-2026-10-27.md` (added)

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
- 2026-10-27: Applied all 18 approved code-review patches on top of `b91e78d`. The new tempo-down
  regression exposed an additional FIFO/reserve mismatch; corrected it with actual-buffer
  frame-space re-anchoring and SoundTouch's input-requirement floor. Hardened tempo publication,
  prime history and diagnostics; corrected evidence claims. Desktop/core/UI 912/912, Fold7 native
  10/10 and positive control 1/1 passed; fresh output 175.953079 BPM with zero xRuns/over-budget
  callbacks. Six deferrals retained. Story and sprint tracking moved `review` → `done`.
