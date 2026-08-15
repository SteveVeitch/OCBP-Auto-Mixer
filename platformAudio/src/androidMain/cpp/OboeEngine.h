#pragma once

#include <atomic>
#include <memory>
#include <vector>

#include <oboe/Oboe.h>

namespace ocbp {

// A trivial stand-in for the Story 2.1 test-tone source. tryRead() reports
// whether a full block of frames was available, matching the boolean-return
// shape a real ring buffer needs. For this synthetic test signal it always
// has data ready.
class RingBufferStub {
public:
    // Fills `mono` with `numFrames` samples of a sine wave at the given
    // amplitude/frequency, advancing `phase` in place. Returns true if data
    // was available (always true for this synthetic stub).
    bool tryRead(float *mono, int32_t numFrames, double &phase, float amplitude, double phaseIncrement) const;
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
//   - a synthetic test-signal generator (sine wave via RingBufferStub) and,
//     as of Story 2.3, a real decode-ahead DecodeRingBuffer - selected by
//     [useDecodedTrackSource]/[clearDecodedTrackSource], defaulting to the
//     test tone so the Story 2.1 diagnostic harness keeps working unchanged.
//
// AD-14 discipline: onAudioReady never allocates, never blocks, never calls a
// JNI/platform API. It only performs atomic loads of control-published values
// and writes samples into the buffer Oboe already allocated for this callback.
class OboeEngine : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
public:
    OboeEngine();

    oboe::Result start();
    void stop();

    // Control-thread setter - safe to call concurrently with onAudioReady
    // running on the real-time thread (relaxed atomic stores/loads only).
    // amplitude is clamped to [0, 1] so a bad control-thread value can never
    // produce an out-of-range/clipped-by-wraparound sample downstream.
    void setTestSignal(float amplitude, float frequencyHz);

    // Control/IO-thread call (Story 2.3): pushes decoded stereo frames into
    // the real-time ring buffer. Returns frames actually accepted.
    int32_t pushDecodedFrames(const float *frames, int32_t count);
    void useDecodedTrackSource();
    void clearDecodedTrackSource();
    // Story 2.3 review: pauses/resumes without draining the ring - resume continues exactly
    // where playback left off (Task 3's "PAUSED/STOPPED feed silence" requirement).
    void setDecodedSourcePaused(bool paused);

    int64_t frameCount() const;
    int64_t underrunCount() const;
    int32_t sampleRate() const;
    int32_t framesPerBurst() const;
    bool isUsingLowLatencyPath() const;

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream *stream, void *audioData, int32_t numFrames) override;
    void onErrorAfterClose(oboe::AudioStream *stream, oboe::Result error) override;

private:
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
    std::atomic<bool> mUsingDecodedTrackSource{false};
    std::atomic<bool> mDecodedSourcePaused{false};
    RingBufferStub mRingBufferStub;
    DecodeRingBuffer mDecodeRingBuffer;
};

} // namespace ocbp
