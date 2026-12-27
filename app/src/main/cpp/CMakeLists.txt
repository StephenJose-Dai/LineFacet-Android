cmake_minimum_required(VERSION 3.18)
project(linefacet_mp3 C)
file(GLOB SHINE ${CMAKE_CURRENT_SOURCE_DIR}/shine/*.c)
add_library(linefacet_mp3 SHARED mp3_jni.c ${SHINE})
# Shine expects signed char, which is not the default on ARM.
target_compile_options(linefacet_mp3 PRIVATE -O2 -fsigned-char -fvisibility=hidden)
# Devices with 16 KB memory pages need this alignment.
target_link_options(linefacet_mp3 PRIVATE -Wl,-z,max-page-size=16384)
