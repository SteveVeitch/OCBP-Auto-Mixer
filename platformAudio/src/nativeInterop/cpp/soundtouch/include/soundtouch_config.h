// SoundTouch build configuration for OCBP Auto Mixer.
// Pins float samples (stereo 48 kHz interleaved) and disables autotools dependency.

#ifndef SOUNDTOUCH_CONFIG_H
#define SOUNDTOUCH_CONFIG_H

// Use 32-bit float samples (matches Oboe/WASAPI 48 kHz stereo float pipeline).
#define SOUNDTOUCH_FLOAT_SAMPLES 1

// Enable x86 SIMD optimizations on desktop; on ARM (Android) the auto-detect in STTypes.h handles it.
#if (_M_IX86 || __i386__ || __x86_64__ || _M_X64)
    #define SOUNDTOUCH_ALLOW_X86_OPTIMIZATIONS 1
#endif

#endif // SOUNDTOUCH_CONFIG_H
