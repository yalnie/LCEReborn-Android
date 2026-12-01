# The PC launcher: profiles, the game's live log, news and setting up the game files from the player's own dumps.
# It is built with the Qt that tools/build/qt.py installs into build/qt.

file(READ "${CMAKE_SOURCE_DIR}/tools/build/qt.json" LCE_QT_PINS)
string(JSON LCE_QT_VERSION GET "${LCE_QT_PINS}" version)
if(ANDROID)
  set(LCE_QT_ANDROID_PREFIX "" CACHE PATH "Path to Qt 6 for Android (e.g. build/qt/6.12.0/android_arm64_v8a)")
  if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(LCE_QT_ANDROID_FOLDER "android_arm64_v8a")
  elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
    set(LCE_QT_ANDROID_FOLDER "android_armv7")
  elseif(ANDROID_ABI STREQUAL "x86_64")
    set(LCE_QT_ANDROID_FOLDER "android_x86_64")
  else()
    set(LCE_QT_ANDROID_FOLDER "android_${ANDROID_ABI}")
  endif()
  set(_lce_qt_android_default "${CMAKE_SOURCE_DIR}/build/qt/${LCE_QT_VERSION}/${LCE_QT_ANDROID_FOLDER}")
  if(LCE_QT_ANDROID_PREFIX)
    list(PREPEND CMAKE_PREFIX_PATH "${LCE_QT_ANDROID_PREFIX}")
    list(PREPEND CMAKE_FIND_ROOT_PATH "${LCE_QT_ANDROID_PREFIX}")
  endif()
  list(APPEND CMAKE_PREFIX_PATH "${_lce_qt_android_default}")
  list(APPEND CMAKE_FIND_ROOT_PATH "${_lce_qt_android_default}")
  if(QT_HOST_PATH)
    list(APPEND CMAKE_FIND_ROOT_PATH "${QT_HOST_PATH}")
  endif()
  find_package(Qt6 REQUIRED COMPONENTS Widgets Network)
else()
  if(WIN32)
    set(LCE_QT_HOST windows)
  elseif(APPLE)
    set(LCE_QT_HOST darwin)
  elseif(CMAKE_SYSTEM_PROCESSOR MATCHES "^(aarch64|arm64|ARM64)$")
    set(LCE_QT_HOST linux_arm64)
  else()
    set(LCE_QT_HOST linux)
  endif()
  string(JSON LCE_QT_FOLDER GET "${LCE_QT_PINS}" hosts ${LCE_QT_HOST} folder)
  list(APPEND CMAKE_PREFIX_PATH "${CMAKE_SOURCE_DIR}/build/qt/${LCE_QT_VERSION}/${LCE_QT_FOLDER}")
  find_package(Qt6 ${LCE_QT_VERSION} QUIET COMPONENTS Widgets Network)
endif()
if(NOT Qt6_FOUND)
  message(FATAL_ERROR "Qt ${LCE_QT_VERSION} was not found for the launcher. Run:\n"
                      "  python tools/build/qt.py\n"
                      "or configure with -DLCE_BUILD_LAUNCHER=OFF to build only the game.")
endif()

qt_standard_project_setup()

qt_add_executable(LCERebornLauncher WIN32 MACOSX_BUNDLE
  BlockIcons.cpp
  BuildVersion.cpp
  GameArt.cpp
  GameDownload.cpp
  GameFiles.cpp
  GameLog.cpp
  GameRunner.cpp
  LauncherPaths.cpp
  LiveAccounts.cpp
  LiveCosmeticPack.cpp
  MainWindow.cpp
  NewsTab.cpp
  ProfileDialog.cpp
  ProfilePopup.cpp
  Profiles.cpp
  ProfilesTab.cpp
  SetupPage.cpp
  Skins.cpp
  Theme.cpp
  UpdateCheck.cpp
  Widgets.cpp
  main.cpp)

set_source_files_properties("${CMAKE_SOURCE_DIR}/resources/launcher/icon.png" PROPERTIES QT_RESOURCE_ALIAS icon.png)
set_source_files_properties("${CMAKE_SOURCE_DIR}/resources/pc/icon.png" PROPERTIES QT_RESOURCE_ALIAS mark.png)
foreach(mode battle tumble glide)
  set_source_files_properties("${CMAKE_SOURCE_DIR}/resources/pc/minigames/${mode}.png" PROPERTIES QT_RESOURCE_ALIAS "${mode}.png")
endforeach()
qt_add_resources(LCERebornLauncher launcher_resources
  PREFIX /launcher
  FILES "${CMAKE_SOURCE_DIR}/resources/launcher/icon.png" "${CMAKE_SOURCE_DIR}/resources/pc/icon.png"
        "${CMAKE_SOURCE_DIR}/resources/pc/minigames/battle.png"
        "${CMAKE_SOURCE_DIR}/resources/pc/minigames/tumble.png"
        "${CMAKE_SOURCE_DIR}/resources/pc/minigames/glide.png")

add_custom_target(lce_launcher_build_info
  COMMAND "${CMAKE_COMMAND}" -DSOURCE_DIR="${CMAKE_SOURCE_DIR}" -DOUTPUT="${CMAKE_CURRENT_BINARY_DIR}/BuildInfo.hpp"
          -P "${CMAKE_CURRENT_SOURCE_DIR}/BuildInfo.cmake"
  BYPRODUCTS "${CMAKE_CURRENT_BINARY_DIR}/BuildInfo.hpp")
add_dependencies(LCERebornLauncher lce_launcher_build_info)
target_include_directories(LCERebornLauncher PRIVATE "${CMAKE_CURRENT_BINARY_DIR}" "${CMAKE_SOURCE_DIR}/source")
target_link_libraries(LCERebornLauncher PRIVATE Qt6::Widgets Qt6::Network)
option(LCE_BUILD_LIVE_JOIN_TESTS "Build standalone Live join URL and local IPC checks" OFF)
if(LCE_BUILD_LIVE_JOIN_TESTS)
  add_executable(LCERebornLiveJoinUrlTest "${CMAKE_SOURCE_DIR}/tools/tests/live_join_test.cpp")
  target_link_libraries(LCERebornLiveJoinUrlTest PRIVATE Qt6::Core)
  add_executable(LCERebornLiveJoinIpcTest "${CMAKE_SOURCE_DIR}/tools/tests/live_join_ipc_test.cpp")
  target_link_libraries(LCERebornLiveJoinIpcTest PRIVATE Qt6::Core Qt6::Network)
  set_target_properties(LCERebornLiveJoinUrlTest LCERebornLiveJoinIpcTest PROPERTIES
    CXX_STANDARD 17 RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}")
endif()
option(LCE_BUILD_GAME_DOWNLOAD_TESTS "Build the isolated game download/import integration check" OFF)
option(LCE_BUILD_LIVE_UI_TESTS "Build isolated Live profile card rendering checks" OFF)
option(LCE_BUILD_PROFILE_TESTS "Build launcher profile/account regression checks" OFF)
if(LCE_BUILD_PROFILE_TESTS)
  add_executable(LCERebornProfileAccountsTest "${CMAKE_SOURCE_DIR}/tools/tests/profile_accounts_test.cpp"
    Profiles.cpp LiveAccounts.cpp ProfileDialog.cpp Widgets.cpp Theme.cpp GameArt.cpp LauncherPaths.cpp)
  target_link_libraries(LCERebornProfileAccountsTest PRIVATE Qt6::Widgets Qt6::Network)
  if(WIN32)
    target_link_libraries(LCERebornProfileAccountsTest PRIVATE crypt32)
  endif()
  set_target_properties(LCERebornProfileAccountsTest PROPERTIES
    CXX_STANDARD 17 RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}")
endif()
if(LCE_BUILD_LIVE_UI_TESTS)
  add_executable(LCERebornProfileAvatarTest "${CMAKE_SOURCE_DIR}/tools/tests/profile_avatar_test.cpp"
    Skins.cpp Profiles.cpp LiveAccounts.cpp LiveCosmeticPack.cpp LauncherPaths.cpp)
  target_link_libraries(LCERebornProfileAvatarTest PRIVATE Qt6::Widgets Qt6::Network)
  if(WIN32)
    target_link_libraries(LCERebornProfileAvatarTest PRIVATE crypt32)
  endif()
  set_target_properties(LCERebornProfileAvatarTest PROPERTIES
    CXX_STANDARD 17 RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}")
  add_executable(LCERebornProfileCardTest "${CMAKE_SOURCE_DIR}/tools/tests/profile_card_test.cpp"
    Widgets.cpp Theme.cpp GameArt.cpp LauncherPaths.cpp)
  target_link_libraries(LCERebornProfileCardTest PRIVATE Qt6::Widgets)
  set_target_properties(LCERebornProfileCardTest PROPERTIES
    CXX_STANDARD 17 RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}")
endif()
if(LCE_BUILD_GAME_DOWNLOAD_TESTS)
  add_executable(LCERebornGameFilesTest "${CMAKE_SOURCE_DIR}/tools/tests/game_files_test.cpp"
    GameDownload.cpp GameFiles.cpp)
  target_link_libraries(LCERebornGameFilesTest PRIVATE Qt6::Widgets Qt6::Network)
  set_target_properties(LCERebornGameFilesTest PROPERTIES
    CXX_STANDARD 17 RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}")
  add_executable(LCERebornSetupPageTest "${CMAKE_SOURCE_DIR}/tools/tests/setup_page_test.cpp"
    SetupPage.cpp GameDownload.cpp GameFiles.cpp Widgets.cpp Theme.cpp GameArt.cpp)
  target_link_libraries(LCERebornSetupPageTest PRIVATE Qt6::Widgets Qt6::Network)
  set_target_properties(LCERebornSetupPageTest PROPERTIES
    CXX_STANDARD 17 RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}")
  qt_add_resources(LCERebornSetupPageTest launcher_setup_test_resources PREFIX /launcher
    FILES "${CMAKE_SOURCE_DIR}/resources/launcher/icon.png" "${CMAKE_SOURCE_DIR}/resources/pc/icon.png")
endif()
set_target_properties(LCERebornLauncher PROPERTIES
  CXX_STANDARD 17
  RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}")

if(NOT ANDROID)
  add_custom_command(TARGET LCERebornLauncher POST_BUILD
    COMMAND "${CMAKE_COMMAND}" -E copy_directory "${CMAKE_SOURCE_DIR}/live" "$<TARGET_FILE_DIR:LCERebornLauncher>/live"
    COMMAND "${CMAKE_COMMAND}" -E copy_directory "${CMAKE_SOURCE_DIR}/resources/pc" "$<TARGET_FILE_DIR:LCERebornLauncher>/resources")
endif()

if(WIN32)
  add_executable(LCERebornUpdateHelper WIN32 UpdateHelper.cpp)
  target_compile_definitions(LCERebornUpdateHelper PRIVATE UNICODE _UNICODE)
  target_link_libraries(LCERebornUpdateHelper PRIVATE shell32)
  set_target_properties(LCERebornUpdateHelper PROPERTIES CXX_STANDARD 17
    RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}")
  target_link_libraries(LCERebornLauncher PRIVATE winmm shell32)
  set(LCE_LAUNCHER_ICON "${CMAKE_SOURCE_DIR}/resources/launcher/icon.ico")
  file(WRITE "${CMAKE_CURRENT_BINARY_DIR}/LCERebornLauncher.rc" "1 ICON \"${LCE_LAUNCHER_ICON}\"\n")
  target_sources(LCERebornLauncher PRIVATE "${CMAKE_CURRENT_BINARY_DIR}/LCERebornLauncher.rc")
  set_source_files_properties("${CMAKE_CURRENT_BINARY_DIR}/LCERebornLauncher.rc" PROPERTIES
    OBJECT_DEPENDS "${LCE_LAUNCHER_ICON}")

  get_target_property(LCE_QMAKE Qt6::qmake IMPORTED_LOCATION)
  get_filename_component(LCE_QT_BIN "${LCE_QMAKE}" DIRECTORY)
  add_custom_command(TARGET LCERebornLauncher POST_BUILD
    COMMAND "${LCE_QT_BIN}/windeployqt.exe" --no-translations --no-compiler-runtime --no-system-d3d-compiler
            --no-system-dxc-compiler --no-opengl-sw --no-quick-import --verbose 0 "$<TARGET_FILE:LCERebornLauncher>")
elseif(NOT APPLE AND NOT ANDROID)
  # The Linux package keeps Qt's libraries in lib/ beside the launcher (tools/package_pc.py).
  set_target_properties(LCERebornLauncher PROPERTIES BUILD_RPATH "\$ORIGIN/lib")
endif()
