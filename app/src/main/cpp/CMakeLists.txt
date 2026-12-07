cmake_minimum_required(VERSION 3.22.1)
project(vision_native LANGUAGES CXX)

add_library(vision_native SHARED
    jni_vision.cpp
)

target_compile_options(vision_native PRIVATE -O3 -std=c++20 -Wall -Wextra)

find_library(log-lib log)

target_link_libraries(vision_native
    ${log-lib}
)
