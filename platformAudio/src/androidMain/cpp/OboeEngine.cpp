#include "OboeEngine.h"

#include <algorithm>
#include <android/log.h>
#include <cmath>

#define TAG "OboeEngine"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace ocbp {

namespace {
constexpr double kTwoPi = 2.0 * M_PI;
// Fixed-size scratch buffer for the render-graph stages below. Oboe's
// default buffer capacity is a small multiple of framesPerBurst (tens of ms
// at 48 kHz); this cap is generous headroom without needing a heap
// allocation inside onAudioReady (AD-14).
constexpr int32_t kMaxFramesPerCallback = 4096;
constexpr int32_t kChannels = 2;
// ~3s of decode-ahead headroom at 48 kHz (Story 2.3) - comfortably outpaces
// steady-state playback consumption. Matches the Kotlin DecodeRingBuffer's
// desktop-side sizing.
constexpr int32_t kDecodeRingCapacityFrames = 48000 * 3;

// --- Render-graph stages (Task 4, Story 2.1): named, no-op pass-throughs so Stories
// 2.7 (EQ/gain) and 2.9 (crossfader/mixer) have seams to fill instead of a
// monolithic function to restructure. Each stage operates on the same
// interleaved-stereo buffer in place. ---

// Story 2.7 fills this in with the real per-deck 3-band EQ.
void applyEqPassthrough(float * /*stereo*/, int32_t /*numFrames*/) {
    // no-op this story
}

// Story 2.7/2.9 fills this in with the real per-deck gain/transition envelope.
void applyGainPassthrough(float * /*stereo*/, int32_t /*numFrames*/) {
    // no-op this story
}

// Sink stage: copies the interleaved-stereo render-graph output to the
// stream's buffer (or emits silence when the active source reports no data -
// AD-13's underrun policy). Both sources (test tone, decoded track) produce
// genuine stereo-interleaved data matching the stream's channel count.
void writeToSink(float *out, const float *stereo, int32_t numFrames, int channels, bool hasData) {
    const size_t sampleCount = static_cast<size_t>(numFrames) * channels;
    if (!hasData) {
        std::fill(out, out + sampleCount, 0.0f);
        return;
    }
    std::copy(stereo, stereo + sampleCount, out);
}
} // namespace

bool RingBufferStub::tryRead(float *mono, int32_t numFrames, double &phase, float amplitude, double phaseIncrement) const {
    for (int32_t i = 0; i < numFrames; ++i) {
        mono[i] = amplitude > 0.0f ? static_cast<float>(amplitude * std::sin(phase)) : 0.0f;
        phase += phaseIncrement;
        if (phase >= kTwoPi) {
            phase -= kTwoPi;
        }
    }
    // A stub of a decode-ahead ring buffer never truly runs dry for a
    // synthetic test signal; the boolean return preserves the calling shape
    // the real DecodeRingBuffer uses, which may actually run empty.
    return true;
}

DecodeRingBuffer::DecodeRingBuffer(int32_t capacityFrames, int32_t channels)
        : mBuffer(static_cast<size_t>(capacityFrames) * channels, 0.0f),
          mCapacity(capacityFrames),
          mChannels(channels) {}

int32_t DecodeRingBuffer::availableToRead() const {
    const int32_t w = mWriteIndex.load(std::memory_order_acquire);
    const int32_t r = mReadIndex.load(std::memory_order_acquire);
    return (w - r + mCapacity) % mCapacity;
}

int32_t DecodeRingBuffer::tryWrite(const float *frames, int32_t count) {
    const int32_t availableToWrite = mCapacity - 1 - availableToRead();
    const int32_t writable = std::min(count, availableToWrite);
    if (writable <= 0) return 0;
    int32_t w = mWriteIndex.load(std::memory_order_relaxed);
    for (int32_t i = 0; i < writable; ++i) {
        for (int32_t c = 0; c < mChannels; ++c) {
            mBuffer[static_cast<size_t>(w) * mChannels + c] = frames[static_cast<size_t>(i) * mChannels + c];
        }
        w = (w + 1) % mCapacity;
    }
    mWriteIndex.store(w, std::memory_order_release);
    return writable;
}

int32_t DecodeRingBuffer::tryRead(float *out, int32_t count) {
    const int32_t readable = std::min(count, availableToRead());
    if (readable <= 0) return 0;
    int32_t r = mReadIndex.load(std::memory_order_relaxed);
    for (int32_t i = 0; i < readable; ++i) {
        for (int32_t c = 0; c < mChannels; ++c) {
            out[static_cast<size_t>(i) * mChannels + c] = mBuffer[static_cast<size_t>(r) * mChannels + c];
        }
        r = (r + 1) % mCapacity;
    }
    mReadIndex.store(r, std::memory_order_release);
    return readable;
}

void DecodeRingBuffer::clear() {
    mReadIndex.store(mWriteIndex.load(std::memory_order_acquire), std::memory_order_release);
}

OboeEngine::OboeEngine() : mDecodeRingBuffer(kDecodeRingCapacityFrames, kChannels) {}

oboe::Result OboeEngine::start() {
    // Guard against silently overwriting/leaking an already-open stream if
    // start() is called twice without an intervening stop().
    if (mStream) {
        stop();
    }

    oboe::AudioStreamBuilder builder;
    oboe::Result result = builder.setDirection(oboe::Direction::Output)
            ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
            ->setSharingMode(oboe::SharingMode::Exclusive)
            ->setFormat(oboe::AudioFormat::Float)
            ->setChannelCount(oboe::ChannelCount::Stereo)
            ->setSampleRate(48000)
            ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
            ->setDataCallback(this)
            ->setErrorCallback(this)
            ->openStream(mStream);

    if (result != oboe::Result::OK) {
        LOGE("Failed to open stream: %s", oboe::convertToText(result));
        return result;
    }

    mSampleRate.store(mStream->getSampleRate(), std::memory_order_relaxed);
    // AAudio + LowLatency performance mode together is the API 27+ MMAP path;
    // below that (or if the device denies it), Oboe transparently falls back
    // to OpenSL ES - query what we actually got, never assume the request was
    // honored (AD-24: minSdk 23, AAudio low-latency needs API 27+).
    mUsingLowLatency.store(
            mStream->getPerformanceMode() == oboe::PerformanceMode::LowLatency
                    && mStream->getAudioApi() == oboe::AudioApi::AAudio,
            std::memory_order_relaxed);

    LOGI("Stream opened: api=%s perfMode=%s sharingMode=%s format=%s sampleRate=%d framesPerBurst=%d channels=%d",
         oboe::convertToText(mStream->getAudioApi()),
         oboe::convertToText(mStream->getPerformanceMode()),
         oboe::convertToText(mStream->getSharingMode()),
         oboe::convertToText(mStream->getFormat()),
         mStream->getSampleRate(),
         mStream->getFramesPerBurst(),
         mStream->getChannelCount());

    result = mStream->requestStart();
    if (result != oboe::Result::OK) {
        LOGE("Failed to start stream: %s", oboe::convertToText(result));
    }
    return result;
}

void OboeEngine::stop() {
    if (mStream) {
        mStream->stop();
        mStream->close();
        mStream.reset();
    }
    mFrameCount.store(0, std::memory_order_relaxed);
    mStubUnderrunCount.store(0, std::memory_order_relaxed);
    mPhase = 0.0;
    mDecodeRingBuffer.clear();
    mDecodedSourcePaused.store(false, std::memory_order_relaxed);
}

void OboeEngine::setTestSignal(float amplitude, float frequencyHz) {
    // Clamp defensively at the synthesis boundary: an out-of-range value from
    // the control side must never reach the real-time thread unclamped.
    mAmplitude.store(std::clamp(amplitude, 0.0f, 1.0f), std::memory_order_relaxed);
    mFrequencyHz.store(std::max(frequencyHz, 0.0f), std::memory_order_relaxed);
}

int32_t OboeEngine::pushDecodedFrames(const float *frames, int32_t count) {
    return mDecodeRingBuffer.tryWrite(frames, count);
}

void OboeEngine::useDecodedTrackSource() {
    mUsingDecodedTrackSource.store(true, std::memory_order_relaxed);
}

void OboeEngine::clearDecodedTrackSource() {
    mUsingDecodedTrackSource.store(false, std::memory_order_relaxed);
    mDecodedSourcePaused.store(false, std::memory_order_relaxed);
    mDecodeRingBuffer.clear();
}

void OboeEngine::setDecodedSourcePaused(bool paused) {
    mDecodedSourcePaused.store(paused, std::memory_order_relaxed);
}

int64_t OboeEngine::frameCount() const {
    return mFrameCount.load(std::memory_order_relaxed);
}

int64_t OboeEngine::underrunCount() const {
    // Folds together two distinct sources: this engine's own reported-empty
    // count (from either source running dry) and Oboe/AAudio's real stream-
    // level xRun counter. This is a control-thread query (not called from
    // onAudioReady), so calling into the stream here is safe under AD-14.
    int64_t total = mStubUnderrunCount.load(std::memory_order_relaxed);
    if (mStream) {
        oboe::ResultWithValue<int32_t> result = mStream->getXRunCount();
        if (result) {
            total += static_cast<int64_t>(result.value());
        }
    }
    return total;
}

int32_t OboeEngine::sampleRate() const { return mSampleRate.load(std::memory_order_relaxed); }

int32_t OboeEngine::framesPerBurst() const {
    return mStream ? mStream->getFramesPerBurst() : 0;
}

bool OboeEngine::isUsingLowLatencyPath() const { return mUsingLowLatency.load(std::memory_order_relaxed); }

oboe::DataCallbackResult OboeEngine::onAudioReady(oboe::AudioStream *stream, void *audioData, int32_t numFrames) {
    auto *out = static_cast<float *>(audioData);
    const int channels = stream->getChannelCount();
    const int32_t framesThisCallback = numFrames <= kMaxFramesPerCallback ? numFrames : kMaxFramesPerCallback;

    // Render-graph pull, matching the spine's node order: source (test tone
    // or Story 2.3's real decode ring) -> EQ (pass-through) -> gain
    // (pass-through) -> sink. Fixed-size stack buffer - no heap allocation on
    // the hot path (AD-14).
    float stereo[kMaxFramesPerCallback * kChannels];
    bool hasData;

    if (mUsingDecodedTrackSource.load(std::memory_order_relaxed)) {
        if (mDecodedSourcePaused.load(std::memory_order_relaxed)) {
            // Task 3 (review, code review 2026-08-15): paused feeds silence WITHOUT draining
            // the ring buffer, so resuming continues exactly where playback left off with zero
            // data loss (unlike clearDecodedTrackSource's discard).
            std::fill(stereo, stereo + static_cast<size_t>(framesThisCallback) * kChannels, 0.0f);
            hasData = true; // deliberate silence, not starvation - not an underrun
        } else {
            const int32_t framesRead = mDecodeRingBuffer.tryRead(stereo, framesThisCallback);
            if (framesRead < framesThisCallback) {
                // Underrun policy (AD-13): silence-fill the remainder, keep the
                // clock advancing (below), count it off the hot path (a relaxed
                // atomic increment is not a blocking call - AD-14 forbids a log
                // call here; a control-thread poller reads underrunCount() and
                // logs deltas instead, see OboeAudioEngine's underrun watcher).
                std::fill(stereo + static_cast<size_t>(framesRead) * kChannels,
                          stereo + static_cast<size_t>(framesThisCallback) * kChannels, 0.0f);
                mStubUnderrunCount.fetch_add(1, std::memory_order_relaxed);
            }
            hasData = framesRead > 0;
        }
    } else {
        const float amplitude = mAmplitude.load(std::memory_order_relaxed);
        const float frequency = mFrequencyHz.load(std::memory_order_relaxed);
        const double phaseIncrement = frequency > 0.0f
                ? (kTwoPi * static_cast<double>(frequency) / static_cast<double>(mSampleRate.load(std::memory_order_relaxed)))
                : 0.0;
        float mono[kMaxFramesPerCallback];
        hasData = mRingBufferStub.tryRead(mono, framesThisCallback, mPhase, amplitude, phaseIncrement);
        for (int32_t i = 0; i < framesThisCallback; ++i) {
            stereo[i * kChannels] = mono[i];
            stereo[i * kChannels + 1] = mono[i];
        }
        if (!hasData) {
            mStubUnderrunCount.fetch_add(1, std::memory_order_relaxed);
        }
    }

    applyEqPassthrough(stereo, framesThisCallback);
    applyGainPassthrough(stereo, framesThisCallback);
    writeToSink(out, stereo, framesThisCallback, channels, hasData);
    if (framesThisCallback < numFrames) {
        // Defensive tail-fill if Oboe ever requests more than our fixed
        // scratch buffer holds (not expected at any real framesPerBurst).
        std::fill(out + static_cast<size_t>(framesThisCallback) * channels, out + static_cast<size_t>(numFrames) * channels, 0.0f);
    }

    // Master frame clock (AD-20): the ONLY place this counter advances.
    mFrameCount.fetch_add(numFrames, std::memory_order_relaxed);

    return oboe::DataCallbackResult::Continue;
}

void OboeEngine::onErrorAfterClose(oboe::AudioStream *stream, oboe::Result error) {
    LOGE("Stream error after close: %s", oboe::convertToText(error));
}

} // namespace ocbp
