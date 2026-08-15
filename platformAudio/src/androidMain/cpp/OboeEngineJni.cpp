#include <jni.h>

#include "OboeEngine.h"

namespace {

// Single-engine singleton: this project has exactly one output sink and one deck so far (no
// multi-deck routing yet - that lands when Epic 2's later stories add a second deck). A
// handle-based multi-instance design would be over-engineering until that's actually needed.
ocbp::OboeEngine *engineInstance() {
    static ocbp::OboeEngine instance;
    return &instance;
}

} // namespace

extern "C" {

JNIEXPORT jint JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeStart(JNIEnv *, jobject) {
    return static_cast<jint>(engineInstance()->start());
}

JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeStop(JNIEnv *, jobject) {
    engineInstance()->stop();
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
    return static_cast<jlong>(engineInstance()->underrunCount());
}

JNIEXPORT jint JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeGetSampleRate(JNIEnv *, jobject) {
    return static_cast<jint>(engineInstance()->sampleRate());
}

JNIEXPORT jint JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeGetFramesPerBurst(JNIEnv *, jobject) {
    return static_cast<jint>(engineInstance()->framesPerBurst());
}

JNIEXPORT jboolean JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeIsUsingLowLatencyPath(JNIEnv *, jobject) {
    return static_cast<jboolean>(engineInstance()->isUsingLowLatencyPath());
}

JNIEXPORT jint JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativePushDecodedFrames(JNIEnv *env, jobject, jfloatArray frames, jint count) {
    // Review, code review 2026-08-15: clamp count against the actual array length so a caller
    // bug can never make the native side read past the JNI buffer.
    const jsize arrayLength = env->GetArrayLength(frames);
    const jint maxFrames = arrayLength / 2; // stereo interleaved
    const jint safeCount = count > maxFrames ? maxFrames : count;
    if (safeCount <= 0) return 0;
    jfloat *elements = env->GetFloatArrayElements(frames, nullptr);
    if (elements == nullptr) return 0;
    const jint accepted = static_cast<jint>(engineInstance()->pushDecodedFrames(elements, safeCount));
    env->ReleaseFloatArrayElements(frames, elements, JNI_ABORT);
    return accepted;
}

JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeUseDecodedTrackSource(JNIEnv *, jobject) {
    engineInstance()->useDecodedTrackSource();
}

JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeClearDecodedTrackSource(JNIEnv *, jobject) {
    engineInstance()->clearDecodedTrackSource();
}

JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_OboeAudioEngine_nativeSetDecodedSourcePaused(JNIEnv *, jobject, jboolean paused) {
    engineInstance()->setDecodedSourcePaused(paused);
}

} // extern "C"
