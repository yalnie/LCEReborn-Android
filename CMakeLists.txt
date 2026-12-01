cmake_minimum_required(VERSION 3.22)

if(NOT CMAKE_BUILD_TYPE AND NOT CMAKE_CONFIGURATION_TYPES)
  set(CMAKE_BUILD_TYPE Release CACHE STRING "Build type" FORCE)
endif()

project(LCEReborn LANGUAGES C CXX)

set(LCE_THIRD_PARTY "${CMAKE_SOURCE_DIR}/build/third_party" CACHE PATH
    "Third-party sources laid out by tools/build/deps.py and tools/build/layout.py")

if(NOT EXISTS "${LCE_THIRD_PARTY}/boost/boost")
  message(FATAL_ERROR "Third-party sources not found in ${LCE_THIRD_PARTY}. Run:\n"
                      "  python tools/build/deps.py build/deps\n"
                      "  python tools/build/layout.py build/deps build/third_party")
endif()

set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

set(LCE_SOURCE "${CMAKE_SOURCE_DIR}/source")

# Settings every unit of the PC build shares.
add_library(lce_common INTERFACE)

target_include_directories(lce_common INTERFACE
  "${LCE_SOURCE}"
  "${LCE_THIRD_PARTY}/curl/include"
  "${LCE_THIRD_PARTY}/stb"
  "${LCE_THIRD_PARTY}/zlib"
  "${LCE_THIRD_PARTY}/libpng-wiiu"
  "${LCE_THIRD_PARTY}/libpng"
  "${LCE_THIRD_PARTY}/rapidxml")
target_include_directories(lce_common SYSTEM INTERFACE "${LCE_THIRD_PARTY}/boost")

target_compile_definitions(lce_common INTERFACE
  LCE_PLATFORM_PC=1
  NDEBUG
  BOOST_ENABLE_ASSERT_HANDLER
  BOOST_NO_EXCEPTIONS
  $<$<CONFIG:Debug,RelWithDebInfo>:LCE_DEBUG_BUILD=1>)

if(NINTENDO_SWITCH)
  target_compile_definitions(lce_common INTERFACE LCE_PLATFORM_SWITCH=1)
endif()

if(MSVC)
  target_compile_definitions(lce_common INTERFACE
    _HAS_EXCEPTIONS=0
    _CRT_SECURE_NO_WARNINGS
    NOMINMAX
    WIN32_LEAN_AND_MEAN)
  # Debug information for the crash reports' stacks, without changing the optimised code.
  target_compile_options(lce_common INTERFACE /EHs-c- /GR /utf-8 /bigobj /Z7)
else()
  target_compile_options(lce_common INTERFACE -fno-exceptions -frtti -fsigned-char)
endif()

if(CMAKE_CXX_COMPILER_ID STREQUAL "Clang")
  target_compile_options(lce_common INTERFACE -Wno-c++11-narrowing)
elseif(CMAKE_CXX_COMPILER_ID STREQUAL "GNU")
  target_compile_options(lce_common INTERFACE -Wno-narrowing)
endif()

# SDL3, for the window, input and audio of the PC layer.
include(FetchContent)
set(SDL_SHARED OFF CACHE BOOL "" FORCE)
set(SDL_STATIC ON CACHE BOOL "" FORCE)
set(SDL_TEST_LIBRARY OFF CACHE BOOL "" FORCE)
set(SDL_EXAMPLES OFF CACHE BOOL "" FORCE)
if(NINTENDO_SWITCH)
  # The devkitPro fork has libnx backends for video, gamepad, audio and input.
  set(switch_portlibs_include "${DEVKITPRO}/portlibs/switch/include")
  find_package(OpenGL CONFIG REQUIRED PATHS "${DEVKITPRO}/portlibs/switch/lib/cmake/OpenGL" NO_DEFAULT_PATH)
  # SDL calls the desktop FindOpenGL module, which expects GLX on this target.
  # Keep Mesa's include path available to SDL's actual desktop GL header probe.
  set(OPENGL_INCLUDE_DIR "${OPENGL_INCLUDE_DIR}" CACHE PATH "devkitPro Mesa OpenGL headers" FORCE)
  unset(HAVE_OPENGL CACHE)
  set(SDL_OPENGL ON CACHE BOOL "" FORCE)
  set(SDL_OPENGLES ON CACHE BOOL "" FORCE)
  set(SDL_PTHREADS ON CACHE BOOL "" FORCE)
  set(SDL_PTHREADS_PRIVATE ON)
  set(SDL_VULKAN OFF CACHE BOOL "" FORCE)
  set(SDL_HIDAPI OFF CACHE BOOL "" FORCE)
  set(SDL_HAPTIC OFF CACHE BOOL "" FORCE)
  set(LCE_FETCH_TIMESTAMP_ARG)
  if(CMAKE_VERSION VERSION_GREATER_EQUAL 3.24)
    set(LCE_FETCH_TIMESTAMP_ARG DOWNLOAD_EXTRACT_TIMESTAMP TRUE)
  endif()
  FetchContent_Declare(SDL3
    URL https://codeload.github.com/devkitPro/SDL/tar.gz/c329016c0e338ab4397ad930f83330c9fe058348
    URL_HASH SHA256=6047e4787f105ab4a0c6293ee3090ce5d1ebad112fcbe2a3e5a8874b0cc6f709
    ${LCE_FETCH_TIMESTAMP_ARG})
else()
  set(LCE_FETCH_TIMESTAMP_ARG)
  if(CMAKE_VERSION VERSION_GREATER_EQUAL 3.24)
    set(LCE_FETCH_TIMESTAMP_ARG DOWNLOAD_EXTRACT_TIMESTAMP TRUE)
  endif()
  FetchContent_Declare(SDL3
    URL https://github.com/libsdl-org/SDL/releases/download/release-3.4.16/SDL3-3.4.16.tar.gz
    URL_HASH SHA256=7322236cd12090c3eb40b9728be4d49c76f66ad17d04369584d4ecad5cf77c68
    ${LCE_FETCH_TIMESTAMP_ARG})
endif()
FetchContent_MakeAvailable(SDL3)
if(NINTENDO_SWITCH)
  target_include_directories(SDL3-static SYSTEM PRIVATE "${switch_portlibs_include}")
  if(NOT HAVE_OPENGL OR NOT HAVE_OPENGL_EGL)
    message(FATAL_ERROR "The Nintendo Switch client requires SDL with desktop OpenGL and EGL from switch-mesa.")
  endif()
endif()

# Opus keeps game voice traffic small enough for relay sessions while keeping end-to-end latency low.
set(OPUS_BUILD_SHARED_LIBRARY OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_PROGRAMS OFF CACHE BOOL "" FORCE)
set(OPUS_DISABLE_INTRINSICS ON CACHE BOOL "" FORCE)
set(OPUS_INSTALL_PKG_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(opus_release_urls https://github.com/xiph/opus/releases/download/v1.5.2/opus-1.5.2.tar.gz)
if((CMAKE_SYSTEM_NAME STREQUAL "Linux" OR ANDROID) AND NOT NINTENDO_SWITCH)
  list(PREPEND opus_release_urls https://downloads.xiph.org/releases/opus/opus-1.5.2.tar.gz)
endif()
FetchContent_Declare(opus
  URL ${opus_release_urls}
  URL_HASH SHA256=65c1d2f78b9f2fb20082c38cbe47c951ad5839345876e46941612ee87f9a7ce1
  ${LCE_FETCH_TIMESTAMP_ARG})
FetchContent_MakeAvailable(opus)

# RNNoise v0.1 includes its default model in the source archive, so release builds
# do not download model weights at runtime or depend on an external audio service.
FetchContent_Declare(rnnoise
  GIT_REPOSITORY https://github.com/xiph/rnnoise.git
  GIT_TAG cdf196b1e9de2f8ff1003328ebf9a4316477429d)
FetchContent_MakeAvailable(rnnoise)
add_library(lce_rnnoise STATIC
  "${rnnoise_SOURCE_DIR}/src/denoise.c"
  "${rnnoise_SOURCE_DIR}/src/rnn.c"
  "${rnnoise_SOURCE_DIR}/src/rnn_data.c"
  "${rnnoise_SOURCE_DIR}/src/pitch.c"
  "${rnnoise_SOURCE_DIR}/src/kiss_fft.c"
  "${rnnoise_SOURCE_DIR}/src/celt_lpc.c")
target_include_directories(lce_rnnoise PUBLIC "${rnnoise_SOURCE_DIR}/include" PRIVATE "${rnnoise_SOURCE_DIR}/src")
# RNNoise v0.1 embeds a copy of Opus FFT with the same exported C names.
target_compile_definitions(lce_rnnoise PRIVATE
  opus_fft_impl=rnnoise_fft_impl
  opus_fft_c=rnnoise_fft_c
  opus_ifft_c=rnnoise_ifft_c)
if(MSVC)
  target_compile_definitions(lce_rnnoise PRIVATE _USE_MATH_DEFINES _CRT_SECURE_NO_WARNINGS)
endif()

# The game core, in the C++ dialect it was written in.
file(GLOB_RECURSE LCE_GAME_SOURCES CONFIGURE_DEPENDS "${LCE_SOURCE}/game/*.cpp")
# Units under game/ that the PC build does not compile: the Miles sound engine and the game's glue to it (PC audio
# is platform/pc/audio), the Wii U NEX and NQR online stack and the Mii picker.
set(LCE_WIIU_ONLY_GAME_SOURCES
  game/client/audio/EventSystem.cpp
  game/client/audio/FalloffGraph.cpp
  game/client/audio/PlatformSoundEngineImpl.cpp
  game/core/PODHandleArray.cpp
  game/util/LegacyUtilityFunctions.cpp
  game/core/NS_JobConnectEndPoint_CPP.cpp
  game/core/NS_Job_CPP.cpp
  game/core/NS_SystemChecker_CPP__SystemCheckFunctor.cpp
  game/core/SampleNotificationEventHandler.cpp
  game/network/INQRNetworkManagerListener.cpp
  game/ui/UIScene_AvatarSelectMenu.cpp)
foreach(unit ${LCE_WIIU_ONLY_GAME_SOURCES})
  list(REMOVE_ITEM LCE_GAME_SOURCES "${LCE_SOURCE}/${unit}")
endforeach()
# The vendor units the game core uses that are not Wii U middleware: its own data structures and stb_truetype.
set(LCE_VENDOR_SOURCES
  vendor/_ConnectionProgressParams.cpp
  vendor/_LoadingInputParams.cpp
  vendor/_MapDataMappings.cpp
  vendor/_MapDataMappings_old.cpp
  vendor/_NetworkGameInitData.cpp
  vendor/_Polygon.cpp
  vendor/_SaveListDetails.cpp
  vendor/_SkinAdjustments.cpp
  vendor/_TutorialPopupInfo.cpp
  vendor/_XPARTY_USER_INFO.cpp
  vendor/_XUSER_SIGNIN_INFO.cpp
  vendor/stb_truetype.cpp)
foreach(unit ${LCE_VENDOR_SOURCES})
  list(APPEND LCE_GAME_SOURCES "${LCE_SOURCE}/${unit}")
endforeach()
add_library(lce_game OBJECT ${LCE_GAME_SOURCES})
target_link_libraries(lce_game PRIVATE lce_common)
set_target_properties(lce_game PROPERTIES CXX_STANDARD 14)

# The PC platform layer.
file(GLOB_RECURSE LCE_PLATFORM_SOURCES CONFIGURE_DEPENDS "${LCE_SOURCE}/platform/pc/*.cpp")
list(FILTER LCE_PLATFORM_SOURCES EXCLUDE REGEX "/platform/pc/audio/")
# Each program's entry point: the game's Main.cpp and the dedicated server's ServerMain.cpp.
list(FILTER LCE_PLATFORM_SOURCES EXCLUDE REGEX "/platform/pc/(Server)?Main\\.cpp$")
if(NINTENDO_SWITCH)
  list(FILTER LCE_PLATFORM_SOURCES EXCLUDE REGEX "/platform/pc/(PcCrashReport|PcDiscord|PcServer|PcStopSignals)\\.cpp$")
  list(APPEND LCE_PLATFORM_SOURCES
    "${LCE_SOURCE}/platform/switch/SwitchRuntime.cpp"
    "${LCE_SOURCE}/platform/switch/SwitchDesktopServices.cpp"
    "${LCE_SOURCE}/platform/wiiu/WiiULiveSignIn.cpp"
    "${LCE_SOURCE}/platform/wiiu/WiiULiveSocial.cpp"
    "${LCE_SOURCE}/platform/wiiu/WiiULiveGames.cpp"
    "${LCE_SOURCE}/platform/wiiu/WiiULiveCosmetics.cpp"
    "${LCE_SOURCE}/platform/wiiu/WiiULiveRelay.cpp"
    "${LCE_SOURCE}/platform/wiiu/WiiURelayTls.cpp")
endif()
# The LAN and internet play shared with the Wii U build.
file(GLOB LCE_NET_SOURCES CONFIGURE_DEPENDS "${LCE_SOURCE}/net/*.cpp")
list(APPEND LCE_PLATFORM_SOURCES ${LCE_NET_SOURCES})
# Units under platform/wiiu shared with PC: 4J's memory helpers and System (whose clock is switched per platform).
list(APPEND LCE_PLATFORM_SOURCES
  "${LCE_SOURCE}/platform/wiiu/Memory.cpp"
  "${LCE_SOURCE}/platform/wiiu/System.cpp")
add_library(lce_platform OBJECT ${LCE_PLATFORM_SOURCES})
target_link_libraries(lce_platform PRIVATE lce_common lce_zlib SDL3::SDL3-static)
if(NINTENDO_SWITCH)
  find_package(Python3 REQUIRED COMPONENTS Interpreter)
  set(live_certs "${CMAKE_BINARY_DIR}/live-certs")
  execute_process(
    COMMAND "${Python3_EXECUTABLE}" "${CMAKE_SOURCE_DIR}/tools/gamedata/live_roots.py" "${live_certs}"
    COMMAND_ERROR_IS_FATAL ANY)
  set(bearssl "${CMAKE_SOURCE_DIR}/build/third_party/bearssl")
  file(GLOB_RECURSE bearssl_sources CONFIGURE_DEPENDS "${bearssl}/src/*.c")
  if(NOT bearssl_sources)
    message(FATAL_ERROR "Run tools/build/layout.py to stage BearSSL before building the Switch client.")
  endif()
  add_library(lce_switch_bearssl STATIC ${bearssl_sources})
  target_include_directories(lce_switch_bearssl PUBLIC "${bearssl}/inc" PRIVATE "${bearssl}/src")
  target_compile_definitions(lce_switch_bearssl PRIVATE BR_USE_URANDOM=0 BR_USE_GETENTROPY=0)
  find_library(switch_curl NAMES curl PATHS "${DEVKITPRO}/portlibs/switch/lib" NO_DEFAULT_PATH REQUIRED)
  find_library(switch_curl_zlib NAMES z PATHS "${DEVKITPRO}/portlibs/switch/lib" NO_DEFAULT_PATH REQUIRED)
  target_include_directories(lce_platform PRIVATE "${live_certs}")
  set_property(SOURCE "${LCE_SOURCE}/platform/wiiu/WiiULiveSignIn.cpp" APPEND
    PROPERTY INCLUDE_DIRECTORIES "${switch_portlibs_include}")
  target_link_libraries(lce_platform PRIVATE lce_switch_bearssl)
endif()
set_target_properties(lce_platform PROPERTIES CXX_STANDARD 17)
add_custom_target(lce_build_info
  COMMAND "${CMAKE_COMMAND}" -DSOURCE_DIR="${CMAKE_SOURCE_DIR}" -DOUTPUT="${CMAKE_BINARY_DIR}/generated/BuildInfo.hpp"
          -P "${CMAKE_SOURCE_DIR}/launcher/BuildInfo.cmake"
  BYPRODUCTS "${CMAKE_BINARY_DIR}/generated/BuildInfo.hpp")
add_dependencies(lce_platform lce_build_info)
set(LCE_DISCORD_APP_ID "" CACHE STRING "Discord application used for Rich Presence when --discord-app is not given")
target_compile_definitions(lce_platform PRIVATE LCE_DISCORD_APP_ID="${LCE_DISCORD_APP_ID}")
target_include_directories(lce_platform PRIVATE "${CMAKE_BINARY_DIR}/generated")
if(MSVC)
  # Boost 1.53 still uses std::auto_ptr and std::unary_function, which C++17 removes.
  target_compile_definitions(lce_platform PRIVATE _HAS_AUTO_PTR_ETC=1)
elseif(ANDROID)
  target_compile_definitions(lce_platform PRIVATE
    _LIBCPP_ENABLE_CXX17_REMOVED_UNARY_BINARY_FUNCTION=1
    _LIBCPP_ENABLE_CXX17_REMOVED_AUTO_PTR=1)
endif()

# Audio: the game's sound bank and Bink Audio, played through SDL.
file(GLOB_RECURSE LCE_PC_AUDIO_SOURCES CONFIGURE_DEPENDS "${LCE_SOURCE}/platform/pc/audio/*.cpp")
add_library(lce_audio OBJECT ${LCE_PC_AUDIO_SOURCES})
target_link_libraries(lce_audio PRIVATE lce_common SDL3::SDL3-static opus lce_rnnoise)
set_target_properties(lce_audio PROPERTIES CXX_STANDARD 17)

# zlib and libpng, the releases the game was built against (libpng with the game's own png.h and pngwrite.c).
set(LCE_ZLIB_SOURCES adler32.c compress.c crc32.c deflate.c infback.c inffast.c inflate.c inftrees.c trees.c
                     uncompr.c zutil.c)
list(TRANSFORM LCE_ZLIB_SOURCES PREPEND "${LCE_THIRD_PARTY}/zlib/")
add_library(lce_zlib STATIC ${LCE_ZLIB_SOURCES})
target_include_directories(lce_zlib PUBLIC "${LCE_THIRD_PARTY}/zlib")

set(LCE_PNG_SOURCES png.c pngerror.c pngget.c pngmem.c pngpread.c pngread.c pngrio.c pngrtran.c pngrutil.c pngset.c
                    pngtrans.c pngwio.c pngwtran.c pngwutil.c)
list(TRANSFORM LCE_PNG_SOURCES PREPEND "${LCE_THIRD_PARTY}/libpng/")
add_library(lce_png STATIC ${LCE_PNG_SOURCES} "${LCE_THIRD_PARTY}/libpng-wiiu/pngwrite.c")
target_include_directories(lce_png PUBLIC "${LCE_THIRD_PARTY}/libpng-wiiu" "${LCE_THIRD_PARTY}/libpng")
target_link_libraries(lce_png PUBLIC lce_zlib)

if(MSVC)
  target_compile_definitions(lce_zlib PRIVATE _CRT_SECURE_NO_WARNINGS)
  target_compile_definitions(lce_png PRIVATE _CRT_SECURE_NO_WARNINGS)
endif()

function(lce_add_program target main)
  if(ANDROID)
    add_library(${target} SHARED "${LCE_SOURCE}/platform/pc/${main}" $<TARGET_OBJECTS:lce_game>
                $<TARGET_OBJECTS:lce_platform> $<TARGET_OBJECTS:lce_audio>)
    set_target_properties(${target} PROPERTIES OUTPUT_NAME "main")
  else()
    add_executable(${target} "${LCE_SOURCE}/platform/pc/${main}" $<TARGET_OBJECTS:lce_game>
                   $<TARGET_OBJECTS:lce_platform> $<TARGET_OBJECTS:lce_audio>)
  endif()
  target_link_libraries(${target} PRIVATE lce_common lce_png lce_zlib SDL3::SDL3-static opus lce_rnnoise)
  if(NINTENDO_SWITCH)
    target_link_libraries(${target} PRIVATE lce_switch_bearssl "${switch_curl}" "${switch_curl_zlib}")
  endif()
  set_target_properties(${target} PROPERTIES CXX_STANDARD 17)
  target_compile_definitions(${target} PRIVATE LCE_DISCORD_APP_ID="${LCE_DISCORD_APP_ID}")
  if(WIN32)
    target_link_libraries(${target} PRIVATE shell32 ws2_32 dbghelp)
    # The executable's icon (tools/pcart/make_icon.py).
    target_sources(${target} PRIVATE "${CMAKE_BINARY_DIR}/LCEReborn.rc")
  elseif(ANDROID)
    target_link_libraries(${target} PRIVATE log android ${CMAKE_DL_LIBS})
    target_compile_definitions(${target} PRIVATE
      _LIBCPP_ENABLE_CXX17_REMOVED_UNARY_BINARY_FUNCTION=1
      _LIBCPP_ENABLE_CXX17_REMOVED_AUTO_PTR=1)
  elseif(NOT NINTENDO_SWITCH)
    find_package(Threads REQUIRED)
    target_link_libraries(${target} PRIVATE Threads::Threads ${CMAKE_DL_LIBS})
    # Function names in crash report stacks.
    set_target_properties(${target} PROPERTIES ENABLE_EXPORTS ON)
  endif()
  if(MSVC)
    target_compile_definitions(${target} PRIVATE _HAS_AUTO_PTR_ETC=1)
    target_link_options(${target} PRIVATE /errorlimit:0 /DEBUG /OPT:REF /OPT:ICF)
  endif()
endfunction()

if(WIN32)
  set(LCE_ICON "${CMAKE_SOURCE_DIR}/resources/pc/icon.ico")
  file(WRITE "${CMAKE_BINARY_DIR}/LCEReborn.rc" "1 ICON \"${LCE_ICON}\"\n")
  set_source_files_properties("${CMAKE_BINARY_DIR}/LCEReborn.rc" PROPERTIES OBJECT_DEPENDS "${LCE_ICON}")
endif()

lce_add_program(LCEReborn Main.cpp)
if(NINTENDO_SWITCH)
  set(LCE_SWITCH_ASSETS_DIR "" CACHE PATH "Prepared base game and Update 688 assets for the full Switch NRO")
  include(tools/build/switch-romfs.cmake)

  nx_generate_nacp(OUTPUT LCEReborn.nacp NAME "LCEReborn" AUTHOR "LCEReborn" VERSION "1.2.8")
  lce_switch_romfs(switch_client_romfs)
  nx_create_nro(LCEReborn_nro TARGET LCEReborn OUTPUT LCEReborn.nro NACP LCEReborn.nacp ROMFS switch_client_romfs)

  if(LCE_SWITCH_ASSETS_DIR)
    lce_switch_romfs(switch_full_romfs "${LCE_SWITCH_ASSETS_DIR}")
    nx_create_nro(LCEReborn_full_nro TARGET LCEReborn OUTPUT LCEReborn-Full.nro
                  NACP LCEReborn.nacp ROMFS switch_full_romfs)
  endif()
  return()
endif()

if(NOT ANDROID)
  lce_add_program(LCERebornServer ServerMain.cpp)
  # The PC interface art (tools/pcart) is read from resources/ in the working folder unless --resource-dir is given.
  add_custom_command(TARGET LCEReborn POST_BUILD
    COMMAND ${CMAKE_COMMAND} -E copy_directory "${CMAKE_SOURCE_DIR}/resources/pc"
            "$<TARGET_FILE_DIR:LCEReborn>/resources")
  if(EXISTS "${CMAKE_SOURCE_DIR}/packs")
    add_custom_command(TARGET LCEReborn POST_BUILD
      COMMAND ${CMAKE_COMMAND} -E copy_directory "${CMAKE_SOURCE_DIR}/packs"
              "$<TARGET_FILE_DIR:LCEReborn>/packs")
  endif()
endif()

if(ANDROID)
  option(LCE_BUILD_LAUNCHER "Build the Qt launcher (needs Qt for Android)" OFF)
else()
  option(LCE_BUILD_LAUNCHER "Build the Qt launcher (needs python tools/build/qt.py first)" ON)
endif()
if(LCE_BUILD_LAUNCHER)
  add_subdirectory(launcher)
endif()
