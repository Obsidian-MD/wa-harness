cmake_minimum_required(VERSION 3.22.1)
project(wa_harness C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)

add_compile_options(-Wall -Wextra -Wno-unused-parameter -fvisibility=default)

if(DEFINED WA_HARNESS_VERSION)
    add_compile_definitions(WA_HARNESS_VERSION="${WA_HARNESS_VERSION}")
endif()

include_directories(
    ${CMAKE_CURRENT_SOURCE_DIR}/core/include
)

set(CORE_SOURCES
    core/src/util/log.c
    core/src/loader/elf_loader.c
    core/src/jni/harness_jni.c
)

add_library(wa_harness SHARED
    ${CORE_SOURCES}
)

find_library(log-lib log)
find_library(android-lib android)

target_link_libraries(wa_harness
    ${log-lib}
    ${android-lib}
    dl
)

add_library(wa_mod_probe SHARED
    mods/probe/wa_mod_probe.c
)

target_include_directories(wa_mod_probe PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/core/include
)

# ART method hooks (LSPlant + ShadowHook), loaded on first use. ShadowHook only ships ARM targets,
# so this library exists on arm64-v8a and armeabi-v7a only; WaArtHook reports it absent elsewhere.
if(ANDROID_ABI MATCHES "^arm")
    find_package(lsplant REQUIRED CONFIG)

    # ShadowHook is vendored (the published AAR ships no x86/x86_64 prefab libraries, which breaks the
    # prefab resolver on those ABIs). Linked here as an imported library from third_party/shadowhook.
    add_library(shadowhook SHARED IMPORTED)
    set_target_properties(shadowhook PROPERTIES
        IMPORTED_LOCATION ${CMAKE_CURRENT_SOURCE_DIR}/third_party/shadowhook/jni/${ANDROID_ABI}/libshadowhook.so
        INTERFACE_INCLUDE_DIRECTORIES ${CMAKE_CURRENT_SOURCE_DIR}/third_party/shadowhook/include
    )

    add_library(wa_art_hooks SHARED
        core/src/hooks/wa_art_hooks.cpp
    )

    set_target_properties(wa_art_hooks PROPERTIES CXX_STANDARD 20 CXX_STANDARD_REQUIRED ON)

    target_link_libraries(wa_art_hooks
        lsplant::lsplant
        shadowhook
        ${log-lib}
    )
endif()


# Optional native mod mirroring native WhatsApp logcat output to the WaTrace "native" channel.
add_library(wa_mod_trace_native SHARED
    mods/trace_native/wa_mod_trace_native.c
)

target_include_directories(wa_mod_trace_native PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/core/include
)

target_link_libraries(wa_mod_trace_native
    ${log-lib}
)
