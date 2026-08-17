// JNI bridge for SoundTouch 2.4.1 (LGPL-2.1) — desktop target.
// Provides time-stretch/pitch processing via SoundTouch's C++ API, callable from Kotlin
// through JNI. Each native handle is an opaque pointer to a soundtouch::SoundTouch instance.

#include <jni.h>
#include <SoundTouch.h>
#include <cstdint>
#include <cmath>

using namespace soundtouch;

static inline SoundTouch* toHandle(jlong h) {
    return reinterpret_cast<SoundTouch*>(h);
}

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_ocbpautomixer_audio_DesktopSoundTouchBridge_nativeCreate(
        JNIEnv* /*env*/, jobject /*thiz*/) {
    auto* st = new SoundTouch();
    st->setSampleRate(48000);
    st->setChannels(2);
    return reinterpret_cast<jlong>(st);
}

JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_DesktopSoundTouchBridge_nativeDestroy(
        JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    delete toHandle(handle);
}

JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_DesktopSoundTouchBridge_nativeSetTempo(
        JNIEnv* /*env*/, jobject /*thiz*/, jlong handle, jfloat tempo) {
    if (handle == 0) return;
    if (std::isnan(tempo) || std::isinf(tempo) || tempo <= 0.0f) return;
    toHandle(handle)->setTempo(tempo);
}

JNIEXPORT void JNICALL
Java_com_ocbpautomixer_audio_DesktopSoundTouchBridge_nativeSetPitch(
        JNIEnv* /*env*/, jobject /*thiz*/, jlong handle, jfloat pitch) {
    if (handle == 0) return;
    if (std::isnan(pitch) || std::isinf(pitch) || pitch <= 0.0f) return;
    toHandle(handle)->setPitch(pitch);
}

JNIEXPORT jint JNICALL
Java_com_ocbpautomixer_audio_DesktopSoundTouchBridge_nativeProcess(
        JNIEnv* env, jobject /*thiz*/, jlong handle,
        jfloatArray inputJ, jint inputFrames,
        jfloatArray outputJ, jint outputFrames) {
    if (handle == 0) return 0;

    if (inputFrames < 0 || outputFrames < 0) return 0;

    const jint inputLen = env->GetArrayLength(inputJ);
    const jint outputLen = env->GetArrayLength(outputJ);
    if (inputFrames > inputLen / 2 || outputFrames > outputLen / 2) return 0;

    jfloat* input = env->GetFloatArrayElements(inputJ, nullptr);
    if (!input) return 0;

    jfloat* output = env->GetFloatArrayElements(outputJ, nullptr);
    if (!output) {
        env->ReleaseFloatArrayElements(inputJ, input, JNI_ABORT);
        return 0;
    }

    auto* st = toHandle(handle);

    // SoundTouch's numSamples is already a frame count for stereo — "a single sample
    // contains data for both channels" (SoundTouch.h). Do NOT multiply by channel count
    // here; FIFOSampleBuffer's internal memcpy already does `numSamples * channels`.
    // (A previous review patch multiplied by 2 here, believing numSamples meant total
    // interleaved values — that was backwards and caused a real 2x heap buffer
    // overflow: over-read on putSamples, over-write on receiveSamples. Root-caused via
    // the vendored header + FIFOSampleBuffer.cpp memcpy math and a fresh crash dump
    // showing an access violation inside nativeProcess itself, not just at DLL unload.)
    const uint inputSamples = static_cast<uint>(inputFrames);
    const uint maxOutputSamples = static_cast<uint>(outputFrames);

    st->putSamples(reinterpret_cast<const SAMPLETYPE*>(input), inputSamples);
    env->ReleaseFloatArrayElements(inputJ, input, JNI_ABORT);

    if (env->ExceptionCheck()) {
        env->ReleaseFloatArrayElements(outputJ, output, JNI_ABORT);
        return 0;
    }

    auto receivedSamples = st->receiveSamples(
            reinterpret_cast<SAMPLETYPE*>(output),
            maxOutputSamples);

    if (env->ExceptionCheck()) {
        env->ReleaseFloatArrayElements(outputJ, output, JNI_ABORT);
        return 0;
    }

    env->ReleaseFloatArrayElements(outputJ, output, 0);

    // receivedSamples is already a frame count (see note above) — no /2 needed.
    return static_cast<jint>(receivedSamples);
}

} // extern "C"
