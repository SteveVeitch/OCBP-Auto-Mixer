#include "OboeEngine.h"

#include <algorithm>
#include <android/log.h>
#include <chrono>
#include <cmath>
#include <cstring>
#include <limits>

#define TAG "OboeEngine"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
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
// Story 5.15: the fixed output-buffer period this engine asks the sink for (16 ms at 48 kHz).
// Sized to cover SoundTouch's periodic bulk pass (measured 6.5-8.6 ms on the Fold7) with margin -
// see the request site in start() and the AD-16 latency budget it sits inside.
constexpr int32_t kOutputBufferFrames = 768;
// ~3s of decode-ahead headroom at 48 kHz (Story 2.3) - comfortably outpaces
// steady-state playback consumption. Matches the Kotlin DecodeRingBuffer's
// desktop-side sizing.
constexpr int32_t kDecodeRingCapacityFrames = 48000 * 3;

// --- Render-graph stages (Task 4, Story 2.1): named seams so each stage lands as its own
// function instead of a monolithic one to restructure. EQ (Story 2.19) is real but applied
// earlier, per-deck, inside onAudioReady's per-deck loop (AD-2 chain order: stretch -> EQ ->
// gain, before the mixer sum) - NOT here; there is deliberately no post-mix EQ stage anymore
// (that was the bug Story 2.19 fixed). The per-deck crossfader gain is applied in that same
// per-deck loop, folded into the transition envelope multiply. Only master volume is a true
// post-mix stage. ---

// Story 2.18 (AD-2's "master" render-graph stage): the single final gain applied AFTER the two
// decks are summed, right before the sink - regardless of source (decoded-track mix or the
// Story 2.1 test-tone fallback). Mirrors DesktopAudioEngine.applyMasterVolume's exact semantics.
void applyMasterVolume(float *stereo, int32_t numFrames, float masterVolume) {
    // std::clamp is NaN-transparent (NaN compares false against both bounds); fail closed to
    // unity on non-finite input (review patch, Story 2.18).
    const float gain = std::isfinite(masterVolume) ? std::clamp(masterVolume, 0.0f, 1.0f) : 1.0f;
    if (gain == 1.0f) return;
    const size_t end = static_cast<size_t>(numFrames) * kChannels;
    for (size_t i = 0; i < end; ++i) {
        stereo[i] *= gain;
    }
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
    return tryRead(out, 0, count);
}

int32_t DecodeRingBuffer::tryRead(float *out, int32_t outOffsetFrames, int32_t count) {
    const int32_t readable = std::min(count, availableToRead());
    if (readable <= 0) return 0;
    int32_t r = mReadIndex.load(std::memory_order_relaxed);
    int32_t o = outOffsetFrames;
    for (int32_t i = 0; i < readable; ++i) {
        for (int32_t c = 0; c < mChannels; ++c) {
            out[static_cast<size_t>(o) * mChannels + c] = mBuffer[static_cast<size_t>(r) * mChannels + c];
        }
        r = (r + 1) % mCapacity;
        ++o;
    }
    mReadIndex.store(r, std::memory_order_release);
    return readable;
}

void DecodeRingBuffer::clear() {
    mReadIndex.store(mWriteIndex.load(std::memory_order_acquire), std::memory_order_release);
}

OboeEngine::OboeEngine()
        : mDecodeRingBuffers{{DecodeRingBuffer(kDecodeRingCapacityFrames, kChannels), DecodeRingBuffer(kDecodeRingCapacityFrames, kChannels)}} {
    // Story 3.4, Task 5: configure each deck's SoundTouch processor once (48 kHz stereo - the
    // stream contract) and seed the applied-tempo sentinel so the first engagement always calls
    // setTempo. Construction happens here on whatever thread first touches the JNI singleton -
    // never inside onAudioReady (AD-14).
    for (size_t deck = 0; deck < static_cast<size_t>(kMaxDecks); ++deck) {
        mSoundTouch[deck].setSampleRate(48000);
        mSoundTouch[deck].setChannels(kChannels);
        mAppliedTempo[deck].store(std::numeric_limits<float>::quiet_NaN(), std::memory_order_relaxed);
        // Story 5.15: the engaged path's staging buffer is sized HERE, once, on whatever thread
        // first touches the JNI singleton - the real-time thread only ever writes into it (AD-14).
        // kStretchStagingFrames covers ordinary ratios in one pass; stretchRead can reuse it for
        // multiple bounded passes when a larger native ratio or a live prime needs more input.
        mStretchInput[deck].assign(static_cast<size_t>(kStretchStagingFrames) * kChannels, 0.0f);
    }
}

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
    // Review patch (Story 2.19, BH-3): the EQ coefficients are computed against the pinned
    // Kotlin-side 48000 (AUDIO_SAMPLE_RATE_HZ, sharedCore). AD-15 anchors output at 48k, but Oboe
    // can fall back to the device's real rate when 48k is unavailable - which shifts every EQ
    // corner/center by the rate ratio. Warn loudly so the 4.4 parity-gate listening pass can spot
    // it, then keep running (the fixed-buffer path below adapts to whatever opened).
    if (mStream->getSampleRate() != 48000) {
        LOGW("Stream opened at %d Hz - EQ coefficients assume 48000 Hz; corners/centers shifted by %.3f",
             mStream->getSampleRate(),
             static_cast<double>(48000) / static_cast<double>(mStream->getSampleRate()));
    }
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

    // Story 5.15: FIXED output-buffer period (AD-15's fixed-buffer strategy). AAudio opens this
    // stream with framesPerBurst=96 (2 ms) and a default 192-frame buffer, i.e. a 4 ms callback
    // deadline - and SoundTouch's TDStretch does its overlap/seek work in bulk passes that
    // measured 6.5-8.6 ms on the Fold7 (perfectly periodic, every 32 callbacks, at identical
    // steady-state feed: it is the processor's own cost, not this engine's per-callback work,
    // which stays under 0.3 ms mean). No amount of feed pacing can fit a 6.5 ms bulk pass into a
    // 4 ms deadline, so the sink missed deadlines and crackled (stream xRuns with a bit-clean
    // captured PCM). A 16 ms buffer gives every callback the headroom to cover the processor's
    // bulk pass; AD-16 already budgets ~100 ms for SoundTouch, so this costs nothing musically.
    if (mStream) {
        const int32_t burst = mStream->getFramesPerBurst();
        const int32_t capacity = mStream->getBufferCapacityInFrames();
        const int32_t preferred = std::max(kOutputBufferFrames, burst > 0 ? burst * 2 : 0);
        int32_t target = preferred;
        if (capacity > 0) target = std::min(target, capacity);
        const oboe::ResultWithValue<int32_t> setResult = mStream->setBufferSizeInFrames(target);
        if (!setResult) {
            // Review patch (Story 5.15): this used to be logged and then ignored. Oboe returns
            // ErrorUnimplemented for buffer sizing on the OpenSL ES backend (API 23-26, AD-24's
            // fallback), so those devices silently keep the stream's default period - while still
            // running the 16 ms-tuned burst constants and the lookahead prime. Say so loudly, and
            // report the period we actually got so the budget below is never a fiction.
            LOGW("Output buffer request UNSUPPORTED (%s): target %d frames not applied; the default "
                 "period stands and the ~6.5-8.6 ms TDStretch bulk pass may overrun it",
                 oboe::convertToText(setResult.error()), target);
        } else if (setResult.value() < preferred) {
            LOGW("Output buffer request shortfall: target %d frames, actual %d - bulk DSP passes may "
                 "overrun the calibrated deadline", preferred, setResult.value());
        }
        LOGI("Output buffer request: target %d frames (%.2f ms) of capacity %d, burst %d -> actual %d frames (%.2f ms)",
             target, static_cast<double>(target) * 1000.0 / 48000.0, capacity, burst,
             setResult ? setResult.value() : -1,
             setResult ? static_cast<double>(setResult.value()) * 1000.0 / 48000.0 : -1.0);
    }

    // Story 5.15 diagnostics: the callback's deadline is the stream's own buffer period. Read it
    // once, here, on the control thread (never in the callback - AD-14).
    //
    // Review patch: reset the counters and publish the budget BEFORE requestStart(). They used to be
    // reset after it, so every callback dispatched during start/prime - the most expensive ones this
    // engine ever runs - was counted and then erased, and anything that overran before the budget was
    // stored compared against 0 and was skipped entirely. The measurement window now starts before
    // the first callback can run.
    mDiagCallbackCount.store(0, std::memory_order_relaxed);
    mDiagCallbackOverBudget.store(0, std::memory_order_relaxed);
    mDiagCallbackMaxNanos.store(0, std::memory_order_relaxed);
    mDiagCallbackTotalNanos.store(0, std::memory_order_relaxed);
    // Review patch: the spike ring is part of the reset too - only the total used to be cleared, so a
    // fresh run reported the previous run's rows as its own and corrupted the control comparison.
    clearDiagSpikes();
    mDiagFedCallbacks.store(0, std::memory_order_relaxed);
    mDiagOverBudgetFed.store(0, std::memory_order_relaxed);
    mDiagOverBudgetNoFeed.store(0, std::memory_order_relaxed);
    const int32_t streamBufferFrames = mStream ? mStream->getBufferSizeInFrames() : 0;
    const int32_t streamRate = mStream ? mStream->getSampleRate() : 0;
    mDiagCallbackBudgetNanos.store(
            (streamBufferFrames > 0 && streamRate > 0)
                    ? static_cast<int64_t>((static_cast<double>(streamBufferFrames) * 1.0e9) / streamRate)
                    : 0,
            std::memory_order_relaxed);
    if (streamBufferFrames > 0 && streamRate > 0) {
        LOGI("Callback budget: %d frames @ %d Hz = %.2f ms",
             streamBufferFrames, streamRate,
             static_cast<double>(streamBufferFrames) * 1000.0 / streamRate);
    } else {
        LOGW("Callback budget UNKNOWN (frames=%d rate=%d): over-budget callbacks cannot be counted "
             "for this run", streamBufferFrames, streamRate);
    }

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
        // Story 3.4, Task 5: a full engine stop also empties each deck's SoundTouch FIFOs and
        // forgets its applied tempo - a restarted engine never inherits stale stretch state
        // (desktop parity: resetStretcher on start()).
        resetDeckStretcher(deck);
        // Review patch: a stopped engine has no "this deck has sounded" history either - the next
        // load starts fresh, so its prime may be hidden behind silence again.
        mStretchEverSounded[static_cast<size_t>(deck)].store(false, std::memory_order_relaxed);
        // Story 5.13 (AD-25): drop any jog staging carry on restart (desktop parity).
        resetJogState(deck);
        // Story 7.4 (AD-30): a restarted engine is a fresh stream - any program committed against
        // the previous run is stale, and no feedback about it may survive.
        resetBlendStateForSourceChange(deck);
        // Instrumented-parity finding (2026-11-07, first on-device run): a per-field TRANSITION
        // envelope published before stop() survived the restart, so a post-restart deck rendered
        // at the PREVIOUS render's envelope value instead of identity (the parity test measured
        // source * 0.6 from a stale 0.6 envelope). A stopped stream drops its own render state -
        // the same "never stuck at the faded gain of the audio it replaced" identity discipline
        // resetBlendStateForSourceChange applies to the blend latch. Control re-arms any envelope
        // it wants on the next session; a restarted engine starts silent-at-identity.
        clearDeckEnvelope(deck);
    }
    // Story 7.4 (AD-32): the whole record is withdrawn with the stream; the next session re-arms.
    clearBlendProgram();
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
    const size_t deck = static_cast<size_t>(clampedDeckIndex(deckIndex));
    // Story 7.4 (AD-30): a track load is a genuine decode-source discontinuity - a program compiled
    // against the previous stream must never be applied to this one.
    resetBlendStateForSourceChange(static_cast<int32_t>(deck));
    mUsingDecodedTrackSource[deck].store(true, std::memory_order_relaxed);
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
    // Story 2.19 (AC-6): a fresh load must never inherit the previous track's EQ filter memory -
    // reset all 3 bands x 2 channels of history (coefficients themselves are untouched here; they
    // persist across track loads, matching real-DJ-mixer behavior where EQ knobs stay put).
    resetDeckEq(static_cast<int32_t>(deck));
    // Story 3.4, Task 5: a fresh load must never inherit the previous track's stretched FIFO
    // contents or applied tempo. The deck's using-flag is already false (first statement of this
    // method), so at most one in-flight callback can still be inside stretchDeck - the accepted
    // one-callback TOCTOU documented on the schedule storage.
    resetDeckStretcher(static_cast<int32_t>(deck));
    // Review patch (Story 5.15): this IS the "new track" boundary, so the deck has not sounded yet
    // and its prime may be hidden behind silence. Deliberately NOT inside resetDeckStretcher, because
    // a seek also resets the stretcher and a seek on a sounding deck must not be re-classified as a
    // fresh load and muted again after a seek-to-zero.
    mStretchEverSounded[deck].store(false, std::memory_order_relaxed);
    // Story 5.13 (AD-25): nor a jog staging carry from the previous track.
    resetJogState(static_cast<int32_t>(deck));
    // Story 7.4 (AD-30): the deck's stream is being replaced - bump its continuity generation,
    // forget every blend fact about the old stream, and drop its feedback record.
    resetBlendStateForSourceChange(static_cast<int32_t>(deck));
}

void OboeEngine::setDecodedSourcePaused(int32_t deckIndex, bool paused) {
    mDecodedSourcePaused[static_cast<size_t>(clampedDeckIndex(deckIndex))].store(paused, std::memory_order_relaxed);
}

// Story 5.1 (progress-bar seek): identical flush to clearDecodedTrackSource EXCEPT
// mUsingDecodedTrackSource is left untouched - the deck stays engaged in the render graph
// while the decoder repositions on the control/IO side. See OboeEngine.h's KDoc.
// Post-ship review fix: mAudibleFramesConsumed resets to [audibleTargetFrame] (the Kotlin
// caller's tempo-converted value), not an unconditional 0 - see OboeEngine.h's KDoc.
void OboeEngine::seekResetDeckPosition(int32_t deckIndex, int64_t audibleTargetFrame) {
    const size_t deck = static_cast<size_t>(clampedDeckIndex(deckIndex));
    mDecodeRingBuffers[deck].clear();
    mAudibleFramesConsumed[deck].store(audibleTargetFrame, std::memory_order_relaxed);
    mCompletedScheduleTargets[deck].store(0, std::memory_order_relaxed);
    resetDeckEq(static_cast<int32_t>(deck));
    resetDeckStretcher(static_cast<int32_t>(deck));
    // Story 5.13 (AD-25): a seek invalidates any jog staging carry.
    resetJogState(static_cast<int32_t>(deck));
    // Story 7.4 (AD-30): a seek is a genuine source discontinuity for the blend too.
    resetBlendStateForSourceChange(static_cast<int32_t>(deck));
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

// --- Story 3.4, Task 5: per-deck SoundTouch tempo + transition envelope ---

void OboeEngine::setDeckTempo(int32_t deckIndex, float tempo) {
    const size_t deck = static_cast<size_t>(clampedDeckIndex(deckIndex));
    // Review patch (Story 5.15): the engage gate used to be `tempo > 0`, which accepted +inf and any
    // wild finite value. Both are reachable from a control-side bug and both are fatal downstream:
    // `ceil(produced * tempo)` is an undefined int64 conversion, `feedCap` goes negative, and
    // `SoundTouch::setTempo` divides by the tempo. Non-finite revokes (identity playback); a finite
    // value outside the accepted range is clamped and logged here, on the control thread (never the
    // real-time thread - AD-14). sharedCore's own clamp is 0.909..1.1112, so this never fires in
    // normal operation.
    float committed = tempo;
    if (!std::isfinite(committed)) {
        LOGE("setDeckTempo: non-finite tempo %f on deck %d - revoking to identity", tempo, deckIndex);
        committed = 0.0f;
    } else if (committed > 0.0f) {
        const float clamped = std::clamp(committed, kMinCommittedTempo, kMaxCommittedTempo);
        if (clamped != committed) {
            LOGE("setDeckTempo: tempo %f on deck %d is outside [%f, %f] - clamped",
                 committed, deckIndex, kMinCommittedTempo, kMaxCommittedTempo);
            committed = clamped;
        }
        // Zero/negative (revoked) or ~unity closes the stretch gate entirely - identity playback,
        // processor untouched. Same epsilon contract as DesktopAudioEngine's IDENTITY_TEMPO_EPSILON.
    }
    const bool engaged = committed > 0.0f && std::fabs(committed - 1.0f) >= kIdentityTempoEpsilon;
    // Payload BEFORE the gate. The two atomics are still read separately, so on the way DOWN to
    // unity a reader can observe active=1 with tempo=0; `stretchRead` fails safe to an identity read
    // in exactly that window (review patch), which is what makes the pair safe in both directions:
    // enabled-with-stale-payload is impossible here, and enabled-with-zero-tempo can no longer
    // produce a silent callback.
    mDeckTempo[deck].store(engaged ? committed : 0.0f, std::memory_order_relaxed);
    mStretchActive[deck].store(engaged ? 1 : 0, std::memory_order_release);
}

void OboeEngine::setDeckEnvelope(int32_t deckIndex, int64_t startFrame, int64_t endFrame, float startGain, float endGain) {
    const size_t deck = static_cast<size_t>(clampedDeckIndex(deckIndex));
    // Payload first, gate last: an observer that acquire-loads active==true sees fully-written,
    // clamped values (same ordering argument as setDeckSchedule). Clamp defensively at the
    // commit boundary - a bad control-side value must never reach samples unclamped.
    mEnvStartFrame[deck].store(startFrame, std::memory_order_relaxed);
    mEnvEndFrame[deck].store(endFrame, std::memory_order_relaxed);
    mEnvStartGain[deck].store(std::clamp(startGain, 0.0f, 1.0f), std::memory_order_relaxed);
    mEnvEndGain[deck].store(std::clamp(endGain, 0.0f, 1.0f), std::memory_order_relaxed);
    mEnvelopeActive[deck].store(1, std::memory_order_release);
}

void OboeEngine::clearDeckEnvelope(int32_t deckIndex) {
    mEnvelopeActive[static_cast<size_t>(clampedDeckIndex(deckIndex))].store(0, std::memory_order_release);
}

// --- Story 2.18: master volume + per-deck crossfader gain ---

void OboeEngine::setMasterVolume(float volume) {
    // std::clamp is NaN-transparent; fail closed to unity on non-finite input (review patch,
    // Story 2.18). The render side's applyMasterVolume has the same guard, so a rogue value is
    // clamped twice — the setter guards the store, the render side guards the multiply.
    const float clamped = std::isfinite(volume) ? std::clamp(volume, 0.0f, 1.0f) : 1.0f;
    mMasterVolume.store(clamped, std::memory_order_relaxed);
}

void OboeEngine::setDeckCrossfaderGain(int32_t deckIndex, float gain) {
    // Same NaN fail-closed discipline: an undefined crossfader gain must not multiply NaN into
    // that deck's samples (review patch, Story 2.18).
    const float clamped = std::isfinite(gain) ? std::clamp(gain, 0.0f, 1.0f) : 1.0f;
    mCrossfaderGain[static_cast<size_t>(clampedDeckIndex(deckIndex))].store(clamped, std::memory_order_relaxed);
}

// --- Story 2.19: per-deck 3-band EQ ---

void OboeEngine::setDeckEqCoefficients(int32_t deckIndex, const float *coefficients15) {
    const size_t deck = static_cast<size_t>(clampedDeckIndex(deckIndex));
    // Fixed order (mirrors OboeEngineJni.cpp's nativeSetDeckEqCoefficients contract exactly):
    // [0..4] = bass b0,b1,b2,a1,a2; [5..9] = mid; [10..14] = treble. Relaxed stores - no gate
    // needed, identity is always a safe default (see this class's own KDoc on the member fields).
    // Review patch (Story 2.19, ECH-1): every coefficient is sanitized at THIS crossing - a
    // non-finite value (NaN/Inf from a rogue publish) would poison that band's y1/y2 IIR history
    // permanently (only a track load clears it) AND slip through both sink clamps, which are
    // NaN-transparent. Per-slot identity fallback keeps b0 = 1, everything else 0 (the exact
    // pass-through constant), same fail-closed discipline Story 2.18's review applied to
    // master/crossfader at their setters.
    float sanitized[15];
    for (int32_t i = 0; i < 15; ++i) {
        sanitized[i] = std::isfinite(coefficients15[i]) ? coefficients15[i] : (i % 5 == 0 ? 1.0f : 0.0f);
    }
    mEqBassB0[deck].store(sanitized[0], std::memory_order_relaxed);
    mEqBassB1[deck].store(sanitized[1], std::memory_order_relaxed);
    mEqBassB2[deck].store(sanitized[2], std::memory_order_relaxed);
    mEqBassA1[deck].store(sanitized[3], std::memory_order_relaxed);
    mEqBassA2[deck].store(sanitized[4], std::memory_order_relaxed);
    mEqMidB0[deck].store(sanitized[5], std::memory_order_relaxed);
    mEqMidB1[deck].store(sanitized[6], std::memory_order_relaxed);
    mEqMidB2[deck].store(sanitized[7], std::memory_order_relaxed);
    mEqMidA1[deck].store(sanitized[8], std::memory_order_relaxed);
    mEqMidA2[deck].store(sanitized[9], std::memory_order_relaxed);
    mEqTrebleB0[deck].store(sanitized[10], std::memory_order_relaxed);
    mEqTrebleB1[deck].store(sanitized[11], std::memory_order_relaxed);
    mEqTrebleB2[deck].store(sanitized[12], std::memory_order_relaxed);
    mEqTrebleA1[deck].store(sanitized[13], std::memory_order_relaxed);
    mEqTrebleA2[deck].store(sanitized[14], std::memory_order_relaxed);
}

float OboeEngine::applyBiquad(BiquadState &state, float b0, float b1, float b2, float a1, float a2, float input) {
    // Direct-Form-I: mirrors sharedCore's Biquad.kt BiquadState.process() exactly - keep both in
    // sync if this ever changes.
    const float output = b0 * input + b1 * state.x1 + b2 * state.x2 - a1 * state.y1 - a2 * state.y2;
    state.x2 = state.x1;
    state.x1 = input;
    state.y2 = state.y1;
    state.y1 = output;
    return output;
}

void OboeEngine::resetDeckEq(int32_t deckIndex) {
    const size_t deck = static_cast<size_t>(clampedDeckIndex(deckIndex));
    // Review patch (Story 2.19, BH-1): these are PLAIN (non-atomic) struct zero-writes from the
    // control thread, so this is NOT covered by the "filter history is render-thread-only" rule -
    // it shares the same accepted one-callback TOCTOU as resetDeckStretcher() below (the ECH-1
    // render guard additionally re-zeroes any poison mid-callback). The writes are word-sized and
    // the callback reads at most one callback behind the current publish; documented here so no
    // future reader mistakes this file's "never touched by the control thread" comment for a
    // promise these fields make.
    mEqBassState[deck] = {};
    mEqMidState[deck] = {};
    mEqTrebleState[deck] = {};
}

void OboeEngine::resetDeckStretcher(int32_t deckIndex) {
    const size_t deck = static_cast<size_t>(clampedDeckIndex(deckIndex));
    soundtouch::SoundTouch &st = mSoundTouch[deck];
    st.clear();
    st.setTempo(1.0f);
    mAppliedTempo[deck].store(std::numeric_limits<float>::quiet_NaN(), std::memory_order_relaxed);
    // Story 5.15: the FIFO is gone, so the input/output ledger must restart too - otherwise the
    // new track would inherit the previous one's owed-input credit (or debt) and either burst or
    // stall its first callbacks. Zeroing both repays exactly one lookahead on re-engagement.
    mStretchFedFrames[deck] = 0;
    mStretchProducedFrames[deck] = 0;
    // Review patch: the ledger's tempo anchor restarts with it (0 = "no ledger yet"), so the next
    // stretchRead prices from scratch instead of re-anchoring against a dead track's history.
    mStretchLedgerTempo[deck] = 0.0f;
    mDiagStretchFedFrames[deck].store(0, std::memory_order_relaxed);
    mDiagStretchProducedFrames[deck].store(0, std::memory_order_relaxed);
    mDiagStretchLookaheadFrames[deck].store(kStretchLookaheadFrames, std::memory_order_relaxed);
    // Story 5.15 (first-beep fix): a reset stretcher must re-decide how to hide its prime, and is
    // un-primed again - the next audible frame comes after a fresh (possibly muted) prime.
    mStretchPrimeDecided[deck] = 0;
    mStretchMuteUntilPrimed[deck] = 0;
    mStretchPrimed[deck] = 0;
}

int32_t OboeEngine::stretchDeck(int32_t deckIndex, const float *input, int32_t framesIn, float *output, int32_t maxFrames) {
    const size_t deck = static_cast<size_t>(clampedDeckIndex(deckIndex));
    soundtouch::SoundTouch &st = mSoundTouch[deck];
    // stretchRead already applied its validated tempo. Never re-read the control atomic during
    // feed/drain: that could price input at one tempo and process or discard it at another.
    if (framesIn > 0) {
        // CORRECTED STEREO ARITHMETIC (SoundTouchJni.cpp:73-84, verbatim): numSamples means
        // FRAMES (interleaved stereo pairs) for putSamples/receiveSamples - never multiply by
        // the channel count; FIFOSampleBuffer's internal memcpy already does numSamples *
        // channels. (The 2x mistake caused a real EXCEPTION_ACCESS_VIOLATION once.)
        st.putSamples(reinterpret_cast<const soundtouch::SAMPLETYPE *>(input), static_cast<uint>(framesIn));
    }
    // Unclaimed output stays in SoundTouch's own FIFO - receiveSamples takes what fits, so a
    // short receive is FIFO priming/latency (~100 ms, AD-16) *or* an under-supplied input pass,
    // NOT starvation by itself; the caller silence-fills the tail without counting an underrun.
    // This also bounds sub-unity backlog: surplus waits inside SoundTouch instead of being
    // dropped or forced out.
    const uint received = st.receiveSamples(reinterpret_cast<soundtouch::SAMPLETYPE *>(output), static_cast<uint>(maxFrames));
    return static_cast<int32_t>(received);
}

int32_t OboeEngine::stretchRead(int32_t deckIndex, float *output, int32_t maxFrames, int32_t &rawFramesOut, bool &ringDryOut, bool &primingOut) {
    const size_t deck = static_cast<size_t>(clampedDeckIndex(deckIndex));
    rawFramesOut = 0;
    ringDryOut = false;
    primingOut = false;
    const float tempo = mDeckTempo[deck].load(std::memory_order_relaxed);
    if (maxFrames <= 0) return 0;
    if (!std::isfinite(tempo) || tempo <= 0.0f) {
        // Review patch (Story 5.15): mStretchActive and mDeckTempo are published as two separate
        // atomics, so the caller's gate can read "engaged" while the tempo read here is already 0
        // (returning to unity). The old behaviour was `return 0` - a full silent callback with
        // ringDry false, i.e. an unaccounted callback-sized dropout. Fail safe to the identity read:
        // no ledger, no FIFO, and the buffer is genuinely filled from the decode ring.
        const int32_t framesRead = mDecodeRingBuffers[deck].tryRead(output, maxFrames);
        rawFramesOut = framesRead;
        ringDryOut = framesRead < maxFrames;
        return framesRead;
    }
    soundtouch::SoundTouch &st = mSoundTouch[deck];
    if (mAppliedTempo[deck].load(std::memory_order_relaxed) != tempo) {
        st.setTempo(tempo);
        mAppliedTempo[deck].store(tempo, std::memory_order_relaxed);
    }
    // TDStretch changes its sequence/seek window with tempo. At 0.75, even its input batch alone
    // exceeds the nominal 4800-frame reserve; capping credit there deadlocks feed against receive.
    // This is a pure DSP query (no platform call), in SOURCE frames, with the nominal 100 ms floor.
    const int64_t lookahead = std::max<int64_t>(kStretchLookaheadFrames, st.getSetting(SETTING_INITIAL_LATENCY));
    // Re-anchor using the actual FIFO contents. A nominal-reserve re-anchor also stalls after a
    // tempo-down: pending OUTPUT made at the old tempo represents less input at the new tempo.
    // Price only that queued output plus unprocessed input, not the played history. Rounding is
    // bounded to one input frame; no FIFO flush, invented output or audible-position reset.
    if (mStretchLedgerTempo[deck] > 0.0f && mStretchLedgerTempo[deck] != tempo) {
        const double buffered = static_cast<double>(st.numUnprocessedSamples()) +
                static_cast<double>(st.numSamples()) * static_cast<double>(tempo);
        mStretchProducedFrames[deck] =
                static_cast<int64_t>(std::llround((static_cast<double>(mStretchFedFrames[deck]) - buffered) /
                                                static_cast<double>(tempo)));
    }
    mStretchLedgerTempo[deck] = tempo;
    float *staging = mStretchInput[deck].data();
    const int32_t stagingFrames = static_cast<int32_t>(mStretchInput[deck].size() / kChannels);
    if (staging == nullptr || stagingFrames <= 0) return 0;

    // Story 5.15 (first-beep fix): on the FIRST stretched read since this deck's stretcher was reset,
    // decide whether the prime may be hidden from the listener. A deck that has not yet produced any
    // audible frame (a fresh load) can stay MUTED until the FIFO is primed - otherwise the callbacks
    // it takes to fill the ~100 ms lookahead each produce a partial buffer and the remainder is
    // silence, i.e. the first beep's attack is chopped into a click (measured on the Fold7: audible
    // on the first beep, clean for the whole rest of the set). A deck that is ALREADY sounding (a
    // live tempo change from unity) must never be muted - a dropout mid-mix is worse than the
    // prime - so it repays the lookahead in one bounded burst instead and the next callback is steady.
    if (mStretchPrimeDecided[deck] == 0) {
        mStretchPrimeDecided[deck] = 1;
        // Review patch (Story 5.15): gate on "has this deck EVER sounded since it was loaded", not on
        // mAudibleFramesConsumed - a seek rewrites that counter (to 0 for a seek-to-zero), which
        // re-classified a sounding deck as a fresh load and muted it again. The ever-sounded
        // flag is cleared only at a genuine new-track boundary (clearDecodedTrackSource/stop).
        mStretchMuteUntilPrimed[deck] = mStretchEverSounded[deck].load(std::memory_order_relaxed) ? 0 : 1;
    }

    // Story 5.15: pace input before receiving, with a bounded extra slice per read. The recorded
    // pre-buffer Fold7 control measured max 8.599 ms, 352/13,102 callbacks over its 4 ms budget,
    // and 217 xRuns. Spreading the prime bounds feed work; SoundTouch's 6.5-8.6 ms bulk passes
    // remain, so the fixed sink buffer separately raises the measured budget to 16 ms.
    const int64_t steadyNeed = static_cast<int64_t>(std::ceil(
            static_cast<double>(maxFrames) * static_cast<double>(tempo)));
    int64_t produced = 0;
    int64_t fed = 0;
    bool ringShort = false;
    // Story 5.15 (first-beep fix): "priming" = the FIFO has not yet reached its steady-state
    // lookahead depth. How much extra input ONE read may take depends on whether that prime is
    // audible: a muted fresh load spreads it across reads, while an already-sounding deck repays
    // it in one bounded burst - its callback is never deliberately prime-muted.
    const bool priming = mStretchFedFrames[deck] < lookahead;
    int64_t extraSlice = kStretchFeedBurstFrames;
    if (priming) {
        extraSlice = mStretchMuteUntilPrimed[deck] != 0 ? kStretchPrimeBurstFrames : lookahead;
    }
    const int64_t feedCap = steadyNeed + extraSlice;
    while (fed < feedCap) {
        const int64_t earned = static_cast<int64_t>(std::ceil(
                static_cast<double>(mStretchProducedFrames[deck] + produced) * static_cast<double>(tempo))) +
                lookahead;
        const int64_t owed = earned - mStretchFedFrames[deck];
        if (owed <= 0) break; // backlog already at the lookahead: nothing to top up
        const int32_t want = static_cast<int32_t>(std::min<int64_t>({owed, stagingFrames, feedCap - fed}));
        const int32_t got = mDecodeRingBuffers[deck].tryRead(staging, want);
        if (got <= 0) {
            ringShort = true; // decode-ahead genuinely empty while input was owed
            break;
        }
        mStretchFedFrames[deck] += got;
        fed += got;
        rawFramesOut += got;
        produced += stretchDeck(deckIndex, staging, got,
                                output + static_cast<size_t>(produced) * kChannels, maxFrames - produced);
        if (produced >= maxFrames) break; // this callback is full; any further input waits a callback
        if (got < want) {
            ringShort = true; // the ring had LESS than the tempo owed
            break;
        }
    }
    // Drain whatever is left in the processor's FIFO into the rest of this callback's buffer. Never
    // fed on demand any more (see above) - the FIFO's depth is the ledger's business.
    if (produced < maxFrames) {
        produced += stretchDeck(deckIndex, nullptr, 0,
                                output + static_cast<size_t>(produced) * kChannels, maxFrames - produced);
    }
    mStretchProducedFrames[deck] += produced;
    // Story 5.15 honesty rule: the ring running short only matters if it actually left this
    // callback unable to fill its buffer. A short input pass that STILL produced maxFrames output
    // (the processor's FIFO had the difference) is not an audible gap and must never be counted -
    // otherwise a healthy stretched deck reports starvation on every callback and the counter
    // stops meaning anything (measured: 400 spurious flags per 26 s run).
    ringDryOut = ringShort && produced < maxFrames;
    // Story 5.15 (first-beep fix): latch "primed" on the first callback that has BOTH the lookahead
    // in place and a complete buffer out of the processor. Before that the deck is not yet able to
    // deliver continuous audio, so a muted fresh load stays muted (see the caller).
    if (mStretchFedFrames[deck] >= lookahead && produced >= maxFrames) {
        mStretchPrimed[deck] = 1;
    }
    primingOut = mStretchPrimed[deck] == 0;
    // Review patch (Story 5.15): publish the read-side mirror of the ledger - relaxed atomic
    // stores per stretched callback, so stretchLedger()/JNI can prove from a test that the committed
    // tempo really paced INPUT consumption. Diagnostics only; never read by the render logic.
    mDiagStretchFedFrames[deck].store(mStretchFedFrames[deck], std::memory_order_relaxed);
    mDiagStretchProducedFrames[deck].store(mStretchProducedFrames[deck], std::memory_order_relaxed);
    mDiagStretchLookaheadFrames[deck].store(lookahead, std::memory_order_relaxed);
    return produced;
}

// --- Story 5.13 (AD-25): per-deck jog rate-bend resampler ---
//
// A jog nudge is a phase-only, short, self-cancelling rate offset the control thread commits as a
// bend (start/duration/net-shift); this render side only EVALUATES it (AD-2). The bend changes how
// fast the deck's post-stretch tape is consumed - NOT its pitch/tempo automation (AD-16/AD-4) - so
// it sits immediately after the read/stretch stage and before the EQ. This is the SYNCHRONIZED
// twin of DesktopAudioEngine's applyJogResample/refillJogTape/engageJog - keep both in sync.

void OboeEngine::setDeckJogBend(int32_t deckIndex, int64_t startFrame, int64_t durationFrames, int64_t netShiftFrames) {
    const size_t deck = static_cast<size_t>(clampedDeckIndex(deckIndex));
    if (durationFrames <= 0 || netShiftFrames == 0) {
        clearDeckJogBend(deckIndex);
        return;
    }
    // Seqlock-lite publish (review patch, 5.13): odd version before the payload writes, even
    // (release) after. The release-gate on mJogActive only orders a 0->1 transition, so a RE-ANCHOR
    // (active already 1 - every tap-and-hold repeat) previously gave the render reader no ordering
    // and it could observe a torn (start, duration, netShift) triple and evaluate a bogus rate for
    // one callback. The version bump closes that gap without an unbounded reader spin (AD-14).
    const uint32_t seq = mJogSeq[deck].load(std::memory_order_relaxed);
    mJogSeq[deck].store(seq + 1, std::memory_order_relaxed); // odd => writer in progress
    mJogStartFrame[deck].store(startFrame, std::memory_order_relaxed);
    mJogDurationFrames[deck].store(durationFrames, std::memory_order_relaxed);
    mJogNetShiftFrames[deck].store(netShiftFrames, std::memory_order_relaxed);
    mJogActive[deck].store(1, std::memory_order_relaxed);
    mJogSeq[deck].store(seq + 2, std::memory_order_release); // even => published
}

void OboeEngine::clearDeckJogBend(int32_t deckIndex) {
    mJogActive[static_cast<size_t>(clampedDeckIndex(deckIndex))].store(0, std::memory_order_release);
}

float OboeEngine::jogRateAt(int64_t frame, int64_t startFrame, int64_t durationFrames, int64_t netShiftFrames) {
    // Mirrors sharedCore's JogBendMath.rateAt exactly (half-sine bump; fail-closed to unity).
    if (durationFrames <= 0 || netShiftFrames == 0) return 1.0f;
    if (frame < startFrame || frame >= startFrame + durationFrames) return 1.0f;
    const double s = static_cast<double>(frame - startFrame) / static_cast<double>(durationFrames);
    const double amplitude = static_cast<double>(netShiftFrames) * M_PI / (2.0 * static_cast<double>(durationFrames));
    const double rate = 1.0 + amplitude * std::sin(M_PI * s);
    return std::isfinite(rate) ? static_cast<float>(rate) : 1.0f;
}

int32_t OboeEngine::produceJogTape(int32_t deckIndex, float *out, int32_t outOffsetFrames, int32_t maxFrames) {
    const size_t deck = static_cast<size_t>(clampedDeckIndex(deckIndex));
    float *segment = out + static_cast<size_t>(outOffsetFrames) * kChannels;
    if (mStretchActive[deck].load(std::memory_order_acquire)) {
        // Story 5.15: the jog tape is produced off the SAME stretched stream as the plain path, so
        // it draws from the same owed-input ledger - a tempo-shifted deck must not produce its tape
        // at the raw ring's rate and inject the same silence-padding defect into the jog path.
        // Empty decode-ahead while stretching is the honest starvation signal; a short receive is
        // FIFO priming (AD-16), never an underrun (same split as the plain stretch path).
        int32_t rawFramesRead = 0;
        bool ringDry = false;
        bool primingIgnored = false; // jog runs mid-playback: the prime is never hidden here
        const int32_t got = stretchRead(static_cast<int32_t>(deck), segment, maxFrames, rawFramesRead, ringDry, primingIgnored);
        mJogRingDry[deck] = ringDry;
        return got;
    }
    // tryRead applies its OWN outOffsetFrames against the pointer it is handed, so it must receive
    // the BASE pointer - passing `segment` (already offset) double-applied the offset, writing at
    // 2x and overflowing the output buffer on the drain tail. DecodeRingBuffer::tryRead(out, offset,
    // count) is the single-offset contract (desktop parity: DecodeRingBuffer.tryRead(target, offset,
    // count)).
    const int32_t read = mDecodeRingBuffers[deck].tryRead(out, outOffsetFrames, maxFrames);
    // Genuine-source-emptiness only (review patch, 5.13): a SHORT refill block is normal priming,
    // not starvation - the old `read < maxFrames` false-flagged an underrun on every partial refill.
    mJogRingDry[deck] = read == 0;
    return read;
}

void OboeEngine::refillJogTape(int32_t deckIndex) {
    const size_t deck = static_cast<size_t>(clampedDeckIndex(deckIndex));
    const int32_t consumed = static_cast<int32_t>(mJogReadPos[deck]);
    if (consumed > 0) {
        const int32_t remaining = mJogTapeLen[deck] - consumed;
        if (remaining > 0) {
            std::memmove(mJogTape[deck].data(),
                         mJogTape[deck].data() + static_cast<size_t>(consumed) * kChannels,
                         static_cast<size_t>(remaining) * kChannels * sizeof(float));
        }
        mJogTapeLen[deck] = remaining > 0 ? remaining : 0;
        mJogReadPos[deck] -= consumed;
        mJogStartAbsFrame[deck] += consumed;
    }
    const int32_t free = kJogTapeCapacityFrames - mJogTapeLen[deck];
    if (free <= 0) return;
    const int32_t block = std::min(kJogTapeBlockFrames, free);
    const int32_t got = produceJogTape(static_cast<int32_t>(deck), mJogTape[deck].data(), mJogTapeLen[deck], block);
    if (got > 0) mJogTapeLen[deck] += got;
}

void OboeEngine::engageJog(int32_t deckIndex) {
    const size_t deck = static_cast<size_t>(clampedDeckIndex(deckIndex));
    mJogEngaged[deck] = true;
    mJogTapeLen[deck] = 0;
    mJogReadPos[deck] = 0.0;
    mJogStartAbsFrame[deck] = mAudibleFramesConsumed[deck].load(std::memory_order_relaxed);
    mJogRingDry[deck] = false;
    mJogOutPos[deck] = 0;
}

void OboeEngine::resetJogState(int32_t deckIndex) {
    const size_t deck = static_cast<size_t>(clampedDeckIndex(deckIndex));
    mJogEngaged[deck] = false;
    mJogTapeLen[deck] = 0;
    mJogReadPos[deck] = 0.0;
    mJogStartAbsFrame[deck] = 0;
    mJogRingDry[deck] = false;
    mJogOutPos[deck] = 0;
    mJogAppliedStart[deck] = 0;
    mJogAppliedDuration[deck] = 0;
    mJogAppliedNetShift[deck] = 0;
}

int32_t OboeEngine::applyJogResample(int32_t deckIndex, float *target, int32_t frames, int64_t &tapeAdvanceOut) {
    const size_t deck = static_cast<size_t>(clampedDeckIndex(deckIndex));
    const int64_t chunkStartAudible = mAudibleFramesConsumed[deck].load(std::memory_order_relaxed);
    // Seqlock-lite read (review patch, 5.13): read the (active, start, duration, netShift) set under
    // a version guard with a BOUNDED retry (never an unbounded spin - AD-14), because a re-anchor's
    // release-gate on an already-1 mJogActive carries no ordering. On exhaustion fall back to the
    // already-applied triple (last-good) so one callback can never evaluate a torn rate.
    bool active = mJogActive[deck].load(std::memory_order_acquire) != 0;
    int64_t startFrame = mJogAppliedStart[deck];
    int64_t duration = mJogAppliedDuration[deck];
    int64_t netShift = mJogAppliedNetShift[deck];
    for (int attempt = 0; attempt < kJogSeqRetries; ++attempt) {
        const uint32_t s1 = mJogSeq[deck].load(std::memory_order_acquire);
        if ((s1 & 1u) != 0u) continue; // writer mid-publish
        const bool a = mJogActive[deck].load(std::memory_order_relaxed) != 0;
        const int64_t st = mJogStartFrame[deck].load(std::memory_order_relaxed);
        const int64_t du = mJogDurationFrames[deck].load(std::memory_order_relaxed);
        const int64_t ne = mJogNetShiftFrames[deck].load(std::memory_order_relaxed);
        const uint32_t s2 = mJogSeq[deck].load(std::memory_order_acquire);
        if (s1 == s2) {
            active = a;
            startFrame = st;
            duration = du;
            netShift = ne;
            break;
        }
    }
    float *tape = mJogTape[deck].data();

    // A republished bend with a different identity is a mid-window re-anchor: restart the rate
    // profile at unity (mJogOutPos = 0) while the tape read continues untouched - position stays
    // continuous (AC-4). Mirrors DesktopAudioEngine's `jogBendApplied != deckBend` re-engage.
    if (mJogAppliedStart[deck] != startFrame || mJogAppliedDuration[deck] != duration ||
        mJogAppliedNetShift[deck] != netShift) {
        mJogOutPos[deck] = 0;
        mJogAppliedStart[deck] = startFrame;
        mJogAppliedDuration[deck] = duration;
        mJogAppliedNetShift[deck] = netShift;
    }

    int32_t out = 0;
    while (out < frames) {
        int32_t idx = static_cast<int32_t>(mJogReadPos[deck]);
        if (idx + 1 >= mJogTapeLen[deck]) {
            refillJogTape(static_cast<int32_t>(deck));
            idx = static_cast<int32_t>(mJogReadPos[deck]);
            if (idx + 1 >= mJogTapeLen[deck]) break; // genuine starvation
        }
        const float frac = static_cast<float>(mJogReadPos[deck] - idx);
        const float l0 = tape[idx * kChannels + 0];
        const float r0 = tape[idx * kChannels + 1];
        const float l1 = tape[(idx + 1) * kChannels + 0];
        const float r1 = tape[(idx + 1) * kChannels + 1];
        target[out * kChannels + 0] = l0 + (l1 - l0) * frac;
        target[out * kChannels + 1] = r0 + (r1 - r0) * frac;
        ++out;
        // Rate keyed on OUTPUT frames elapsed since onset (not the tape position), so the
        // integral of (rate - 1) over the window is exactly netShiftFrames and the tape advances
        // by duration + netShift over duration output frames (AC-1). Chunk-size independent.
        const float rate = active ? jogRateAt(startFrame + mJogOutPos[deck], startFrame, duration, netShift) : 1.0f;
        ++mJogOutPos[deck];
        mJogReadPos[deck] += rate;
    }
    tapeAdvanceOut = (mJogStartAbsFrame[deck] + static_cast<int64_t>(mJogReadPos[deck])) - chunkStartAudible;
    // Review patch, 5.13: report the CALLBACK's genuine dryness, not a short refill block. A fully
    // filled callback is never dry; a short one keeps whatever the last produceJogTape observed
    // (read == 0 => the source was genuinely empty, not FIFO priming).
    if (out == frames) mJogRingDry[deck] = false;
    return out;
}

int32_t OboeEngine::drainAndDisengageJog(int32_t deckIndex, float *target, int32_t frames) {
    const size_t deck = static_cast<size_t>(clampedDeckIndex(deckIndex));
    const int32_t start = static_cast<int32_t>(mJogReadPos[deck]);
    const int32_t carried = mJogTapeLen[deck] - start;
    if (carried > frames) {
        // More staged tape than one callback: hand back a full callback's worth and STAY engaged so
        // the remainder drains next callback - never drop it (review patch, 5.13: the desktop twin is
        // safe only because its CHUNK_FRAMES (480) exceeds the tape capacity (260); an Android Oboe
        // burst can be smaller, so clipping here would silently lose audio on revoke).
        std::memcpy(target, mJogTape[deck].data() + static_cast<size_t>(start) * kChannels,
                    static_cast<size_t>(frames) * kChannels * sizeof(float));
        mJogReadPos[deck] += static_cast<double>(frames);
        mJogRingDry[deck] = false;
        return frames;
    }
    const int32_t head = carried > 0 ? carried : 0;
    if (head > 0) {
        std::memcpy(target, mJogTape[deck].data() + static_cast<size_t>(start) * kChannels,
                    static_cast<size_t>(head) * kChannels * sizeof(float));
    }
    mJogEngaged[deck] = false;
    mJogTapeLen[deck] = 0;
    mJogReadPos[deck] = 0.0;
    mJogStartAbsFrame[deck] = 0;
    mJogOutPos[deck] = 0;
    // Tail: the ordinary read(+stretch) path for the remainder - identical to the non-jog branch
    // (review patch, 5.13: the drain hand-back must use the PLAIN path's underrun predicate - the
    // RAW decode read vs requested - so a stretch-primed short OUTPUT is never miscounted as dry;
    // reusing produceJogTape here would have applied the jog-path's `read == 0` emptiness rule).
    const int32_t remaining = frames - head;
    int32_t tail;
    if (mStretchActive[deck].load(std::memory_order_acquire)) {
        // Story 5.15: the tail draws on the same owed-input ledger as the plain path (the raw read
        // is inside stretchRead now), and its honesty predicate is the raw read, not the receive.
        int32_t rawFramesRead = 0;
        bool ringDry = false;
        bool primingIgnored = false; // jog drain runs mid-playback: the prime is never hidden here
        tail = stretchRead(static_cast<int32_t>(deck), target + static_cast<size_t>(head) * kChannels, remaining,
                           rawFramesRead, ringDry, primingIgnored);
        mJogRingDry[deck] = ringDry;
    } else {
        const int32_t framesRead = mDecodeRingBuffers[deck].tryRead(target, head, remaining);
        tail = framesRead;
        mJogRingDry[deck] = framesRead < remaining;
    }
    return head + tail;
}

float OboeEngine::envelopeGainAt(int64_t position, int64_t startFrame, int64_t endFrame, float startGain, float endGain) {
    if (position < startFrame) return startGain;    // before the ramp: hold startGain (desktop GainRamp parity, Story 3.10)
    if (position >= endFrame) return endGain;       // hold endGain - outgoing stays silent until stopped
    if (endFrame <= startFrame) return endGain;     // degenerate span guard (commit side validates too)
    const double t = static_cast<double>(position - startFrame) / static_cast<double>(endFrame - startFrame);
    return startGain + (endGain - startGain) * static_cast<float>(t);
}

// --- Story 7.4 (AD-29/AD-30/AD-31/AD-32/AD-33): the whole-program delivery channel ---
//
// Publish: whole-record double buffering (control writes the buffer the render side is not reading,
// then flips one atomic index). Evaluate: fixed-array index arithmetic only - no allocation, no
// locks, no platform calls, no normalisation (AD-14/AD-31). The desktop twin of every decision here
// is DesktopAudioEngine's activateBlendProgram/resolveDeckProgram/mixDeckChunk blend path; the two
// are pinned to the same golden vectors by BlendProgramParityInstrumentedTest.

namespace {
constexpr int32_t kBlendOutcomeNotReady = 0;
constexpr int32_t kBlendOutcomeStalled = 1;
constexpr int32_t kBlendOutcomeLate = 2;
constexpr int32_t kBlendOutcomeReached = 3;
constexpr int32_t kBlendOutcomeEos = 4;
constexpr int32_t kBlendOutcomeCancelled = 5;
constexpr int32_t kBlendOutcomeCompleted = 6;
constexpr int32_t kBlendFeedbackAbsent = -1;
constexpr int32_t kBlendSeqRetries = 8;
} // namespace

bool OboeEngine::blendOutcomeIsTerminal(int32_t outcome) {
    return outcome == kBlendOutcomeCancelled || outcome == kBlendOutcomeCompleted;
}

void OboeEngine::recordBlendOutcome(int32_t deck, int32_t outcome) {
    DeckBlendState &state = mDeckBlend[static_cast<size_t>(deck)];
    const int32_t current = state.lastOutcome;
    if (blendOutcomeIsTerminal(current)) return;
    if (outcome > current) state.lastOutcome = outcome;   // BlendOutcome.precedence IS the ordinal
}

void OboeEngine::publishBlendFeedback(int32_t deck) {
    const size_t index = static_cast<size_t>(deck);
    DeckBlendState &state = mDeckBlend[index];
    if (state.revision == 0) return;   // nothing committed for this deck - no evidence to report
    BlendFeedbackSlot &slot = mBlendFeedback[index];
    // Seqlock: odd while writing, even when consistent. A reader that sees an odd or changed version
    // simply retries a bounded number of times (control side, never the audio thread).
    slot.seq.fetch_add(1, std::memory_order_acq_rel);
    std::atomic_thread_fence(std::memory_order_release);
    slot.fields[0] = state.revision;
    slot.fields[1] = state.programGeneration;
    slot.fields[2] = state.sourceOrigin;
    slot.fields[3] = state.audibleOrigin;
    slot.fields[4] = mAudibleFramesConsumed[index].load(std::memory_order_relaxed);
    // AD-30: this engine keeps no integral of the source-stream rate, so a genuine source position
    // cannot be served. Absence is reported rather than invented by scaling the audible position.
    slot.fields[5] = kBlendFeedbackAbsent;
    float epoch = state.rateEpoch;
    int64_t epochBits = 0;
    std::memcpy(&epochBits, &epoch, sizeof(epochBits));
    slot.fields[6] = epochBits;
    slot.fields[7] = state.releasedFrame;
    slot.fields[8] = state.lastOutcome;
    slot.fields[9] = state.completedFrame;
    slot.valid.store(true, std::memory_order_relaxed);
    std::atomic_thread_fence(std::memory_order_release);
    slot.seq.fetch_add(1, std::memory_order_acq_rel);
}

void OboeEngine::latchCancelledBlend(int32_t deck, int64_t revision) {
    DeckBlendState &state = mDeckBlend[static_cast<size_t>(deck)];
    state.revision = revision;
    state.latchActive = true;
    state.lastOutcome = kBlendOutcomeCancelled;
    publishBlendFeedback(deck);
}

const OboeEngine::BlendProgramRecord *OboeEngine::resolveDeckProgram(int32_t deck, const BlendProgramRecord *program) {
    DeckBlendState &state = mDeckBlend[static_cast<size_t>(deck)];
    if (program != nullptr) {
        int32_t slot = -1;
        for (int32_t i = 0; i < program->deckCount; ++i) {
            if (program->deckIndices[static_cast<size_t>(i)] == deck) {
                slot = i;
                break;
            }
        }
        if (slot < 0) {
            // This revision does not carry the deck: it was cancelled/superseded (AD-32). Latch the
            // last evaluated gain/EQ and report CANCELLED once - a cancelled fade never un-mutes.
            if (state.revision != 0 && program->revision >= state.revision &&
                !blendOutcomeIsTerminal(state.lastOutcome)) {
                latchCancelledBlend(deck, program->revision);
            }
            return nullptr;
        }
        const std::array<int64_t, kBlendDeckMetaStride> &meta = program->meta[static_cast<size_t>(slot)];
        const int64_t generation = mDeckSourceGeneration[static_cast<size_t>(deck)].load(std::memory_order_acquire);
        if (meta[0] != generation) {
            // AD-30: the stream was repositioned underneath the program (load/seek/clear/restart).
            // Its origins and curves no longer describe this audio, so drop it - reported as
            // CANCELLED, because a committed blend that never executed is exactly the "invented
            // outcome" AC-3 forbids. The latch is cleared too: a newly loaded track must be audible
            // at identity, never stuck at the faded gain of the track before it.
            state.revision = program->revision;
            state.programGeneration = meta[0];
            state.sourceOrigin = meta[1];
            state.audibleOrigin = meta[2];
            state.latchActive = false;
            state.latchGain = 1.0f;
            for (auto &band : state.latchEq) band = {{1.0f, 0.0f, 0.0f, 0.0f, 0.0f}};
            state.releasedFrame = -1;
            state.completedFrame = -1;
            state.lastOutcome = kBlendOutcomeCancelled;
            publishBlendFeedback(deck);
            return nullptr;
        }
        if (program->revision != state.revision && program->revision >= state.revision) {
            // Adopt-forward only (review finding): a published record is always the newest
            // (sharedCore revisions are monotonic), so an older head arriving here is a
            // regression — do not let it re-arm outcomes/epochs from stale numbers.
            const float tempo = mDeckTempo[static_cast<size_t>(deck)].load(std::memory_order_relaxed);
            state.revision = program->revision;
            state.programGeneration = meta[0];
            state.sourceOrigin = meta[1];
            state.audibleOrigin = meta[2];
            state.rateEpoch = (std::isfinite(tempo) && tempo > 0.0f) ? tempo : 1.0f;
            state.releasedFrame = -1;
            state.completedFrame = -1;
            state.lastOutcome = kBlendOutcomeNotReady;
            state.latchActive = false;
        }
        return program;
    }
    // No record at all: either none was activated, or the whole thing was withdrawn. A deck that
    // adopted a revision and is not terminal is cancelled here, so a whole-record withdrawal still
    // latches (AD-32).
    if (state.revision != 0 && !blendOutcomeIsTerminal(state.lastOutcome)) {
        latchCancelledBlend(deck, state.revision);
    }
    return nullptr;
}

void OboeEngine::resetBlendStateForSourceChange(int32_t deck) {
    // Control-side reset racing the render thread's publishBlendFeedback is safe under the
    // reader's bounded-retry protocol (review finding, verified by protocol walk): a reader
    // that snapshots the pre-reset even seq and reads a stale valid==true fails the final seq
    // re-check (the two fetch_adds land the seq at old+2, still even) and retries — so a
    // torn-but-consistent stale record is impossible, and absence is reported honestly (AD-33).
    const size_t index = static_cast<size_t>(deck);
    mDeckSourceGeneration[index].fetch_add(1, std::memory_order_acq_rel);
    DeckBlendState &state = mDeckBlend[index];
    state.revision = 0;
    state.programGeneration = 0;
    state.sourceOrigin = 0;
    state.audibleOrigin = 0;
    state.rateEpoch = 1.0f;
    state.releasedFrame = -1;
    state.completedFrame = -1;
    state.lastOutcome = kBlendOutcomeNotReady;
    state.latchActive = false;
    state.latchGain = 1.0f;
    for (auto &band : state.latchEq) band = {{1.0f, 0.0f, 0.0f, 0.0f, 0.0f}};
    BlendFeedbackSlot &slot = mBlendFeedback[index];
    slot.seq.fetch_add(1, std::memory_order_acq_rel);
    slot.valid.store(false, std::memory_order_relaxed);
    slot.seq.fetch_add(1, std::memory_order_acq_rel);
}

bool OboeEngine::setBlendProgram(
        int64_t revision,
        int32_t gateDeckIndex,
        int64_t gateFrameInclusive,
        int32_t deckCount,
        const int32_t *deckIndices,
        const int64_t *deckMeta,
        const int64_t *gainFrames,
        const float *gainValues,
        const float *eqCoefficients) {
    // Control thread only. Structural validation ONLY (core already validated musical content):
    // a program this fixed storage cannot hold is refused, never truncated (AD-29).
    if (revision <= 0) {
        LOGE("setBlendProgram: non-positive revision %lld refused", static_cast<long long>(revision));
        return false;
    }
    if (deckCount <= 0 || deckCount > kMaxDecks) {
        LOGE("setBlendProgram: deckCount %d outside 1..%d refused", deckCount, kMaxDecks);
        return false;
    }
    for (int32_t i = 0; i < deckCount; ++i) {
        const int32_t deck = deckIndices[i];
        if (deck < 0 || deck >= kMaxDecks) {
            LOGE("setBlendProgram: deck index %d outside 0..%d refused", deck, kMaxDecks - 1);
            return false;
        }
        // A deck may carry exactly ONE slot of the record (resolveDeckProgram binds by first
        // match); a duplicate would silently overwrite the second deck's slot (review finding).
        for (int32_t j = i + 1; j < deckCount; ++j) {
            if (deckIndices[j] == deck) {
                LOGE("setBlendProgram: duplicate deck index %d - refused", deck);
                return false;
            }
        }
        const int64_t *meta = deckMeta + static_cast<size_t>(i) * kBlendDeckMetaStride;
        const int64_t gainCount = meta[5];
        if (gainCount < 2 || gainCount > kMaxGainKnots) {
            LOGE("setBlendProgram: gain knot count %lld outside 2..%d refused",
                 static_cast<long long>(gainCount), kMaxGainKnots);
            return false;
        }
        for (int32_t band = 0; band < kBlendEqBands; ++band) {
            const int64_t knots = meta[6 + band];
            if (knots < 0 || knots > kMaxEqKnots) {
                LOGE("setBlendProgram: eq band %d knot count %lld outside 0..%d refused",
                     band, static_cast<long long>(knots), kMaxEqKnots);
                return false;
            }
            if (knots > 0 && meta[12 + band] <= 0) {
                LOGE("setBlendProgram: eq band %d interval %lld is not positive - refused",
                     band, static_cast<long long>(meta[12 + band]));
                return false;
            }
        }
    }
    if (gateDeckIndex >= 0) {
        bool found = false;
        for (int32_t i = 0; i < deckCount; ++i) {
            if (deckIndices[i] == gateDeckIndex) found = true;
        }
        if (!found) {
            LOGE("setBlendProgram: release gate deck %d has no entry - refused", gateDeckIndex);
            return false;
        }
    }

    BlendProgramRecord &next = blendWriteBuffer();
    next.revision = revision;
    next.gateDeck = gateDeckIndex;
    next.gateFrameInclusive = gateFrameInclusive;
    next.deckCount = deckCount;
    for (int32_t i = 0; i < deckCount; ++i) {
        const size_t slot = static_cast<size_t>(i);
        next.deckIndices[slot] = deckIndices[i];
        std::memcpy(next.meta[slot].data(),
                    deckMeta + slot * static_cast<size_t>(kBlendDeckMetaStride),
                    sizeof(int64_t) * static_cast<size_t>(kBlendDeckMetaStride));
        std::memcpy(next.gainFrames[slot].data(),
                    gainFrames + slot * static_cast<size_t>(kMaxGainKnots),
                    sizeof(int64_t) * static_cast<size_t>(kMaxGainKnots));
        std::memcpy(next.gainValues[slot].data(),
                    gainValues + slot * static_cast<size_t>(kMaxGainKnots),
                    sizeof(float) * static_cast<size_t>(kMaxGainKnots));
        std::memcpy(next.eqCoefficients[slot].data(),
                    eqCoefficients + slot * static_cast<size_t>(kMaxEqKnots) * static_cast<size_t>(kBlendEqBands) * 5,
                    sizeof(float) * static_cast<size_t>(kMaxEqKnots) * static_cast<size_t>(kBlendEqBands) * 5);
    }
    for (int32_t i = deckCount; i < kMaxDecks; ++i) {
        next.deckIndices[static_cast<size_t>(i)] = -1;
    }
    // Payload fully written before the index flips: the render side reads the index with acquire, so
    // a callback that observes the new buffer also observes every field in it.
    const int32_t current = mBlendPublished.load(std::memory_order_relaxed);
    mBlendPublished.store(current ^ 1, std::memory_order_release);
    return true;
}

void OboeEngine::clearBlendProgram() {
    // Withdraw the whole record. The write buffer of the newly published (inactive) side keeps its
    // stale content, but revision 0 means "no program", and the render side latches per deck.
    BlendProgramRecord &next = blendWriteBuffer();
    next.revision = 0;
    next.gateDeck = -1;
    next.gateFrameInclusive = 0;
    next.deckCount = 0;
    for (auto &deck : next.deckIndices) deck = -1;
    const int32_t current = mBlendPublished.load(std::memory_order_relaxed);
    mBlendPublished.store(current ^ 1, std::memory_order_release);
}

bool OboeEngine::readBlendFeedback(int32_t deckIndex, int64_t out[kBlendFeedbackFields]) const {
    const size_t deck = static_cast<size_t>(clampedDeckIndex(deckIndex));
    const BlendFeedbackSlot &slot = mBlendFeedback[deck];
    for (int32_t attempt = 0; attempt < kBlendSeqRetries; ++attempt) {
        const uint32_t before = slot.seq.load(std::memory_order_acquire);
        if ((before & 1u) != 0u) continue;   // mid-write; retry (bounded)
        if (!slot.valid.load(std::memory_order_relaxed)) return false;
        for (int32_t i = 0; i < kBlendFeedbackFields; ++i) out[i] = slot.fields[static_cast<size_t>(i)];
        std::atomic_thread_fence(std::memory_order_acquire);
        if (slot.seq.load(std::memory_order_relaxed) == before) return true;
    }
    return false;   // torn for longer than the retry budget: report absence, never a half record
}

int64_t OboeEngine::deckSourceGeneration(int32_t deckIndex) const {
    return mDeckSourceGeneration[static_cast<size_t>(clampedDeckIndex(deckIndex))].load(std::memory_order_acquire);
}

float OboeEngine::gainPolylineAt(const int64_t *frames, const float *gains, int32_t count, int64_t frame,
                                 int32_t &cursor) {
    // The knot contract guarantees count >= 2 (setBlendProgram refuses anything below it — review
    // decision D1: the 2-knot minimum IS the constant-gain encoding, two identical knots) — this
    // guard only stop-gaps a future caller regression, never an audio-path decision.
    if (count < 1) return 1.0f;
    if (frame <= frames[0]) return gains[0];
    const int32_t last = count - 1;
    if (frame >= frames[last]) return gains[last];
    if (cursor < 0) cursor = 0;
    if (cursor > last - 1) cursor = last - 1;
    while (cursor < last - 1 && frames[cursor + 1] <= frame) ++cursor;
    while (cursor > 0 && frames[cursor] > frame) --cursor;
    const int64_t span = frames[cursor + 1] - frames[cursor];
    if (span <= 0) return gains[cursor + 1];
    const double t = static_cast<double>(frame - frames[cursor]) / static_cast<double>(span);
    return gains[cursor] + static_cast<float>(t * static_cast<double>(gains[cursor + 1] - gains[cursor]));
}

std::array<OboeEngine::BiquadState, 2> &OboeEngine::eqStateFor(int32_t deck, int32_t band) {
    const size_t index = static_cast<size_t>(deck);
    if (band == 0) return mEqBassState[index];
    if (band == 1) return mEqMidState[index];
    return mEqTrebleState[index];
}

void OboeEngine::applyEqBandFixed(int32_t deck, int32_t band, const float *coefficients5, float *target,
                                  int32_t outFrames, int32_t fromFrame) {
    const float b0 = coefficients5[0];
    const float b1 = coefficients5[1];
    const float b2 = coefficients5[2];
    const float a1 = coefficients5[3];
    const float a2 = coefficients5[4];
    // Same fail-closed discipline as the legacy cascade: a non-finite set means identity for this
    // band for this callback, and the band's history is ditched so no poison can outlive it.
    if (!(std::isfinite(b0) && std::isfinite(b1) && std::isfinite(b2) && std::isfinite(a1) &&
          std::isfinite(a2))) {
        eqStateFor(deck, band) = {};
        return;
    }
    auto &states = eqStateFor(deck, band);
    for (int32_t i = fromFrame; i < outFrames; ++i) {
        for (int32_t ch = 0; ch < kChannels; ++ch) {
            float &sample = target[static_cast<size_t>(i) * kChannels + static_cast<size_t>(ch)];
            sample = applyBiquad(states[static_cast<size_t>(ch)], b0, b1, b2, a1, a2, sample);
        }
    }
}

void OboeEngine::applyEqBandCurve(int32_t deck, int32_t band, const BlendProgramRecord &record,
                                  int32_t recordIndex, int64_t startPosition, float *target,
                                  int32_t outFrames) {
    const std::array<int64_t, kBlendDeckMetaStride> &meta = record.meta[static_cast<size_t>(recordIndex)];
    const int64_t knotCount = meta[6 + band];
    if (knotCount <= 0) return;
    const int64_t knotStart = meta[9 + band];
    const int64_t interval = meta[12 + band];
    if (interval <= 0) return;
    const float *bandCoefficients = reinterpret_cast<const float *>(
        record.eqCoefficients[static_cast<size_t>(recordIndex)].data()) +
        static_cast<size_t>(band) * static_cast<size_t>(kMaxEqKnots) * 5;
    // Piecewise-constant lookup (sharedCore EqBandCurve.coefficientsAt parity): index arithmetic
    // only, and the filter state carries across segments so this stays ONE cascade.
    int32_t offset = 0;
    int64_t position = startPosition;
    int64_t index = 0;
    if (position > knotStart) index = (position - knotStart) / interval;
    if (index > knotCount - 1) index = knotCount - 1;
    if (index < 0) index = 0;
    while (offset < outFrames) {
        int64_t segment;
        if (index >= knotCount - 1) {
            segment = outFrames - offset;   // the last knot holds for the rest of the chunk
        } else {
            segment = knotStart + (index + 1) * interval - position;
            if (segment < 1) segment = 1;
            if (segment > outFrames - offset) segment = outFrames - offset;
        }
        const int32_t end = offset + static_cast<int32_t>(segment);
        applyEqBandFixed(deck, band,
                         bandCoefficients + static_cast<size_t>(index) * 5,
                         target, end, offset);
        offset = end;
        position += segment;
        ++index;
    }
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

int64_t OboeEngine::stubUnderrunCount() const {
    return mStubUnderrunCount.load(std::memory_order_relaxed);
}

int64_t OboeEngine::streamXRunCount() const {
    if (!mStream) return 0;
    oboe::ResultWithValue<int32_t> result = mStream->getXRunCount();
    return result ? static_cast<int64_t>(result.value()) : 0;
}

int32_t OboeEngine::sampleRate() const { return mSampleRate.load(std::memory_order_relaxed); }

int32_t OboeEngine::framesPerBurst() const {
    return mStream ? mStream->getFramesPerBurst() : 0;
}

bool OboeEngine::isUsingLowLatencyPath() const { return mUsingLowLatency.load(std::memory_order_relaxed); }

oboe::DataCallbackResult OboeEngine::onAudioReady(oboe::AudioStream *stream, void *audioData, int32_t numFrames) {
    struct CallbackObservation {
        std::atomic<int32_t>& count;
        explicit CallbackObservation(std::atomic<int32_t>& value) : count(value) { count.fetch_add(1, std::memory_order_acq_rel); }
        ~CallbackObservation() { count.fetch_sub(1, std::memory_order_release); }
    } observation(mDiagnosticCallbacks);
    // Story 5.15 diagnostics: start of this callback's wall-clock measurement (see
    // recordCallbackDuration; never used for musical timing - AD-20).
    const int64_t callbackStartNanos = std::chrono::duration_cast<std::chrono::nanoseconds>(
            std::chrono::steady_clock::now().time_since_epoch()).count();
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

    // Story 5.15 diagnostics: per-callback totals for the spike ring - how much raw input the decks
    // pulled off their decode rings and how many output frames they rendered. Purely observational;
    // never read by the render logic itself (AD-20 untouched).
    int64_t callbackFedFrames = 0;
    int64_t callbackOutFrames = 0;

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
        // legitimately sum past +/-1.0; the mix is clamped to the valid range AFTER the master
        // stage (Review patch, Story 2.18 - the pinned chain is "summed across decks, x
        // masterVolume, then clamp"; clamping the raw sum BEFORE the master multiply would
        // double-clip hot two-deck material at the default equal-power center and make Android
        // audibly quieter than desktop).
        bool anySounding = false;
        bool anyPartialRead = false;
        std::fill(stereo, stereo + static_cast<size_t>(framesThisCallback) * kChannels, 0.0f);

        // --- Story 7.4 (AD-29/AD-30/AD-32): ONE program read per callback, then a per-deck pre-pass.
        // The record comes from the whole-record double buffer: one acquire index read, one buffer,
        // used for this callback's whole duration (never a torn revision). Adoption, staleness,
        // cancellation and the release-gate role are all resolved BEFORE any deck renders, because
        // each of them changes what that deck may play.
        const int32_t blendIndex = mBlendPublished.load(std::memory_order_acquire);
        const BlendProgramRecord &blendRecord = mBlendPrograms[static_cast<size_t>(blendIndex & 1)];
        const BlendProgramRecord *program = blendRecord.revision != 0 ? &blendRecord : nullptr;
        const int32_t gateDeck = program != nullptr ? program->gateDeck : -1;
        const int64_t gateFrame = program != nullptr ? program->gateFrameInclusive : 0;
        bool gateReleaseMissed = false;
        int32_t gateReleaseOffset[kMaxDecks];
        const BlendProgramRecord *deckProgram[kMaxDecks];
        int32_t deckProgramSlot[kMaxDecks];
        bool deckGated[kMaxDecks];
        bool deckSkip[kMaxDecks];
        for (int32_t deck = 0; deck < kMaxDecks; ++deck) {
            const size_t index = static_cast<size_t>(deck);
            gateReleaseOffset[index] = -1;
            deckProgram[index] = nullptr;
            deckProgramSlot[index] = -1;
            deckGated[index] = false;
            deckSkip[index] = false;
            if (!mUsingDecodedTrackSource[index].load(std::memory_order_relaxed)) {
                deckSkip[index] = true; // deck not loaded at all - contributes nothing
                continue;
            }
            deckProgram[index] = resolveDeckProgram(deck, program);
            if (deckProgram[index] != nullptr) {
                for (int32_t i = 0; i < program->deckCount; ++i) {
                    if (program->deckIndices[static_cast<size_t>(i)] == deck) {
                        deckProgramSlot[index] = i;
                        break;
                    }
                }
            }
            const bool released = mDeckBlend[index].releasedFrame >= 0;
            deckGated[index] = deckProgram[index] != nullptr && gateDeck >= 0 && gateDeck != deck && !released;
            if (mDecodedSourcePaused[index].load(std::memory_order_relaxed) && !released) {
                // A gate-held deck is deliberately paused by control and the gate is what releases
                // it, so the pause must not skip the gating decision; a deck the program has already
                // released is program-owned transport. Everything else is deliberate silence - no
                // drain, never an underrun.
                if (!deckGated[index]) {
                    deckSkip[index] = true;
                    continue;
                }
            }
        }
        // Two passes (AD-29): every deck that is NOT gate-held renders first - the gate OWNER
        // included, since its advancing position is what releases the others - then each held deck
        // renders at the exact release frame resolved above, mid-buffer rather than at the edge.
        for (int32_t pass = 0; pass <= 1; ++pass) {
        for (int32_t deck = 0; deck < kMaxDecks; ++deck) {
            const size_t index = static_cast<size_t>(deck);
            if (deckSkip[index]) continue;
            const bool gated = deckGated[index];
            if ((pass == 1) != gated) continue;
            if (gated && gateReleaseOffset[index] < 0) {
                // Still held: contributes nothing this chunk and its audible position does not
                // move. Reported honestly as NOT_READY - never "late" or "reached".
                recordBlendOutcome(deck, kBlendOutcomeNotReady);
                publishBlendFeedback(deck);
                continue;
            }
            const int32_t releaseOffset = gated ? gateReleaseOffset[index] : 0;
            const int32_t wanted = framesThisCallback - releaseOffset;
            if (wanted <= 0) {
                recordBlendOutcome(deck, kBlendOutcomeNotReady);
                publishBlendFeedback(deck);
                continue;
            }
            float *target = (gated || anySounding) ? scratch : stereo;
            if (gated) {
                // The released deck's own audible space starts at the release frame, so it renders
                // its block from index 0 and the block is summed at the release offset afterwards:
                // no pre-release audio is invented and no audio is moved earlier by a mid-buffer
                // release.
                std::fill(scratch, scratch + static_cast<size_t>(wanted) * kChannels, 0.0f);
                mDeckBlend[index].releasedFrame = gateFrame;
                recordBlendOutcome(deck, gateReleaseMissed ? kBlendOutcomeLate : kBlendOutcomeReached);
            }
            anySounding = true;
            // Story 3.4: the OUTPUT-timeline position of this chunk's first frame. Envelopes are
            // indexed against post-stretch audible positions - what is actually heard.
            const int64_t chunkStartAudible =
                mAudibleFramesConsumed[static_cast<size_t>(deck)].load(std::memory_order_relaxed);

            // --- Story 5.13 (AD-25): read stage. When a jog rate-bend is committed (or a prior
            // one is still draining) the deck reads through the consumer-side resampler; otherwise
            // the plain read (+ stretch) path - unchanged and bit-exact. `tapeAdvance` is the tape
            // position delta: the frames produced on every non-jog path, the fractional-rate tape
            // consumed on the jog path (AC-4).
            const bool jogActive = mJogActive[static_cast<size_t>(deck)].load(std::memory_order_acquire) != 0;
            int32_t outFrames;
            int64_t tapeAdvance;
            bool deckPartialRead;
            if (jogActive || mJogEngaged[static_cast<size_t>(deck)]) {
                if (jogActive) {
                    if (!mJogEngaged[static_cast<size_t>(deck)]) {
                        engageJog(static_cast<int32_t>(deck));
                    }
                    outFrames = applyJogResample(static_cast<int32_t>(deck), target, wanted, tapeAdvance);
                } else {
                    outFrames = drainAndDisengageJog(static_cast<int32_t>(deck), target, wanted);
                    tapeAdvance = outFrames;
                }
                deckPartialRead = mJogRingDry[static_cast<size_t>(deck)];
            } else if (mStretchActive[static_cast<size_t>(deck)].load(std::memory_order_acquire)) {
                // --- Story 3.4, Task 5 / Story 5.15: live SoundTouch time-stretch ---
                // Engaged only when the control side committed a genuinely non-unity tempo; the
                // identity branch below stays bit-exact (pre-Story-3.4 behaviour). The RAW read has
                // to live inside stretchRead, because how much input a full callback owes depends
                // on the committed tempo (see its ledger): at tempo > 1 one callback's worth of
                // input yields less than one callback of output, so the old "read one callback,
                // feed it, silence-fill the shortfall" shape padded every callback with silence
                // and paced stretched playback at the SOURCE tempo. `ringDry` is the honest
                // starvation signal; a short FIFO receive is AD-16 latency, never an underrun.
                int32_t rawFramesRead = 0;
                bool ringDry = false;
                bool stretchPriming = false;
                outFrames = stretchRead(static_cast<int32_t>(deck), target, wanted, rawFramesRead, ringDry, stretchPriming);
                callbackFedFrames += rawFramesRead; // Story 5.15 diagnostics (see above)
                tapeAdvance = outFrames;
                deckPartialRead = ringDry;
                if (stretchPriming && mStretchMuteUntilPrimed[static_cast<size_t>(deck)] != 0) {
                    // This deck has not sounded since load. Hide partial prime output until the
                    // FIFO supplies a complete buffer; preserve the consumed-tape position.
                    // The discarded head is variable, not a measured ~10 ms or ~45-50 ms constant.
                    // The clean first-beep capture starts after priming and does not isolate this
                    // mute's effect (AC-5 evidence limit; head-trim parity is deferred 5.15-W2).
                    std::fill(target, target + static_cast<size_t>(wanted) * kChannels, 0.0f);
                    outFrames = 0;
                    // tapeAdvance deliberately keeps the produced frame count: the audible position
                    // advances by what was consumed, so scheduling/beat-grid math stays truthful.
                }
            } else {
                const int32_t framesRead = mDecodeRingBuffers[static_cast<size_t>(deck)].tryRead(target, wanted);
                outFrames = framesRead;
                // Identity path: bit-exact pre-Story-3.4 behaviour (no processor involvement).
                tapeAdvance = outFrames;
                deckPartialRead = framesRead < wanted;
            }
            // Review patch (Story 5.15): this deck has now genuinely sounded, so no later
            // re-engagement of its stretcher (after a seek, or a tempo crossing through unity) may
            // hide the prime behind silence - AC-5's "never mute an already-sounding deck".
            if (outFrames > 0) {
                mStretchEverSounded[static_cast<size_t>(deck)].store(true, std::memory_order_relaxed);
                // A first stretch may be revoked before priming finishes. If unity then sounds,
                // the later re-engagement must not retain that first read's muted-prime decision.
                mStretchMuteUntilPrimed[static_cast<size_t>(deck)] = 0;
            }
            callbackOutFrames += outFrames; // Story 5.15 diagnostics (see above)

            // --- Story 2.19 + Story 7.4: real per-deck 3-band EQ (AD-2 chain order: stretch -> EQ -> gain) ---
            // Cascaded bass -> mid -> treble, each band's own left/right filter state for THIS
            // deck, applied before the gain loop below and before the mixer sum. Coefficients are
            // relaxed atomic loads - always well-defined (identity by default), no gate needed.
            //
            // Story 7.4 precedence (AD-29/AD-34): while this deck has a program entry, each band's
            // movement comes from the program's precomputed curve, evaluated at the deck's own
            // audible position - the per-field coefficients are INERT for that band. A band the user
            // has taken over (ownership mask) uses the per-field value INSTEAD (never multiplied by
            // the curve). A deck with no program keeps the pre-7.4 path byte-for-byte; a cancelled
            // program keeps its last evaluated coefficients (AD-32 latch - never a mid-fade snap).
            if (outFrames > 0) {
                const float legacyBands[kBlendEqBands][5] = {
                    {mEqBassB0[index].load(std::memory_order_relaxed), mEqBassB1[index].load(std::memory_order_relaxed),
                     mEqBassB2[index].load(std::memory_order_relaxed), mEqBassA1[index].load(std::memory_order_relaxed),
                     mEqBassA2[index].load(std::memory_order_relaxed)},
                    {mEqMidB0[index].load(std::memory_order_relaxed), mEqMidB1[index].load(std::memory_order_relaxed),
                     mEqMidB2[index].load(std::memory_order_relaxed), mEqMidA1[index].load(std::memory_order_relaxed),
                     mEqMidA2[index].load(std::memory_order_relaxed)},
                    {mEqTrebleB0[index].load(std::memory_order_relaxed), mEqTrebleB1[index].load(std::memory_order_relaxed),
                     mEqTrebleB2[index].load(std::memory_order_relaxed), mEqTrebleA1[index].load(std::memory_order_relaxed),
                     mEqTrebleA2[index].load(std::memory_order_relaxed)},
                };
                const bool blendEqActive = deckProgram[deck] != nullptr || mDeckBlend[index].latchActive;
                if (!blendEqActive) {
                    // Pre-7.4 path, unchanged: ONE finiteness decision for the whole cascade, then a
                    // single pass. Review patch (Story 2.19, ECH-1): if any loaded coefficient were
                    // somehow non-finite, fail the whole cascade closed to identity for this callback
                    // AND reset each band's filter memory, so no NaN can ever multiply into y1/y2 and
                    // outlive a track load.
                    const bool eqCoefficientsFinite =
                            std::isfinite(legacyBands[0][0]) && std::isfinite(legacyBands[0][1]) &&
                            std::isfinite(legacyBands[0][2]) && std::isfinite(legacyBands[0][3]) &&
                            std::isfinite(legacyBands[0][4]) &&
                            std::isfinite(legacyBands[1][0]) && std::isfinite(legacyBands[1][1]) &&
                            std::isfinite(legacyBands[1][2]) && std::isfinite(legacyBands[1][3]) &&
                            std::isfinite(legacyBands[1][4]) &&
                            std::isfinite(legacyBands[2][0]) && std::isfinite(legacyBands[2][1]) &&
                            std::isfinite(legacyBands[2][2]) && std::isfinite(legacyBands[2][3]) &&
                            std::isfinite(legacyBands[2][4]);
                    auto &bassState = mEqBassState[index];
                    auto &midState = mEqMidState[index];
                    auto &trebleState = mEqTrebleState[index];
                    for (int32_t i = 0; i < outFrames; ++i) {
                        for (int32_t ch = 0; ch < kChannels; ++ch) {
                            float &sample = target[static_cast<size_t>(i) * kChannels + static_cast<size_t>(ch)];
                            if (eqCoefficientsFinite) {
                                sample = applyBiquad(bassState[static_cast<size_t>(ch)], legacyBands[0][0], legacyBands[0][1],
                                                     legacyBands[0][2], legacyBands[0][3], legacyBands[0][4], sample);
                                sample = applyBiquad(midState[static_cast<size_t>(ch)], legacyBands[1][0], legacyBands[1][1],
                                                     legacyBands[1][2], legacyBands[1][3], legacyBands[1][4], sample);
                                sample = applyBiquad(trebleState[static_cast<size_t>(ch)], legacyBands[2][0], legacyBands[2][1],
                                                     legacyBands[2][2], legacyBands[2][3], legacyBands[2][4], sample);
                            }
                            // else: identity pass-through for this callback (b0=1, b1/b2/a1/a2=0) -
                            // sample is left untouched.
                        }
                    }
                    if (!eqCoefficientsFinite) {
                        // Ditch any poison that might already sit in the filter memory before the
                        // next finite publish restores real filtering.
                        mEqBassState[index] = {};
                        mEqMidState[index] = {};
                        mEqTrebleState[index] = {};
                    }
                } else {
                    const BlendProgramRecord *entry = deckProgram[deck];
                    const int32_t slot = deckProgramSlot[deck];
                    const int64_t ownedMask = entry != nullptr ? entry->meta[static_cast<size_t>(slot)][4] : 0;
                    for (int32_t band = 0; band < kBlendEqBands; ++band) {
                        const bool owned = (ownedMask & (kBlendOwnedEqBass << band)) != 0;
                        const bool curveApplies = entry != nullptr && !owned &&
                            entry->meta[static_cast<size_t>(slot)][6 + band] > 0;
                        if (curveApplies) {
                            applyEqBandCurve(deck, band, *entry, slot, chunkStartAudible, target, outFrames);
                        } else if (mDeckBlend[index].latchActive && entry == nullptr) {
                            applyEqBandFixed(deck, band, mDeckBlend[index].latchEq[static_cast<size_t>(band)].data(),
                                             target, outFrames, 0);
                        } else {
                            applyEqBandFixed(deck, band, legacyBands[band], target, outFrames, 0);
                        }
                    }
                    if (entry != nullptr) {
                        // AD-32: keep what this chunk actually ended on, per band, so a cancellation
                        // holds it instead of reverting to identity/user values mid-fade.
                        const int64_t lastPosition = chunkStartAudible + outFrames - 1;
                        for (int32_t band = 0; band < kBlendEqBands; ++band) {
                            const bool owned = (ownedMask & (kBlendOwnedEqBass << band)) != 0;
                            const int64_t knots = entry->meta[static_cast<size_t>(slot)][6 + band];
                            auto &latch = mDeckBlend[index].latchEq[static_cast<size_t>(band)];
                            if (!owned && knots > 0) {
                                const int64_t knotStart = entry->meta[static_cast<size_t>(slot)][9 + band];
                                const int64_t interval = entry->meta[static_cast<size_t>(slot)][12 + band];
                                int64_t knotIndex = lastPosition > knotStart
                                        ? (lastPosition - knotStart) / interval : 0;
                                if (knotIndex > knots - 1) knotIndex = knots - 1;
                                if (knotIndex < 0) knotIndex = 0;
                                const float *coefficients = reinterpret_cast<const float *>(
                                    entry->eqCoefficients[static_cast<size_t>(slot)].data()) +
                                    static_cast<size_t>(band) * static_cast<size_t>(kMaxEqKnots) * 5 +
                                    static_cast<size_t>(knotIndex) * 5;
                                for (int32_t i = 0; i < 5; ++i) latch[static_cast<size_t>(i)] = coefficients[i];
                            } else {
                                for (int32_t i = 0; i < 5; ++i) latch[static_cast<size_t>(i)] = legacyBands[band][i];
                            }
                        }
                    }
                }
            }

            // --- Story 3.4, Task 5: real per-deck transition envelope (replaces applyGainPassthrough) ---
            // Story 2.18: now ALSO folds in this deck's crossfader gain (AD-2's "mixer/crossfader"
            // stage) - both are per-deck, pre-sum multiplies, so they combine into ONE per-frame
            // multiply. Evaluated per output frame at that frame's own audible position, BEFORE
            // the mixer sum - exactly where AD-21 places the envelope (on each deck's own signal).
            // A revoked/absent envelope or crossfader entry leaves that factor at identity gain.
            //
            // Story 2.18 critical fix: this loop previously only ran when mEnvelopeActive was set,
            // which SKIPPED it entirely whenever no transition envelope was active - the common
            // case. The crossfader must apply regardless of envelope activity, so the guard is now
            // `outFrames > 0` alone; each factor independently defaults to identity.
            //
            // Story 7.4 precedence (AD-29/AD-34): with a program entry, the gain node's movement
            // comes from the program's committed polyline and the per-field envelope is INERT for
            // this deck; a user-owned GAIN (ownership mask) uses the per-field envelope instead.
            // The crossfader is always the user's own control and is never part of a program
            // (AD-21). A cancelled program keeps its last evaluated gain (AD-32 - never an un-mute).
            const float crossfaderGain = mCrossfaderGain[static_cast<size_t>(deck)].load(std::memory_order_relaxed);
            const bool envelopeActive = mEnvelopeActive[static_cast<size_t>(deck)].load(std::memory_order_acquire);
            if (outFrames > 0) {
                const int64_t envStart = mEnvStartFrame[static_cast<size_t>(deck)].load(std::memory_order_relaxed);
                const int64_t envEnd = mEnvEndFrame[static_cast<size_t>(deck)].load(std::memory_order_relaxed);
                const float g0 = mEnvStartGain[static_cast<size_t>(deck)].load(std::memory_order_relaxed);
                const float g1 = mEnvEndGain[static_cast<size_t>(deck)].load(std::memory_order_relaxed);
                const BlendProgramRecord *gainEntry = deckProgram[deck];
                const int32_t gainSlot = deckProgramSlot[deck];
                const bool gainOwned = gainEntry != nullptr &&
                    (gainEntry->meta[static_cast<size_t>(gainSlot)][4] & kBlendOwnedGain) != 0;
                const bool polylineApplies = gainEntry != nullptr && !gainOwned;
                const int32_t gainKnots = polylineApplies
                    ? static_cast<int32_t>(gainEntry->meta[static_cast<size_t>(gainSlot)][5]) : 0;
                const int64_t *gainFrames = polylineApplies ? gainEntry->gainFrames[static_cast<size_t>(gainSlot)].data() : nullptr;
                const float *gainValues = polylineApplies ? gainEntry->gainValues[static_cast<size_t>(gainSlot)].data() : nullptr;
                int32_t gainCursor = 0;
                int64_t position = chunkStartAudible;
                float lastNodeGain = mDeckBlend[index].latchGain;
                for (int32_t i = 0; i < outFrames; ++i, ++position) {
                    float nodeGain;
                    if (polylineApplies && gainKnots >= 2) {
                        nodeGain = gainPolylineAt(gainFrames, gainValues, gainKnots, position, gainCursor);
                    } else if (gainEntry != nullptr) {
                        // User owns the gain for this deck: the per-field envelope IS the authority.
                        nodeGain = envelopeActive ? envelopeGainAt(position, envStart, envEnd, g0, g1) : 1.0f;
                    } else if (mDeckBlend[index].latchActive) {
                        nodeGain = mDeckBlend[index].latchGain;
                    } else {
                        nodeGain = envelopeActive ? envelopeGainAt(position, envStart, envEnd, g0, g1) : 1.0f;
                    }
                    lastNodeGain = nodeGain;
                    const float gain = nodeGain * crossfaderGain;
                    target[static_cast<size_t>(i) * kChannels + 0] *= gain;
                    target[static_cast<size_t>(i) * kChannels + 1] *= gain;
                }
                if (gainEntry != nullptr) mDeckBlend[index].latchGain = lastNodeGain;
            }

            // Story 2.13 (Prep D, AD-20): the ONLY place this deck's audible position advances -
            // Story 3.4 semantics shift: by OUT frames genuinely produced (post-stretch), never
            // framesThisCallback or raw framesRead, so a partial/underrun read or a FIFO still
            // priming never claims audio that was not really there. Story 5.13: on the jog path the
            // advance is the fractional-rate TAPE consumed (tapeAdvance), keeping this counter the
            // true post-stretch tape position (AD-25/AC-4).
            if (!mDiagnosticPcm.empty() && outFrames > 0 && mDiagnosticFirst[deck] < 0) {
                mDiagnosticFirst[deck] = mFrameCount.load(std::memory_order_relaxed);
                mDiagnosticPosition[deck] = chunkStartAudible;
            }
            const int64_t audibleNow =
                mAudibleFramesConsumed[static_cast<size_t>(deck)].fetch_add(tapeAdvance, std::memory_order_relaxed) + tapeAdvance;
            // Story 7.4 (AD-29): when THIS deck owns the release gate, its advancing position is
            // what releases the other decks - resolved to a buffer offset so a gate that falls
            // inside this callback buffer releases at that exact frame, not at the buffer edge. A
            // gate already strictly behind us is reported LATE (a target passed without being
            // observed at the exact frame), never relabelled as reached; a gate landing exactly on
            // the buffer's first frame is released at offset 0 and is ON TIME.
            if (program != nullptr && gateDeck == deck) {
                int32_t offset = -1;
                if (gateFrame < chunkStartAudible) {
                    gateReleaseMissed = true;
                    offset = 0;
                } else if (gateFrame < audibleNow) {
                    const int64_t delta = gateFrame - chunkStartAudible;
                    offset = static_cast<int32_t>(delta);
                    if (offset < 0) offset = 0;
                    if (offset > framesThisCallback - 1) offset = framesThisCallback - 1;
                }
                if (offset >= 0) {
                    for (int32_t other = 0; other < kMaxDecks; ++other) {
                        const size_t otherIndex = static_cast<size_t>(other);
                        if (other == deck) continue;
                        if (deckProgram[otherIndex] == nullptr) continue;
                        if (!mUsingDecodedTrackSource[otherIndex].load(std::memory_order_relaxed)) continue;
                        if (mDeckBlend[otherIndex].releasedFrame >= 0) continue;
                        gateReleaseOffset[otherIndex] = offset;
                    }
                }
            }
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
                int32_t slotIndex = counted;
                while (slotIndex < scheduleSize && slotIndex < static_cast<int32_t>(targets.size()) &&
                       targets[static_cast<size_t>(slotIndex)] <= audibleNow) {
                    slotIndex++;
                }
                if (slotIndex > counted) {
                    mCompletedScheduleTargets[static_cast<size_t>(deck)].fetch_add(slotIndex - counted, std::memory_order_relaxed);
                }
            }
            // Story 3.4: silence-fill discipline splits in two. A short RING read is a genuine
            // underrun (counted below); a short STRETCHER receive is FIFO latency (~100 ms,
            // AD-16) and must NOT count as starvation - both cases leave the tail zeroed so
            // nothing stale leaks into the mix.
            if (outFrames < wanted) {
                std::fill(target + static_cast<size_t>(outFrames) * kChannels,
                          target + static_cast<size_t>(wanted) * kChannels, 0.0f);
            }
            if (deckPartialRead) {
                anyPartialRead = true;
            }
            if (gated) {
                // The released deck's block was rendered from index 0 of `scratch` and is summed
                // into the mix at the release offset - frames before it stay silent (the mix buffer
                // was zeroed), so no pre-release audio is invented and none is moved earlier.
                float *mixInto = stereo + static_cast<size_t>(releaseOffset) * kChannels;
                for (size_t i = 0; i < static_cast<size_t>(wanted) * kChannels; ++i) {
                    mixInto[i] += scratch[i];
                }
            } else if (target == scratch) {
                // No clamp here (review patch, Story 2.18): the sum may legitimately exceed
                // +/-1.0 and is clamped once, AFTER applyMasterVolume, so both engines follow the
                // same "sum -> x master -> clamp" chain (§4.3 pinned order).
                for (size_t i = 0; i < static_cast<size_t>(framesThisCallback) * kChannels; ++i) {
                    stereo[i] += scratch[i];
                }
            }
            // Story 7.4 (AD-33): this deck's program outcome for this chunk. Starvation is reported
            // as STALLED (never silently swallowed); the completion boundary comes from the committed
            // curves themselves, so it cannot disagree with what was actually executed.
            if (deckProgram[deck] != nullptr) {
                if (outFrames == 0) recordBlendOutcome(deck, kBlendOutcomeStalled);
                const int32_t slot = deckProgramSlot[deck];
                const int32_t gainKnots = static_cast<int32_t>(deckProgram[deck]->meta[static_cast<size_t>(slot)][5]);
                int64_t programEnd = deckProgram[deck]->gainFrames[static_cast<size_t>(slot)]
                                         [static_cast<size_t>(gainKnots - 1)];
                for (int32_t band = 0; band < kBlendEqBands; ++band) {
                    const int64_t knots = deckProgram[deck]->meta[static_cast<size_t>(slot)][6 + band];
                    if (knots <= 0) continue;
                    const int64_t curveEnd = deckProgram[deck]->meta[static_cast<size_t>(slot)][9 + band] +
                        (knots - 1) * deckProgram[deck]->meta[static_cast<size_t>(slot)][12 + band];
                    if (curveEnd > programEnd) programEnd = curveEnd;
                }
                if (audibleNow >= programEnd) {
                    mDeckBlend[index].completedFrame = programEnd;
                    recordBlendOutcome(deck, kBlendOutcomeCompleted);
                }
            }
            publishBlendFeedback(deck);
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

    // Story 2.19: EQ used to have a post-mix passthrough stage here (applyEqPassthrough) -
    // removed. Real EQ now runs per-deck, pre-mix, inside onAudioReady's per-deck loop, matching
    // AD-2's chain order. Nothing replaces this call site.
    // Story 2.18: master volume is the last stage before the sink, applied uniformly to BOTH the
    // decoded-track mix and the test-tone fallback path above.
    applyMasterVolume(stereo, framesThisCallback, mMasterVolume.load(std::memory_order_relaxed));
    // Review patch (Story 2.18): the +/-1.0 clamp moved here, AFTER the master multiply — the
    // pinned §4.3 order ("summed across decks, x masterVolume, then clamp") and the exact chain
    // DesktopAudioEngine.kt uses (multiply then .coerceIn(-1f,1f)). Clamping before master made
    // Android double-clip hot two-deck material at the default equal-power center, audibly quieter
    // than desktop on the app's default state (NFR-1 parity).
    for (size_t i = 0; i < static_cast<size_t>(framesThisCallback) * kChannels; ++i) {
        stereo[i] = stereo[i] > 1.0f ? 1.0f : (stereo[i] < -1.0f ? -1.0f : stereo[i]);
    }
    writeToSink(out, stereo, framesThisCallback, channels, hasData);
    if (!mDiagnosticPcm.empty()) {
        if (mDiagnosticStart < 0) mDiagnosticStart = mFrameCount.load(std::memory_order_relaxed);
        const int32_t capacity = static_cast<int32_t>(mDiagnosticPcm.size() / 2);
        const int32_t accepted = std::min(numFrames, capacity - mDiagnosticFrames);
        for (int32_t i = 0; i < accepted; ++i) {
            for (int32_t c = 0; c < 2; ++c) {
                mDiagnosticPcm[(mDiagnosticFrames + i) * 2 + c] =
                    (i < framesThisCallback && hasData) ? stereo[i * 2 + c] : 0.0f;
            }
        }
        mDiagnosticFrames += accepted;
        mDiagnosticOverflow += numFrames - accepted;
    }
    if (framesThisCallback < numFrames) {
        // Defensive tail-fill if Oboe ever requests more than our fixed
        // scratch buffer holds (not expected at any real framesPerBurst).
        std::fill(out + static_cast<size_t>(framesThisCallback) * channels, out + static_cast<size_t>(numFrames) * channels, 0.0f);
    }

    // Master frame clock (AD-20): the ONLY place this counter advances.
    mFrameCount.fetch_add(numFrames, std::memory_order_relaxed);

    recordCallbackDuration(callbackStartNanos, callbackFedFrames, callbackOutFrames);
    return oboe::DataCallbackResult::Continue;
}

void OboeEngine::recordCallbackDuration(int64_t startNanos, int64_t fedFrames, int64_t producedFrames) {
    const int64_t elapsed = std::chrono::duration_cast<std::chrono::nanoseconds>(
            std::chrono::steady_clock::now().time_since_epoch()).count() - startNanos;
    if (elapsed <= 0) return;
    const int64_t index = mDiagCallbackCount.fetch_add(1, std::memory_order_relaxed);
    mDiagCallbackTotalNanos.fetch_add(elapsed, std::memory_order_relaxed);
    if (fedFrames > 0) mDiagFedCallbacks.fetch_add(1, std::memory_order_relaxed);
    const int64_t previousMax = mDiagCallbackMaxNanos.load(std::memory_order_relaxed);
    if (elapsed > previousMax) mDiagCallbackMaxNanos.store(elapsed, std::memory_order_relaxed);
    const int64_t budget = mDiagCallbackBudgetNanos.load(std::memory_order_relaxed);
    if (budget > 0 && elapsed > budget) {
        mDiagCallbackOverBudget.fetch_add(1, std::memory_order_relaxed);
        if (fedFrames > 0) {
            mDiagOverBudgetFed.fetch_add(1, std::memory_order_relaxed);
        } else {
            mDiagOverBudgetNoFeed.fetch_add(1, std::memory_order_relaxed);
        }
        // Review patch: `%` on a negative int32 (the counter wraps after 2^31 spikes) yielded a
        // NEGATIVE slot index - an out-of-bounds write to the ring from the real-time thread. Do the
        // modulo in unsigned space.
        const uint32_t sequence = mDiagSpikeCount.load(std::memory_order_relaxed);
        const int32_t slot = static_cast<int32_t>(sequence % static_cast<uint32_t>(kDiagSpikeSlots));
        mDiagSpikes[static_cast<size_t>(slot)][0].store(index, std::memory_order_relaxed);
        mDiagSpikes[static_cast<size_t>(slot)][1].store(elapsed, std::memory_order_relaxed);
        mDiagSpikes[static_cast<size_t>(slot)][2].store(fedFrames, std::memory_order_relaxed);
        mDiagSpikes[static_cast<size_t>(slot)][3].store(producedFrames, std::memory_order_relaxed);
        // Single RT writer: publish the count AFTER filling the slot, so a first-time reader
        // cannot treat an unwritten row as valid. Unsigned wrap keeps indexing non-negative.
        mDiagSpikeCount.store(sequence + 1u, std::memory_order_release);
    }
}

void OboeEngine::stretchLedger(int32_t deckIndex, int64_t out[3]) const {
    const size_t deck = static_cast<size_t>(clampedDeckIndex(deckIndex));
    if (out == nullptr) return;
    out[0] = mDiagStretchFedFrames[deck].load(std::memory_order_relaxed);
    out[1] = mDiagStretchProducedFrames[deck].load(std::memory_order_relaxed);
    out[2] = std::max(kStretchLookaheadFrames, mDiagStretchLookaheadFrames[deck].load(std::memory_order_relaxed));
}

OboeEngine::CallbackStats OboeEngine::callbackStats() const {
    CallbackStats stats;
    stats.count = mDiagCallbackCount.load(std::memory_order_relaxed);
    stats.budgetNanos = mDiagCallbackBudgetNanos.load(std::memory_order_relaxed);
    stats.overBudget = mDiagCallbackOverBudget.load(std::memory_order_relaxed);
    stats.maxNanos = mDiagCallbackMaxNanos.load(std::memory_order_relaxed);
    stats.totalNanos = mDiagCallbackTotalNanos.load(std::memory_order_relaxed);
    return stats;
}

void OboeEngine::configureDiagnosticCapture(int32_t frames) {
    // Caller enforces stopped engine. Hard bound protects accidental control-side huge allocation.
    frames = std::max(0, std::min(frames, 48000 * 600));
    mDiagnosticPcm.assign(static_cast<size_t>(frames) * 2, 0.0f);
    mDiagnosticFrames = 0;
    mDiagnosticOverflow = 0;
    mDiagnosticStart = -1;
    mDiagnosticFirst.fill(-1);
    mDiagnosticPosition.fill(-1);
}

void OboeEngine::onErrorAfterClose(oboe::AudioStream *stream, oboe::Result error) {
    LOGE("Stream error after close: %s", oboe::convertToText(error));
}

} // namespace ocbp
