cmake_minimum_required(VERSION 3.22.1)
project(shellkit_unoodle LANGUAGES CXX)

add_library(unoodle SHARED
    unoodle_bridge.cpp
    ooz/kraken.cpp
    ooz/lzna.cpp
    ooz/bitknit.cpp
)

target_include_directories(unoodle PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/ooz
)

# Exact compiler flags required by ooz/kraken.cpp (matches Peanuts Native third_party/ooz/build.sh)
target_compile_options(unoodle PRIVATE
    -O2
    -g0
    -fno-strict-aliasing
    -fwrapv
    -fno-strict-overflow
    -fvisibility=hidden
    -w
)

# Android 15/16 16 KB page-size alignment + static C++ runtime
target_link_options(unoodle PRIVATE
    -static-libstdc++
    -Wl,-z,max-page-size=16384
)
