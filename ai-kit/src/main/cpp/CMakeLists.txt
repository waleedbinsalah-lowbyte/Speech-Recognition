cmake_minimum_required(VERSION 3.22.1)
project(aikit LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)  # static whisper libs are linked into our shared lib

# ---- whisper.cpp (vendored in third_party, built as static libs) ----
set(WHISPER_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/whisper.cpp)

if(ANDROID_ABI STREQUAL "arm64-v8a")
  # Phones differ in CPU features (dotprod, fp16, i8mm, SVE...). ggml is built once per feature
  # set as libggml-cpu-android_*.so, and aikit_jni.cpp loads the best one this phone supports.
  # About 12% faster than the plain armv8.0 build on a Cortex-A76/A55 phone, and still runs on
  # older armv8.0 phones.
  set(BUILD_SHARED_LIBS     ON  CACHE BOOL "" FORCE)
  set(GGML_BACKEND_DL       ON  CACHE BOOL "" FORCE)
  set(GGML_CPU_ALL_VARIANTS ON  CACHE BOOL "" FORCE)
  set(GGML_CPU_ARM_ARCH     ""  CACHE STRING "" FORCE)
  set(AIKIT_CPU_VARIANTS    ON)
else()
  # x86_64 is only for the emulator: one static build is enough.
  set(BUILD_SHARED_LIBS     OFF CACHE BOOL "" FORCE)
  set(AIKIT_CPU_VARIANTS    OFF)
endif()
set(WHISPER_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER   OFF CACHE BOOL "" FORCE)
set(WHISPER_ALL_WARNINGS   OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE            OFF CACHE BOOL "" FORCE)  # cross-compiling: never tune for the build machine
set(GGML_OPENMP            OFF CACHE BOOL "" FORCE)  # ggml's own thread pool works well on Android

add_subdirectory(${WHISPER_DIR} whisper EXCLUDE_FROM_ALL)

if(AIKIT_CPU_VARIANTS)
  # The CPU backends are loaded at run time, not linked, so build them explicitly.
  # Three builds cover phones well (about 0.9 MB each): plain armv8.0 for old phones,
  # dotprod + fp16 (Cortex-A55/A75/A76/A78 and up), and + i8mm (Armv8.6/Armv9 phones).
  # ggml's SVE/SME variants are left out to keep the app small.
  foreach(variant android_armv8.0_1 android_armv8.2_2 android_armv8.6_1)
    list(APPEND AIKIT_CPU_TARGETS ggml-cpu-${variant})
  endforeach()
endif()

# ---- our JNI bridge ----
add_library(aikit SHARED aikit_jni.cpp)

target_include_directories(aikit PRIVATE ${WHISPER_DIR}/include ${WHISPER_DIR}/ggml/include)
find_library(LOG_LIB log)
target_link_libraries(aikit PRIVATE whisper ${LOG_LIB} android)

target_compile_options(aikit PRIVATE -O3 -fvisibility=hidden -ffunction-sections -fdata-sections)
target_link_options(aikit PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
if(AIKIT_CPU_VARIANTS)
  add_dependencies(aikit ${AIKIT_CPU_TARGETS})
  target_compile_definitions(aikit PRIVATE AIKIT_CPU_VARIANTS)
  target_link_libraries(aikit PRIVATE ggml ggml-base)
endif()

# Android 15+ devices can use 16 KB memory pages.
target_link_options(aikit PRIVATE "-Wl,-z,max-page-size=16384")
