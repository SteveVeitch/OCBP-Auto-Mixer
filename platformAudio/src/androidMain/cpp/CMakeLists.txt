cmake_minimum_required(VERSION 3.22.1)

project(ocbp_audio)

# Pinned explicitly rather than relying on the NDK/CMake toolchain default -
# Oboe's public API (AudioStreamBuilder chaining, std::atomic usage) is
# written against C++17.
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(ocbp_audio SHARED
        OboeEngineJni.cpp
        OboeEngine.cpp)

# Prefab-packaged Oboe binaries + headers (pre-built path per GettingStarted.md
# "Option 1" - do NOT build Oboe from source in this project).
find_package(oboe REQUIRED CONFIG)

target_link_libraries(ocbp_audio
        log
        oboe::oboe)
