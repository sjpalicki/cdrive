# SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
# SPDX-License-Identifier: GPL-3.0-or-later

# Compiled into the shared library itself (not dosboxcommon) so the JNI entry
# points are always kept by the linker
target_sources(dosbox PRIVATE android.cpp controller.cpp saf_fs.cpp touchpad.cpp)

find_library(ANDROID_LOG_LIBRARY log REQUIRED)
target_link_libraries(dosbox PRIVATE ${ANDROID_LOG_LIBRARY})

# SDL is linked statically; keep its JNI entry point, which Java needs when it
# loads libmain.so. Align LOAD segments to 16 KB for Android 15+ devices.
target_link_options(dosbox PRIVATE "-Wl,--undefined=JNI_OnLoad" "-Wl,-z,max-page-size=16384")

# Route file system calls through saf_fs.cpp, which handles the virtual paths
# of folders picked with the Storage Access Framework
set(WRAPPED_FUNCTIONS
  open __open_2 stat lstat access mkdir rmdir unlink rename chmod
  opendir readdir closedir fopen fopen64 getxattr setxattr fsetxattr realpath
)
foreach(function ${WRAPPED_FUNCTIONS})
  target_link_options(dosbox PRIVATE "-Wl,--wrap=${function}")
endforeach()

# The Nuked SC-55 CLAP plugin for Roland Sound Canvas emulation, which the
# desktop release packages bundle too. Android only loads native code that
# ships in the APK, so it is built here and linked into the plugins folder at
# startup (see android.cpp).
set(NUKED_SC55_DIR ${PROJECT_SOURCE_DIR}/android/third-party/Nuked-SC55-CLAP)

if (EXISTS ${NUKED_SC55_DIR}/CMakeLists.txt)
  file(READ ${NUKED_SC55_DIR}/CMakeLists.txt NUKED_SC55_CMAKE)
  string(REGEX MATCH "VERSION +([0-9]+)\\.([0-9]+)\\.([0-9]+)" _ "${NUKED_SC55_CMAKE}")

  # Fills in the plugin's metadata header like its own build does
  function(configure_nuked_sc55_header major minor patch)
    set(PROJECT_VERSION_MAJOR ${major})
    set(PROJECT_VERSION_MINOR ${minor})
    set(PROJECT_VERSION_PATCH ${patch})
    set(PROJECT_VERSION "${major}.${minor}.${patch}")
    set(PLUGIN_VENDOR    "John Novak")
    set(PLUGIN_URL       "https://github.com/johnnovak/Nuked-SC55-CLAP")
    set(PLUGIN_NAME      "Nuked-SC55-CLAP")
    set(PLUGIN_FILENAME  "Nuked-SC55.clap")
    set(PLUGIN_COPYRIGHT "© 2021-2026 John Novak")
    configure_file(${NUKED_SC55_DIR}/src/plugin.h.in
                   ${CMAKE_CURRENT_BINARY_DIR}/nuked-sc55/plugin.h @ONLY)
  endfunction()
  configure_nuked_sc55_header(${CMAKE_MATCH_1} ${CMAKE_MATCH_2} ${CMAKE_MATCH_3})

  set(NUKED_SC55_SRC ${NUKED_SC55_DIR}/src)
  add_library(nuked_sc55_clap MODULE
    ${NUKED_SC55_SRC}/nuked-sc55/backend/emu.cpp
    ${NUKED_SC55_SRC}/nuked-sc55/backend/file_hashing.cpp
    ${NUKED_SC55_SRC}/nuked-sc55/backend/file_io.cpp
    ${NUKED_SC55_SRC}/nuked-sc55/backend/lcd.cpp
    ${NUKED_SC55_SRC}/nuked-sc55/backend/mcu.cpp
    ${NUKED_SC55_SRC}/nuked-sc55/backend/mcu_interrupt.cpp
    ${NUKED_SC55_SRC}/nuked-sc55/backend/mcu_opcodes.cpp
    ${NUKED_SC55_SRC}/nuked-sc55/backend/mcu_timer.cpp
    ${NUKED_SC55_SRC}/nuked-sc55/backend/pcm.cpp
    ${NUKED_SC55_SRC}/nuked-sc55/backend/rom.cpp
    ${NUKED_SC55_SRC}/nuked-sc55/backend/rom_io.cpp
    ${NUKED_SC55_SRC}/nuked-sc55/backend/standard_romsets.cpp
    ${NUKED_SC55_SRC}/nuked-sc55/backend/submcu.cpp
    ${NUKED_SC55_SRC}/nuked-sc55/sha/sha224-256.c
    ${NUKED_SC55_SRC}/nuked-sc55/common/rom_loader.cpp
    ${NUKED_SC55_SRC}/nuked_sc55.cpp
    ${NUKED_SC55_SRC}/plugin.cpp
  )
  # Packaged as libNuked-SC55.so
  set_target_properties(nuked_sc55_clap PROPERTIES OUTPUT_NAME Nuked-SC55)
  target_include_directories(nuked_sc55_clap PRIVATE
    ${NUKED_SC55_DIR}/include
    ${CMAKE_CURRENT_BINARY_DIR}/nuked-sc55
  )
  find_path(SPEEX_RESAMPLER_INCLUDE_DIR speex/speex_resampler.h REQUIRED)
  target_include_directories(nuked_sc55_clap PRIVATE ${SPEEX_RESAMPLER_INCLUDE_DIR})
  target_link_libraries(nuked_sc55_clap PRIVATE PkgConfig::SPEEXDSP)

  # Third-party code: don't apply DOSBox's warning flags
  target_compile_options(nuked_sc55_clap PRIVATE -w)
  target_link_options(nuked_sc55_clap PRIVATE "-Wl,-z,defs" "-Wl,-z,max-page-size=16384")
else()
  message(WARNING "Nuked SC-55 plugin source not found; run 'git submodule update --init'")
endif()
