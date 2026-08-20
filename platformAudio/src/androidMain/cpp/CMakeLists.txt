cmake_minimum_required(VERSION 3.22.1)

project(ocbp_audio)

# Pinned explicitly rather than relying on the NDK/CMake toolchain default -
# Oboe's public API (AudioStreamBuilder chaining, std::atomic usage) is
# written against C++17.
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# SoundTouch 2.4.1 (LGPL-2.1) — vendored source for real-time time-stretch/pitch (AD-16).
set(SOUNDTOUCH_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../../nativeInterop/cpp/soundtouch)

add_library(ocbp_audio SHARED
        OboeEngineJni.cpp
        OboeEngine.cpp
        # SoundTouch core (time-stretch/pitch only — BPM detection is pure-Kotlin per Story 2.2)
        ${SOUNDTOUCH_DIR}/src/SoundTouch.cpp
        ${SOUNDTOUCH_DIR}/src/TDStretch.cpp
        ${SOUNDTOUCH_DIR}/src/RateTransposer.cpp
        ${SOUNDTOUCH_DIR}/src/FIFOSampleBuffer.cpp
        ${SOUNDTOUCH_DIR}/src/AAFilter.cpp
        ${SOUNDTOUCH_DIR}/src/FIRFilter.cpp
        ${SOUNDTOUCH_DIR}/src/InterpolateCubic.cpp
        ${SOUNDTOUCH_DIR}/src/InterpolateLinear.cpp
        ${SOUNDTOUCH_DIR}/src/InterpolateShannon.cpp
        ${SOUNDTOUCH_DIR}/src/PeakFinder.cpp
        ${SOUNDTOUCH_DIR}/src/cpu_detect_x86.cpp
        ${SOUNDTOUCH_DIR}/src/sse_optimized.cpp
        ${SOUNDTOUCH_DIR}/src/mmx_optimized.cpp)

target_include_directories(ocbp_audio PRIVATE
        ${SOUNDTOUCH_DIR}/include
        ${SOUNDTOUCH_DIR}/src)

# Prefab-packaged Oboe binaries + headers (pre-built path per GettingStarted.md
# "Option 1" - do NOT build Oboe from source in this project).
find_package(oboe REQUIRED CONFIG)

target_link_libraries(ocbp_audio
        log
        oboe::oboe)
