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

# The Maven runtime ships the native libraries. Use the matching release's C ABI headers.
set(SDZ_LITERT_VERSION "2.3.0" CACHE STRING "LiteRT Maven runtime version")
if(POLICY CMP0135)
    cmake_policy(SET CMP0135 NEW)
endif()
include(FetchContent)
FetchContent_Declare(litert_headers
    URL https://github.com/google-ai-edge/LiteRT/releases/download/v${SDZ_LITERT_VERSION}/litert_cc_sdk.zip
    URL_HASH SHA256=44ebb188ae1a510f233639fa499928fdaaba46436a153a2dbfbb9d87d59728d2
    SOURCE_SUBDIR litert/c
)
FetchContent_MakeAvailable(litert_headers)
configure_file(
    ${litert_headers_SOURCE_DIR}/litert/build_common/build_config.h.in
    ${CMAKE_CURRENT_BINARY_DIR}/include/litert/build_common/build_config.h
)
add_library(sdz_litert SHARED litert_yolo.cpp)
target_include_directories(sdz_litert PRIVATE
    ${litert_headers_SOURCE_DIR}
    ${CMAKE_CURRENT_BINARY_DIR}/include
)
target_link_libraries(sdz_litert PRIVATE ${CMAKE_DL_LIBS})
