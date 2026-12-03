cmake_minimum_required(VERSION 3.22.1)
project(lessonnotes_whisper C CXX)

# Whisper is unusably slow without optimisation, so build it optimised even inside debug APKs.
set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)

# arm64 with half-precision and dot-product instructions (most phones from 2019 on).
# The app checks the phone's CPU for these before loading the library.
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_CPU_ARM_ARCH "armv8.2-a+fp16+dotprod" CACHE STRING "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(WHISPER_ALL_WARNINGS OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)

include(FetchContent)
FetchContent_Declare(
    whisper
    GIT_REPOSITORY https://github.com/ggml-org/whisper.cpp.git
    GIT_TAG v1.9.6
    GIT_SHALLOW TRUE
)
FetchContent_MakeAvailable(whisper)

add_library(lessonnotes_whisper SHARED whisper_jni.c)
target_compile_options(lessonnotes_whisper PRIVATE -O3)
target_link_libraries(lessonnotes_whisper whisper log)
target_link_options(lessonnotes_whisper PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
