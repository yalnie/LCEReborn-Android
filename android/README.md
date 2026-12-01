# LCEReborn Android Port (with Qt Launcher)

This directory contains an Android Gradle project that builds **LCEReborn** (`libmain.so`) and the **Qt 6 Launcher** (`libLCERebornLauncher_arm64-v8a.so`) into a single Android APK using the Android NDK, CMake, Qt 6 for Android, and SDL3.

## Architecture

- **`QtLauncherActivity`** (`org.qtproject.qt.android.bindings.QtActivity`): Runs the full Qt 6 Widgets launcher (`LCERebornLauncher`) on Android with profile management, game file setup/download, news, skins, and LCE Live accounts.
- **`LCERebornActivity`** (`org.libsdl.app.SDLActivity`, running in `android:process=":game"`): Launched by `QtLauncherActivity` via Android `Intent` with all CLI arguments, environment variables, and Live session token. Running in a dedicated `:game` process keeps SDL3 and Qt 6 lifecycles and EGL contexts cleanly isolated.
- **`LauncherActivity`**: Built-in Java fallback launcher automatically used if Qt 6 for Android is not present locally.

## Prerequisites

1. **Android SDK** (Platform 34, Build-Tools 34.0.0, NDK `26.3.11579264` or `27.2.12479018`, CMake `3.22.1+`, JDK 17).
2. **Third-party C++ dependencies** fetched from the repository root:
   ```bash
   python3 tools/build/deps.py build/deps
   python3 tools/build/layout.py build/deps build/third_party
   ```
3. **Qt 6 for Android** (optional for fallback build, required for Qt Launcher):
   ```bash
   python3 tools/build/qt.py
   ./build/qt/venv/bin/python -m aqt install-qt linux android 6.12.0 android_arm64_v8a --outputdir build/qt --archives qtbase
   ```

## Building

### With Qt Launcher
```bash
cd android
./gradlew assembleDebug \
  -PqtAndroidDir="$PWD/../build/qt/6.12.0/android_arm64_v8a" \
  -PqtHostDir="$PWD/../build/qt/6.12.0/gcc_64"
```
Optionally pass `-PandroidOpenSslDir=/path/to/android_openssl` to bundle OpenSSL 3 for Qt Network HTTPS support.

### Without Qt (Fallback Java Launcher)
```bash
cd android
./gradlew assembleDebug
```
