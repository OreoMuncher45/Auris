# JamesDSP native engine for Auris.
#
# Auris already owns the decoded Float32 stream before it reaches the audio
# sink (see DspChain / PrecisionAudioSink), so JamesDSP runs in-process on
# exactly Auris' own playback: no root, no AudioRecord capture and no effect on
# other apps.
#
# The engine sources under `libjamesdsp/` are the byte-identical upstream
# submodule used by RootlessJamesDSP.  `toolbox/` is RootlessJamesDSP's
# libjdspimptoolbox (impulse response loading + offline resampling) and
# EELStdOutExtension provides Liveprog's stdout hook.  Everything is linked
# into one self-contained pair of .so files.
cmake_minimum_required(VERSION 3.22.1)

file(GLOB_RECURSE JAMESDSP_SOURCES CONFIGURE_DEPENDS
    "${CMAKE_CURRENT_SOURCE_DIR}/libjamesdsp/*.c")
list(APPEND JAMESDSP_SOURCES "${CMAKE_CURRENT_SOURCE_DIR}/cpthread.c")
list(APPEND JAMESDSP_SOURCES "${CMAKE_CURRENT_SOURCE_DIR}/EELStdOutExtension.c")

add_library(jamesdsp STATIC ${JAMESDSP_SOURCES})
set_target_properties(jamesdsp PROPERTIES POSITION_INDEPENDENT_CODE ON)
target_compile_options(jamesdsp PRIVATE
    -O3
    -ffast-math
    -std=gnu11
    -fvisibility=hidden
    # RootlessJamesDSP builds the engine with -DJAMESDSP_REFERENCE_IMPL; that
    # starts the convolution benchmark thread which the automatic convolver
    # segment sizing depends on.  Without it the convolver falls back to a
    # conservative layout instead of the reference one.
    -DJAMESDSP_REFERENCE_IMPL
    # The engine predates Clang 18's stricter C type checking. Rootless
    # JamesDSP builds it with an older NDK; these are the same source-level
    # patterns, not new bugs in the DSP math.
    -Wno-incompatible-function-pointer-types
    -Wno-incompatible-pointer-types
    -Wno-int-conversion
    -Wno-implicit-function-declaration
    -Wno-deprecated-non-prototype
    -Wno-error=implicit-int)
target_include_directories(jamesdsp PUBLIC
    "${CMAKE_CURRENT_SOURCE_DIR}/libjamesdsp")

find_library(jamesdsp_log-lib log)

add_library(bitchord_jamesdsp SHARED
    jni/JamesDspJni.cpp)
target_compile_options(bitchord_jamesdsp PRIVATE
    -O3
    -ffast-math
    -std=gnu11
    -fvisibility=hidden)
target_include_directories(bitchord_jamesdsp PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}"
    "${CMAKE_CURRENT_SOURCE_DIR}/libjamesdsp")
target_link_options(bitchord_jamesdsp PRIVATE
    "-Wl,-z,max-page-size=16384")
target_link_libraries(bitchord_jamesdsp jamesdsp ${jamesdsp_log-lib})

# Impulse response reader and offline resampler, ported from RootlessJamesDSP's
# libjdspimptoolbox.  It carries its own copy of libsamplerate (as upstream
# does) and is a separate .so so those symbols do not collide with the copy
# inside libjamesdsp.
file(GLOB TOOLBOX_SOURCES CONFIGURE_DEPENDS
    "${CMAKE_CURRENT_SOURCE_DIR}/toolbox/main/*.c"
    "${CMAKE_CURRENT_SOURCE_DIR}/toolbox/libsamplerate/*.c")

add_library(bitchord_jdsp_toolbox SHARED ${TOOLBOX_SOURCES})
target_compile_options(bitchord_jdsp_toolbox PRIVATE
    -O3
    -ffast-math
    -std=gnu11
    -fvisibility=hidden
    -Wno-incompatible-function-pointer-types
    -Wno-incompatible-pointer-types
    -Wno-int-conversion
    -Wno-implicit-function-declaration
    -Wno-deprecated-non-prototype)
target_include_directories(bitchord_jdsp_toolbox PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}/libjamesdsp"
    "${CMAKE_CURRENT_SOURCE_DIR}/toolbox"
    "${CMAKE_CURRENT_SOURCE_DIR}/toolbox/main")
target_link_options(bitchord_jdsp_toolbox PRIVATE
    "-Wl,-z,max-page-size=16384"
    # The toolbox carries its own copies of a handful of helpers that also
    # live in libjamesdsp (channel splitting, FFT bit reversal).  Upstream
    # links them as two shared libraries and lets the toolbox's definitions
    # interpose; a static archive needs the same permission explicitly.
    "-Wl,--allow-multiple-definition")
target_link_libraries(bitchord_jdsp_toolbox jamesdsp ${jamesdsp_log-lib})
