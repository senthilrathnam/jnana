cmake_minimum_required(VERSION 3.22.1...4.1)
project(convrec_whisper C CXX)

if(NOT WHISPER_DIR)
    message(FATAL_ERROR "Pass -DWHISPER_DIR=<path to whisper.cpp>")
endif()

# Don't embed this machine's folder names in the library (ggml's asserts use __FILE__).
get_filename_component(JNANA_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../.." ABSOLUTE)
add_compile_options("-ffile-prefix-map=${JNANA_ROOT}/=" "-ffile-prefix-map=${WHISPER_DIR}/=whisper.cpp/")

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)   # cross-compiling for the phone
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)   # ggml's own threadpool; avoids shipping libomp

add_subdirectory(${WHISPER_DIR} whisper_build)

add_library(convrec_whisper SHARED whisper_jni.cpp)
target_link_libraries(convrec_whisper PRIVATE whisper log)
