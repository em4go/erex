cmake_minimum_required(VERSION 3.22)
project(hexspeech LANGUAGES C CXX)

include(FetchContent)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "Link Whisper and ggml into the JNI library" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "")
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "")
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "")
set(GGML_NATIVE OFF CACHE BOOL "")
set(GGML_OPENMP OFF CACHE BOOL "")
set(GGML_LLAMAFILE OFF CACHE BOOL "")
set(GGML_CPU_ARM_ARCH armv8-a CACHE STRING "")
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
# Interactive decoding needs optimized kernels even in the debuggable APK.
add_compile_options($<$<CONFIG:Debug>:-O2> $<$<CONFIG:Release,RelWithDebInfo>:-O3>)
# Only the JNI entry points (JNIEXPORT) are exported; unused code, such as ggml's backend loader, is dropped.
set(CMAKE_C_VISIBILITY_PRESET hidden)
set(CMAKE_CXX_VISIBILITY_PRESET hidden)
set(CMAKE_VISIBILITY_INLINES_HIDDEN ON)
add_compile_options(-fvisibility=hidden -ffunction-sections -fdata-sections)
# A keyboard's process should not carry code that forks, executes programs, sets a ptracer or loads shared objects from
# a path: the patch keeps ggml_abort's backtrace in process (stock ggml forks gdb or lldb). A bump it no longer fits fails.
# whisper-state-timings.patch reads a decode's encoder and decoder time from its own state, and whisper-threadpool.patch
# lets a decode's state run on a thread pool kept with the model, which dictation keeps and Labs › Diagnostics compares.
# whisper-language-choice.patch lets Labs › Automatic listens for the language pick a decode's language among a few, from
# the first window the decode encodes anyway.
find_program(PATCH_EXECUTABLE patch REQUIRED)
FetchContent_Declare(whisper_cpp
    URL https://codeload.github.com/ggml-org/whisper.cpp/tar.gz/d1be6fde11ac6e0407606b4e42fe72d34add8037
    URL_HASH SHA256=645445da884df6dbd52b30f82d7be7c01d1767c938714e477e786b88d529e9f4
    TLS_VERIFY ON
    PATCH_COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/ggml-no-debugger.patch
          COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/whisper-state-timings.patch
          COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/whisper-threadpool.patch
          COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/whisper-language-choice.patch)
FetchContent_MakeAvailable(whisper_cpp)

add_library(hexspeech SHARED hexspeech.cpp)
target_compile_features(hexspeech PRIVATE cxx_std_17)
target_link_libraries(hexspeech PRIVATE whisper android log)
target_link_options(hexspeech PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
add_custom_command(TARGET hexspeech POST_BUILD VERBATIM
    COMMAND ${CMAKE_COMMAND} -DNM=${CMAKE_NM} -DLIB=$<TARGET_FILE:hexspeech> -P ${CMAKE_CURRENT_LIST_DIR}/check-imports.cmake)

# Parakeet and Cohere dictation (Labs): transcribe.cpp at the commit desktop Hex pins, in a library of its own,
# libhexenglish.so, loaded only when one of those switches is on. It vendors its own ggml, which builds whisper.cpp's
# targets' names, so it is a separate CMake build. The same patch keeps ggml_abort in process, and a second one leaves
# only the two families the app ships (Parakeet TDT-CTC 110M and Cohere Transcribe 2 Nano) in transcribe.cpp's model
# registry, so the linker drops the other families. Either failing to apply fails the build.
include(ExternalProject)
set(HEXENGLISH_FLAGS "-fvisibility=hidden -ffunction-sections -fdata-sections")
ExternalProject_Add(transcribe_cpp
    URL https://codeload.github.com/anomalyco/transcribe.cpp/tar.gz/5c01a045f55ba0068b61f1a82a2628aa7bf8919f
    URL_HASH SHA256=911004bff25115288278e336c072498d53fc09841a85b2a1e02545fd85eb8bda
    TLS_VERIFY ON
    DOWNLOAD_EXTRACT_TIMESTAMP ON
    PATCH_COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/ggml-no-debugger.patch
        COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/transcribe-parakeet-cohere-only.patch
        COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/transcribe-cohere-threadpool.patch
        COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/transcribe-cohere-opt.patch
        COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/transcribe-cohere-kernels.patch
    CMAKE_ARGS -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE} -DANDROID_ABI=${ANDROID_ABI}
        -DANDROID_PLATFORM=${ANDROID_PLATFORM} -DANDROID_STL=${ANDROID_STL}
        -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=${ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES}
        -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM} -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON
        "-DCMAKE_C_FLAGS=${HEXENGLISH_FLAGS}" "-DCMAKE_CXX_FLAGS=${HEXENGLISH_FLAGS} -fvisibility-inlines-hidden"
        -DTRANSCRIBE_BUILD_TESTS=OFF -DTRANSCRIBE_BUILD_EXAMPLES=OFF -DTRANSCRIBE_BUILD_TOOLS=OFF -DTRANSCRIBE_METAL=OFF
        -DTRANSCRIBE_VULKAN=OFF -DTRANSCRIBE_USE_SYSTEM_BLAS=OFF -DTRANSCRIBE_USE_OPENMP=OFF -DTRANSCRIBE_BUILD_SHARED=OFF
        -DTRANSCRIBE_GGML_BACKEND_DL=OFF -DTRANSCRIBE_INSTALL=OFF -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=ON
        -DGGML_CPU_ARM_ARCH=armv8-a
    INSTALL_COMMAND ""
    BUILD_BYPRODUCTS <BINARY_DIR>/src/libtranscribe.a <BINARY_DIR>/ggml/src/libggml.a
        <BINARY_DIR>/ggml/src/libggml-cpu.a <BINARY_DIR>/ggml/src/libggml-base.a)
ExternalProject_Get_Property(transcribe_cpp SOURCE_DIR BINARY_DIR)
add_library(hexenglish SHARED hexenglish.cpp)
add_dependencies(hexenglish transcribe_cpp)
target_compile_features(hexenglish PRIVATE cxx_std_17)
target_include_directories(hexenglish PRIVATE ${SOURCE_DIR}/include)
target_link_libraries(hexenglish PRIVATE -Wl,--start-group ${BINARY_DIR}/src/libtranscribe.a ${BINARY_DIR}/ggml/src/libggml.a
    ${BINARY_DIR}/ggml/src/libggml-cpu.a ${BINARY_DIR}/ggml/src/libggml-base.a -Wl,--end-group android log)
target_link_options(hexenglish PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
add_custom_command(TARGET hexenglish POST_BUILD VERBATIM
    COMMAND ${CMAKE_COMMAND} -DNM=${CMAKE_NM} -DLIB=$<TARGET_FILE:hexenglish> -P ${CMAKE_CURRENT_LIST_DIR}/check-imports.cmake)

# Optimized ARMv8.2-A + dotprod + fp16 builds (for phones without i8mm, e.g. Cortex-A76/A78/X1) and
# ARMv8.2-A + dotprod + fp16 + i8mm builds (chosen at runtime via AT_HWCAP/AT_HWCAP2).
# Both reuse the already-fetched and patched source trees of whisper_cpp and transcribe_cpp.
ExternalProject_Add(whisper_cpp_v82dp
    SOURCE_DIR ${whisper_cpp_SOURCE_DIR}
    DOWNLOAD_COMMAND ""
    UPDATE_COMMAND ""
    PATCH_COMMAND ""
    CMAKE_ARGS -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE} -DANDROID_ABI=${ANDROID_ABI}
        -DANDROID_PLATFORM=${ANDROID_PLATFORM} -DANDROID_STL=${ANDROID_STL}
        -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=${ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES}
        -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM} -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON
        "-DCMAKE_C_FLAGS=${HEXENGLISH_FLAGS}" "-DCMAKE_CXX_FLAGS=${HEXENGLISH_FLAGS} -fvisibility-inlines-hidden"
        -DBUILD_SHARED_LIBS=OFF -DWHISPER_BUILD_TESTS=OFF -DWHISPER_BUILD_EXAMPLES=OFF -DWHISPER_BUILD_SERVER=OFF
        -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=OFF
        -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16
    INSTALL_COMMAND ""
    BUILD_BYPRODUCTS <BINARY_DIR>/src/libwhisper.a <BINARY_DIR>/ggml/src/libggml.a
        <BINARY_DIR>/ggml/src/libggml-cpu.a <BINARY_DIR>/ggml/src/libggml-base.a)
ExternalProject_Get_Property(whisper_cpp_v82dp BINARY_DIR)
set(WHISPER_V82DP_BIN ${BINARY_DIR})
add_library(hexspeech_v82dp SHARED hexspeech.cpp)
add_dependencies(hexspeech_v82dp whisper_cpp_v82dp)
target_compile_features(hexspeech_v82dp PRIVATE cxx_std_17)
target_include_directories(hexspeech_v82dp PRIVATE ${whisper_cpp_SOURCE_DIR}/include ${whisper_cpp_SOURCE_DIR}/ggml/include)
target_link_libraries(hexspeech_v82dp PRIVATE -Wl,--start-group ${WHISPER_V82DP_BIN}/src/libwhisper.a
    ${WHISPER_V82DP_BIN}/ggml/src/libggml.a ${WHISPER_V82DP_BIN}/ggml/src/libggml-cpu.a
    ${WHISPER_V82DP_BIN}/ggml/src/libggml-base.a -Wl,--end-group android log)
target_link_options(hexspeech_v82dp PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
add_custom_command(TARGET hexspeech_v82dp POST_BUILD VERBATIM
    COMMAND ${CMAKE_COMMAND} -DNM=${CMAKE_NM} -DLIB=$<TARGET_FILE:hexspeech_v82dp> -P ${CMAKE_CURRENT_LIST_DIR}/check-imports.cmake)

ExternalProject_Add(whisper_cpp_v82
    SOURCE_DIR ${whisper_cpp_SOURCE_DIR}
    DOWNLOAD_COMMAND ""
    UPDATE_COMMAND ""
    PATCH_COMMAND ""
    CMAKE_ARGS -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE} -DANDROID_ABI=${ANDROID_ABI}
        -DANDROID_PLATFORM=${ANDROID_PLATFORM} -DANDROID_STL=${ANDROID_STL}
        -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=${ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES}
        -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM} -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON
        "-DCMAKE_C_FLAGS=${HEXENGLISH_FLAGS}" "-DCMAKE_CXX_FLAGS=${HEXENGLISH_FLAGS} -fvisibility-inlines-hidden"
        -DBUILD_SHARED_LIBS=OFF -DWHISPER_BUILD_TESTS=OFF -DWHISPER_BUILD_EXAMPLES=OFF -DWHISPER_BUILD_SERVER=OFF
        -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=OFF
        -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16+i8mm
    INSTALL_COMMAND ""
    BUILD_BYPRODUCTS <BINARY_DIR>/src/libwhisper.a <BINARY_DIR>/ggml/src/libggml.a
        <BINARY_DIR>/ggml/src/libggml-cpu.a <BINARY_DIR>/ggml/src/libggml-base.a)
ExternalProject_Get_Property(whisper_cpp_v82 BINARY_DIR)
set(WHISPER_V82_BIN ${BINARY_DIR})
add_library(hexspeech_v82 SHARED hexspeech.cpp)
add_dependencies(hexspeech_v82 whisper_cpp_v82)
target_compile_features(hexspeech_v82 PRIVATE cxx_std_17)
target_include_directories(hexspeech_v82 PRIVATE ${whisper_cpp_SOURCE_DIR}/include ${whisper_cpp_SOURCE_DIR}/ggml/include)
target_link_libraries(hexspeech_v82 PRIVATE -Wl,--start-group ${WHISPER_V82_BIN}/src/libwhisper.a
    ${WHISPER_V82_BIN}/ggml/src/libggml.a ${WHISPER_V82_BIN}/ggml/src/libggml-cpu.a
    ${WHISPER_V82_BIN}/ggml/src/libggml-base.a -Wl,--end-group android log)
target_link_options(hexspeech_v82 PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
add_custom_command(TARGET hexspeech_v82 POST_BUILD VERBATIM
    COMMAND ${CMAKE_COMMAND} -DNM=${CMAKE_NM} -DLIB=$<TARGET_FILE:hexspeech_v82> -P ${CMAKE_CURRENT_LIST_DIR}/check-imports.cmake)

ExternalProject_Add(transcribe_cpp_v82dp
    DEPENDS transcribe_cpp
    SOURCE_DIR ${SOURCE_DIR}
    DOWNLOAD_COMMAND ""
    UPDATE_COMMAND ""
    PATCH_COMMAND ""
    CMAKE_ARGS -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE} -DANDROID_ABI=${ANDROID_ABI}
        -DANDROID_PLATFORM=${ANDROID_PLATFORM} -DANDROID_STL=${ANDROID_STL}
        -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=${ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES}
        -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM} -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON
        "-DCMAKE_C_FLAGS=${HEXENGLISH_FLAGS}" "-DCMAKE_CXX_FLAGS=${HEXENGLISH_FLAGS} -fvisibility-inlines-hidden"
        -DTRANSCRIBE_BUILD_TESTS=OFF -DTRANSCRIBE_BUILD_EXAMPLES=OFF -DTRANSCRIBE_BUILD_TOOLS=OFF -DTRANSCRIBE_METAL=OFF
        -DTRANSCRIBE_VULKAN=OFF -DTRANSCRIBE_USE_SYSTEM_BLAS=OFF -DTRANSCRIBE_USE_OPENMP=OFF -DTRANSCRIBE_BUILD_SHARED=OFF
        -DTRANSCRIBE_GGML_BACKEND_DL=OFF -DTRANSCRIBE_INSTALL=OFF -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=ON
        -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16
    INSTALL_COMMAND ""
    BUILD_BYPRODUCTS <BINARY_DIR>/src/libtranscribe.a <BINARY_DIR>/ggml/src/libggml.a
        <BINARY_DIR>/ggml/src/libggml-cpu.a <BINARY_DIR>/ggml/src/libggml-base.a)
ExternalProject_Get_Property(transcribe_cpp_v82dp BINARY_DIR)
set(TRANSCRIBE_V82DP_BIN ${BINARY_DIR})
add_library(hexenglish_v82dp SHARED hexenglish.cpp)
add_dependencies(hexenglish_v82dp transcribe_cpp_v82dp)
target_compile_features(hexenglish_v82dp PRIVATE cxx_std_17)
target_include_directories(hexenglish_v82dp PRIVATE ${SOURCE_DIR}/include)
target_link_libraries(hexenglish_v82dp PRIVATE -Wl,--start-group ${TRANSCRIBE_V82DP_BIN}/src/libtranscribe.a
    ${TRANSCRIBE_V82DP_BIN}/ggml/src/libggml.a ${TRANSCRIBE_V82DP_BIN}/ggml/src/libggml-cpu.a
    ${TRANSCRIBE_V82DP_BIN}/ggml/src/libggml-base.a -Wl,--end-group android log)
target_link_options(hexenglish_v82dp PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
add_custom_command(TARGET hexenglish_v82dp POST_BUILD VERBATIM
    COMMAND ${CMAKE_COMMAND} -DNM=${CMAKE_NM} -DLIB=$<TARGET_FILE:hexenglish_v82dp> -P ${CMAKE_CURRENT_LIST_DIR}/check-imports.cmake)

ExternalProject_Add(transcribe_cpp_v82
    DEPENDS transcribe_cpp
    SOURCE_DIR ${SOURCE_DIR}
    DOWNLOAD_COMMAND ""
    UPDATE_COMMAND ""
    PATCH_COMMAND ""
    CMAKE_ARGS -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE} -DANDROID_ABI=${ANDROID_ABI}
        -DANDROID_PLATFORM=${ANDROID_PLATFORM} -DANDROID_STL=${ANDROID_STL}
        -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=${ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES}
        -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM} -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON
        "-DCMAKE_C_FLAGS=${HEXENGLISH_FLAGS} -mtune=cortex-a715" "-DCMAKE_CXX_FLAGS=${HEXENGLISH_FLAGS} -mtune=cortex-a715 -fvisibility-inlines-hidden"
        -DTRANSCRIBE_BUILD_TESTS=OFF -DTRANSCRIBE_BUILD_EXAMPLES=OFF -DTRANSCRIBE_BUILD_TOOLS=OFF -DTRANSCRIBE_METAL=OFF
        -DTRANSCRIBE_VULKAN=OFF -DTRANSCRIBE_USE_SYSTEM_BLAS=OFF -DTRANSCRIBE_USE_OPENMP=OFF -DTRANSCRIBE_BUILD_SHARED=OFF
        -DTRANSCRIBE_GGML_BACKEND_DL=OFF -DTRANSCRIBE_INSTALL=OFF -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=ON
        -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16+i8mm
    INSTALL_COMMAND ""
    BUILD_BYPRODUCTS <BINARY_DIR>/src/libtranscribe.a <BINARY_DIR>/ggml/src/libggml.a
        <BINARY_DIR>/ggml/src/libggml-cpu.a <BINARY_DIR>/ggml/src/libggml-base.a)
ExternalProject_Get_Property(transcribe_cpp_v82 BINARY_DIR)
set(TRANSCRIBE_V82_BIN ${BINARY_DIR})
add_library(hexenglish_v82 SHARED hexenglish.cpp)
add_dependencies(hexenglish_v82 transcribe_cpp_v82)
target_compile_features(hexenglish_v82 PRIVATE cxx_std_17)
target_include_directories(hexenglish_v82 PRIVATE ${SOURCE_DIR}/include)
target_link_libraries(hexenglish_v82 PRIVATE -Wl,--start-group ${TRANSCRIBE_V82_BIN}/src/libtranscribe.a
    ${TRANSCRIBE_V82_BIN}/ggml/src/libggml.a ${TRANSCRIBE_V82_BIN}/ggml/src/libggml-cpu.a
    ${TRANSCRIBE_V82_BIN}/ggml/src/libggml-base.a -Wl,--end-group android log)
target_link_options(hexenglish_v82 PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
add_custom_command(TARGET hexenglish_v82 POST_BUILD VERBATIM
    COMMAND ${CMAKE_COMMAND} -DNM=${CMAKE_NM} -DLIB=$<TARGET_FILE:hexenglish_v82> -P ${CMAKE_CURRENT_LIST_DIR}/check-imports.cmake)

# Offline Spanish neural next-word LSTM (Labs): pure C++ reader with zero ML runtime dependencies.
add_library(hexnwp SHARED hexnwp.cpp nwp_model.cpp)
target_compile_features(hexnwp PRIVATE cxx_std_17)
target_compile_options(hexnwp PRIVATE -O3 -funroll-loops)
target_link_libraries(hexnwp PRIVATE android log)
target_link_options(hexnwp PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
add_custom_command(TARGET hexnwp POST_BUILD VERBATIM
    COMMAND ${CMAKE_COMMAND} -DNM=${CMAKE_NM} -DLIB=$<TARGET_FILE:hexnwp> -P ${CMAKE_CURRENT_LIST_DIR}/check-imports.cmake)

# Fast Spanish dictation (Labs): Telegram's TinyASR INT4 Zipformer via libtinyasr.a (runtime ARM64 SIMD dispatch).
add_library(hextinyasr SHARED hextinyasr.cpp)
target_compile_features(hextinyasr PRIVATE cxx_std_17)
target_include_directories(hextinyasr PRIVATE "${TINYASR_PREBUILT_DIR}/include")
target_link_libraries(hextinyasr PRIVATE "${TINYASR_PREBUILT_DIR}/${ANDROID_ABI}/libtinyasr.a" android log m)
target_link_options(hextinyasr PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,--wrap=prctl)
add_custom_command(TARGET hextinyasr POST_BUILD VERBATIM
    COMMAND ${CMAKE_COMMAND} -DNM=${CMAKE_NM} -DLIB=$<TARGET_FILE:hextinyasr> -P ${CMAKE_CURRENT_LIST_DIR}/check-imports.cmake)
