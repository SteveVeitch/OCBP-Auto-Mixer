#include <jni.h>
#include <android/log.h>
#include <mutex>

#include "OboeEngine.h"

#define TAG "OboeEngineJni"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {
ocbp::OboeEngine *engineInstance();
std::mutex diagnosticLifecycle;
bool nativeRunning = false;
bool requireQuiescent(JNIEnv* env) {
    if (nativeRunning || !engineInstance()->diagnosticQuiescent()) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "Shared native engine is not callback-quiescent");
        return false;
    }
    return true;
}

// Single-engine singleton: this project has exactly one output sink (deck routing happens
// INSIDE the engine via the deckIndex parameter - see OboeEngine::kMaxDecks). A handle-based
// multi-engine design would be over-engineering; the deck index keeps the process-wide engine
// single while the two decks route into their own per-deck rings (Story 2.10).
ocbp::OboeEngine *engineInstance() {
    static ocbp::OboeEngine instance;
    return &instance;
}

} // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeConfigureDiagnosticCapture(JNIEnv *env, jobject, jint frames) {
    std::lock_guard<std::mutex> guard(diagnosticLifecycle);
    if (!requireQuiescent(env)) return;
    engineInstance()->configureDiagnosticCapture(frames);
}

JNIEXPORT jfloatArray JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeReadDiagnosticPcm(JNIEnv *env, jobject) {
    std::lock_guard<std::mutex> guard(diagnosticLifecycle);
    if (!requireQuiescent(env)) return nullptr;
    auto *engine = engineInstance();
    const jsize count = engine->diagnosticFrames() * 2;
    jfloatArray result = env->NewFloatArray(count);
    if (result != nullptr && count > 0) env->SetFloatArrayRegion(result, 0, count, engine->diagnosticPcm().data());
    return result;
}

JNIEXPORT jlongArray JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeReadDiagnosticTelemetry(JNIEnv *env, jobject) {
    std::lock_guard<std::mutex> guard(diagnosticLifecycle);
    if (!requireQuiescent(env)) return nullptr;
    auto *engine = engineInstance();
    const jlong values[] = {engine->diagnosticStart(), engine->diagnosticOverflow(),
        engine->diagnosticFirst(0), engine->diagnosticFirst(1),
        engine->diagnosticPosition(0), engine->diagnosticPosition(1)};
    jlongArray result = env->NewLongArray(6);
    if (result != nullptr) env->SetLongArrayRegion(result, 0, 6, values);
    return result;
}

JNIEXPORT jint JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeStart(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> guard(diagnosticLifecycle);
    const auto result = engineInstance()->start();
    nativeRunning = result == oboe::Result::OK;
    return static_cast<jint>(result);
}

JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeStop(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> guard(diagnosticLifecycle);
    engineInstance()->stop();
    nativeRunning = false;
}

JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeSetTestSignal(JNIEnv *, jobject, jfloat amplitude, jfloat frequencyHz) {
    engineInstance()->setTestSignal(amplitude, frequencyHz);
}

JNIEXPORT jlong JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeGetFrameCount(JNIEnv *, jobject) {
    return static_cast<jlong>(engineInstance()->frameCount());
}

JNIEXPORT jlong JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeGetUnderrunCount(JNIEnv *, jobject) {
    // Review patch (Story 5.15): these diagnostics read mStream, which nativeStop() closes and
    // resets under diagnosticLifecycle. Without the same lock a diagnostic call racing teardown was a
    // data race on the shared_ptr - a potential use-after-free inside a diagnostic getter.
    std::lock_guard<std::mutex> guard(diagnosticLifecycle);
    return static_cast<jlong>(engineInstance()->underrunCount());
}

// Story 5.15 (diagnostics): the split halves of nativeGetUnderrunCount - engine-side starvation
// vs the stream's own xRun counter (see OboeEngine.h).
JNIEXPORT jlong JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeGetStubUnderrunCount(JNIEnv *, jobject) {
    return static_cast<jlong>(engineInstance()->stubUnderrunCount());
}

JNIEXPORT jlong JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeGetStreamXRunCount(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> guard(diagnosticLifecycle);
    return static_cast<jlong>(engineInstance()->streamXRunCount());
}

// Story 5.15 (diagnostics): [count, budgetNanos, overBudget, maxNanos, totalNanos] for the real-time
// callback, so a sink xRun can be attributed to our work vs. the OS descheduling the thread.
JNIEXPORT jlongArray JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeGetCallbackStats(JNIEnv *env, jobject) {
    const auto stats = engineInstance()->callbackStats();
    const jlong values[] = {stats.count, stats.budgetNanos, stats.overBudget, stats.maxNanos, stats.totalNanos};
    jlongArray result = env->NewLongArray(5);
    if (result != nullptr) env->SetLongArrayRegion(result, 0, 5, values);
    return result;
}

// Story 5.15 (review patch): [fedFrames, producedFrames, lookaheadFrames] for one deck's stretch feed
// ledger. After priming, (fed - lookahead) / produced approximates the committed tempo. `produced`
// is re-anchored on tempo changes; actual output progress is measured separately.
JNIEXPORT jlongArray JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeGetStretchLedger(JNIEnv *env, jobject, jint deckIndex) {
    int64_t values[3] = {0, 0, 0};
    engineInstance()->stretchLedger(deckIndex, values);
    const jlong out[3] = {values[0], values[1], values[2]};
    jlongArray result = env->NewLongArray(3);
    if (result == nullptr) return nullptr;
    env->SetLongArrayRegion(result, 0, 3, out);
    return result;
}

// Story 5.15 diagnostics: the last over-budget callbacks, so a spike's SHAPE is visible without
// logging from the real-time thread. Layout:
//   [0] spikeCount (total over-budget callbacks, may exceed the ring)
//   [1] fedCallbacks (callbacks that pulled any raw input)
//   [2] overBudgetFed, [3] overBudgetNoFeed
//   [4 ..] min(spikeCount, kDiagSpikeSlots) rows of {index, durationNanos, fedFrames, producedFrames}
JNIEXPORT jlongArray JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeGetDiagSpikes(JNIEnv *env, jobject) {
    constexpr jsize kFixed = 4;
    constexpr jsize kSlotWidth = 4;
    constexpr jsize kSlots = ocbp::OboeEngine::kDiagSpikeSlots;
    jlong values[kFixed + kSlots * kSlotWidth];
    const uint32_t spikeCount = engineInstance()->diagSpikeCount();
    const jsize filled = spikeCount > static_cast<uint32_t>(kSlots) ? kSlots : static_cast<jsize>(spikeCount);
    values[0] = static_cast<jlong>(spikeCount);
    values[1] = static_cast<jlong>(engineInstance()->diagFedCallbacks());
    values[2] = static_cast<jlong>(engineInstance()->diagOverBudgetFed());
    values[3] = static_cast<jlong>(engineInstance()->diagOverBudgetNoFeed());
    for (jsize slot = 0; slot < filled; ++slot) {
        for (jsize field = 0; field < kSlotWidth; ++field) {
            values[kFixed + slot * kSlotWidth + field] =
                    static_cast<jlong>(engineInstance()->diagSpikeValue(slot, field));
        }
    }
    const jsize kTotal = kFixed + filled * kSlotWidth;
    jlongArray result = env->NewLongArray(kTotal);
    if (result != nullptr) env->SetLongArrayRegion(result, 0, kTotal, values);
    return result;
}

JNIEXPORT jlong JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeGetAudiblePositionFrames(JNIEnv *, jobject, jint deckIndex) {
    return static_cast<jlong>(engineInstance()->audiblePositionFrames(deckIndex));
}
// Story 3.2 (AD-20): control-thread push of one deck's committed schedule segment. `targets` is
// a plain long[] of bar-boundary frames in ascending order; an empty/null array revokes the
// deck's schedule (size gate 0 - no targets can close). JNI_ABORT on release: we only read.
JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeSetDeckSchedule(JNIEnv *env, jobject, jint deckIndex, jint baseCompletedTargets, jlongArray targets) {
    const jsize count = targets == nullptr ? 0 : env->GetArrayLength(targets);
    jlong *elements = count > 0 ? env->GetLongArrayElements(targets, nullptr) : nullptr;
    engineInstance()->setDeckSchedule(deckIndex, baseCompletedTargets,
                                       reinterpret_cast<const int64_t *>(elements), static_cast<int32_t>(count));
    if (elements != nullptr) {
        env->ReleaseLongArrayElements(targets, elements, JNI_ABORT);
    }
}

// Story 3.2: control-thread read of the render-side completion counter for [deckIndex].
JNIEXPORT jint JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeGetCompletedScheduleTargets(JNIEnv *, jobject, jint deckIndex) {
    return engineInstance()->completedScheduleTargets(deckIndex);
}

// --- Story 3.4, Task 5: per-deck tempo + envelope pushes (control-thread only) ---

JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeSetDeckTempo(JNIEnv *, jobject, jint deckIndex, jfloat tempo) {
    engineInstance()->setDeckTempo(deckIndex, tempo);
}

JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeSetDeckEnvelope(JNIEnv *, jobject, jint deckIndex, jlong startFrame, jlong endFrame, jfloat startGain, jfloat endGain) {
    engineInstance()->setDeckEnvelope(deckIndex,
                                      static_cast<int64_t>(startFrame),
                                      static_cast<int64_t>(endFrame),
                                      startGain,
                                      endGain);
}

JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeClearDeckEnvelope(JNIEnv *, jobject, jint deckIndex) {
    engineInstance()->clearDeckEnvelope(deckIndex);
}

// --- Story 2.18: master volume + per-deck crossfader gain (control-thread only) ---

JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeSetMasterVolume(JNIEnv *, jobject, jfloat volume) {
    engineInstance()->setMasterVolume(volume);
}

JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeSetDeckCrossfaderGain(JNIEnv *, jobject, jint deckIndex, jfloat gain) {
    engineInstance()->setDeckCrossfaderGain(deckIndex, gain);
}

// --- Story 5.13 (AD-25): per-deck jog rate-bend (control-thread only) ---

JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeSetDeckJogBend(JNIEnv *, jobject, jint deckIndex, jlong startFrame, jlong durationFrames, jlong netShiftFrames) {
    engineInstance()->setDeckJogBend(deckIndex,
                                     static_cast<int64_t>(startFrame),
                                     static_cast<int64_t>(durationFrames),
                                     static_cast<int64_t>(netShiftFrames));
}

JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeClearDeckJogBend(JNIEnv *, jobject, jint deckIndex) {
    engineInstance()->clearDeckJogBend(deckIndex);
}

// Story 2.19: [coefficients] is a plain float[15] - 3 bands x 5 floats each, fixed order (bass
// b0,b1,b2,a1,a2, then mid, then treble). JNI_ABORT on release: read-only, never mutate the
// Kotlin-side array. Mirrors nativeSetDeckSchedule's existing array-passing pattern.
JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeSetDeckEqCoefficients(JNIEnv *env, jobject, jint deckIndex, jfloatArray coefficients) {
    // Review patch (Story 2.19, ECH-3): the native reader assumes exactly 15 floats (3 bands x 5);
    // a short array would be an OOB read of adjacent engine state on the control thread. Enforce
    // the contract at the boundary - log and bail, never read past the real length.
    const jsize expected = 15;
    const jsize actual = coefficients == nullptr ? 0 : env->GetArrayLength(coefficients);
    if (actual < expected) {
        LOGE("nativeSetDeckEqCoefficients: expected %d floats, got %d - ignoring EQ publish", expected, actual);
        return;
    }
    jfloat *elements = env->GetFloatArrayElements(coefficients, nullptr);
    if (elements == nullptr) return;
    engineInstance()->setDeckEqCoefficients(deckIndex, reinterpret_cast<const float *>(elements));
    env->ReleaseFloatArrayElements(coefficients, elements, JNI_ABORT);
}

JNIEXPORT jint JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeGetSampleRate(JNIEnv *, jobject) {
    return static_cast<jint>(engineInstance()->sampleRate());
}

JNIEXPORT jint JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeGetFramesPerBurst(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> guard(diagnosticLifecycle);
    return static_cast<jint>(engineInstance()->framesPerBurst());
}

JNIEXPORT jboolean JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeIsUsingLowLatencyPath(JNIEnv *, jobject) {
    return static_cast<jboolean>(engineInstance()->isUsingLowLatencyPath());
}

JNIEXPORT jint JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativePushDecodedFrames(JNIEnv *env, jobject, jint deckIndex, jfloatArray frames, jint count) {
    // Review, code review 2026-08-15: clamp count against the actual array length so a caller
    // bug can never make the native side read past the JNI buffer.
    const jsize arrayLength = env->GetArrayLength(frames);
    const jint maxFrames = arrayLength / 2; // stereo interleaved
    const jint safeCount = count > maxFrames ? maxFrames : count;
    if (safeCount <= 0) return 0;
    jfloat *elements = env->GetFloatArrayElements(frames, nullptr);
    if (elements == nullptr) return 0;
    const jint accepted = static_cast<jint>(engineInstance()->pushDecodedFrames(deckIndex, elements, safeCount));
    env->ReleaseFloatArrayElements(frames, elements, JNI_ABORT);
    return accepted;
}

JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeUseDecodedTrackSource(JNIEnv *, jobject, jint deckIndex) {
    engineInstance()->useDecodedTrackSource(deckIndex);
}

JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeClearDecodedTrackSource(JNIEnv *, jobject, jint deckIndex) {
    engineInstance()->clearDecodedTrackSource(deckIndex);
}

JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeSetDecodedSourcePaused(JNIEnv *, jobject, jint deckIndex, jboolean paused) {
    engineInstance()->setDecodedSourcePaused(deckIndex, paused);
}

JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeSeekResetDeckPosition(JNIEnv *, jobject, jint deckIndex, jlong audibleTargetFrame) {
    engineInstance()->seekResetDeckPosition(deckIndex, audibleTargetFrame);
}

// --- Story 7.4 (AD-29/AD-30/AD-31/AD-32/AD-33): whole-program blend delivery ---
//
// ONE activation call carries the complete committed blend (both decks' gain polylines, precomputed
// EQ knot tables, paired origins, source generations and the release gate). The per-field setters
// above are deliberately NOT used for a blend and stay exactly as they were, so a deck with no
// program behaves byte-for-byte as before (AC-5). Lengths are validated at this boundary so a
// caller bug can never make the native reader walk past a real array (same discipline as
// nativeSetDeckEqCoefficients).
JNIEXPORT jboolean JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeSetBlendProgram(
        JNIEnv *env, jobject, jlong revision, jint gateDeckIndex, jlong gateFrameInclusive,
        jintArray deckIndices, jlongArray deckMeta, jlongArray gainFrames, jfloatArray gainValues,
        jfloatArray eqCoefficients) {
    auto *engine = engineInstance();
    constexpr jsize kExpectedMetaStride = ocbp::OboeEngine::kBlendDeckMetaStride;
    constexpr jsize kMaxGainKnots = ocbp::OboeEngine::kMaxGainKnots;
    constexpr jsize kMaxEqKnots = ocbp::OboeEngine::kMaxEqKnots;
    constexpr jsize kEqBands = ocbp::OboeEngine::kBlendEqBands;
    const jsize deckCount = deckIndices == nullptr ? 0 : env->GetArrayLength(deckIndices);
    if (deckCount <= 0 || deckCount > ocbp::OboeEngine::kMaxDecks) {
        LOGE("nativeSetBlendProgram: deck count %d outside 1..%d", deckCount, ocbp::OboeEngine::kMaxDecks);
        return JNI_FALSE;
    }
    if (deckMeta == nullptr || env->GetArrayLength(deckMeta) < deckCount * kExpectedMetaStride ||
        gainFrames == nullptr || env->GetArrayLength(gainFrames) < deckCount * kMaxGainKnots ||
        gainValues == nullptr || env->GetArrayLength(gainValues) < deckCount * kMaxGainKnots ||
        eqCoefficients == nullptr ||
        env->GetArrayLength(eqCoefficients) < deckCount * kMaxEqKnots * kEqBands * 5) {
        LOGE("nativeSetBlendProgram: array length mismatch (decks=%d) - ignoring publish", deckCount);
        return JNI_FALSE;
    }
    jint *indices = env->GetIntArrayElements(deckIndices, nullptr);
    jlong *meta = env->GetLongArrayElements(deckMeta, nullptr);
    jlong *frames = env->GetLongArrayElements(gainFrames, nullptr);
    jfloat *gains = env->GetFloatArrayElements(gainValues, nullptr);
    jfloat *coefficients = env->GetFloatArrayElements(eqCoefficients, nullptr);
    bool accepted = false;
    if (indices != nullptr && meta != nullptr && frames != nullptr && gains != nullptr && coefficients != nullptr) {
        accepted = engine->setBlendProgram(
            static_cast<int64_t>(revision), static_cast<int32_t>(gateDeckIndex),
            static_cast<int64_t>(gateFrameInclusive), static_cast<int32_t>(deckCount),
            reinterpret_cast<const int32_t *>(indices),
            reinterpret_cast<const int64_t *>(meta),
            reinterpret_cast<const int64_t *>(frames),
            reinterpret_cast<const float *>(gains),
            reinterpret_cast<const float *>(coefficients));
    } else {
        LOGE("nativeSetBlendProgram: could not pin one of the input arrays - publish refused");
    }
    if (coefficients != nullptr) env->ReleaseFloatArrayElements(eqCoefficients, coefficients, JNI_ABORT);
    if (gains != nullptr) env->ReleaseFloatArrayElements(gainValues, gains, JNI_ABORT);
    if (frames != nullptr) env->ReleaseLongArrayElements(gainFrames, frames, JNI_ABORT);
    if (meta != nullptr) env->ReleaseLongArrayElements(deckMeta, meta, JNI_ABORT);
    if (indices != nullptr) env->ReleaseIntArrayElements(deckIndices, indices, JNI_ABORT);
    return accepted ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeClearBlendProgram(JNIEnv *, jobject) {
    engineInstance()->clearBlendProgram();
}

// AD-33: one call returning the deck's WHOLE feedback record, captured in a single callback. Ten
// fixed fields; null when the deck has no evidence (no program ever adopted for it).
JNIEXPORT jlongArray JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeReadBlendFeedback(JNIEnv *env, jobject, jint deckIndex) {
    int64_t values[ocbp::OboeEngine::kBlendFeedbackFields] = {0};
    if (!engineInstance()->readBlendFeedback(deckIndex, values)) return nullptr;
    constexpr jsize kFields = ocbp::OboeEngine::kBlendFeedbackFields;
    jlong out[kFields];
    for (jsize i = 0; i < kFields; ++i) out[i] = static_cast<jlong>(values[i]);
    jlongArray result = env->NewLongArray(kFields);
    if (result != nullptr) env->SetLongArrayRegion(result, 0, kFields, out);
    return result;
}

JNIEXPORT jlong JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeGetDeckSourceGeneration(JNIEnv *, jobject, jint deckIndex) {
    return static_cast<jlong>(engineInstance()->deckSourceGeneration(deckIndex));
}

} // extern "C"
