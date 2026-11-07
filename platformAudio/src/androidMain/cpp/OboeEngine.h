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
    //
    // Per-field atomics avoid a data race with diagnostic readers. A live snapshot can still span
    // callbacks; exact multi-field observations require a quiescent stream.
    static constexpr int32_t kDiagSpikeSlots = 16;
    uint32_t diagSpikeCount() const { return mDiagSpikeCount.load(std::memory_order_acquire); }
    int64_t diagSpikeValue(int32_t slot, int32_t field) const {
        if (slot < 0 || slot >= kDiagSpikeSlots || field < 0 || field >= 4) return -1;
        return mDiagSpikes[static_cast<size_t>(slot)][static_cast<size_t>(field)].load(
                std::memory_order_relaxed);
    }
    /**
     * Story 5.15 diagnostics: {fedFrames, producedFrames, lookaheadFrames}. After priming,
     * (fed - lookahead) / produced approximates the input/output tempo ratio. `produced` is a
     * ledger coordinate re-anchored on tempo changes, not a lifetime output count. Live reads are
     * per-field snapshots; tests allow a callback's skew and measure actual position deltas too.
     */
    void stretchLedger(int32_t deckIndex, int64_t out[3]) const;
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

    // --- Story 7.4 (AD-29/AD-30/AD-31/AD-32/AD-33/AD-34): one whole committed blend program ---
    //
    // The platformAudio desktop twin of everything below is DesktopAudioEngine's
    // activateBlendProgram/resolveDeckProgram/mixDeckChunk blend path. This header stores the SAME
    // bounded record with fixed-capacity arrays (no allocation after construction, AD-14) and the
    // render callback evaluates it with the SAME hold/interpolate/hold gain semantics and the SAME
    // piecewise-constant EQ knot indexing, so the two targets cannot drift (AD-31 "sinks add no
    // normalisation"). Neither target normalises, validates or rescales: core already did.
    //
    // Precedence (AD-29/AD-34) is identical to desktop: while a deck has an entry in the activated
    // program, its render-side gain/EQ come from the program unless the matching ownership-mask bit
    // is set, in which case the deck's ordinary per-field channels (the envelope setter above and
    // the EQ coefficients above) are used INSTEAD of (never multiplied by) the program's curve.
    // A deck absent from the program keeps the pre-7.4 behaviour byte-for-byte (AC-5), which is why
    // every existing per-field setter above is deliberately untouched.

    /** AD-29 bound: a blend's gain polyline can never exceed this many knots (GainPolyline parity). */
    static constexpr int32_t kMaxGainKnots = 64;
    /** AD-31 bound: one EQ band's knot table can never exceed this many knots (EqBandCurve parity). */
    static constexpr int32_t kMaxEqKnots = 512;
    /** Bass, mid, treble - the same order as the deck EQ chain and the 15-float setter above. */
    static constexpr int32_t kBlendEqBands = 3;
    /** Per-deck metadata stride handed to setBlendProgram (see the layout in OboeEngineJni.cpp). */
    static constexpr int32_t kBlendDeckMetaStride = 16;
    /** Width of the one-call feedback record returned by readBlendFeedback (indices 0..9). */
    static constexpr int32_t kBlendFeedbackFields = 10;

    // AD-34 ownership-mask bits (BlendControl order: GAIN, EQ_BASS, EQ_MID, EQ_TREBLE).
    static constexpr int32_t kBlendOwnedGain = 1 << 0;
    static constexpr int32_t kBlendOwnedEqBass = 1 << 1;
    static constexpr int32_t kBlendOwnedEqMid = 1 << 2;
    static constexpr int32_t kBlendOwnedEqTreble = 1 << 3;

    /**
     * AD-29/AD-32: activates ONE whole program in a single control-thread call. The record is
     * published by whole-record double buffering: the control thread always fills the buffer the
     * render side is NOT reading and then flips one atomic index, so a render callback either sees
     * the previous revision or the new one - never a mixture, never a partially written record, and
     * with no retry loop or consistency bookkeeping on the audio thread (AD-14). Both buffers are
     * allocated once at construction and never freed, so a callback that captured the previous
     * index keeps a valid record for its whole duration. Nothing here validates musical content -
     * core already did - only the structural capacity this fixed storage can hold; a structural
     * problem is refused (returns false) rather than silently truncated.
     *
     * Review decision D1 (2026-11-07, owner-confirmed): the 2-knot gain minimum is INTENTIONAL -
     * a constant gain is expressed as two identical knots, and the compiled programs always
     * carry start + end, so the minimum matches the contract rather than supporting a
     * single-knot encoding.
     *
     * @param deckMeta per deck (stride kBlendDeckMetaStride):
     *   [0] sourceGeneration, [1] sourceOriginFrames, [2] audibleOriginFrames, [3] reserved,
     *   [4] ownedMask, [5] gainKnotCount, [6..8] eqKnotCount[bass,mid,treble],
     *   [9..11] eqStartFrame[bass,mid,treble], [12..14] eqIntervalFrames[bass,mid,treble],
     *   [15] reserved.
     * @param gainFrames per deck: kMaxGainKnots slots (the first gainKnotCount are meaningful).
     * @param gainValues per deck: kMaxGainKnots slots, the same knot order.
     * @param eqCoefficients per deck: kBlendEqBands * kMaxEqKnots * 5 floats
     *   (band-major, then knot, then b0,b1,b2,a1,a2 - the same 5-float order as the existing setter).
     */
    bool setBlendProgram(
            int64_t revision,
            int32_t gateDeckIndex,
            int64_t gateFrameInclusive,
            int32_t deckCount,
            const int32_t *deckIndices,
            const int64_t *deckMeta,
            const int64_t *gainFrames,
            const float *gainValues,
            const float *eqCoefficients);

    /** Withdraws the whole record (revision 0 = none). Every deck then latches its last evaluated
     *  gain/EQ once (AD-32), exactly like DesktopAudioEngine's whole-record withdrawal. */
    void clearBlendProgram();

    /**
     * AD-33: one call returning this deck's WHOLE feedback record - values captured in the SAME
     * render callback, never stitched together from per-field getters. Returns false when the deck
     * has no evidence (no program ever adopted for it).
     *
     * out[0] revision, [1] sourceGeneration, [2] sourceOriginFrames, [3] audibleOriginFrames,
     * [4] audiblePositionFrames, [5] sourcePositionFrames (-1 = absent), [6] rateEpoch raw float
     * bits, [7] releaseFrame (-1 = still held / no gate), [8] BlendOutcome ordinal,
     * [9] completedAtFrame (-1 = not completed).
     */
    bool readBlendFeedback(int32_t deckIndex, int64_t out[kBlendFeedbackFields]) const;

    /** AD-30: this deck's decode-source continuity generation (bumped on load/seek/clear/rebind/
     *  restart, never on pause/resume). Control reads it once before compiling a blend. */
    int64_t deckSourceGeneration(int32_t deckIndex) const;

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
    std::atomic<uint32_t> mDiagSpikeCount{0};
    std::array<std::array<std::atomic<int64_t>, 4>, kDiagSpikeSlots> mDiagSpikes{};
    std::atomic<int64_t> mDiagFedCallbacks{0};
    std::atomic<int64_t> mDiagOverBudgetFed{0};
    std::atomic<int64_t> mDiagOverBudgetNoFeed{0};
    // Control-thread only, before requestStart(): no writer can retain a previous run's rows.
    void clearDiagSpikes() {
        mDiagSpikeCount.store(0, std::memory_order_relaxed);
        for (auto &slot : mDiagSpikes) {
            for (auto &field : slot) field.store(0, std::memory_order_relaxed);
        }
    }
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
    // Defensive native range (Story 5.15). sharedCore normally supplies 0.9091..1.1112;
    // native regression tests also exercise 0.75 and 1.5. Reject non-finite values and clamp
    // positive finite values here before ledger arithmetic or SoundTouch's tempo division.
    static constexpr float kMinCommittedTempo = 0.25f;
    static constexpr float kMaxCommittedTempo = 4.0f;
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
    //     lookahead = max(kStretchLookaheadFrames, SoundTouch initial input requirement)
    //     owed = ceil(producedFrames * T) + lookahead - fedFrames
    //
    // PRECONDITION (review patch): that identity only holds for ONE constant T, because `produced`
    // is cumulative since the last reset. Held across a tempo change it re-prices history by
    // `produced * (T1 - T0)`: upward that is a phantom debt repaid into the FIFO (latency drift, and
    // `FIFOSampleBuffer::ensureCapacity` allocating on the real-time thread - AD-14), downward it
    // makes `owed` permanently negative, i.e. a silent deck with no underrun counted. `stretchRead`
    // therefore RE-ANCHORS `produced` against the processor's actual pending frames at each change:
    //     buffered := unprocessedInput + readyOutput * T_new
    //     produced := round((fed - buffered) / T_new)
    // This prices ONLY the queued output at the new tempo, never the played history. Substituting
    // the nominal lookahead for `buffered` is insufficient: queued output was made at T_old and
    // TDStretch's input batch requirement changes with tempo. The lookahead is at least 4800 frames
    // and at least SoundTouch's reported initial input requirement; the same feed cap repays any
    // shortfall. Between changes the feed follows T times the output rate. The ledger coordinate
    // may be negative if repriced queued output exceeds lifetime input; audible position never is
    // re-anchored. This is the frame-space counterpart to desktop's pacing epoch (Story 5.14).
    // Render-thread accounting; resetDeckStretcher clears it (live-reset race: deferred 5.15-W3).
    static constexpr int64_t kStretchLookaheadFrames = 4800; // ~100 ms floor; desktop nominal value
    // At sharedCore's max tempo (~1.1112), a 4096-frame read plus the fresh-prime slice needs
    // ceil(4096 * 1.1112) + 1024 = 5576 frames. The test's 1.5 tempo needs at most 7168 for the
    // same case. Both fit here; larger native ratios or an audible re-engagement use multiple
    // staging passes within the same per-read feed cap.
    static constexpr int32_t kStretchStagingFrames = 4096 * 2;
    // How much input a SINGLE stretchRead call may take beyond its steady-state need
    // (ceil(maxFrames * tempo)). This is the RT-cost guard, not a musical constant: the stream used
    // to run this engine at 96-frame bursts (192-frame buffer, a 4 ms deadline on the Fold7) and
    // the pre-buffer control measured max 8.599 ms, 352/13,102 callbacks over that 4 ms budget,
    // and 217 xRuns. This cap spreads lookahead repayment; it does not bound SoundTouch's
    // periodic bulk-pass cost, which still needs the larger output buffer. The cap is per CALL;
    // the jog path calls stretchRead more than once per callback, so its effective per-callback
    // ceiling is higher (deferred, 5.15-W1).
    static constexpr int64_t kStretchFeedBurstFrames = 512;
    // Extra input per read while a fresh load primes silently. Prime duration and discarded head
    // depend on callback size, tempo and FIFO output; the 768-frame SINK buffer is not the callback
    // size. Neither the old ~10 ms claim nor a fixed ~45-50 ms estimate is measured evidence.
    static constexpr int64_t kStretchPrimeBurstFrames = 1024;
    std::array<std::vector<float>, kMaxDecks> mStretchInput; // sized once, in the constructor
    // Plain render-side accounting (control-side reset caveat above); read-side atomic mirrors below.
    std::array<int64_t, kMaxDecks> mStretchFedFrames{};
    std::array<int64_t, kMaxDecks> mStretchProducedFrames{};
    // The tempo `mStretchProducedFrames` is currently priced in. 0 = no ledger yet (fresh reset).
    // A mismatch with the committed tempo triggers the frame-space re-anchor described above.
    std::array<float, kMaxDecks> mStretchLedgerTempo{};
    // Read-side mirror of the ledger for stretchLedger()/JNI (diagnostics + tests only).
    std::array<std::atomic<int64_t>, kMaxDecks> mDiagStretchFedFrames{};
    std::array<std::atomic<int64_t>, kMaxDecks> mDiagStretchProducedFrames{};
    std::array<std::atomic<int64_t>, kMaxDecks> mDiagStretchLookaheadFrames{};
    // Prime state is reset with the stretcher. The initial mute decision is revoked as soon as
    // the deck outputs audio (including at unity). The separate ever-sounded flag survives seeks;
    // only clearDecodedTrackSource/stop clear it. Atomic because those boundaries are control-side.
    std::array<int8_t, kMaxDecks> mStretchPrimeDecided{};
    std::array<int8_t, kMaxDecks> mStretchMuteUntilPrimed{};
    std::array<int8_t, kMaxDecks> mStretchPrimed{};
    std::array<std::atomic<bool>, kMaxDecks> mStretchEverSounded{};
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

    // --- Story 7.4 (AD-29/AD-30/AD-31/AD-32/AD-33/AD-34): whole committed blend program ---
    //
    // PUBLISHED RECORD (control-thread writer, render-thread reader, whole-record double buffered).
    // Two complete copies live here; setBlendProgram() fills the one the render side is NOT reading
    // and then flips mBlendPublished with a release store. The render callback reads that index once
    // per callback and uses the resulting buffer for its whole duration, so it never observes a
    // half-written revision and never needs a retry loop (AD-14). Capacity is fixed and validated at
    // the crossing: over-capacity input is refused, never truncated (AD-29).
    struct BlendProgramRecord {
        int64_t revision = 0;                 // 0 = no program
        int32_t gateDeck = -1;                // -1 = no release gate
        int64_t gateFrameInclusive = 0;
        int32_t deckCount = 0;
        std::array<int32_t, kMaxDecks> deckIndices{{-1, -1}};
        std::array<std::array<int64_t, kBlendDeckMetaStride>, kMaxDecks> meta{};
        std::array<std::array<int64_t, kMaxGainKnots>, kMaxDecks> gainFrames{};
        std::array<std::array<float, kMaxGainKnots>, kMaxDecks> gainValues{};
        // band-major, then knot, then the fixed 5-float b0,b1,b2,a1,a2 order.
        std::array<std::array<std::array<float, 5>, kMaxEqKnots * kBlendEqBands>, kMaxDecks> eqCoefficients{};
    };
    std::array<BlendProgramRecord, 2> mBlendPrograms{};
    std::atomic<int32_t> mBlendPublished{0};
    /** Control-thread-only mirror of what it last published (revisions match mBlendPrograms' active). */
    BlendProgramRecord &blendWriteBuffer() {
        return mBlendPrograms[static_cast<size_t>(mBlendPublished.load(std::memory_order_relaxed) ^ 1)];
    }

    /**
     * AD-30/AD-32: per-deck render-side adoption state. Written ONLY by the render thread
     * (resolveDeckProgram / the chunk body), plus the control-side rese||t on a genuine source
     * discontinuity (resetBlendStateForSourceChange, called after the deck's using-flag is cleared -
     * the same accepted one-callback TOCTOU this class documents for the stretcher/EQ resets).
     */
    struct DeckBlendState {
        int64_t revision = 0;             // adopted program revision (0 = none)
        int64_t programGeneration = 0;
        int64_t sourceOrigin = 0;
        int64_t audibleOrigin = 0;
        float rateEpoch = 1.0f;
        int64_t releasedFrame = -1;       // -1 = still held (or never gated)
        int64_t completedFrame = -1;
        int32_t lastOutcome = 0;          // BlendOutcome.NOT_READY ordinal
        bool latchActive = false;
        float latchGain = 1.0f;
        // Latched per-band coefficients (identity = 1,0,0,0,0) so a cancelled blend never reverts a
        // faded deck to the user's value mid-fade (AD-32).
        std::array<std::array<float, 5>, kBlendEqBands> latchEq{{
            {{1.0f, 0.0f, 0.0f, 0.0f, 0.0f}},
            {{1.0f, 0.0f, 0.0f, 0.0f, 0.0f}},
            {{1.0f, 0.0f, 0.0f, 0.0f, 0.0f}},
        }};
    };
    std::array<DeckBlendState, kMaxDecks> mDeckBlend{};

    // AD-30: decode-source continuity generation per deck. Control reads it before compiling; a
    // mismatch at activation (or at adoption time) invalidates the program. Bumped on load, clear,
    // seek and engine stop - never on pause/resume, tempo change, jog or a new revision.
    std::array<std::atomic<int64_t>, kMaxDecks> mDeckSourceGeneration{};

    /** AD-33: published feedback records, one seqlock per deck (fixed-width primitive writes only).
     *  Wrapped in a struct so the fields can be plain (the seqlock orders them) while the version
     *  stays atomic. */
    struct BlendFeedbackSlot {
        std::atomic<uint32_t> seq{0};
        std::array<int64_t, kBlendFeedbackFields> fields{};
        std::atomic<bool> valid{false};
    };
    std::array<BlendFeedbackSlot, kMaxDecks> mBlendFeedback{};

    static bool blendOutcomeIsTerminal(int32_t outcome);
    /** AD-33: fixed-precedence outcome latch - a terminal outcome is never overwritten. */
    void recordBlendOutcome(int32_t deck, int32_t outcome);
    /** AD-33: writes this deck's whole evidence record (one seqlock write, no allocation). */
    void publishBlendFeedback(int32_t deck);
    /** AD-32: latch the last evaluated gain/EQ and report CANCELLED once. Render-thread only. */
    void latchCancelledBlend(int32_t deck, int64_t revision);
    /** AD-29/AD-30/AD-32: adoption / staleness / cancellation for one deck. Render-thread only. */
    const BlendProgramRecord *resolveDeckProgram(int32_t deck, const BlendProgramRecord *program);
    /** AD-30: forget every blend fact that described this deck's previous stream. */
    void resetBlendStateForSourceChange(int32_t deck);
    /** AD-29 parity with sharedCore's GainPolyline.gainAt (hold/interpolate/hold). [cursor] is
     *  advanced monotonically so a whole chunk costs O(frames + knots), not O(frames * knots). */
    static float gainPolylineAt(const int64_t *frames, const float *gains, int32_t count, int64_t frame, int32_t &cursor);
    /** AD-31: one band's precomputed curve applied over the chunk, in knot-sized segments. */
    void applyEqBandCurve(int32_t deck, int32_t band, const BlendProgramRecord &record, int32_t recordIndex,
                          int64_t startPosition, float *target, int32_t outFrames);
    /** AD-31: one band of fixed 5-float coefficients applied over [fromFrame, outFrames). */
    void applyEqBandFixed(int32_t deck, int32_t band, const float *coefficients5, float *target,
                          int32_t outFrames, int32_t fromFrame);
    /** The render-side per-channel biquad state for one band of one deck. */
    std::array<BiquadState, 2> &eqStateFor(int32_t deck, int32_t band);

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
     *  starvation - only the caller's raw ring read can prove starvation (see stretchRead).
     *  stretchRead applies its single validated tempo before any feed/drain pass. */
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
