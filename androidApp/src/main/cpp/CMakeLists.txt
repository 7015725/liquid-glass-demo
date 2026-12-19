cmake_minimum_required(VERSION 3.22.1)
project(flowglass_native LANGUAGES C CXX)

include(FetchContent)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_C_STANDARD 11)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# Enforce 16 KB ELF page alignment for Android 15+ (targetSdk 37) devices.
set(FLOWGLASS_LINK_FLAGS
    "-Wl,-z,max-page-size=16384"
    "-Wl,-z,common-page-size=16384"
    "-Wl,--gc-sections"
)
set(FLOWGLASS_COMPILE_FLAGS
    -O3
    -fvisibility=hidden
    -ffunction-sections
    -fdata-sections
    -Wall
    -Wextra
)

# ── Pinned third-party C/C++ sources (version + SHA-256 locked) ───────────────
# Allow optional local archive override for offline/airgapped builds while keeping
# identical SHA-256 verification.
set(FLOWGLASS_LIBYUV_SHA256 "e29c3abcfdf3315b1864c6a744cfd77561e276f8782bc7e22dca421efadf42ca")
if(DEFINED ENV{FLOWGLASS_LIBYUV_ARCHIVE} AND EXISTS "$ENV{FLOWGLASS_LIBYUV_ARCHIVE}")
    set(FLOWGLASS_LIBYUV_URL "$ENV{FLOWGLASS_LIBYUV_ARCHIVE}")
else()
    set(FLOWGLASS_LIBYUV_URL "https://github.com/lemenkov/libyuv/archive/21e4fed99f7985967d2f41349e6492a20ef7eef0.tar.gz")
endif()

FetchContent_Declare(
    libyuv_src
    URL "${FLOWGLASS_LIBYUV_URL}"
    URL_HASH "SHA256=${FLOWGLASS_LIBYUV_SHA256}"
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE
    SOURCE_SUBDIR "__flowglass_no_cmake__"
)
FetchContent_MakeAvailable(libyuv_src)

# Minimal static libyuv subset (arm64-v8a NEON + C common): ABGRToJ400, ScalePlane, ARGBScale.
set(YUV_MINI_COMMON_SRCS
    ${libyuv_src_SOURCE_DIR}/source/cpu_id.cc
    ${libyuv_src_SOURCE_DIR}/source/convert_from_argb.cc
    ${libyuv_src_SOURCE_DIR}/source/convert_to_argb.cc
    ${libyuv_src_SOURCE_DIR}/source/convert_argb.cc
    ${libyuv_src_SOURCE_DIR}/source/planar_functions.cc
    ${libyuv_src_SOURCE_DIR}/source/rotate_any.cc
    ${libyuv_src_SOURCE_DIR}/source/rotate_argb.cc
    ${libyuv_src_SOURCE_DIR}/source/rotate_common.cc
    ${libyuv_src_SOURCE_DIR}/source/row_any.cc
    ${libyuv_src_SOURCE_DIR}/source/row_common.cc
    ${libyuv_src_SOURCE_DIR}/source/scale.cc
    ${libyuv_src_SOURCE_DIR}/source/scale_any.cc
    ${libyuv_src_SOURCE_DIR}/source/scale_argb.cc
    ${libyuv_src_SOURCE_DIR}/source/scale_common.cc
)

add_library(yuv_mini STATIC ${YUV_MINI_COMMON_SRCS})
target_include_directories(yuv_mini PUBLIC ${libyuv_src_SOURCE_DIR}/include)
target_compile_definitions(yuv_mini PUBLIC
    LIBYUV_DISABLE_JPEG
    LIBYUV_DISABLE_SVE
    LIBYUV_DISABLE_SME
    LIBYUV_DISABLE_X86
    LIBYUV_DISABLE_LSX
    LIBYUV_DISABLE_LASX
    LIBYUV_DISABLE_RVV
    LIBYUV_DISABLE_HVX
    LIBYUV_DISABLE_WASMSIMD
    LIBYUV_DISABLE_RELAXEDSIMD
)
target_compile_options(yuv_mini PRIVATE
    -O3
    -fvisibility=hidden
    -ffunction-sections
    -fdata-sections
    -Wno-unused-parameter
    -Wno-sign-compare
)

if(CMAKE_ANDROID_ARCH_ABI STREQUAL "arm64-v8a" OR CMAKE_SYSTEM_PROCESSOR MATCHES "^(aarch64|arm64)")
    add_library(yuv_mini_neon64 OBJECT
        ${libyuv_src_SOURCE_DIR}/source/rotate_neon64.cc
        ${libyuv_src_SOURCE_DIR}/source/row_neon64.cc
        ${libyuv_src_SOURCE_DIR}/source/scale_neon64.cc
    )
    target_include_directories(yuv_mini_neon64 PRIVATE ${libyuv_src_SOURCE_DIR}/include)
    target_compile_definitions(yuv_mini_neon64 PRIVATE
        LIBYUV_DISABLE_JPEG
        LIBYUV_DISABLE_SVE
        LIBYUV_DISABLE_SME
    )
    # Only the dedicated NEON64 asm units receive dotprod+i8mm (runtime-gated by cpu_id.cc).
    target_compile_options(yuv_mini_neon64 PRIVATE
        -O3
        -march=armv8.2-a+dotprod+i8mm
        -fvisibility=hidden
        -ffunction-sections
        -fdata-sections
        -Wno-unused-parameter
    )
    target_sources(yuv_mini PRIVATE $<TARGET_OBJECTS:yuv_mini_neon64>)
endif()

# ── zxing-cpp v2.3.0 (Apache-2.0, reader-only static build) ───────────────────
set(FLOWGLASS_ZXING_SHA256 "64e4139103fdbc57752698ee15b5f0b0f7af9a0331ecbdc492047e0772c417ba")
if(DEFINED ENV{FLOWGLASS_ZXING_ARCHIVE} AND EXISTS "$ENV{FLOWGLASS_ZXING_ARCHIVE}")
    set(FLOWGLASS_ZXING_URL "$ENV{FLOWGLASS_ZXING_ARCHIVE}")
else()
    set(FLOWGLASS_ZXING_URL "https://github.com/zxing-cpp/zxing-cpp/archive/refs/tags/v2.3.0.tar.gz")
endif()

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(ZXING_READERS ON CACHE BOOL "" FORCE)
set(ZXING_WRITERS OFF CACHE BOOL "" FORCE)
set(ZXING_EXPERIMENTAL_API OFF CACHE BOOL "" FORCE)
set(ZXING_USE_BUNDLED_ZINT OFF CACHE BOOL "" FORCE)
set(ZXING_C_API OFF CACHE BOOL "" FORCE)
set(ZXING_EXAMPLES OFF CACHE BOOL "" FORCE)
set(ZXING_BLACKBOX_TESTS OFF CACHE BOOL "" FORCE)
set(ZXING_UNIT_TESTS OFF CACHE BOOL "" FORCE)
set(ZXING_PYTHON_MODULE OFF CACHE BOOL "" FORCE)

FetchContent_Declare(
    zxing_cpp_src
    URL "${FLOWGLASS_ZXING_URL}"
    URL_HASH "SHA256=${FLOWGLASS_ZXING_SHA256}"
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE
)
FetchContent_MakeAvailable(zxing_cpp_src)

if(TARGET ZXing)
    # Trim heavy 2D-only readers (Aztec / DataMatrix / MaxiCode / PDF417) and the all-format
    # dispatcher: the JNI layer dispatches QR + 1D readers directly. Keeps .so within budget.
    get_target_property(FLOWGLASS_ZXING_SOURCES ZXing SOURCES)
    set(FLOWGLASS_ZXING_FILTERED "")
    foreach(src IN LISTS FLOWGLASS_ZXING_SOURCES)
        if(src MATCHES "(^|/)src/(aztec|datamatrix|maxicode|pdf417)/" OR
           src MATCHES "(^|/)src/(MultiFormatReader|ReadBarcode|WriteBarcode|ZXingCpp)\\.(cpp|h)$")
            continue()
        endif()
        if(NOT IS_ABSOLUTE "${src}" AND NOT src MATCHES "^\\$<")
            list(APPEND FLOWGLASS_ZXING_FILTERED "${zxing_cpp_src_SOURCE_DIR}/core/${src}")
        else()
            list(APPEND FLOWGLASS_ZXING_FILTERED "${src}")
        endif()
    endforeach()
    set_property(TARGET ZXing PROPERTY SOURCES ${FLOWGLASS_ZXING_FILTERED})
    target_compile_options(ZXing PRIVATE
        -Oz
        -flto=thin
        -fno-rtti
        -fvisibility=hidden
        -fvisibility-inlines-hidden
        -ffunction-sections
        -fdata-sections
    )
endif()

# ── Flowglass shared JNI libraries (all 16 KB ELF aligned) ───────────────────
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
target_link_libraries(flowglass_vision PRIVATE yuv_mini log m)

add_library(flowglass_barcode SHARED
    barcode/barcode_jni.cpp
)
target_compile_options(flowglass_barcode PRIVATE ${FLOWGLASS_COMPILE_FLAGS} -Oz -flto=thin -fno-rtti)
target_link_options(flowglass_barcode PRIVATE ${FLOWGLASS_LINK_FLAGS} -flto=thin -Wl,--icf=all)
target_link_libraries(flowglass_barcode PRIVATE ZXing::ZXing log)

add_library(flowglass_input SHARED
    input/input_jni.cpp
)
target_compile_options(flowglass_input PRIVATE ${FLOWGLASS_COMPILE_FLAGS})
target_link_options(flowglass_input PRIVATE ${FLOWGLASS_LINK_FLAGS})
target_link_libraries(flowglass_input PRIVATE log)
