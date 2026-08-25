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

    int64_t frameCount() const;
    int64_t underrunCount() const;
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
    // Commits one deck's linear gain ramp (desktop GainRamp parity: before startFrame = identity,
    // past endFrame = hold endGain). Gains clamped to [0,1]; payload stored before the release-
    // store gate so an active==true observer sees consistent values.
    void setDeckEnvelope(int32_t deckIndex, int64_t startFrame, int64_t endFrame, float startGain, float endGain);
    // Revokes [deckIndex]'s envelope (identity gain again). Absent-map-entry revocation from
    // publish() lands here.
    void clearDeckEnvelope(int32_t deckIndex);

    int32_t sampleRate() const;
    int32_t framesPerBurst() const;
    bool isUsingLowLatencyPath() const;

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream *stream, void *audioData, int32_t numFrames) override;
    void onErrorAfterClose(oboe::AudioStream *stream, oboe::Result error) override;

private:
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
    // Envelope fixed storage + gate.
    std::array<std::atomic<int32_t>, kMaxDecks> mEnvelopeActive{};
    std::array<std::atomic<int64_t>, kMaxDecks> mEnvStartFrame{};
    std::array<std::atomic<int64_t>, kMaxDecks> mEnvEndFrame{};
    std::array<std::atomic<float>, kMaxDecks> mEnvStartGain{};
    std::array<std::atomic<float>, kMaxDecks> mEnvEndGain{};

    /** Story 3.4: empties the deck's SoundTouch FIFOs and forces a fresh setTempo on next
     *  engagement. Callers clear the deck's using-flag FIRST (one-callback TOCTOU, disclosed). */
    void resetDeckStretcher(int32_t deckIndex);
    /** Story 3.4: routes one chunk through the deck's processor; returns OUTPUT frames written
     *  to [target] (<= maxFrames). A short receive is FIFO latency, not starvation. */
    int32_t stretchDeck(int32_t deckIndex, float *target, int32_t framesIn, int32_t maxFrames);
    /** Story 3.4: desktop GainRamp.gainAt parity (identity before startFrame, linear between,
     *  hold endGain past endFrame; degenerate span falls back to endGain). Static + pure so the
     *  callback does pure index math only (AD-14). */
    static float envelopeGainAt(int64_t position, int64_t startFrame, int64_t endFrame, float startGain, float endGain);
};

} // namespace ocbp
