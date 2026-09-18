cmake_minimum_required(VERSION 3.22)
project(ocbp_soundtouch_jni)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Produce a shared library loadable by the desktop JVM via System.loadLibrary().
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

set(SOUNDTOUCH_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../../nativeInterop/cpp/soundtouch)

add_library(ocbp_soundtouch SHARED
        SoundTouchJni.cpp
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

target_include_directories(ocbp_soundtouch PRIVATE
        ${SOUNDTOUCH_DIR}/include
        ${SOUNDTOUCH_DIR}/src)

# JNI headers — JAVA_HOME must be set to a JDK (not JRE) installation.
# CMake's FindJNI has path-escaping issues on Windows; specify manually.
if(DEFINED ENV{JAVA_HOME})
    set(JAVA_HOME_DIR $ENV{JAVA_HOME})
else()
    set(JAVA_HOME_DIR "C:/Users/steve/.gradle/jdks/eclipse_adoptium-17-amd64-windows.2")
endif()

target_include_directories(ocbp_soundtouch PRIVATE
        "${JAVA_HOME_DIR}/include"
        "${JAVA_HOME_DIR}/include/win32")
