cmake_minimum_required(VERSION 3.22.1)
project(tinyasr_jni C)

set(TINYASR_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../build/tinyasr")
set(TINYASR_LIB "${TINYASR_ROOT}/${ANDROID_ABI}/libtinyasr.a")
set(TINYASR_INCLUDE "${TINYASR_ROOT}/include")

if(NOT EXISTS "${TINYASR_LIB}" OR NOT EXISTS "${TINYASR_INCLUDE}/tinyasr.h")
  message(FATAL_ERROR "tinyasr native library or header is missing under ${TINYASR_ROOT} (expected ${TINYASR_LIB} and ${TINYASR_INCLUDE}/tinyasr.h). Run make android/tinyasr.")
endif()

add_library(tinyasr STATIC IMPORTED)
set_target_properties(tinyasr PROPERTIES IMPORTED_LOCATION "${TINYASR_LIB}")

add_library(tinyasr_jni SHARED tinyasr_jni.c)
target_include_directories(tinyasr_jni PRIVATE "${TINYASR_INCLUDE}")
target_compile_options(tinyasr_jni PRIVATE -Wall -Wextra -Werror)
target_link_options(tinyasr_jni PRIVATE -Wl,-z,max-page-size=16384)
target_link_libraries(tinyasr_jni tinyasr log m dl)
