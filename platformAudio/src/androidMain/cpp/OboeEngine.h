#pragma once

#include <array>
#include <atomic>
#include <memory>
#include <vector>

#include <oboe/Oboe.h>
#include <SoundTouch.h>

namespace ocbp {

// A trivial stand-in for the Story 2.1 test-tone source. tryRead() reports
// whether a full block of frames was available, matching the boolean-return
// shape a real ring buffer needs. For this synthetic test signal it always
// has data ready.
class RingBufferStub {
public:
    // Fills `interleaved` with `numFrames` frames of a sine wave at the given
    // amplitude/frequency, duplicating each sample across `channels` channels
    // (Story 2.10: writes directly in interleaved-stereo form so the tone path
    // needs no separate mono intermediate on the real-time stack). Advances
    // `phase` in place. Returns true if data was available (always true for
    // this synthetic stub).
    bool tryRead(float *interleaved, int32_t numFrames, double &phase, float amplitude, double phaseIncrement, int32_t channels) const;
};

// Lock-free single-producer/single-consumer ring buffer of interleaved
// stereo float frames (Story 2.3, AD-13). This is Android's real-time reader
// twin of platformAudio's Kotlin `DecodeRingBuffer` (desktop) - the
// architectural fork Story 2.1 established (Android's real-time thread is
// native C++, so its ring buffer must be native too; a Kotlin ring buffer
// would need a per-callback JNI crossing to read, which AD-14 forbids).
// tryWrite() is called from the control/IO thread (a Deck's decode-ahead
// loop, via JNI); tryRead() is called from onAudioReady (the real-time
// thread). Fixed capacity, no allocation after construction.
class DecodeRingBuffer {
public:
    explicit DecodeRingBuffer(int32_t capacityFrames, int32_t channels = 2);

    int32_t tryWrite(const float *frames, int32_t count);
    int32_t tryRead(float *out, int32_t count);
    // Story 5.13: offset variant (desktop DecodeRingBuffer.tryRead parity) - writes frames
    // starting at [outOffsetFrames], so the jog tape staging can head a read after already-
    // produced frames without a temporary copy.
    int32_t tryRead(float *out, int32_t outOffsetFrames, int32_t count);
    void clear();

private:
    int32_t availableToRead() const;

    std::vector<float> mBuffer;
    int32_t mCapacity;
    int32_t mChannels;
    std::atomic<int32_t> mWriteIndex{0};
    std::atomic<int32_t> mReadIndex{0};
};

// Real-time output engine backing platformAudio's Android AudioEnginePort
// implementation (Story 2.1; Story 2.3 adds real per-deck decoded playback).
// Owns:
//   - the master frame clock (AD-20): a monotonic frame counter advanced only
//     inside onAudioReady, never by any other thread.
//   - a synthetic test-signal generator (sine wave via RingBufferStub) and, as
//     of Story 2.3, per-deck decode-ahead DecodeRingBuffers - the test tone is
//     used only while NO deck has its decoded source engaged (Story 2.1's soak
//     harness keeps working unchanged); otherwise every engaged deck's ring is
//     read and the results are mixed together (Story 2.10 two-deck support).
//
// Story 2.10: the four decoded-source control methods are deck-scoped by an
// integer deck index (0/1, from Kotlin's DeckId -> 0/1 mapping), each with its
// own ring buffer and per-deck active/paused flags, so deck 1 and deck 2 can
// both be live at once and one can be paused/cleared without touching the
// other. [kMaxDecks] is 2 - exactly the product's two physical deck slots.
//
// AD-14 discipline: onAudioReady never allocates, never blocks, never calls a
// JNI/platform API. It only performs atomic loads of control-published values
// and writes samples into the buffer Oboe already allocated for this callback.
class OboeEngine : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
public:
    static constexpr int32_t kMaxDecks = 2;

    OboeEngine();

    oboe::Result start();
    void stop();

    // Diagnostic-only lifecycle: configure while stopped; read ONLY after stop joins callback.
    void configureDiagnosticCapture(int32_t frames);
    bool diagnosticQuiescent() const { return !mStream && mDiagnosticCallbacks.load(std::memory_order_acquire) == 0; }
    const std::vector<float>& diagnosticPcm() const { return mDiagnosticPcm; }
    int32_t diagnosticFrames() const { return mDiagnosticFrames; }
    int64_t diagnosticOverflow() const { return mDiagnosticOverflow; }
    int64_t diagnosticStart() const { return mDiagnosticStart; }
    int64_t diagnosticFirst(int32_t deck) const { return mDiagnosticFirst[deck]; }
    int64_t diagnosticPosition(int32_t deck) const { return mDiagnosticPosition[deck]; }

    // Story 5.15 diagnostics: how long the real-time callback actually takes, and how often it
    // overruns the stream's own buffer period. Used ONLY to attribute sink xRuns (our work vs. the
    // OS descheduling the thread); never consulted for musical timing (AD-20 untouched). The clock
    // read is the vDSO monotonic clock - a relaxed atomic per callback, no allocation, no locks.
    struct CallbackStats {
        int64_t count = 0;         // callbacks measured
        int64_t budgetNanos = 0;   // the stream's buffer period (0 = unknown)
        int64_t overBudget = 0;    // callbacks that took longer than the period
        int64_t maxNanos = 0;      // worst observed
        int64_t totalNanos = 0;    // sum, for a mean
    };
    CallbackStats callbackStats() const;
    /** Records one callback's wall duration; called at the END of onAudioReady (diagnostics only). */
    void recordCallbackDuration(int64_t startNanos, int64_t fedFrames, int64_t producedFrames);
    // Bounded, allocation-free ring of the LAST few over-budget callbacks, so a spike's shape is
    // visible without logging from the real-time thread: {callbackIndex, durationNanos, fedFrames,
    // producedFrames} per slot.
    static constexpr int32_t kDiagSpikeSlots = 16;
    std::array<std::array<int64_t, 4>, kDiagSpikeSlots> mDiagSpikes{};
    std::atomic<int32_t> mDiagSpikeCount{0};
    int32_t diagSpikeCount() const { return mDiagSpikeCount.load(std::memory_order_relaxed); }
    int64_t diagSpikeValue(int32_t slot, int32_t field) const { return mDiagSpikes[slot][field]; }
    std::atomic<int64_t> mDiagFedCallbacks{0};
    std::atomic<int64_t> mDiagOverBudgetFed{0};
    std::atomic<int64_t> mDiagOverBudgetNoFeed{0};
    int64_t diagFedCallbacks() const { return mDiagFedCallbacks.load(std::memory_order_relaxed); }
    int64_t diagOverBudgetFed() const { return mDiagOverBudgetFed.load(std::memory_order_relaxed); }
    int64_t diagOverBudgetNoFeed() const { return mDiagOverBudgetNoFeed.load(std::memory_order_relaxed); }

    // Control-thread setter - safe to call concurrently with onAudioReady
    // running on the real-time thread (relaxed atomic stores/loads only).
    // amplitude is clamped to [0, 1] so a bad control-thread value can never
    // produce an out-of-range/clipped-by-wraparound sample downstream.
    void setTestSignal(float amplitude, float frequencyHz);

    // Control/IO-thread calls (Story 2.3, deck-scoped Story 2.10): [deckIndex] selects which
    // deck's ring/flag to act on (clamped to the valid range defensively - a stray index must
    // never index out of bounds). pushDecodedFrames returns frames actually accepted.
    int32_t pushDecodedFrames(int32_t deckIndex, const float *frames, int32_t count);
    void useDecodedTrackSource(int32_t deckIndex);
    void clearDecodedTrackSource(int32_t deckIndex);
    // Story 2.3 review: pauses/resumes without draining the ring - resume continues exactly
    // where playback left off (Task 3's "PAUSED/STOPPED feed silence" requirement).
    void setDecodedSourcePaused(int32_t deckIndex, bool paused);
    // Story 5.1 (progress-bar seek): lightweight position reset for seek - same ring/position/
    // EQ/stretcher flush as clearDecodedTrackSource, but does NOT clear mUsingDecodedTrackSource
    // (the deck stays engaged through the reposition - the decode-ahead thread refills from the
    // new position without a full clear/re-engage cycle). Mirrors DesktopAudioEngine.kt's
    // seekResetDeckPosition exactly. Post-ship review fix: [audibleTargetFrame] resets
    // mAudibleFramesConsumed to the caller's already tempo-converted value (Kotlin side divides
    // by the committed tempo before crossing the JNI boundary) instead of an unconditional 0 -
    // otherwise the counter desyncs from the track's own beat-grid anchor for the rest of the
    // track after any seek (see AudioEnginePort.kt's KDoc for the full rationale).
    void seekResetDeckPosition(int32_t deckIndex, int64_t audibleTargetFrame);

    int64_t frameCount() const;
    int64_t underrunCount() const;
    // Story 5.15 (diagnostics): the two halves of underrunCount() split apart, so a control-thread
    // caller can tell THIS engine's starvation (a deck's decode-ahead ring could not supply what
    // the committed tempo owed) from AAudio's stream-level xRuns (the sink itself missed its
    // deadline). Both are named "underruns" but they live on opposite sides of the callback: only
    // a stub underrun can appear in a diagnostic PCM capture, and only an xRun can crackle on a
    // device while the captured PCM stays clean.
    int64_t stubUnderrunCount() const;
    int64_t streamXRunCount() const;
    // Story 2.13 (Prep D, AD-20): true render-side audible position for [deckIndex] - frames
    // actually read out of that deck's DecodeRingBuffer inside onAudioReady for real output.
    // See OboeEngine.cpp's onAudioReady for the exact advance site and DesktopAudioEngine.kt's
    // matching Kotlin implementation for the full cross-platform contract this mirrors.
    int64_t audiblePositionFrames(int32_t deckIndex) const;
    // Story 3.2 (AD-20): monotonic per-deck count of committed schedule targets whose frame that
    // deck's audible position has passed since the last reset - the control-thread-observable
    // "schedule slot closed" signal. Advanced ONLY inside onAudioReady (see the evaluation site
    // there); mirrors DesktopAudioEngine's DeckSource.completedScheduleTargets exactly.
    int32_t completedScheduleTargets(int32_t deckIndex) const;
    // Story 3.2: control-thread push of one deck's committed schedule (from OboeAudioEngine.publish,
    // a control-thread JNI crossing - never per-callback). Copies [count] targets (clamped to
    // kMaxScheduleTargets) into the deck's fixed storage, then release-stores base-then-size so
    // the real-time side only ever evaluates a fully-written array.
    void setDeckSchedule(int32_t deckIndex, int32_t baseCompletedTargets, const int64_t *targets, int32_t count);

    // --- Story 3.4, Task 5: per-deck SoundTouch tempo + transition envelope (control-thread
    // setters following the exact setDeckSchedule gate-store pattern; both are pushed from
    // OboeAudioEngine.publish, never called per-callback). ---

    // Commits [tempo] for [deckIndex]. A zero/negative or ~unity tempo (|t-1| < 1e-3) closes the
    // stretch gate - identity playback, processor untouched. Otherwise opens it; onAudioReady
    // applies setTempo lazily and routes ring reads through the processor.
    void setDeckTempo(int32_t deckIndex, float tempo);
    // Commits one deck's linear gain ramp (desktop GainRamp parity: before startFrame = hold
    // startGain, past endFrame = hold endGain — Story 3.10: a phase-rolled incoming fade-in must
    // sit at its own start gain (0, silent) through its pre-roll, never at identity). Gains clamped
    // to [0,1]; payload stored before the release-store gate so an active==true observer sees
    // consistent values.
    void setDeckEnvelope(int32_t deckIndex, int64_t startFrame, int64_t endFrame, float startGain, float endGain);
    // Revokes [deckIndex]'s envelope (identity gain again). Absent-map-entry revocation from
    // publish() lands here.
    void clearDeckEnvelope(int32_t deckIndex);

    // --- Story 2.18: master volume + per-deck crossfader gain (control-thread setters,
    // following the exact setDeckTempo/setDeckEnvelope gate-store pattern; both pushed from
    // OboeAudioEngine.publish, never called per-callback). ---

    // Commits the single final render-graph "master" stage gain, clamped to [0,1] (attenuation
    // only, no boost) — applied AFTER the two decks are summed, right before the sink.
    void setMasterVolume(float volume);
    // Commits [deckIndex]'s precomputed equal-power crossfader gain (CrossfaderCurve, the
    // Kotlin-side control-thread computation) — applied per-deck, BEFORE the mixer sum, combined
    // multiplicatively with that deck's transition envelope gain. Clamped to [0,1].
    void setDeckCrossfaderGain(int32_t deckIndex, float gain);

    // --- Story 5.13 (AD-25): per-deck jog rate-bend (control-thread setter; pushed from
    // OboeAudioEngine.publish, never per-callback). A committed bend drives the consumer-side
    // fractional resampler (see applyJogResample below). Same gate-store discipline as the
    // schedule/envelope/tempo setters; payload stored before the release-store gate. A bend with
    // durationFrames <= 0 or netShiftFrames == 0 is a no-op (revokes instead). ---
    void setDeckJogBend(int32_t deckIndex, int64_t startFrame, int64_t durationFrames, int64_t netShiftFrames);
    // Revokes [deckIndex]'s bend (identity resample rate again) — absent-map-entry revocation
    // from publish() lands here; a paused/stopped deck can never carry a stale bend. Unlike the
    // envelope, a jog bend is a RELATIVE rate offset, so pause deliberately revokes it.
    void clearDeckJogBend(int32_t deckIndex);

    // --- Story 2.19: per-deck 3-band EQ coefficients (control-thread setter; pushed from
    // OboeAudioEngine.publish, never called per-callback). The coefficient MATH (sqrt/cos/sin/pow)
    // lives ONLY in Kotlin (sharedCore's Biquad.kt/EqCurve.kt) - this is a plain data commit, no
    // trig on the C++ side at all. ---

    // Commits [deckIndex]'s 15 already-computed biquad coefficients (3 bands x 5 floats each,
    // fixed order: bass b0,b1,b2,a1,a2, then mid, then treble - see OboeEngineJni.cpp's
    // nativeSetDeckEqCoefficients for the JNI-side array contract). No gate flag needed (unlike
    // the envelope's revoke/absent concept): identity (b0=1,rest=0) is always a safe default, so
    // there is nothing to "revoke" - plain relaxed atomic stores, same accepted one-callback
    // torn-read window this codebase already tolerates elsewhere (schedule targets, envelope).
    // Review patch (Story 2.19, BH-4/ECH-2): note that the 15 floats are loaded INDIVIDUALLY, so
    // the torn window can span ACROSS BANDS within the same deck - one callback may read, e.g.,
    // new bass-b0 with old bass-b1, an instantaneously non-biquad denominator. Desktop avoids this
    // because its RenderSnapshot is swapped as one atomic reference. Self-corrects on the next
    // publish (sub-10ms) and every coefficient is fail-closed finite (ECH-1); re-evaluated at the
    // 4.4 parity gate if EQ + concurrent dragging ever shows artifacts, which is the known,
    // accepted cost of the single-header copy below.
    void setDeckEqCoefficients(int32_t deckIndex, const float *coefficients15);

    int32_t sampleRate() const;
    int32_t framesPerBurst() const;
    bool isUsingLowLatencyPath() const;

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream *stream, void *audioData, int32_t numFrames) override;
    void onErrorAfterClose(oboe::AudioStream *stream, oboe::Result error) override;

private:
    std::vector<float> mDiagnosticPcm; // empty/default-disabled; allocation is control-side only
    std::atomic<int32_t> mDiagnosticCallbacks{0};
    int32_t mDiagnosticFrames = 0;
    int64_t mDiagnosticOverflow = 0;
    int64_t mDiagnosticStart = -1;
    std::array<int64_t, 2> mDiagnosticFirst{{-1, -1}};
    std::array<int64_t, 2> mDiagnosticPosition{{-1, -1}};
    /** Story 2.10: bounds-guards the deck index from the JNI/Kotlin layer (a stray value must clamp, never index out of bounds). */
    int32_t clampedDeckIndex(int32_t deckIndex) const;

    std::shared_ptr<oboe::AudioStream> mStream;
    std::atomic<float> mAmplitude{0.0f};
    std::atomic<float> mFrequencyHz{0.0f};
    std::atomic<int64_t> mFrameCount{0};
    // Underrun policy (AD-13): incremented off the hot path's blocking-log
    // concern (a relaxed atomic increment is not a blocking call) whenever a
    // source reports no/partial data; underrunCount() also folds in the
    // stream's real xRun counter so all sources are visible to callers.
    std::atomic<int64_t> mStubUnderrunCount{0};
    // Story 5.15 diagnostics (see callbackStats above) - written by the real-time thread only.
    std::atomic<int64_t> mDiagCallbackCount{0};
    std::atomic<int64_t> mDiagCallbackOverBudget{0};
    std::atomic<int64_t> mDiagCallbackMaxNanos{0};
    std::atomic<int64_t> mDiagCallbackTotalNanos{0};
    std::atomic<int64_t> mDiagCallbackBudgetNanos{0};
    double mPhase = 0.0;
    // Written once on the control thread before the stream starts, then read
    // every callback on the real-time thread - atomic for consistency with
    // the rest of this class's cross-thread discipline (AD-14), even though
    // today's single start()-before-requestStart() ordering already makes
    // the plain-field version safe in practice.
    std::atomic<int32_t> mSampleRate{48000};
    std::atomic<bool> mUsingLowLatency{false};
    // Story 2.10: per-deck source state - each deck engages/pauses independently.
    std::array<std::atomic<bool>, kMaxDecks> mUsingDecodedTrackSource{};
    std::array<std::atomic<bool>, kMaxDecks> mDecodedSourcePaused{};
    RingBufferStub mRingBufferStub;
    std::array<DecodeRingBuffer, kMaxDecks> mDecodeRingBuffers;
    // Story 2.13 (Prep D, AD-20): advanced ONLY inside onAudioReady, by exactly the frames
    // genuinely read from that deck's ring (underrun-honest - a partial read never claims
    // audio that was not really there).
    std::array<std::atomic<int64_t>, kMaxDecks> mAudibleFramesConsumed{};
    // Story 3.2 (AD-20/AD-14): committed-schedule state per deck. Targets live in fixed-capacity
    // storage written once per publish by the control thread (setDeckSchedule); the real-time side
    // reads them only after the mScheduleSize release-store opens the gate, so onAudioReady never
    // allocates and never takes a lock. A mid-republish torn read by at most one callback can at
    // worst delay or advance a single slot closure - the same accepted TOCTOU shape Story 2.13
    // documented for its counters (disclosed, deliberately not over-synchronized).
    static constexpr int32_t kMaxScheduleTargets = 256;
    std::array<std::vector<int64_t>, kMaxDecks> mScheduleTargets;
    std::array<std::atomic<int32_t>, kMaxDecks> mScheduleBase{};
    std::array<std::atomic<int32_t>, kMaxDecks> mScheduleSize{};
    std::array<std::atomic<int32_t>, kMaxDecks> mCompletedScheduleTargets{};

    // --- Story 3.4, Task 5: per-deck SoundTouch time-stretch + transition envelope ---
    //
    // Same gate-store discipline as the schedule storage above: control-thread writers fill the
    // payload then release-store a gate; onAudioReady acquire-loads the gate and relaxed-loads
    // the payload. The accepted one-callback TOCTOU shape documented for mScheduleTargets applies
    // identically here (a torn read self-corrects on the next callback/publish).
    static constexpr float kIdentityTempoEpsilon = 1e-3f;
    // One processor per deck, constructed at engine init (48 kHz stereo - matches the stream
    // contract; AD-16's ~100 ms processing latency is internal FIFO, never musical-timing math).
    std::array<soundtouch::SoundTouch, kMaxDecks> mSoundTouch{};
    // Committed tempo per deck (0 = none/revoked); mStretchActive gates callback-side processing.
    std::array<std::atomic<float>, kMaxDecks> mDeckTempo{};
    std::array<std::atomic<int32_t>, kMaxDecks> mStretchActive{};
    // Last tempo actually applied via setTempo (NaN sentinel = reapply on next engagement).
    // Touched by the RT thread in stretchDeck and by control-thread resets AFTER the deck's
    // using-flag cleared (same one-callback window as above).
    std::array<std::atomic<float>, kMaxDecks> mAppliedTempo{};

    // --- Story 5.15 (AD-16): input pacing for the stretch engaged path ---
    //
    // At committed tempo T the processor turns input into output at 1/T, so a callback that must
    // EMIT framesThisCallback output frames has to be FED ceil(framesThisCallback * T) input
    // frames - strictly more than one callback's worth whenever T > 1. Feeding from (and receiving
    // into) the same one-callback buffer capped the supply at one callback, so at every T > 1 the
    // receive legitimately came up short and onAudioReady silence-filled the difference: content
    // was stretched correctly but playback stayed paced at the SOURCE tempo (measured on the Fold7:
    // 169.97 BPM audible under a 176 BPM lock, +772 ms per 16 bars). The supply therefore comes
    // from a per-deck staging buffer, sized once in the constructor, indexed by a ledger that is
    // the frame-space twin of DesktopAudioEngine's `inputOwedFrames - stretchProducerConsumedInput`
    // pacing (no wall clock involved - AD-20):
    //     owed = ceil(producedFrames * T) + kStretchLookaheadFrames - fedFrames
    // `produced` and `fed` only ever grow, so the ledger is driftless and self-correcting: it
    // repays exactly one ~100 ms FIFO lookahead (AD-16's processing latency; desktop parity with
    // STRETCH_LOOKAHEAD_FRAMES) on engagement, then feeds at exactly the output rate - never
    // draining the decode-ahead faster than real time, never letting the FIFO grow unbounded.
    // RENDER-THREAD-ONLY (same ownership as the jog staging below); resetDeckStretcher clears it.
    static constexpr int64_t kStretchLookaheadFrames = 4800; // ~100 ms at 48 kHz - desktop parity
    // Sized for one pass per callback up to tempo 2.0 (the widest committed tempo this engine has
    // ever been driven at: sharedCore's Command.TEMPO_MAX is 1.1112, the instrumented tempo test
    // drives 2.0). Beyond that stretchRead simply takes more than one pass. Sized this way so a
    // pass can always satisfy a full callback's owed input - a pass that could not would leave a
    // permanent per-callback input deficit that slowly drains the processor's FIFO into periodic
    // starvation (the exact failure mode this story fixes, at a reduced amplitude).
    static constexpr int32_t kStretchStagingFrames = 4096 * 2;
    // How much input a SINGLE callback may take beyond its steady-state need (ceil(maxFrames *
    // tempo)). This is the RT-cost guard, not a musical constant: AAudio runs this engine at
    // 96-frame bursts (192-frame buffer, 4 ms deadline on the Fold7) and TDStretch costs ~1.3 us per
    // input frame, so a callback that repaid the whole ~100 ms lookahead at once took 9.7 ms and
    // missed its deadline (measured) - a burst of silence in the output, heard as crackle. Capping
    // the extra slice keeps a feeding callback near ~0.9 ms worst case and repays a fresh
    // engagement's lookahead over a handful of callbacks instead (a short one-off prime, AD-16's
    // documented ~100 ms processing latency), never as a single spike.
    static constexpr int64_t kStretchFeedBurstFrames = 512;
    // Story 5.15 (first-beep fix): how much extra input a callback may take while a MUTED fresh
    // load primes its lookahead. Larger than the steady burst (the deck is silent, so the extra
    // ~1.4 ms of TDStretch work costs nobody anything and shortens the muted span to ~10 ms) but
    // still bounded well inside a low-latency callback period.
    static constexpr int64_t kStretchPrimeBurstFrames = 1024;
    std::array<std::vector<float>, kMaxDecks> mStretchInput; // sized once, in the constructor
    std::array<int64_t, kMaxDecks> mStretchFedFrames{};
    std::array<int64_t, kMaxDecks> mStretchProducedFrames{};
    // Story 5.15 (first-beep fix), RT-thread-only: whether this stretch engagement may hide its
    // prime behind silence (decided once per engagement) and whether the prime has completed.
    std::array<int8_t, kMaxDecks> mStretchPrimeDecided{};
    std::array<int8_t, kMaxDecks> mStretchMuteUntilPrimed{};
    std::array<int8_t, kMaxDecks> mStretchPrimed{};
    // Envelope fixed storage + gate.
    std::array<std::atomic<int32_t>, kMaxDecks> mEnvelopeActive{};
    std::array<std::atomic<int64_t>, kMaxDecks> mEnvStartFrame{};
    std::array<std::atomic<int64_t>, kMaxDecks> mEnvEndFrame{};
    std::array<std::atomic<float>, kMaxDecks> mEnvStartGain{};
    std::array<std::atomic<float>, kMaxDecks> mEnvEndGain{};

    // --- Story 2.18: master volume + per-deck crossfader gain. Identity defaults (1.0f) so a
    // process that never calls setMasterVolume/setDeckCrossfaderGain (e.g. a raw engine test)
    // behaves exactly as before this story — same "absent/unset = identity" convention as the
    // envelope/tempo state above and DesktopAudioEngine's RenderSnapshot defaults. ---
    std::atomic<float> mMasterVolume{1.0f};
    std::array<std::atomic<float>, kMaxDecks> mCrossfaderGain{{1.0f, 1.0f}};

    // --- Story 2.19: per-deck 3-band EQ ---
    //
    // COEFFICIENTS cross the control/audio boundary (control-computed via Kotlin's Biquad.kt,
    // published here as plain floats) - relaxed atomics, defaulting to the exact identity
    // (b0=1, rest=0), matching every other "absent/unset = identity" convention in this class.
    // Flat per-field arrays (not a struct-of-atomics) to match this class's existing style
    // (mEnvStartFrame/mEnvEndFrame/mEnvStartGain/mEnvEndGain are the same shape for one envelope).
    std::array<std::atomic<float>, kMaxDecks> mEqBassB0{{1.0f, 1.0f}};
    std::array<std::atomic<float>, kMaxDecks> mEqBassB1{};
    std::array<std::atomic<float>, kMaxDecks> mEqBassB2{};
    std::array<std::atomic<float>, kMaxDecks> mEqBassA1{};
    std::array<std::atomic<float>, kMaxDecks> mEqBassA2{};
    std::array<std::atomic<float>, kMaxDecks> mEqMidB0{{1.0f, 1.0f}};
    std::array<std::atomic<float>, kMaxDecks> mEqMidB1{};
    std::array<std::atomic<float>, kMaxDecks> mEqMidB2{};
    std::array<std::atomic<float>, kMaxDecks> mEqMidA1{};
    std::array<std::atomic<float>, kMaxDecks> mEqMidA2{};
    std::array<std::atomic<float>, kMaxDecks> mEqTrebleB0{{1.0f, 1.0f}};
    std::array<std::atomic<float>, kMaxDecks> mEqTrebleB1{};
    std::array<std::atomic<float>, kMaxDecks> mEqTrebleB2{};
    std::array<std::atomic<float>, kMaxDecks> mEqTrebleA1{};
    std::array<std::atomic<float>, kMaxDecks> mEqTrebleA2{};

    // Per-channel filter MEMORY (x[n-1], x[n-2], y[n-1], y[n-2]) - render-thread-only, NEVER
    // touched by the control thread (unlike the coefficients above), so plain (non-atomic)
    // fields, matching mPhase's existing precedent. Index 0 = left channel, 1 = right channel.
    // Reset to {0,0,0,0} in clearDecodedTrackSource (Story 2.19 AC-6).
    struct BiquadState {
        float x1 = 0.0f;
        float x2 = 0.0f;
        float y1 = 0.0f;
        float y2 = 0.0f;
    };
    std::array<std::array<BiquadState, 2>, kMaxDecks> mEqBassState{};
    std::array<std::array<BiquadState, 2>, kMaxDecks> mEqMidState{};
    std::array<std::array<BiquadState, 2>, kMaxDecks> mEqTrebleState{};

    // --- Story 5.13 (AD-25): per-deck jog rate-bend state ---
    //
    // COMMITTED bend (control-thread setters, gate-store like the envelope): the payload fields
    // are stored before the release-store of mJogActive, so an observer that acquire-observes
    // active==1 sees consistent values. Absent/revoked = identity (rate 1).
    std::array<std::atomic<int32_t>, kMaxDecks> mJogActive{};
    std::array<std::atomic<int64_t>, kMaxDecks> mJogStartFrame{};
    std::array<std::atomic<int64_t>, kMaxDecks> mJogDurationFrames{};
    std::array<std::atomic<int64_t>, kMaxDecks> mJogNetShiftFrames{};
    // Seqlock version for the jog-bend payload (review patch, 5.13): the release-gate above only
    // orders a 0->1 transition, so a RE-ANCHOR (active already 1) gave the render thread no ordering
    // and it could read a torn (start, duration, netShift) triple. The control thread bumps this
    // odd-before / even-after; the render side retries a bounded number of times on an odd or
    // mismatched read (never an unbounded spin - AD-14).
    std::array<std::atomic<uint32_t>, kMaxDecks> mJogSeq{};
    static constexpr int kJogSeqRetries = 8;
    // RENDER-THREAD-ONLY staging (never touched by the control thread; mirrors DesktopAudioEngine's
    // per-DeckSource jog fields). Fixed-size, no allocation on the audio path (AD-14). mJogReadPos
    // is the fractional read position (its integer part indexes mJogTape); mJogStartAbsFrame is the
    // absolute audible frame at mJogTape[0], advanced by compaction so `start + floor(readPos)` is
    // the true post-stretch tape position (AC-4). mJogEngaged = reading through the resampler.
    static constexpr int32_t kJogTapeBlockFrames = 256;
    static constexpr int32_t kJogTapeCapacityFrames = kJogTapeBlockFrames + 4;
    std::array<std::array<float, kJogTapeCapacityFrames * 2>, kMaxDecks> mJogTape{};
    std::array<int32_t, kMaxDecks> mJogTapeLen{};
    std::array<double, kMaxDecks> mJogReadPos{};
    std::array<int64_t, kMaxDecks> mJogStartAbsFrame{};
    std::array<bool, kMaxDecks> mJogEngaged{};
    std::array<bool, kMaxDecks> mJogRingDry{};
    // The rate law is keyed on OUTPUT frames elapsed since the bend's onset (the memlog's "integrated
    // against the deck's audible output frames"), so the integral of (rate-1) over the window is
    // exactly netShiftFrames (AC-1) and the profile starts at unity at every onset/re-anchor (AC-4).
    // These four mirror DesktopAudioEngine's DeckSource.jogOutPos/jogBendApplied exactly.
    std::array<int64_t, kMaxDecks> mJogOutPos{};
    std::array<int64_t, kMaxDecks> mJogAppliedStart{};
    std::array<int64_t, kMaxDecks> mJogAppliedDuration{};
    std::array<int64_t, kMaxDecks> mJogAppliedNetShift{};

    /** Story 2.19: evaluates the Direct-Form-I difference equation for one sample through one
     *  band's filter, mirroring `BiquadState.process()` in sharedCore's `Biquad.kt` EXACTLY -
     *  keep both in sync if this ever changes. Static + pure; the only mutation is to [state]. */
    static float applyBiquad(BiquadState &state, float b0, float b1, float b2, float a1, float a2, float input);

    /** Story 2.19: zeroes all 3 bands x 2 channels of filter memory for [deckIndex] (AC-6). */
    void resetDeckEq(int32_t deckIndex);

    /** Story 3.4: empties the deck's SoundTouch FIFOs and forces a fresh setTempo on next
     *  engagement. Callers clear the deck's using-flag FIRST (one-callback TOCTOU, disclosed). */
    void resetDeckStretcher(int32_t deckIndex);
    /** Story 3.4: routes one chunk through the deck's processor; returns OUTPUT frames written
     *  to [output] (<= maxFrames). [input] and [output] must NOT alias: the engaged path feeds
     *  more than one callback's worth of input (Story 5.15). A short receive is FIFO latency, not
     *  starvation - only the caller's raw ring read can prove starvation (see stretchRead). */
    int32_t stretchDeck(int32_t deckIndex, const float *input, int32_t framesIn, float *output, int32_t maxFrames);
    /** Story 5.15: one callback's (or one jog-tape block's) worth of stretched audio, fed from the
     *  deck's decode-ahead ring at the ledger rate above. [rawFramesOut] is how many INPUT frames
     *  were taken; [ringDryOut] is the honest starvation signal (the ring could not supply what the
     *  committed tempo owed). [primingOut] is true while the processor cannot yet deliver a
     *  continuous buffer (see the first-beep fix in the .cpp). Never allocates, never blocks (AD-14). */
    int32_t stretchRead(int32_t deckIndex, float *output, int32_t maxFrames, int32_t &rawFramesOut, bool &ringDryOut, bool &primingOut);
    /** Story 3.4 / Story 3.10: desktop GainRamp.gainAt parity (hold startGain before startFrame,
     *  linear between, hold endGain past endFrame; degenerate span falls back to endGain). Static +
     *  pure so the callback does pure index math only (AD-14). */
    static float envelopeGainAt(int64_t position, int64_t startFrame, int64_t endFrame, float startGain, float endGain);

    // --- Story 5.13 (AD-25): per-deck jog rate-bend resampler (render-thread-only state below) ---

    /** Story 5.13: half-sine bend rate law - the SYNCHRONIZED C++ port of sharedCore's
     *  `JogBendMath.rateAt` (keep both in sync). Before/at-or-past the window, or on a degenerate
     *  span, returns unity. `rate = 1 + A·sin(π·s)` with `A = netShiftFrames·π/(2·durationFrames)`;
     *  ∫(rate−1) over the window equals netShiftFrames exactly. Static + pure (AD-14). */
    static float jogRateAt(int64_t frame, int64_t startFrame, int64_t durationFrames, int64_t netShiftFrames);

    /** Story 5.13: reads one block of the deck's pre-EQ "tape" (raw decode ring, then through the
     *  deck's stretcher when active) into [out] at [outOffsetFrames]. Sets [mJogRingDry] as the
     *  honest starvation signal (identity: a short ring read; stretch: an empty decode-ahead).
     *  Mirrors DesktopAudioEngine.routeThroughStretcher's role as the jog tape source. */
    int32_t produceJogTape(int32_t deckIndex, float *out, int32_t outOffsetFrames, int32_t maxFrames);

    /** Story 5.13: compacts the deck's jog tape (drops the consumed integer prefix, advancing the
     *  absolute-frame anchor) then pulls one block. Preserves the sub-frame interpolation phase. */
    void refillJogTape(int32_t deckIndex);

    /** Story 5.13: engages the jog path for [deckIndex] - resets staging state and anchors the
     *  absolute-frame origin to the deck's current audible position. */
    void engageJog(int32_t deckIndex);

    /** Story 5.13: clears the deck's jog staging state on stop/restart/clear/seek. */
    void resetJogState(int32_t deckIndex);

    /** Story 5.13: consumes [frames] output frames from the deck's jog tape at the bend rate,
     *  writing them to [target]; sets [tapeAdvanceOut] to the fractional-rate tape consumed (the
     *  audible-counter advance, AC-4). Returns OUTPUT frames produced (short only on starvation). */
    int32_t applyJogResample(int32_t deckIndex, float *target, int32_t frames, int64_t &tapeAdvanceOut);

    /** Story 5.13: lossless handoff back to the plain read path the chunk after a bend is revoked -
     *  any carry heads this chunk, the rest comes from a normal read. Returns OUTPUT frames. */
    int32_t drainAndDisengageJog(int32_t deckIndex, float *target, int32_t frames);
};

} // namespace ocbp
