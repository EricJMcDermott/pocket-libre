cmake_minimum_required(VERSION 3.22.1)
project(pocketlibre_native)

add_library(pocketlibre_native SHARED
    jni_bridge.cpp
    whisper_engine.cpp
    mp3_frame.cpp
)

find_library(log-lib log)

target_include_directories(pocketlibre_native PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})

target_link_libraries(pocketlibre_native
    ${log-lib}
    android
)

# Optional whisper.cpp integration when third_party/whisper.cpp is present
set(WHISPER_DIR ${CMAKE_CURRENT_SOURCE_DIR}/third_party/whisper.cpp)
if(EXISTS "${WHISPER_DIR}/CMakeLists.txt")
    set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
    set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
    add_subdirectory(${WHISPER_DIR} whisper_build EXCLUDE_FROM_ALL)
    target_compile_definitions(pocketlibre_native PRIVATE POCKETLIBRE_HAS_WHISPER=1)
    target_link_libraries(pocketlibre_native whisper)
    target_include_directories(pocketlibre_native PRIVATE ${WHISPER_DIR}/include ${WHISPER_DIR})
else()
    message(STATUS "whisper.cpp not found — building stub transcription engine")
endif()
