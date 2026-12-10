cmake_minimum_required(VERSION 3.28)
project(antigem_lsplant LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 23)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(LSPLANT_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../third_party/lsplant")
set(LSPLANT_BUILD_SHARED OFF CACHE BOOL "" FORCE)
set(LSPLANT_STANDALONE OFF CACHE BOOL "" FORCE)

add_subdirectory("${LSPLANT_ROOT}/lsplant/src/main/jni" "${CMAKE_CURRENT_BINARY_DIR}/lsplant_build")

# Compile vendored xDL + JingMatrix prefix resolver (xdl_dsym_prefix) directly
set(XDL_TEST_DIR "${LSPLANT_ROOT}/test/src/main/jni")
set(XDL_SRC_DIR "${XDL_TEST_DIR}/external/xDL/xdl/src/main/cpp")

add_library(xdl_prefix STATIC
    "${XDL_TEST_DIR}/xdl.c"
    "${XDL_SRC_DIR}/xdl_iterate.c"
    "${XDL_SRC_DIR}/xdl_linker.c"
    "${XDL_SRC_DIR}/xdl_lzma.c"
    "${XDL_SRC_DIR}/xdl_util.c"
)
target_include_directories(xdl_prefix PUBLIC
    "${XDL_TEST_DIR}"
    "${XDL_SRC_DIR}/include"
)
target_compile_options(xdl_prefix PRIVATE -Wno-unused-function -Wno-unused-parameter)

find_package(shadowhook REQUIRED CONFIG)

add_library(antigem_lsplant SHARED
    lsplant_bridge.cpp
)
target_include_directories(antigem_lsplant PRIVATE
    "${LSPLANT_ROOT}/lsplant/src/main/jni/include"
)
target_link_options(antigem_lsplant PRIVATE
    "-Wl,--gc-sections"
    "-Wl,-z,max-page-size=16384"
    "-Wl,-z,common-page-size=16384"
)
target_link_libraries(antigem_lsplant
    PRIVATE
        lsplant_static
        xdl_prefix
        shadowhook::shadowhook
        log
)
