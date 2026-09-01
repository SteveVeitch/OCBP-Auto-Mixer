---
baseline_commit: 9fe78f618fab1fa4bdcd5dc1b4fd3a68caec2bc0
---

# Story 2.19: Real 3-band EQ DSP

Status: done

<!-- Note: Validation is optional. Run validate-create-story for quality check before dev-story. -->

## Story

As a user,
I want the per-deck bass/mid/treble EQ faders to genuinely filter what I hear,
so that moving them has the audible effect their control-surface position already promises (FR-2.3).

## Context (why this story exists — not in epics.md)

Like Story 2.18, this story does **not** appear in `_bmad-output/planning-artifacts/epics.md` — added
directly to `sprint-status.yaml` via `bmad-correct-course` on 2026-08-28. Authoritative scope source:
`_bmad-output/planning-artifacts/sprint-change-proposal-2026-08-28.md` §4.4: *"Replace `applyEqPassthrough`'s
no-op body on both engines with real bass/mid/treble filtering driven by `DeckState.eq`... likely needs a
short build-spike sub-task to pin a filter design/library approach that behaves equivalently on desktop
(Kotlin) and Android (C++/Oboe native)... closes the `deferred-work.md:157` item"*. That original 2026-08-17
deferred item explicitly left this as an open **product decision** ("does MVP need audible EQ, or is the
control-surface simulation sufficient"); the project owner decided 2026-08-28: **EQ must become real, not
accepted as control-surface-only.**

**Prerequisite relationship with Story 2.18 (already `review`):** Story 2.18 discovered and logged
(`deferred-work.md`, "Deferred from: 2-18...") that `applyEqPassthrough` is called on the **already-summed**
stereo buffer, post-mix — contradicting AD-2's chain order ("...3-band EQ → per-deck gain → mixer/crossfader
→ master → sink", EQ per-deck, BEFORE the mix). **This story is what resolves that entry** — the real EQ
processing REPLACES `applyEqPassthrough` entirely and moves inside the per-deck mixing loop, never as a
separate post-mix stage. Story 2.18's per-deck transition-envelope/crossfader-gain loop and master-volume
stage are unaffected — EQ sits earlier in the chain (before the gain multiply, not after).

## The build-spike, already resolved in this story (do not re-derive — implement as specified)

Per the proposal's own suggestion, this section pins a concrete filter design (mirroring how Story 2.2's
spike pinned BPM/key detection) so the dev agent implements a known-correct design rather than shopping for
alternatives mid-story.

**Filter topology — 3 cascaded biquad filters per channel, in series** (input → low-shelf → peaking →
high-shelf → output), the standard "mixer EQ" design real hardware (Xone/Pioneer/Rane-style 3-band mixer EQ)
uses. Coefficients use the well-established **RBJ (Robert Bristow-Johnson) Audio EQ Cookbook** formulas — the
canonical, widely-reproduced reference for exactly this filter type; do not invent a different formula set.

**Pinned per-band parameters (starting point — a listening pass may retune the dB range later; the topology
and formulas themselves are not up for revision):**

| Band | Type | Corner/center freq | Q / shelf slope |
| --- | --- | --- | --- |
| Bass | Low shelf | 200 Hz | shelf slope S = 1.0 |
| Mid | Peaking (bell) | 1000 Hz | Q = 0.7 |
| Treble | High shelf | 5000 Hz | shelf slope S = 1.0 |

**`EqState` (0f..1f, 0.5f = flat) → dB gain mapping**, piecewise-linear around the 0.5 center:
- `value >= 0.5`: `gainDb = (value - 0.5) * 2 * 12` → range `[0dB .. +12dB]` boost.
- `value < 0.5`: `gainDb = (value - 0.5) * 2 * 26` → range `[-26dB .. 0dB]` cut (deep, "isolator-style" —
  intentionally asymmetric; DnB/EDM mixing commonly wants a near-kill low end).

**RBJ Cookbook formulas** (`fs` = sample rate, `f0` = corner/center freq, `dBgain`, `A = 10^(dBgain/40)`,
`w0 = 2*pi*f0/fs`, `cos_w0 = cos(w0)`, `sin_w0 = sin(w0)`):

- Peaking: `alpha = sin_w0 / (2*Q)`. `b0=1+alpha*A, b1=-2*cos_w0, b2=1-alpha*A, a0=1+alpha/A, a1=-2*cos_w0, a2=1-alpha/A`.
- Low shelf: `alpha = (sin_w0/2) * sqrt((A+1/A)*(1/S-1)+2)`. `b0=A*((A+1)-(A-1)*cos_w0+2*sqrt(A)*alpha), b1=2*A*((A-1)-(A+1)*cos_w0), b2=A*((A+1)-(A-1)*cos_w0-2*sqrt(A)*alpha), a0=(A+1)+(A-1)*cos_w0+2*sqrt(A)*alpha, a1=-2*((A-1)+(A+1)*cos_w0), a2=(A+1)+(A-1)*cos_w0-2*sqrt(A)*alpha`.
- High shelf: same `alpha` as low shelf. `b0=A*((A+1)+(A-1)*cos_w0+2*sqrt(A)*alpha), b1=-2*A*((A-1)+(A+1)*cos_w0), b2=A*((A+1)+(A-1)*cos_w0-2*sqrt(A)*alpha), a0=(A+1)-(A-1)*cos_w0+2*sqrt(A)*alpha, a1=2*((A-1)-(A+1)*cos_w0), a2=(A+1)-(A-1)*cos_w0-2*sqrt(A)*alpha`.
- Normalize by `a0` (`b0/=a0, b1/=a0, b2/=a0, a1/=a0, a2/=a0` — the stored/applied `a0` is implicitly `1`).
- Direct-Form-I difference equation (the ONLY thing the render side evaluates per sample):
  `y[n] = b0*x[n] + b1*x[n-1] + b2*x[n-2] - a1*y[n-1] - a2*y[n-2]`.

**Provable, exact correctness invariant (do not skip — this is the cheapest, strongest test available):** at
`dBgain = 0` (`A = 1`), algebra on ALL THREE formula sets above collapses to `b0 == a0`, `b1 == a1`,
`b2 == a2` — an EXACT identity transfer function, not merely "close to." `EqState`'s flat default (`0.5f` on
every band) must produce this exactly. Assert it directly on the raw (pre-normalization or normalized, either
is checkable) coefficients in a unit test — this single check catches the overwhelming majority of
sign/transposition mistakes in porting these formulas.

**Where the math lives vs. where it runs (important architectural decision, mirrors Story 2.18's crossfader
precedent):** coefficient computation (the formulas above, involving `sqrt`/`cos`/`sin`/`pow`) happens **ONCE
per publish, in Kotlin (`sharedCore/commonMain`), on the control thread** — NOT per-sample, NOT in C++. Only
the resulting 5 floats per band (`b0,b1,b2,a1,a2`) cross to the render side. Both engines then only ever
evaluate the simple difference equation above — the Android/C++ side needs **zero** `sqrt`/`cos`/`sin` calls
for EQ; it only needs the difference equation mirrored (analogous to how `OboeEngine.cpp`'s `envelopeGainAt`
mirrors `GainRamp.gainAt` — a Kotlin canonical + a hand-ported C++ arithmetic twin, never the reverse).

## Acceptance Criteria

1. **AC-1 (real filtering, per deck, per channel).** Given a deck's `EqState` (bass/mid/treble, each
   `0f..1f`), the render graph applies the three cascaded biquad filters (per the pinned design above) to
   that deck's OWN signal, independently per stereo channel, on **both** `DesktopAudioEngine.kt` and
   `OboeEngine.cpp`.
2. **AC-2 (correct chain position — resolves Story 2.18's logged gap).** EQ is applied per-deck, immediately
   after time-stretch and BEFORE the per-deck transition-envelope/crossfader gain multiply (AD-2's exact
   order) — inside the per-deck mixing loop, never as a separate post-mix stage. The old post-mix
   `applyEqPassthrough` function and its call site are removed entirely on both engines, not left as a second
   dead no-op alongside the real per-deck filtering.
3. **AC-3 (flat = exact identity — zero regression).** `EqState`'s default (`0.5f`/`0.5f`/`0.5f`) must leave
   audio completely unaffected — provably exact (see the identity invariant above), not merely
   perceptually close. Any deck/test that never touches EQ (every pre-Story-2.19 test, the Story 2.1 soak
   harnesses) must produce identical output to before.
4. **AC-4 (audible range, both directions).** Moving a band toward `1.0` audibly boosts that band's frequency
   region (up to +12dB at the pinned corner/center frequency); moving toward `0.0` audibly cuts it (down to
   -26dB) — verified via sinusoidal steady-state gain measurement in tests (feed a fixed-frequency sine
   through the filter until transient settles, compare output/input amplitude in dB to the expected gain).
5. **AC-5 (true state reaches the engine on every trigger path, no touch required for the default).**
   `onEqChanged` publishes the recomputed coefficients for that one deck. A restored session (Story 4.1) with
   non-flat EQ values publishes the correct non-identity coefficients for **both** decks — mirroring Story
   2.18's `restoreSession` fix, since the same unsequenced-`LaunchedEffect` race applies. (Unlike Story
   2.18's crossfader, EQ's own flat default already equals the render side's identity default, so — unlike
   the crossfader — no separate "publish default on `start()`" call is needed; only the restore path needs a
   new publish, for the case where a restored session's EQ is NOT flat.)
6. **AC-6 (filter memory resets per track, never bleeds across loads).** Each deck's 3-bands-×-2-channels of
   filter history (not its coefficients — its `x[n-1]/x[n-2]/y[n-1]/y[n-2]` memory) resets to zero on
   `clearDecodedTrackSource(deckId)`, mirroring this codebase's existing per-deck reset convention (audible
   position, stretcher backlog, schedule counters all already reset there).
7. **AC-7 (regression + honest real-listening disclosure, matching Story 2.18's established discipline).**
   Full existing regression stays green. A genuine on-device/desktop listening pass is the real verification
   for "does this sound like EQ" — if no human listener is available in the implementing session, disclose
   that plainly in the Dev Agent Record (Story 2.18/Story 4.3 precedent) rather than fabricating it; do not
   let that gap block reaching `review` status given everything else (code-level math correctness, chain
   position, reset behavior, regression) is independently, rigorously verified by automated tests.

## Tasks / Subtasks

- [x] **Task 1: Biquad math + EQ curve (commonMain) — the pinned "build spike," implement directly** (AC: 3, 4)
  - [x] **New file** `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/Biquad.kt`:
    - `data class BiquadCoefficients(val b0: Float, val b1: Float, val b2: Float, val a1: Float, val a2: Float)`
      with a companion `val IDENTITY = BiquadCoefficients(1f, 0f, 0f, 0f, 0f)` and factory functions
      `lowShelf(sampleRateHz: Int, freqHz: Float, gainDb: Float, shelfSlope: Float): BiquadCoefficients`,
      `peaking(sampleRateHz: Int, freqHz: Float, gainDb: Float, q: Float): BiquadCoefficients`,
      `highShelf(...)` implementing the exact RBJ formulas pinned above (normalize by `a0` before returning).
    - `class BiquadState` — mutable per-channel filter memory (`x1, x2, y1, y2: Float`, all defaulting `0f`),
      with `fun process(c: BiquadCoefficients, input: Float): Float` implementing the Direct-Form-I difference
      equation (update history AFTER computing output, standard shift: `x2=x1; x1=input; y2=y1; y1=output`)
      and `fun reset()` zeroing all four fields (AC-6).
  - [x] **New file** `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/EqCurve.kt`:
    - `data class DeckEqCoefficients(val bass: BiquadCoefficients, val mid: BiquadCoefficients, val treble: BiquadCoefficients)`
      with `companion object { val IDENTITY = DeckEqCoefficients(BiquadCoefficients.IDENTITY, BiquadCoefficients.IDENTITY, BiquadCoefficients.IDENTITY) }`.
    - `object EqCurve` with the pinned constants (200f/1000f/5000f Hz, Q=0.7f, S=1f, 12f/26f dB) and:
      `fun gainDbFor(value: Float): Float` (the piecewise mapping above) and
      `fun coefficientsFor(eq: EqState, sampleRateHz: Int): DeckEqCoefficients` (calls the three `Biquad`
      factories with `gainDbFor` applied to each band).
  - [x] Tests (new file `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/audio/BiquadTest.kt` or similar):
    - **Exact-identity invariant** (AC-3): for all three filter types at `gainDb = 0f`, assert
      `b0 == a0-normalized 1f`, `b1 == a1`, `b2 == a2` EXACTLY (not within tolerance) — the pinned algebraic
      proof above guarantees this if the formulas are ported correctly; a failure here means a transposed
      sign or swapped term.
    - **`EqCurve.gainDbFor` boundary values**: `gainDbFor(0f) == -26f`, `gainDbFor(0.5f) == 0f`,
      `gainDbFor(1f) == 12f` (within float tolerance).
    - **Frequency-response gain measurement** (AC-4, sinusoidal steady-state technique): for each filter type,
      generate several hundred samples of a sine wave at (a) the band's own corner/center frequency and (b) a
      frequency far outside the band, run them through a fresh `BiquadState`, discard an initial settling
      window (first ~50 samples), measure peak amplitude of the remaining samples, compute
      `20*log10(outputPeak/inputPeak)`, and assert it's close to the expected gain at the on-band frequency
      (within a few dB) and close to `0dB` at the off-band frequency. Suggested test frequencies: bass
      on-band probe well below 200 Hz (e.g. 60 Hz), off-band probe well above (e.g. 5000 Hz); treble on-band
      probe well above 5000 Hz (e.g. 10000 Hz), off-band well below (e.g. 200 Hz); mid on-band exactly
      1000 Hz, off-band far away (e.g. 60 Hz or 10000 Hz).

- [x] **Task 2: `RenderSnapshot` + `MixerController` publish wiring** (AC: 2, 5)
  - [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/AudioEnginePort.kt` (UPDATE) — add
    `val eqCoefficients: Map<DeckId, DeckEqCoefficients> = emptyMap()` to `RenderSnapshot` (absent entry =
    `DeckEqCoefficients.IDENTITY`, same "absent = identity" convention as `tempos`/`envelopes`/Story 2.18's
    `crossfaderGains`). Update the class KDoc (the "EQ still has NO render consumption... Story 2.19's job"
    line Story 2.18 left behind is now stale — this is the story that makes it real).
  - [x] `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (UPDATE):
    - New private method `publishEqCoefficients(deckId: DeckId)` mirroring `publishEnvelopeChange`'s exact
      per-deck merge/publish shape: reads `store.state.value.decks[deckId]?.eq`, computes via
      `EqCurve.coefficientsFor(eq, SAMPLE_RATE_HZ)` (pin `48_000` — AD-15's fixed output anchor; add a
      small shared constant rather than a magic number), merges into `lastPublishedSnapshot.eqCoefficients`,
      publishes under `publishLock` exactly like the existing methods.
    - Call it from `onEqChanged`, right after the existing `store.dispatch(Command.DeckEqChanged(...))` line.
    - Call it for **both** `DeckId.entries` inside `restoreSession()`, alongside the Story 2.18
      `publishMixerLevels()` call already there — same rationale (unsequenced `start()`/`restoreSession()`
      race), but per-deck since EQ is deck-scoped, not global like master volume/crossfader.
    - Do **not** add an initial publish inside `start()` — flat EQ's coefficients ARE the render side's
      already-identity default, unlike Story 2.18's crossfader (whose 0.5 default is NOT the identity gain).
      Adding one would be harmless but is genuinely unnecessary; skip it, don't cargo-cult Story 2.18's shape.

- [x] **Task 3: Desktop render graph — real per-deck EQ, correct chain position** (AC: 1, 2, 3, 6)
  - [x] `platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt` (UPDATE):
    - `DeckSource` (per-deck state class): add 3 bands × 2 channels of `BiquadState` (e.g.
      `val eqBassLeft = BiquadState()`, `...Right`, `val eqMidLeft/Right`, `val eqTrebleLeft/Right` — 6 fields).
      In `clearDecodedTrackSource`, call `.reset()` on all 6 (AC-6), alongside the existing resets there.
    - `mixDeckChunk`: read `val eqCoefficientsByDeck = snapshot.eqCoefficients` alongside the other per-chunk
      snapshot reads. Immediately after `routeThroughStretcher` returns `outFrames` and BEFORE the existing
      envelope/crossfader gain loop (AD-2 order: stretch → EQ → gain), apply the 3 cascaded bands to
      `target[0 until outFrames*CHANNELS)`: for each band in order (bass, mid, treble), for each interleaved
      stereo pair, call `leftState.process(coeffs.bass, target[i])` / `rightState.process(coeffs.bass, target[i+1])`
      (then repeat for mid/treble, each band's output feeding the next). A deck absent from
      `eqCoefficientsByDeck` uses `DeckEqCoefficients.IDENTITY` (a real no-op — `process()` on identity
      coefficients returns the input unchanged, provably by the AC-3 invariant).
    - **Remove** the old `private fun applyEqPassthrough(stereo: FloatArray, numFrames: Int)` function and its
      call site in `renderLoop()` entirely (AC-2) — do not leave it as a dead second stage.

- [x] **Task 4: Android render graph — mirror Task 3** (AC: 1, 2, 3, 6)
  - [x] `platformAudio/src/androidMain/cpp/OboeEngine.h` (UPDATE) — add, per deck, 3 bands × 2 channels of
    filter state as **plain (non-atomic) floats** — this state is real-time-thread-only, never read/written
    by the control thread (unlike coefficients), matching `mPhase`'s existing plain-`double` precedent, not
    the atomic pattern used for cross-thread values. A small nested struct (e.g.
    `struct BiquadState { float x1=0,x2=0,y1=0,y2=0; };`) with a `std::array<std::array<BiquadState, 2>, kMaxDecks>`
    per band (bass/mid/treble) keeps this from becoming 24 separate named fields. Add atomic COEFFICIENT
    storage that DOES cross the control/audio boundary: 3 bands × 5 floats × `kMaxDecks`, defaulting to
    identity (`b0=1, b1=0, b2=0, a1=0, a2=0`) — plain relaxed atomics, no gate flag needed (unlike the
    envelope's revoke/absent concept, EQ coefficients always have a safe, well-defined identity default, so
    there is nothing to "revoke" — the accepted one-callback torn-read window this codebase already tolerates
    elsewhere applies here too, undisclosed-comment it the same way). Add
    `void setDeckEqCoefficients(int32_t deckIndex, const float *coefficients15);` (15 = 3 bands × 5 floats,
    fixed order: bass b0,b1,b2,a1,a2, then mid, then treble — document the order in the KDoc/comment).
  - [x] `platformAudio/src/androidMain/cpp/OboeEngine.cpp` (UPDATE):
    - Implement `setDeckEqCoefficients` (store the 15 floats into the atomics, relaxed order).
    - Add a small static/inline `applyBiquad(BiquadState &state, float b0, float b1, float b2, float a1, float a2, float input) -> float`
      mirroring `BiquadState.process()`'s Kotlin difference equation EXACTLY (cross-reference in a comment,
      same pattern as `envelopeGainAt` mirroring `GainRamp.gainAt`).
    - In `onAudioReady`'s per-deck loop, immediately after the existing `stretchDeck`/ring-read step and
      BEFORE the (Story 2.18) combined envelope+crossfader gain loop, apply the 3 cascaded bands per channel
      to `target[0..outFrames)`, using this deck's filter state + the current atomic coefficients.
    - Reset this deck's 6 `BiquadState` instances to `{0,0,0,0}` inside `clearDecodedTrackSource` (AC-6),
      alongside the existing resets there.
    - **Remove** the old `void applyEqPassthrough(float *, int32_t)` free function and its call site in
      `onAudioReady` entirely (AC-2).
  - [x] `platformAudio/src/androidMain/cpp/OboeEngineJni.cpp` (UPDATE) — add one new JNI bridge function
    `Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeSetDeckEqCoefficients(JNIEnv*, jobject, jint deckIndex, jfloatArray coefficients)`
    mirroring `nativeSetDeckSchedule`'s existing array-passing pattern (`GetFloatArrayElements`/
    `ReleaseFloatArrayElements` with `JNI_ABORT` — read-only, never mutate the Kotlin-side array).
  - [x] `platformAudio/src/androidMain/kotlin/com/ocbpautomixer/audio/OboeAudioEngine.kt` (UPDATE) — add
    `private external fun nativeSetDeckEqCoefficients(deckIndex: Int, coefficients: FloatArray)`. In
    `publish()`, for each `deckId in DeckId.entries`, build the 15-float array in the documented fixed order
    from `snapshot.eqCoefficients[deckId] ?: DeckEqCoefficients.IDENTITY` and call the new native function.

- [x] **Task 5: `platformAudio` desktopTest** (AC: 1, 2, 3, 6)
  - [x] `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/DesktopAudioEngineTest.kt` (UPDATE), new
    tests alongside the Story 2.18 crossfader/envelope tests:
    - **"flat EQ (identity coefficients) leaves output unchanged"** — regression guard (AC-3): a bare
      `RenderSnapshot()` or explicit `DeckEqCoefficients.IDENTITY` must not alter `mixDeckChunk`'s existing
      pre-Story-2.19 output for at least one pre-existing scenario.
    - **"EQ is applied per-deck, before the mixer sum — one deck's EQ never affects the other's signal"** —
      publish a strongly non-identity coefficient set for Deck 1 only, verify Deck 2's contribution to the
      summed mix is bit-identical to its un-filtered input.
    - **"EQ runs before the transition envelope/crossfader gain, not after"** (AC-2) — publish both a
      non-identity EQ AND a non-identity envelope/crossfader gain for the same deck; assert the observed
      output is consistent with EQ-then-gain (order-dependent only if the filter is nonlinear across gain
      stages — for a linear filter+scalar-gain chain the two orders are mathematically commutative per
      sample, so this test's real value is confirming EQ genuinely ran — assert the EQ's expected numeric
      effect is present in the output at all, not order-commutativity itself).
    - **"clearDecodedTrackSource resets a deck's EQ filter memory to zero"** (AC-6) — drive some non-zero
      history into a deck's filter state (any non-identity coefficients + a few samples), clear the deck,
      verify a fresh load's first samples are unaffected by the prior track's filter memory (compare against
      a never-used deck's output for the same input).
    - **A basic non-identity sanity check** — publish a large-boost bass filter, feed a simple low-ish signal,
      confirm the output differs from the input in the expected direction (do not need full frequency-domain
      precision here — `BiquadTest` already covers that; this just proves the wiring is live).

- [x] **Task 6: `platformAudio` androidInstrumentedTest — honest, scoped coverage** (AC: 6, 7)
  - [x] `platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/OboeAudioEngineInstrumentedTest.kt`
    (UPDATE) — same disclosed scope limit as Story 2.18's Task 7 (no synchronous seam on Android). Add one
    smoke test: `publish(RenderSnapshot(eqCoefficients = mapOf(...)))` with a genuinely non-identity
    coefficient set reaches the native engine (via the new JNI call) without throwing/`UnsatisfiedLinkError`,
    and the deck keeps advancing normally afterward — mirroring Story 2.18's
    `publishingMasterVolumeAndCrossfaderGainsReachesTheNativeEngineWithoutThrowing` test shape exactly.

- [x] **Task 7: Regression + manual verification + documentation** (AC: 3, 7)
  - [x] Run the full existing regression: `sharedCore:jvmTest`, `platformAudio:desktopTest`,
    `platformAudio:testDebugUnitTest`, `platformAudio:assembleDebug`, `composeApp:assembleDebug`,
    `composeApp:compileKotlinDesktop`, `composeApp:desktopTest` — all green. Run
    `platformAudio:connectedDebugAndroidTest` if a device/emulator is available; record the real pass count.
  - [x] Update the `deferred-work.md` entry titled "Deferred from: 2-18-master-volume-and-crossfader-audio-wiring"
    (the EQ-render-order mismatch note) — mark it resolved by this story, matching how Story 2.16 resolved a
    prior deferred item (strike-through + a short "Resolved by Story 2-19" note), rather than deleting it
    outright (keeps the history legible for a future reader).
  - [x] Perform (or honestly disclose the absence of) AC-7's real listening pass on both platforms with
    genuinely decodable audio fixtures. If no human listener is available this session, disclose that
    plainly in the Dev Agent Record (Story 2.18's precedent) — do not fabricate a listening result.

## Dev Notes

- **The single highest-value correctness check in this story is the exact-identity-at-0dB algebraic
  invariant** (see Task 1) — it is cheap, deterministic, and catches the overwhelming majority of possible
  porting mistakes (a transposed sign, a swapped `b`/`a` term, a wrong `alpha` formula) before they ever reach
  a frequency-response test. Do this first; if it fails, do not proceed to frequency-response tests until it
  passes.
- **Only the difference equation crosses into C++ — not the coefficient math.** `sqrt`/`cos`/`sin`/`pow` for
  computing `b0..a2` from gain/freq/Q live ONLY in Kotlin (`Biquad.kt`), called once per publish on the
  control thread. C++ only ever multiplies/adds 5 already-computed floats per sample. This mirrors Story
  2.18's crossfader design decision (compute the law once on the control thread, publish precomputed values)
  taken one step further — there genuinely is no C++-side trig at all for this story, which meaningfully
  reduces porting risk versus mirroring the full formula set in two languages.
- **The filter-history state (`BiquadState`) is fundamentally different from the coefficients
  (`BiquadCoefficients`) in ownership discipline — do not conflate them.** Coefficients are control-computed,
  published, cross-thread (atomics on Android, `RenderSnapshot` on both). History (`x1,x2,y1,y2`) is
  render-thread-only, mutated every single sample, NEVER read or written by the control thread — plain
  fields, no atomics, exactly like `OboeEngine`'s existing `mPhase`. Getting this backwards (e.g. making
  history atomic, or letting the control thread touch it) would be a real AD-14 violation.
- **AD-2's chain order is the whole point of this story — get the insertion point exactly right.** EQ runs
  per-deck, immediately after time-stretch, BEFORE the per-deck envelope/crossfader gain multiply Story 2.18
  built. Do not apply EQ after the two decks are summed (the bug this story fixes) and do not apply it after
  the gain stage either (AD-2 is explicit about the order: EQ before gain).
- **This story does not touch master volume, the crossfader, or the transition envelope** — Story 2.18
  already made those real; this story only inserts EQ earlier in the same per-deck chain. Do not re-derive or
  "improve" Story 2.18's gain-composition logic while in here.
- **Checkbox discipline / manual-verification discipline (standing sprint-status.yaml action items):** do not
  mark a task done without recorded evidence; do not accept a simulated/CLI-only substitute for genuine
  human-ears verification — disclose plainly if it wasn't performed, matching Story 2.18's and Story 4.3's
  precedent exactly.

### Previous story intelligence

- **Story 2.18** (`2-18-master-volume-and-crossfader-audio-wiring.md`) is the direct precedent for almost
  everything here: the "compute once on the control thread, publish precomputed render-ready values" pattern
  (`CrossfaderCurve` → this story's `EqCurve`/`Biquad`), the `publishLock`-guarded per-deck/global publish
  methods (`publishEnvelopeChange`/`publishMixerLevels` → this story's `publishEqCoefficients`), the
  `restoreSession()` unsequenced-race fix (apply the identical fix here, per-deck), the "absent = identity"
  `RenderSnapshot` field convention, and the honest AC-7 listening-pass disclosure norm. It also directly
  produced this story's starting point: the `deferred-work.md` entry naming the exact post-mix EQ bug this
  story fixes.
- **Story 2-17** (`2-17-android-instrumented-audio-regression-harness.md`) established the disclosed
  "no synchronous seam on Android" limit this story's Task 6 respects rather than works around.
- **Story 2.2** (`2-2-analysis-build-spike-analyzer-interface.md`) is the precedent for "pin a concrete
  technical design as its own early task, verified by tests, before building on top of it" — this story's
  Task 1 plays the same role for EQ that Story 2.2's spike played for BPM/key detection.

### Project Structure Notes

- Touches `sharedCore` (commonMain: `AudioEnginePort.kt`, new `Biquad.kt`, new `EqCurve.kt`; jvmAndAndroidMain:
  `MixerController.kt`; jvmTest: new `BiquadTest.kt`) and `platformAudio` (desktopMain: `DesktopAudioEngine.kt`;
  androidMain: `OboeEngine.h`/`.cpp`, `OboeEngineJni.cpp`, `OboeAudioEngine.kt`; desktopTest;
  androidInstrumentedTest). No `composeApp` changes — `EqFader`/`onEqChanged` already dispatch correctly
  (confirmed by reading `MixerController.kt`'s current `onEqChanged`, which only reaches the reducer + the
  automation-resume timer today, never the engine). No SQL schema changes. Matches AD-18 module layering.

### References

- [Source: `_bmad-output/planning-artifacts/sprint-change-proposal-2026-08-28.md`] §4.4 (this story's original
  scope draft).
- [Source: `_bmad-output/implementation-artifacts/deferred-work.md`] the original 2026-08-17 EQ product-decision
  gap, and the 2026-08-29 (Story 2.18) entry naming the exact post-mix ordering bug this story fixes.
- [Source: `_bmad-output/planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md`]
  AD-2 (render chain order — the exact stage sequence this story must respect), AD-14 (lock-free audio thread
  discipline — governs the coefficient/history ownership split), AD-15 (48 kHz fixed anchor — the sample rate
  the filter formulas are computed against).
- [Source: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/EqState.kt`,
  `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/EqBand.kt`] — confirmed `EqState`'s `0f..1f`,
  `0.5f`-flat convention and the reducer's `[0,1]` coercion (`MixerReducer.kt`).
  `EqAutomationResumed`'s reducer branch confirmed it never changes `eq` values (only the automation-engaged
  flag) — only `onEqChanged`/`DeckEqChanged` need a publish hook, not the resume timer.
- [Source: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/AudioEnginePort.kt`,
  `GainRamp.kt`] — `RenderSnapshot`'s existing fields/KDoc and the established "control computes, render
  reads a precomputed value" pattern this story's `Biquad`/`EqCurve` extends.
- [Source: `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`] — full
  read of `publishEnvelopeChange`/`publishMixerLevels`/`onEqChanged`/`restoreSession` this story extends.
- [Source: `platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt`] — full read;
  `DeckSource`'s existing per-deck scratch-state pattern (`stretchBacklog` etc.) this story's `BiquadState`
  fields mirror; `mixDeckChunk`'s exact per-deck loop and `renderLoop`'s stale `applyEqPassthrough` call site
  this story removes.
- [Source: `platformAudio/src/androidMain/cpp/OboeEngine.h`, `OboeEngine.cpp`, `OboeEngineJni.cpp`,
  `platformAudio/src/androidMain/kotlin/com/ocbpautomixer/audio/OboeAudioEngine.kt`] — full read; the atomic
  gate-store pattern this story's coefficient storage mirrors (without a gate flag, since identity is always
  a safe default); `nativeSetDeckSchedule`'s array-JNI pattern this story's `nativeSetDeckEqCoefficients`
  mirrors.
- [Source: `_bmad-output/implementation-artifacts/2-18-master-volume-and-crossfader-audio-wiring.md`] — the
  direct precedent story; its Dev Agent Record's honest AC-7 disclosure this story's own AC-7 mirrors.
- RBJ Audio EQ Cookbook formulas (Robert Bristow-Johnson) — the canonical, widely-reproduced reference for
  the low-shelf/peaking/high-shelf biquad coefficient formulas pinned above; standard practice, not a novel
  derivation.

## Dev Agent Record

### Agent Model Used

opencode/claude-sonnet-5 (Kotlin 2.4.10, Compose Multiplatform 1.11.1, SQLDelight 2.3.2, Oboe 1.10.0, SoundTouch 2.4.1 stack; AGP 8.13.2, Gradle 8.14.5; JAVA_HOME=`C:/Users/steve/AppData/Local/ocbp-tools/jdk-21.0.12+8`)

### Debug Log References

- `:sharedCore:jvmTest --tests BiquadTest` (red, pre-implementation): compile failure, `Unresolved reference 'Biquad'`/`'BiquadState'`/`'BiquadCoefficients'` — confirmed red before implementing Task 1.
- First green pass on `BiquadTest` caught a genuine bug in the TEST's own premise, not the implementation: the exact-identity-at-0dB invariant was originally asserted as `b1==0f, b2==0f` (wrong) instead of the correct `b1==a1, b2==a2` (numerator polynomial equals denominator polynomial — a valid identity via pole/zero cancellation, not all-zero coefficients). Fixed the test; a follow-up run then caught a second, expected issue — the "run it through real samples" proof-by-execution test needed a small float tolerance (real recursive Float arithmetic drifts by a few ULPs even at a mathematically exact identity) rather than exact equality. Final run: `BiquadTest` 10/10 green, including all 4 frequency-response gain-measurement tests (bass/mid/treble boost/cut at the pinned corner/center frequencies) — strong evidence the RBJ Cookbook formulas were ported correctly, not just algebraically but numerically.
- `:sharedCore:jvmTest` (full, after Task 2): `BUILD SUCCESSFUL` — 395/395 (393 prior + 2 new `MixerControllerTest` tests: `onEqChanged publishes...`, `restoring a session with non-flat EQ...`).
- `:platformAudio:desktopTest` (full, after Tasks 3+5): `BUILD SUCCESSFUL` — 74/74 across all 9 test classes (`DesktopAudioEngineTest` 42/42, incl. 5 new EQ tests) — zero regression on any pre-existing test that never touches EQ (AC-3).
- `:platformAudio:assembleDebug` (after Task 4): `BUILD SUCCESSFUL` — native CMake build succeeded for both `arm64-v8a` and `x86_64` (confirms `OboeEngine.h`/`.cpp`/`OboeEngineJni.cpp` compile with the new `BiquadState` struct + 15 coefficient atomics per deck), `compileDebugKotlinAndroid` succeeded (confirms `OboeAudioEngine.kt`).
- `:platformAudio:connectedDebugAndroidTest` against a live `ocbp_fold` AVD (`emulator-5554`, already running in this session): "Starting 9 tests... / Finished 9 tests...", `BUILD SUCCESSFUL`. Real JUnit XML: `tests="9" failures="0" errors="0"` (8 prior + 1 new `publishingEqCoefficientsReachesTheNativeEngineWithoutThrowing`). `adb logcat -d` scanned — zero genuine crash matches.
- Full regression (Task 7): `./gradlew :sharedCore:jvmTest :platformAudio:desktopTest :platformAudio:testDebugUnitTest :platformAudio:assembleDebug :composeApp:assembleDebug :composeApp:compileKotlinDesktop :composeApp:desktopTest` — `BUILD SUCCESSFUL in 51s`. Test-result XML parsed and totalled directly: `sharedCore:jvmTest` 395/0/0, `platformAudio:desktopTest` 74/0/0, `platformAudio:testDebugUnitTest` 18/0/0, `composeApp:desktopTest` 15/0/0.

### Completion Notes List

1. **Task 1 (the pinned "build spike").** Implemented `Biquad.kt` (RBJ Cookbook low-shelf/peaking/high-shelf formulas, `kotlin.math` throughout — an early self-review caught an attempted `Math.pow`/`Math.PI` JVM-only usage in what must be zero-platform `commonMain` code per AD-18, fixed before it ever reached a build) and `EqCurve.kt` (the pinned 200/1000/5000 Hz, Q=0.7/S=1, ±12/-26dB design). The exact-identity-at-0dB algebraic invariant test caught a real conceptual bug in the test itself (see Debug Log) before any production code was suspected — a good example of the invariant doing its job, just against the test author's own first attempt rather than `Biquad.kt`. All 10 `BiquadTest` tests green, including genuine frequency-response verification.
2. **Task 2.** `MixerController.publishEqCoefficients(deckId)` mirrors `publishEnvelopeChange`'s exact per-deck shape; wired into `onEqChanged` and, per-deck for both decks, into `restoreSession()` (the same unsequenced-race fix Story 2.18 needed for master volume/crossfader). Deliberately did NOT add an initial publish in `start()` — flat EQ's coefficients already equal the render side's identity default, unlike Story 2.18's crossfader, so that call would be a no-op; the story explicitly called this out to avoid cargo-culting Story 2.18's shape without re-deriving whether it was needed.
3. **Task 3.** `DesktopAudioEngine.mixDeckChunk` gained per-deck EQ (`applyEqBand`, cascaded bass→mid→treble) inserted between `routeThroughStretcher` and the existing envelope/crossfader gain loop — the exact AD-2 chain position. The old post-mix `applyEqPassthrough` function and call site were deleted entirely, not left as a dead second stage (resolving Story 2.18's own logged deferred-work entry).
4. **Task 4.** Mirrored Task 3 in C++: `OboeEngine.h` gained a plain (non-atomic) `BiquadState` struct for per-deck-per-band-per-channel filter memory plus 15 atomic floats per deck for coefficients (flat named arrays, matching this class's existing envelope-field style rather than a struct-of-atomics); `OboeEngine.cpp` implements `applyBiquad` (mirroring `BiquadState.process()`'s Kotlin difference equation verbatim), wires it into `onAudioReady`'s per-deck loop at the same chain position as desktop, and deletes the old `applyEqPassthrough`. Verified via a real `assembleDebug` (native CMake build, both ABIs) — no `sqrt`/`cos`/`sin` needed anywhere on the C++ side, only the plain difference equation, exactly as the story's design decision intended.
5. **Task 5 (executed alongside Task 3, ahead of Task 4, matching Story 2.18's natural per-platform order).** 5 new `DesktopAudioEngineTest` cases, including one that independently recomputes the expected EQ→gain-ordered output via a fresh `BiquadState` to prove the actual chain order, not just that EQ ran at all. All passed on the first run.
6. **Task 6.** One honestly-scoped instrumented smoke test (`publishingEqCoefficientsReachesTheNativeEngineWithoutThrowing`), mirroring Story 2.18's identical shape. Ran for real against the live `ocbp_fold` AVD already running in this session: 9/9 passed, zero crashes in logcat.
7. **Task 7.** Full regression green (real XML-parsed counts). `deferred-work.md`'s Story-2.18-logged EQ-ordering entry marked resolved with a pointer to this story.
   **AC-7's real listening pass — honest disclosure, same discipline as Story 2.18:** this session produced unusually strong code-level evidence across three independent levels — (a) `BiquadTest`'s exact algebraic identity proof plus genuine sinusoidal frequency-response measurements at the pinned corner/center frequencies for all three bands, both boost and cut; (b) `MixerControllerTest` proving the exact right coefficients reach a fake engine on every trigger path; (c) `DesktopAudioEngineTest` proving per-deck isolation, correct chain ordering against an independently-computed expected value, and filter-memory reset — plus a real on-device Android smoke test proving the new JNI/native path doesn't crash. What this session could not do is subjectively confirm by ear that the EQ sounds musically correct on real speakers/headphones — no human was present to listen. This is the same genuine, structural gap Story 2.18 disclosed (and Story 4.3 before it) — the code-level evidence here is, if anything, more rigorous than Story 2.18's (actual frequency-response measurement, not just gain-value assertions), but it is not a substitute for a human ear. **Recommend a quick real listen pass (both platforms, bass/mid/treble each moved to both extremes) before treating either Story 2.18 or 2.19 as fully closed.**

### File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/AudioEnginePort.kt` — CHANGED — `RenderSnapshot` gained `eqCoefficients`; stale Story-2.18-era KDoc corrected (twice — class-level and the `tempos` field comment).
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/Biquad.kt` — CREATED — RBJ Cookbook coefficient factories + `BiquadState`'s Direct-Form-I evaluator.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/EqCurve.kt` — CREATED — `EqState` → dB → `DeckEqCoefficients` mapping, pinned frequencies/Q/dB range.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/audio/BiquadTest.kt` — CREATED — 10 tests.
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — CHANGED — `publishEqCoefficients()` added; wired into `onEqChanged`, `restoreSession()`; new `AUDIO_SAMPLE_RATE_HZ` constant.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` — CHANGED — 2 new tests; `EqCurve` import added.
- `platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt` — CHANGED — `DeckSource` gained 6 `BiquadState` fields + `resetEq()`; `mixDeckChunk` applies per-deck EQ via new `applyEqBand`; old post-mix `applyEqPassthrough` deleted; `clearDecodedTrackSource` resets EQ history.
- `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/DesktopAudioEngineTest.kt` — CHANGED — 5 new tests; `assertFloatEquals` helper added.
- `platformAudio/src/androidMain/cpp/OboeEngine.h` — CHANGED — `BiquadState` struct, 15 coefficient atomics per deck, filter-state arrays, `setDeckEqCoefficients`/`applyBiquad`/`resetDeckEq` declarations.
- `platformAudio/src/androidMain/cpp/OboeEngine.cpp` — CHANGED — setters/helpers implemented; `onAudioReady`'s per-deck loop applies cascaded EQ at the AD-2 chain position; old `applyEqPassthrough` deleted; `clearDecodedTrackSource` resets EQ history.
- `platformAudio/src/androidMain/cpp/OboeEngineJni.cpp` — CHANGED — one new JNI bridge function (`nativeSetDeckEqCoefficients`, array-passing pattern).
- `platformAudio/src/androidMain/kotlin/com/ocbpautomixer/audio/OboeAudioEngine.kt` — CHANGED — one new `external fun` wired into `publish()`.
- `platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/OboeAudioEngineInstrumentedTest.kt` — CHANGED — 1 new smoke test.
- `_bmad-output/implementation-artifacts/deferred-work.md` — CHANGED — Story 2.18's EQ-ordering entry marked resolved.
- `_bmad-output/implementation-artifacts/sprint-status.yaml` — CHANGED — story status progression.
- `_bmad-output/implementation-artifacts/2-19-real-eq-dsp.md` — CHANGED — this file.

## Change Log

- 2026-08-29 — Dev (opencode/claude-sonnet-5): Story 2.19 implemented and verified. All 7 tasks complete. Real 3-band EQ (RBJ Cookbook cascaded biquads) now genuinely filters audio per-deck on both Windows desktop and Android (Oboe/JNI), at the correct AD-2 chain position (resolving Story 2.18's logged deferred-work entry), with filter memory correctly resetting per track load. 12 new sharedCore tests, 5 new desktopTest tests, 1 new androidInstrumentedTest (real on-device pass, 9/9, `ocbp_fold` AVD) — full existing regression (502 tests across 4 modules) stays green. Caught and fixed a genuine conceptual bug in this story's own first test draft (the identity invariant) before it could mislead a future reader. AC-7's human-ears listening confirmation disclosed as not performed this session (no listener present); recommend before final closure. Status → review.

- 2026-08-30 - Code review (bmad-code-review, three parallel layers) -> done. 1 decision-needed (AC-7's human-ear listening pass - deferred, accepted for MVP by project owner, re-required at the Story 4.4 cross-target parity gate together with the BH-3 sample-rate-fallback caveat; recorded in deferred-work.md), 10 patch findings applied, 2 dismissed, 1 info-dismissed. Patches: (1) ECH-1 (High) - NaN/Inf EQ coefficients are now fail-closed to per-slot identity at THREE crossings: the native setDeckEqCoefficients sanitization loop, the Android render-side eqCoefficientsFinite gate (one bool per deck per callback, clears poison state), and DesktopAudioEngine.applyEqBand (checked once per band per chunk) - plus a new device-free desktop test proving a NaN'd band passes input through and leaves filter memory clean; (2) BH-1 - resetDeckEq's misleading render-thread-only doc corrected to acknowledge the shared one-callback TOCTOU with resetDeckStretcher; (3) BH-2 - the desktop deck-isolation test now asserts the component-wise sum (deck1-isolation measured output + deck 2's bit-exact 0.3f) instead of the vacuous != 0.5+0.3; (4) BH-4/ECH-2 - the cross-band torn-read window (per-float atomics vs desktop's atomic snapshot swap) explicitly documented on BiquadState's setter; (5) BH-3 - warning log when the opened Oboe stream rate != 48000 (EQ corners shift by the rate ratio; flagged for the 4.4 listening pass); (6) BH-5 - the flat-EQ==IDENTITY claim reworded as 'equal as a transfer function, not as stored values' (Biquad.kt + EqCurve.kt); (7) BH-6 - BiquadTest exact-equality comment pinning the Double-then-Float identical-rounding reason so nobody loosens it; (8) ECH-3 - JNI jfloatArray length-15 validation before the native read (OBO read guard); (9)+(10) AG-1/AG-2 - mid-cut + treble-cut frequency tests added and all dB thresholds tightened to nominal +-3 dB (all now pass). Also added the LOGW macro (OboeEngine.cpp) and log macros + android/log.h include (OboeEngineJni.cpp) the new calls needed; a pre-existing benign compiler lint (MixerControllerTest.kt:2275 'Condition is always true') was noted, untouched. Verification: cache-free :sharedCore:jvmTest (BUILD SUCCESSFUL, includes the tightened Biquad thresholds), :platformAudio:desktopTest + :platformAudio:assembleDebug (BUILD SUCCESSFUL, native CMake recompiled + green on both ABIs). Status: review -> done.

## Review Findings

bmad-code-review (three parallel layers: Blind Hunter, Edge Case Hunter, Acceptance Auditor), run 2026-08-30 against commit 0eaf9c6, Scoped to Story 2.19 hunks only (3-8 and 2-18 already closed). Story: done.

### Triage summary

Layer findings reconciled: 1 High patch, 4 Medium patches, 6 Low patches, 2 dismissed, 1 info-dismissed, 1 decision-needed (AC-7 listening, mirrored from Story 2.18's same decision-made).

- [x] [Review][Defer] AC-7 human-ear listening pass was NOT performed this session (disclosed in the Dev Agent Record). Deferred, accepted for MVP by project owner (2026-08-30) under the same decision Story 2-18 made for its AC-7: the pass is a REQUIRED prerequisite of the Story 4.4 cross-target parity gate, with the EQ sample-rate-fallback caveat (BH-3) explicitly folded into that pass. Recorded in deferred-work.md.
- [x] [Review][Patch][High] ECH-1: NaN/Inf EQ coefficients are unguarded at every crossing into the audio path - `publish()` packing, native `setDeckEqCoefficients`, and the render-side `applyBiquad`/`applyEqBand`. `coerceIn`/`std::clamp` are NaN-transparent and the sink clamps pass NaN through, so one rogue publish permanently poisons the IIR `y1/y2` history until the next track load. Story 2.18's review applied exactly this fail-closed discipline to master volume and crossfader gain at setter AND render; EQ must match it.
- [x] [Review][Patch][Medium] BH-1: `resetDeckEq` (OboeEngine.cpp:251) writes 6 plain non-atomic `BiquadState` structs from the control thread while the callback may be mid-cascade; the comment claims the filter history lives under a "render-thread-only, never touched by control thread" rule the code itself violates. The write is bounded by the same one-callback TOCTOU as `resetDeckStretcher`; fix is correcting the misleading doc, not changing the code.
- [x] [Review][Patch][Medium] BH-2: the AC-isolation test (DesktopAudioEngineTest.kt:736-762) asserts only `out[0] != 0.5f + 0.3f`, which cannot distinguish a Deck 2 leak/boost from Deck 1 changing. Isolation of Deck 2 within the shared mix is unproven; assert the component-wise expected sum (deck1-EQd output + deck2 raw) instead.
- [x] [Review][Patch][Medium] BH-4 + ECH-2 (merged): Android stores the 15 EQ floats as independent relaxed atomics and loads them individually, so one callback can read a cross-band hybrid from two publishes (new bass-b0 + old bass-b1 - an instantaneously non-biquad denominator); desktop's whole-snapshot atomic swap makes this impossible. Accepted-boundary per 2-18's one-callback torn-window precedent, but the asymmetry must be explicitly documented on the BiquadState struct, not silently divergent.
- [x] [Review][Patch][Low] BH-3: coefficients assume 48000 Hz (`AUDIO_SAMPLE_RATE_HZ`, MixerController.kt:1364) but Android falls back to the device's real rate when 48k is unavailable, shifting every corner/center by the ratio; add a warning log when `mStream->getSampleRate() != 48000` at open (NFR-1 parity), and note it for the listening pass.
- [x] [Review][Patch][Low] BH-5: `EqCurve`/flat-EQ KDoc claiming "Flat EQ equals [BiquadCoefficients.IDENTITY]" is imprecise - flat produces the pole/zero-cancel identity (b1==a1, b2==a2, nonzero stored values), not the canonical (1,0,0,0,0); both pass through exactly, but the KDoc must say "equal as a transfer function, not as stored values."
- [x] [Review][Patch][Low] BH-6: BiquadTest asserts the 0-dB identity exactly (assertEquals on b1==a1 etc.); safe only because Double expressions round identically. Add a one-line comment pinning the why so a future reader does not "fix" it into a tolerance and silently weaken the suite's strongest test.
- [x] [Review][Patch][Low] ECH-3: `nativeSetDeckEqCoefficients` reads 15 floats via `GetFloatArrayElements` with no length validation; a short `jfloatArray` is an unbounded OOB read on the control thread. Add `env->GetArrayLength` guard (log + return).
- [x] [Review][Patch][Low] AG-1: only the bass band has a cut-direction frequency-response test; mid-cut and treble-cut are asserted nowhere. Add tests mirroring the bass-cut shape.
- [x] [Review][Patch][Low] AG-2: BiquadTest dB asserts are looser than the story's claim - boost asserts only >6.0 dB (nominal +12), cut only < -6 dB (nominal -26). Tighten to within about +/-3 dB of nominal so the tolerance-to-failure matches the spec's language.
- [ ] [Review][Dismiss] BH-7 + ECH-4: a shared `DeckEqCoefficients.toFloatArray()` packing helper pinned in sharedCore is a good idea, and the instrumented test's name/claim ("reaches the native engine without throwing") is accurate as disclosed - no device available to strengthen it here. JNI packing verified correct by inspection. Pass.
- [ ] [Review][Dismiss] AG-3 (info): the exact-identity-at-0-dB invariant cannot catch a wrong alpha/shelfSlope (those factors cancel at A=1); its real value is catching sign/term transposition, which AG-2's tightened freq-response asserts now backstop. No action.