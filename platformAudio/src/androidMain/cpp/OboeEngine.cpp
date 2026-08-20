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

bool RingBufferStub::tryRead(float *interleaved, int32_t numFrames, double &phase, float amplitude, double phaseIncrement, int32_t channels) const {
    for (int32_t i = 0; i < numFrames; ++i) {
        const float sample = amplitude > 0.0f ? static_cast<float>(amplitude * std::sin(phase)) : 0.0f;
        for (int32_t c = 0; c < channels; ++c) {
            interleaved[static_cast<size_t>(i) * channels + c] = sample;
        }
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

OboeEngine::OboeEngine()
        : mDecodeRingBuffers{{DecodeRingBuffer(kDecodeRingCapacityFrames, kChannels), DecodeRingBuffer(kDecodeRingCapacityFrames, kChannels)}} {}

int32_t OboeEngine::clampedDeckIndex(int32_t deckIndex) const {
    if (deckIndex < 0) return 0;
    if (deckIndex >= kMaxDecks) return kMaxDecks - 1;
    return deckIndex;
}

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
    // Story 2.10: clear every deck's ring and reset its pause flag (the "in use" flags are
    // deliberately left untouched, matching pre-Story-2.10 stop() semantics).
    for (int32_t deck = 0; deck < kMaxDecks; ++deck) {
        mDecodeRingBuffers[static_cast<size_t>(deck)].clear();
        mDecodedSourcePaused[static_cast<size_t>(deck)].store(false, std::memory_order_relaxed);
        mAudibleFramesConsumed[static_cast<size_t>(deck)].store(0, std::memory_order_relaxed);
        // Story 3.2: reset the schedule-completion counter on stop too - desktop resets on
        // start() AND clearDecodedTrackSource, Android mirrors both (Story 2.13's code-review
        // parity fix applied to the new counter as well).
        mCompletedScheduleTargets[static_cast<size_t>(deck)].store(0, std::memory_order_relaxed);
    }
}

void OboeEngine::setTestSignal(float amplitude, float frequencyHz) {
    // Clamp defensively at the synthesis boundary: an out-of-range value from
    // the control side must never reach the real-time thread unclamped.
    mAmplitude.store(std::clamp(amplitude, 0.0f, 1.0f), std::memory_order_relaxed);
    mFrequencyHz.store(std::max(frequencyHz, 0.0f), std::memory_order_relaxed);
}

int32_t OboeEngine::pushDecodedFrames(int32_t deckIndex, const float *frames, int32_t count) {
    const size_t deck = static_cast<size_t>(clampedDeckIndex(deckIndex));
    return mDecodeRingBuffers[deck].tryWrite(frames, count);
}

void OboeEngine::useDecodedTrackSource(int32_t deckIndex) {
    mUsingDecodedTrackSource[static_cast<size_t>(clampedDeckIndex(deckIndex))].store(true, std::memory_order_relaxed);
}

void OboeEngine::clearDecodedTrackSource(int32_t deckIndex) {
    const size_t deck = static_cast<size_t>(clampedDeckIndex(deckIndex));
    mUsingDecodedTrackSource[deck].store(false, std::memory_order_relaxed);
    mDecodedSourcePaused[deck].store(false, std::memory_order_relaxed);
    mDecodeRingBuffers[deck].clear();
    // Story 2.13: a fresh load (or an explicit clear) must never carry over a stale audible
    // position from whatever track this deck previously played.
    mAudibleFramesConsumed[deck].store(0, std::memory_order_relaxed);
    // Story 3.2: the completion counter resets with it - a fresh load's schedule starts from
    // base 0 against a zeroed position, so any stale count would corrupt closure indices.
    // (The published schedule itself stays until the next publish, exactly like desktop,
    // where the snapshot outlives a clear; the control-side publisher revokes it.)
    mCompletedScheduleTargets[deck].store(0, std::memory_order_relaxed);
}

void OboeEngine::setDecodedSourcePaused(int32_t deckIndex, bool paused) {
    mDecodedSourcePaused[static_cast<size_t>(clampedDeckIndex(deckIndex))].store(paused, std::memory_order_relaxed);
}

int64_t OboeEngine::frameCount() const {
    return mFrameCount.load(std::memory_order_relaxed);
}

int64_t OboeEngine::audiblePositionFrames(int32_t deckIndex) const {
    return mAudibleFramesConsumed[static_cast<size_t>(clampedDeckIndex(deckIndex))].load(std::memory_order_relaxed);
}

// Story 3.2 (AD-20): control-thread-observable "schedule slot closed" count for [deckIndex] -
// advanced only by onAudioReady's evaluation, reset by stop()/clearDecodedTrackSource. Mirrors
// DesktopAudioEngine's DeckSource.completedScheduleTargets exactly.
int32_t OboeEngine::completedScheduleTargets(int32_t deckIndex) const {
    return mCompletedScheduleTargets[static_cast<size_t>(clampedDeckIndex(deckIndex))].load(std::memory_order_relaxed);
}

void OboeEngine::setDeckSchedule(int32_t deckIndex, int32_t baseCompletedTargets, const int64_t *targets, int32_t count) {
    const size_t deck = static_cast<size_t>(clampedDeckIndex(deckIndex));
    if (count < 0) count = 0;
    if (count > kMaxScheduleTargets) count = kMaxScheduleTargets;
    // Control-thread only (called from publish via JNI - never per-callback). Copy into the
    // fixed-capacity storage FIRST, then open the gate: base (relaxed) before the release-store
    // of size, so a reader that acquire-observes the new size also observes the matching base
    // and fully-written contents. A mid-republish reader can still see the OLD size against
    // half-written contents for at most one callback (~10 ms) - the accepted TOCTOU documented
    // on the members in OboeEngine.h; it self-corrects on the next callback because `counted`
    // is re-derived from the counter every evaluation.
    std::vector<int64_t> &storage = mScheduleTargets[deck];
    storage.clear();
    if (targets != nullptr && count > 0) {
        storage.reserve(static_cast<size_t>(count));
        storage.insert(storage.end(), targets, targets + static_cast<size_t>(count));
    }
    mScheduleBase[deck].store(baseCompletedTargets, std::memory_order_relaxed);
    mScheduleSize[deck].store(count, std::memory_order_release);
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
    // or Story 2.3's real decode rings) -> EQ (pass-through) -> gain
    // (pass-through) -> sink. Fixed-size stack buffers - no heap allocation on
    // the hot path (AD-14). The two-deck mix uses `scratch` for the second
    // sounding deck; the test-tone path needs no separate intermediate at all
    // (RingBufferStub writes interleaved directly), so the callback's peak
    // stack is stereo + scratch = 64 KB regardless of which path runs.
    float stereo[kMaxFramesPerCallback * kChannels];
    float scratch[kMaxFramesPerCallback * kChannels];
    bool hasData;

    // Story 2.10: decoded mode is engaged if ANY deck has its source switched on; the test tone
    // is only used while no deck is loaded at all (so Story 2.1's soak harness still gets its
    // tone, and a second deck can come and go without disturbing a playing first deck).
    bool usingDecoded = false;
    for (int32_t deck = 0; deck < kMaxDecks; ++deck) {
        if (mUsingDecodedTrackSource[static_cast<size_t>(deck)].load(std::memory_order_relaxed)) {
            usingDecoded = true;
            break;
        }
    }

    if (usingDecoded) {
        // Mix every deck whose decoded source is engaged. Each deck reads from its own ring; a
        // paused deck feeds silence WITHOUT draining (resume continues exactly where it left
        // off, Task 3 review semantics). The first sounding deck reads into the pre-zeroed
        // `stereo`; any subsequent sounding deck reads into `scratch` and sums. Two decks can
        // legitimately sum past +/-1.0, so the mix is clamped to the valid range at the sum.
        bool anySounding = false;
        bool anyPartialRead = false;
        std::fill(stereo, stereo + static_cast<size_t>(framesThisCallback) * kChannels, 0.0f);
        for (int32_t deck = 0; deck < kMaxDecks; ++deck) {
            if (!mUsingDecodedTrackSource[static_cast<size_t>(deck)].load(std::memory_order_relaxed)) {
                continue; // deck not loaded at all - contributes nothing
            }
            if (mDecodedSourcePaused[static_cast<size_t>(deck)].load(std::memory_order_relaxed)) {
                continue; // deliberate silence for THIS deck - no drain, never an underrun
            }
            float *target = anySounding ? scratch : stereo;
            anySounding = true;
            const int32_t framesRead = mDecodeRingBuffers[static_cast<size_t>(deck)].tryRead(target, framesThisCallback);
            // Story 2.13 (Prep D, AD-20): the ONLY place this deck's audible position advances -
            // by framesRead (frames genuinely consumed), never framesThisCallback, so a
            // partial/underrun read never claims audio that was not really there.
            const int64_t audibleNow =
                mAudibleFramesConsumed[static_cast<size_t>(deck)].fetch_add(framesRead, std::memory_order_relaxed) + framesRead;
            // Story 3.2 (AD-20/AD-14): evaluate THIS deck's committed schedule segment right where
            // its audible position advanced - allocation-free, no locks, index math over the
            // precomputed target storage only. Skipped exactly where the existing skips are above
            // (a cleared or paused deck is never evaluated - a paused deck's slots cannot close,
            // matching Story 2.13's pause-freeze semantics). Underrun-honest by construction: an
            // underrun advances the position by the short-read count only, delaying closure by
            // exactly the missing frames, never faking completion.
            const int32_t scheduleSize = mScheduleSize[static_cast<size_t>(deck)].load(std::memory_order_acquire);
            if (scheduleSize > 0) {
                const int32_t base = mScheduleBase[static_cast<size_t>(deck)].load(std::memory_order_relaxed);
                const std::vector<int64_t> &targets = mScheduleTargets[static_cast<size_t>(deck)];
                int32_t counted = mCompletedScheduleTargets[static_cast<size_t>(deck)].load(std::memory_order_relaxed) - base;
                if (counted < 0) counted = 0;
                int32_t index = counted;
                while (index < scheduleSize && index < static_cast<int32_t>(targets.size()) &&
                       targets[static_cast<size_t>(index)] <= audibleNow) {
                    index++;
                }
                if (index > counted) {
                    mCompletedScheduleTargets[static_cast<size_t>(deck)].fetch_add(index - counted, std::memory_order_relaxed);
                }
            }
            if (framesRead < framesThisCallback) {
                // Underrun policy (AD-13) for THIS deck: silence-fill the remainder, keep the
                // clock advancing (below), count it off the hot path (a relaxed atomic increment
                // is not a blocking call - a control-thread poller logs deltas instead, see
                // OboeAudioEngine's underrun watcher).
                std::fill(target + static_cast<size_t>(framesRead) * kChannels,
                          target + static_cast<size_t>(framesThisCallback) * kChannels, 0.0f);
                anyPartialRead = true;
            }
            if (target == scratch) {
                for (size_t i = 0; i < static_cast<size_t>(framesThisCallback) * kChannels; ++i) {
                    const float summed = stereo[i] + scratch[i];
                    stereo[i] = summed > 1.0f ? 1.0f : (summed < -1.0f ? -1.0f : summed);
                }
            }
        }
        if (anyPartialRead) {
            mStubUnderrunCount.fetch_add(1, std::memory_order_relaxed);
        }
        // hasData=true whenever at least one deck is sounding; all-decks-paused is deliberate
        // silence, NOT starvation, so it never counts as an underrun (the sink's zero-fill is
        // redundant there - `stereo` is already all zeros).
        hasData = anySounding;
    } else {
        const float amplitude = mAmplitude.load(std::memory_order_relaxed);
        const float frequency = mFrequencyHz.load(std::memory_order_relaxed);
        const double phaseIncrement = frequency > 0.0f
                ? (kTwoPi * static_cast<double>(frequency) / static_cast<double>(mSampleRate.load(std::memory_order_relaxed)))
                : 0.0;
        hasData = mRingBufferStub.tryRead(stereo, framesThisCallback, mPhase, amplitude, phaseIncrement, kChannels);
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
