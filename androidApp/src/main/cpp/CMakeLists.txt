cmake_minimum_required(VERSION 3.22.1)
project(flowglass_native LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_C_STANDARD 11)

# Enforce 16 KB ELF page alignment for Android 15+ (targetSdk 37) devices.
set(FLOWGLASS_LINK_FLAGS "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384")
set(FLOWGLASS_COMPILE_FLAGS -O3 -fvisibility=hidden -Wall -Wextra)

add_library(flowglass_native SHARED
    flowglass_native.cpp
)
target_compile_options(flowglass_native PRIVATE ${FLOWGLASS_COMPILE_FLAGS})
target_link_options(flowglass_native PRIVATE ${FLOWGLASS_LINK_FLAGS})
target_link_libraries(flowglass_native PRIVATE log)

add_library(flowglass_vision SHARED
    vision/vision_jni.cpp
)
target_compile_options(flowglass_vision PRIVATE ${FLOWGLASS_COMPILE_FLAGS})
target_link_options(flowglass_vision PRIVATE ${FLOWGLASS_LINK_FLAGS})
target_link_libraries(flowglass_vision PRIVATE log m)

add_library(flowglass_input SHARED
    input/input_jni.cpp
)
target_compile_options(flowglass_input PRIVATE ${FLOWGLASS_COMPILE_FLAGS})
target_link_options(flowglass_input PRIVATE ${FLOWGLASS_LINK_FLAGS})
target_link_libraries(flowglass_input PRIVATE log)
