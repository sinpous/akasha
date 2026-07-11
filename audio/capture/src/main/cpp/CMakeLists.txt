cmake_minimum_required(VERSION 3.22.1)

project(akasha_audio_capture LANGUAGES C)

set(CMAKE_C_STANDARD 99)
set(CMAKE_C_STANDARD_REQUIRED ON)

set(RNNOISE_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/third_party/rnnoise")
set(SPEEXDSP_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/third_party/speexdsp")

add_library(rnnoise STATIC
    "${RNNOISE_ROOT}/src/denoise.c"
    "${RNNOISE_ROOT}/src/rnn.c"
    "${RNNOISE_ROOT}/src/pitch.c"
    "${RNNOISE_ROOT}/src/kiss_fft.c"
    "${RNNOISE_ROOT}/src/celt_lpc.c"
    "${RNNOISE_ROOT}/src/nnet.c"
    "${RNNOISE_ROOT}/src/nnet_default.c"
    "${RNNOISE_ROOT}/src/parse_lpcnet_weights.c"
    "${RNNOISE_ROOT}/src/rnnoise_data.c"
    "${RNNOISE_ROOT}/src/rnnoise_tables.c"
)
target_include_directories(rnnoise PRIVATE
    "${RNNOISE_ROOT}/include"
    "${RNNOISE_ROOT}/src"
)
target_compile_options(rnnoise PRIVATE -O3 -fvisibility=hidden)
set_target_properties(rnnoise PROPERTIES POSITION_INDEPENDENT_CODE ON)

add_library(speexdsp STATIC "${SPEEXDSP_ROOT}/src/resample.c")
target_include_directories(speexdsp PRIVATE
    "${SPEEXDSP_ROOT}/include"
    "${SPEEXDSP_ROOT}/include/speex"
    "${SPEEXDSP_ROOT}/src"
)
target_compile_definitions(speexdsp PRIVATE
    OUTSIDE_SPEEX
    RANDOM_PREFIX=akasha
    FLOATING_POINT
)
target_compile_options(speexdsp PRIVATE -O3 -fvisibility=hidden)
set_target_properties(speexdsp PROPERTIES POSITION_INDEPENDENT_CODE ON)

add_library(akasha_rnnoise SHARED rnnoise_jni.c)
target_include_directories(akasha_rnnoise PRIVATE
    "${RNNOISE_ROOT}/include"
    "${SPEEXDSP_ROOT}/include"
)
target_compile_definitions(akasha_rnnoise PRIVATE
    OUTSIDE_SPEEX
    RANDOM_PREFIX=akasha
)
target_compile_options(akasha_rnnoise PRIVATE -O3 -fvisibility=hidden)
target_link_libraries(akasha_rnnoise PRIVATE rnnoise speexdsp m)
