cmake_minimum_required(VERSION 3.22.1)
project(aikit LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)  # static whisper libs are linked into our shared lib

# ---- whisper.cpp (vendored in third_party, built as static libs) ----
set(WHISPER_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/whisper.cpp)

set(BUILD_SHARED_LIBS      OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER   OFF CACHE BOOL "" FORCE)
set(WHISPER_ALL_WARNINGS   OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE            OFF CACHE BOOL "" FORCE)  # cross-compiling: never tune for the build machine
set(GGML_OPENMP            OFF CACHE BOOL "" FORCE)  # ggml's own thread pool works well on Android

add_subdirectory(${WHISPER_DIR} whisper EXCLUDE_FROM_ALL)

# ---- our JNI bridge ----
add_library(aikit SHARED aikit_jni.cpp)

target_include_directories(aikit PRIVATE ${WHISPER_DIR}/include ${WHISPER_DIR}/ggml/include)
find_library(LOG_LIB log)
target_link_libraries(aikit PRIVATE whisper ${LOG_LIB} android)

target_compile_options(aikit PRIVATE -O3 -fvisibility=hidden -ffunction-sections -fdata-sections)
target_link_options(aikit PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)

# Android 15+ devices can use 16 KB memory pages.
target_link_options(aikit PRIVATE "-Wl,-z,max-page-size=16384")
