cmake_minimum_required(VERSION 3.22)
project(pocketlibre_native CXX C)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

if(NOT DEFINED WHISPER_DIR)
    message(FATAL_ERROR "WHISPER_DIR must point at the unpacked whisper.cpp sources (Gradle passes it)")
endif()

# One small CPU backend per instruction set, picked at run time from the CPU's
# capabilities, so a Pixel 8 Pro uses dot-product and i8mm kernels while an
# older arm64 phone still works.
set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_IS_DEV OFF CACHE BOOL "" FORCE)

if(ANDROID)
    # 16 KB page compatibility for every library built here.
    add_link_options(-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384)
endif()

add_subdirectory(${WHISPER_DIR} whisper EXCLUDE_FROM_ALL)

add_library(pocketwhisper SHARED whisper_jni.cpp)
target_link_libraries(pocketwhisper PRIVATE whisper ggml)
if(ANDROID)
    target_link_libraries(pocketwhisper PRIVATE android log)
else()
    find_package(JNI REQUIRED)
    target_include_directories(pocketwhisper PRIVATE ${JNI_INCLUDE_DIRS})
endif()

# The CPU backends are dlopen()ed, so nothing links them; build them anyway,
# and put every library where Gradle looks for it.
get_property(_dirs DIRECTORY ${WHISPER_DIR} PROPERTY SUBDIRECTORIES)
function(collect_cpu_backends dir)
    get_property(_targets DIRECTORY ${dir} PROPERTY BUILDSYSTEM_TARGETS)
    foreach(_t ${_targets})
        if(_t MATCHES "^ggml-cpu-" AND NOT _t MATCHES "-feats$")
            add_dependencies(pocketwhisper ${_t})
        endif()
        if(_t MATCHES "^(ggml|whisper)" AND NOT _t MATCHES "-feats$")
            get_target_property(_type ${_t} TYPE)
            if(_type MATCHES "SHARED_LIBRARY|MODULE_LIBRARY")
                # No libggml.so.1: Android only packages and loads lib*.so.
                set_target_properties(${_t} PROPERTIES
                    LIBRARY_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}"
                    VERSION "" SOVERSION "" NO_SONAME OFF)
            endif()
        endif()
    endforeach()
    get_property(_subs DIRECTORY ${dir} PROPERTY SUBDIRECTORIES)
    foreach(_s ${_subs})
        collect_cpu_backends(${_s})
    endforeach()
endfunction()
collect_cpu_backends(${WHISPER_DIR})
