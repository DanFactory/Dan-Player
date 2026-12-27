# Dan (2026-12-20): motorul WebP propriu al wallpaper-ului (libdanwebp.so) - libwebp 1.6.0, DOAR decodor + demux
# (citire animatii), static, cu NEON. Compilat de Gradle (externalNativeBuild), separat de VLC / wsl_compile.sh.
cmake_minimum_required(VERSION 3.18)
project(danwebp C)

set(W ${CMAKE_CURRENT_SOURCE_DIR}/libwebp)

set(WEBP_DEC_SRCS
    ${W}/src/dec/alpha_dec.c ${W}/src/dec/buffer_dec.c ${W}/src/dec/frame_dec.c ${W}/src/dec/idec_dec.c
    ${W}/src/dec/io_dec.c ${W}/src/dec/quant_dec.c ${W}/src/dec/tree_dec.c ${W}/src/dec/vp8_dec.c
    ${W}/src/dec/vp8l_dec.c ${W}/src/dec/webp_dec.c
    ${W}/src/demux/anim_decode.c ${W}/src/demux/demux.c
    ${W}/src/dsp/alpha_processing.c ${W}/src/dsp/alpha_processing_neon.c
    ${W}/src/dsp/cpu.c
    ${W}/src/dsp/dec.c ${W}/src/dsp/dec_clip_tables.c ${W}/src/dsp/dec_neon.c
    ${W}/src/dsp/filters.c ${W}/src/dsp/filters_neon.c
    ${W}/src/dsp/lossless.c ${W}/src/dsp/lossless_neon.c
    ${W}/src/dsp/rescaler.c ${W}/src/dsp/rescaler_neon.c
    ${W}/src/dsp/upsampling.c ${W}/src/dsp/upsampling_neon.c
    ${W}/src/dsp/yuv.c ${W}/src/dsp/yuv_neon.c
    ${W}/src/utils/bit_reader_utils.c ${W}/src/utils/color_cache_utils.c ${W}/src/utils/filters_utils.c
    ${W}/src/utils/huffman_utils.c ${W}/src/utils/palette.c ${W}/src/utils/quant_levels_dec_utils.c
    ${W}/src/utils/random_utils.c ${W}/src/utils/rescaler_utils.c ${W}/src/utils/thread_utils.c
    ${W}/src/utils/utils.c)

add_library(danwebp SHARED danwebp.c ${WEBP_DEC_SRCS})
target_include_directories(danwebp PRIVATE ${W} ${W}/src)
# NEON: pe ARM64 mereu; pe ARM32 NDK r21 il are implicit (armeabi-v7a cu neon) - libwebp il foloseste direct
target_compile_definitions(danwebp PRIVATE HAVE_MALLOC_H HAVE_PTHREAD WEBP_USE_THREAD)
target_compile_options(danwebp PRIVATE -O2 -fvisibility=hidden -ffunction-sections -fdata-sections -Wno-unused-parameter)
if(ANDROID_ABI STREQUAL "armeabi-v7a")
    target_compile_options(danwebp PRIVATE -marm -mfpu=neon)
endif()
target_link_options(danwebp PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL -s)
target_link_libraries(danwebp jnigraphics nativewindow android log)
