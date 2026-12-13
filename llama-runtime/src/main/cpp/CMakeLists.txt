cmake_minimum_required(VERSION 4.1.2)

project("m0_llama" LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED true)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED true)

if(DEFINED ANDROID_ABI)
    if(ANDROID_ABI STREQUAL "arm64-v8a")
        set(GGML_SYSTEM_ARCH "ARM")
        # KleidiAI is an optional CPU optimisation fetched by upstream CMake. Keep this personal
        # build reproducible/offline from the checked-out llama.cpp source; GGUF inference itself
        # remains fully available through the standard ARM CPU backend.
        set(GGML_CPU_KLEIDIAI OFF)
    elseif(ANDROID_ABI STREQUAL "x86_64")
        set(GGML_SYSTEM_ARCH "x86")
        set(GGML_CPU_KLEIDIAI OFF)
    else()
        message(FATAL_ERROR "M0 supports arm64-v8a phones and x86_64 emulators only; found ${ANDROID_ABI}")
    endif()
endif()

set(LLAMA_SRC "${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/llama.cpp")
if(NOT EXISTS "${LLAMA_SRC}/CMakeLists.txt")
    message(FATAL_ERROR "Expected local llama.cpp source at ${LLAMA_SRC}. Clone it before building :llama-runtime.")
endif()

add_subdirectory("${LLAMA_SRC}" "${CMAKE_BINARY_DIR}/llama-build")

add_library(m0_llama SHARED m0_llama_jni.cpp)

target_compile_definitions(m0_llama PRIVATE
    GGML_SYSTEM_ARCH=${GGML_SYSTEM_ARCH}
    GGML_CPU_KLEIDIAI=$<BOOL:${GGML_CPU_KLEIDIAI}>
)

target_include_directories(m0_llama PRIVATE
    "${LLAMA_SRC}"
    "${LLAMA_SRC}/common"
    "${LLAMA_SRC}/include"
    "${LLAMA_SRC}/ggml/include"
    "${LLAMA_SRC}/ggml/src"
)

target_link_libraries(m0_llama
    PRIVATE
    llama
    llama-common
    android
    log
)
