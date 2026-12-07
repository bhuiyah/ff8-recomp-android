# Chocobo World (GitHub #28): FF8 2013's Chocobo_EN.exe run by the x86 interpreter on
# pcrecomp's win32hle. Nothing of the game is in here: the player's exe is read at run time.
#   chocobo_core     STATIC  the host (src/chocobo/chocobo_host.c) + win32hle + the interpreter
#   chocobo_headless         bring-up runner (text screens, scripted buttons)
#   chocobo                  SHARED  the app's library (chocobo_jni.c), when built for the APK
cmake_minimum_required(VERSION 3.22)
project(chocobo C)

get_filename_component(FF7_ROOT "${CMAKE_CURRENT_LIST_DIR}/../.." ABSOLUTE)
set(RT "${FF7_ROOT}/external/pcrecomp/runtime")

add_library(chocobo_core STATIC
  "${CMAKE_CURRENT_LIST_DIR}/chocobo_host.c"
  "${FF7_ROOT}/src/interp/x86_interp.c"
  "${RT}/win32hle/host_lite.c"
  "${RT}/win32hle/host.c"
  "${RT}/win32hle/pe_loader.c"
  "${RT}/win32hle/guest_alloc.c"
  "${RT}/win32hle/kernel32.c"
  "${RT}/win32hle/kernel32_ext.c"
  "${RT}/win32hle/kernel32_crt.c"
  "${RT}/win32hle/gdi32.c"
  "${RT}/win32hle/user32.c")
# src/chocobo first: its game_image.h (Chocobo_EN.exe's ranges) is the one the interpreter sees
target_include_directories(chocobo_core PUBLIC "${CMAKE_CURRENT_LIST_DIR}"
  "${RT}/recomp32" "${RT}/win32hle" "${FF7_ROOT}/src/interp" "${FF7_ROOT}/src/host")
target_compile_definitions(chocobo_core PUBLIC RECOMP_FLAT_MEMORY RECOMP_STRICT_ICALL)
target_compile_options(chocobo_core PRIVATE -O2 -g -fno-strict-aliasing -ffp-contract=off
  -Wall -Wno-unused-function -Wno-unused-but-set-variable)
set_target_properties(chocobo_core PROPERTIES POSITION_INDEPENDENT_CODE ON)
target_link_libraries(chocobo_core PUBLIC m)

add_executable(chocobo_headless "${CMAKE_CURRENT_LIST_DIR}/chocobo_headless.c")
target_link_libraries(chocobo_headless chocobo_core)

if(EXISTS "${CMAKE_CURRENT_LIST_DIR}/chocobo_jni.c")
  add_library(chocobo SHARED "${CMAKE_CURRENT_LIST_DIR}/chocobo_jni.c")
  target_link_libraries(chocobo chocobo_core log aaudio)
endif()
