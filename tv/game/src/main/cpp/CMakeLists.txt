cmake_minimum_required(VERSION 3.31)
project(handheld LANGUAGES C)

set(archive "${CMAKE_CURRENT_SOURCE_DIR}/../../../upstream/mgba.tar")
if(NOT EXISTS "${archive}")
    message(FATAL_ERROR "Run game/prepare_source.py with the pinned mGBA download before building")
endif()
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${archive}")
file(SHA256 "${archive}" digest)
if(NOT digest STREQUAL "54d8b2b08ea55db5eb8e99aee40c3be5f116c2948bd8be979b264989c0a94bff")
    message(FATAL_ERROR "Unexpected mGBA source archive")
endif()
# A changed patch must not reuse an already-patched extraction.
file(SHA256 "${CMAKE_CURRENT_LIST_FILE}" recipe)
set(src "${CMAKE_CURRENT_BINARY_DIR}/source-${digest}-${recipe}")
if(NOT EXISTS "${src}/separate-battery")
    file(ARCHIVE_EXTRACT INPUT "${archive}" DESTINATION "${src}")
    # The upstream version target otherwise uses the *enclosing* repository's Git ID.
    file(READ "${src}/version.cmake" version)
    file(WRITE "${src}/version.cmake" "set(SKIP_GIT ON)\nset(GIT_COMMIT 0756cfb071bf1031b60777cfa02efa360a015c32)\nset(GIT_COMMIT_SHORT 0756cfb)\n${version}")
    # Restoring embedded SRAM would mask the real battery until a later dirty
    # flush, losing a quick in-game save immediately after Resume. RTC writes
    # are also deferred upstream, so flush the clock before reading its bytes.
    set(retro "${src}/src/platform/libretro/libretro.c")
    file(READ "${retro}" code)
    set(rtc "return &((uint8_t*) savedata)[((struct GB*) core->board)->sramSize];")
    string(FIND "${code}" "${rtc}" rtc_hook)
    string(REGEX MATCHALL "SAVESTATE_SAVEDATA [|] SAVESTATE_RTC" matches "${code}")
    list(LENGTH matches save_hooks)
    if(rtc_hook EQUAL -1 OR NOT save_hooks EQUAL 2)
        message(FATAL_ERROR "Unexpected mGBA save or clock hooks")
    endif()
    string(REPLACE "SAVESTATE_SAVEDATA | SAVESTATE_RTC" "SAVESTATE_RTC" code "${code}")
    string(REPLACE "${rtc}" "GBMBCRTCWrite(core->board); ${rtc}" code "${code}")

    # SOUNDBIAS can switch rates mid-frame. Drain queued samples at their
    # original rate before resetting the converter, not all at the final rate.
    string(FIND "${code}" "static int16_t coreSamples[GBA_AUDIO_CHUNK_FRAMES * 2];" begin)
    string(FIND "${code}" "\n\t}\n#endif\n}\n\nstatic void _setupMaps(" end)
    set(change "updateAudioRate = true;\n#ifdef M_CORE_GBA\n\t}")
    string(FIND "${code}" "${change}" change_hook)
    if(begin EQUAL -1 OR end LESS_EQUAL begin OR change_hook EQUAL -1)
        message(FATAL_ERROR "Unexpected mGBA audio hooks")
    endif()
    math(EXPR length "${end} - ${begin}")
    string(SUBSTRING "${code}" ${begin} ${length} drain)
    string(REPLACE "${drain}" "_drainGBAAudio(core->audioSampleRate(core));" code "${code}")
    string(REPLACE "unsigned coreSampleRate = core->audioSampleRate(core);\n\t\t" "" drain "${drain}")
    string(REPLACE "void retro_run(void) {"
        "#ifdef M_CORE_GBA\nstatic void _drainGBAAudio(unsigned coreSampleRate) {\n\t\t${drain}\n}\n#endif\n\nvoid retro_run(void) {"
        code "${code}")
    string(REPLACE "${change}" "${change} else if (rate != audioConverter.inputRate) {
        _drainGBAAudio(audioConverter.inputRate);
        audioConverterReset(&audioConverter, rate);
    }" code "${code}")
    file(WRITE "${retro}" "${code}")
    file(TOUCH "${src}/separate-battery")
endif()
set(BUILD_LIBRETRO ON)
set(LIBRETRO_STATIC ON)
set(SKIP_LIBRARY ON)
set(LIBMGBA_ONLY ON)
add_subdirectory("${src}" core EXCLUDE_FROM_ALL)
target_compile_options(mgba_libretro PRIVATE -O2 -fvisibility=hidden)
add_library(handheld SHARED bridge.c)
target_include_directories(handheld PRIVATE "${src}/src/platform/libretro")
target_link_libraries(handheld PRIVATE mgba_libretro jnigraphics m)
target_link_options(handheld PRIVATE -Wl,-z,max-page-size=16384 -Wl,--exclude-libs,ALL)
