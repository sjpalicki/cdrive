# Building for Android

The Android build produces the CDrive APK for 64-bit ARM devices
(`arm64-v8a`) running Android 10 or later. It uses Gradle for the app and
CMake with vcpkg for the emulator itself, which is built as a shared library
(`libmain.so`) and started by SDL's `SDLActivity`.

## Requirements

- JDK 17 or later
- Android SDK with platform 35, build tools 35.0.0 and CMake 3.31.6
- Android NDK 28.2.13676358
- A vcpkg checkout

Install the SDK packages with `sdkmanager`:

``` shell
sdkmanager "platforms;android-35" "build-tools;35.0.0" \
           "ndk;28.2.13676358" "cmake;3.31.6"
```

## Building

The Nuked SC-55 plugin is a Git submodule; fetch it first:

``` shell
git submodule update --init
```

Point the build at the NDK and vcpkg, then run Gradle from the `android`
directory:

``` shell
export ANDROID_HOME=$HOME/Android/Sdk
export ANDROID_NDK_HOME=$ANDROID_HOME/ndk/28.2.13676358
export VCPKG_ROOT=$HOME/vcpkg

cd android
./gradlew assembleDebug
```

The first build compiles all the dependencies with vcpkg and takes a while.
The APK is written to `android/app/build/outputs/apk/debug/`.

Install it on a device with USB debugging enabled:

``` shell
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb logcat -s CDrive SDL
```

## Testing

The tests come in four parts, which CI runs on every push, pull request and
release tag (see `.github/workflows/android.yml`):

- Shader validation checks that every bundled GLSL shader in
  `resources/shaders/` compiles as both a vertex and fragment shader under
  GLSL ES 3.20 (needs `glslang-tools`).

  ``` shell
  android/scripts/check-shaders.sh
  ```

- Unit tests (`android/app/src/test`) run on the JVM and need no device,
  NDK or vcpkg checkout. They cover controller bindings and per-application
  profiles, Storage Access Framework path handling, ConfigSync, `.ico`
  decoding, cross-process settings persistence (`theme.cfg`, `keyboard.cfg`),
  DOSBox's command line, library entries, and Java-to-C++ protocol parity
  against `controller.cpp`, `android.cpp`, and `saf_fs.cpp`.

  ``` shell
  ./gradlew testReleaseUnitTest
  ```

- The APK smoke test checks a built APK without a device: its v2+ signature,
  declared permissions (no broad storage permissions), bundled licenses,
  native libraries and resources, 16 KB ELF page alignment, Java-to-native
  and native-to-Java JNI entries, and that the native libraries only need
  libraries Android provides.

  ``` shell
  ./gradlew assembleRelease
  scripts/check-apk.sh app/build/outputs/apk/release/app-release.apk
  ```

- Instrumented tests (`android/app/src/androidTest`) run on a device or an
  emulator. They exercise the launcher library/editor flows, settings
  (touch mode, keyboard opacity, theme, About), controller bindings/d-pad/reset
  and per-application profile subtitles, native library loading, and an
  end-to-end `:dosbox` launch (`DosboxLaunchTest` verifying primary config
  creation, `Nuked-SC55.clap` linking, and shutdown cleanup). They run
  against the release build, so the native code is built only once.

  ``` shell
  ./gradlew assembleRelease assembleReleaseAndroidTest
  scripts/run-instrumented-tests.sh \
      app/build/outputs/apk/release/app-release.apk \
      app/build/outputs/apk/androidTest/release/app-release-androidTest.apk
  ```

  The app is arm64-only; in CI, the tests run in parallel on Android 11
  (API 30) and Android 15 (API 35) x86_64 emulators through ARM translation
  (`DosboxLaunchTest` runs full `-c exit` on API 35 and real ARM64 devices,
  and `--version` on Android 11's older x86_64 ARM translator).

## How the app works

- On first start, the app asks for a CDrive folder and creates three folders
  in it: `Config`, which holds the same files as DOSBox's config folder on
  Windows (`dosbox-staging.conf`, the mapper file, `mt32-roms`,
  `soundcanvas-roms`, `soundfonts`, `plugins`, `shaders`, `webserver`),
  `Applications`, the default place for DOS games and programs, and
  `Captures`, for screenshots and audio/video recordings. DOSBox writes its
  config files on the first run.
- Folders are picked with the Storage Access Framework, so the app needs no
  storage permission. DOSBox sees a picked folder as a virtual path
  (`/saf/0`); `src/platform/android/saf_fs.cpp` wraps the C library's file
  functions at link time and sends calls on these paths to `SafBridge.java`.
- Auto Backup rules (`res/xml/data_extraction_rules.xml` and `backup_rules.xml`)
  exclude device-specific SAF URI preferences and regenerated private
  directories while keeping portable settings.
- DOSBox reads its config from the app's private storage. The launcher copies
  changes between it and the `Config` folder before DOSBox starts and when the
  launcher is shown again.
- The main screen lists your applications. Each has a name, a folder (mounted
  as drive C:), an optional icon (the first `.ico` file in the folder by
  default, or a 3.5" floppy badge), an optional per-application controller
  profile, and config files loaded in the order you arrange them. Handheld
  controllers can navigate the list directly (`Y` adds a new application, `X`
  edits the focused entry, and `Start` opens Settings).
- The launcher, settings, and controller screens support Android 15
  edge-to-edge insets, Material You Dynamic Colors (with a DOS cobalt and
  amber fallback palette), and Follow system / Light / Dark themes stored in
  `theme.cfg` so both the launcher and `:dosbox` processes stay in sync.
- The bundled resources are copied to the app's private storage when the app is
  first started or updated.
- The back button, or Select and Start pressed together on a controller, opens
  a menu with the on-screen keyboard, live Pause/Resume, Take screenshot,
  Touchscreen mode, Keyboard opacity, Controller settings (when a controller
  is connected), the key mapper, back to the library, and quit the app. DOSBox
  runs in its own process (`:dosbox`), so going back to the library ends only
  the emulator.
- The Controller screen (in the launcher's settings and the in-game menu)
  binds each controller button to a key or a mouse button (with a "Press a
  button" detector for handheld controllers), and the d-pad and sticks to
  mouse movement, the arrow keys or W A S D. By default A is Enter, B is Esc,
  X is Tab, Y is Space, the left stick moves the mouse, the d-pad is the arrow
  keys, RB is the left mouse button and LB the right one. A slider sets how
  fast a stick moves the mouse (1 to 100%, 25% by default; every 20 steps
  double the speed), and small stick movements give fine control. The d-pad
  can also act as four separate buttons with a binding each, and each trigger
  can repeat its key or mouse button while held, from 2 to 15 times a second
  depending on how far it is pressed. Global bindings are saved to
  `controller.cfg` (and per-application overrides to `active_controller.cfg`
  for the session), and DOSBox's joystick emulation switches live when
  toggling Bindings vs. DOS Joystick mode. Bindings can be saved to and loaded
  from a file, by default in `Config/`. The first controller connected (on a
  handheld, the built-in one) is player 1 and the second is player 2, with its
  own bindings (`p2.` lines in the file; player 2 starts with player 1's
  bindings). In joystick mode the second controller is DOS joystick 2.
- The on-screen keyboard is the app's own (`PcKeyboardView.java`), laid out
  like the Windows "Traditional" on-screen keyboard, with a numeric keypad
  toggle. It sends key presses straight to the emulated keyboard (by the key
  names of the controller bindings), so keys can be held. Tapping Shift,
  Ctrl, Alt or Win keeps it down until the next key; holding it works as
  usual. Its opacity is stored in `keyboard.cfg` and can be adjusted in
  Settings or the in-game menu; its position and keypad toggle are remembered.
- The touchscreen works like a laptop touchpad: drag one finger to move the
  mouse, tap to left-click, hold one finger and tap a second one to
  right-click, tap and then touch again and move to drag with the left button
  held, and tap with three fingers to show or hide the on-screen keyboard.
  In tablet mode (Settings › Touchscreen, saved to `touch.cfg` in the app's
  private storage) the cursor jumps to the finger instead. A stylus is an
  absolute mouse: SDL turns its tip into the left button, its side button
  into the right one and hovering into mouse movement.
  A real mouse and keyboard work as usual; `mouse_capture` defaults to
  `seamless`.
- The OpenGL renderer (`output = opengl`, the default) runs on OpenGL ES 3.2,
  with the shaders compiled as GLSL ES 3.20. If the device can't create an
  OpenGL ES 3.2 context, DOSBox falls back to the `texture` output.

## Releases

Pushing a tag named `v<version>`, for example `v0.84.0-1`,
builds the APK and publishes it as a GitHub Release. The release is signed with
the key stored in these repository secrets:

- `ANDROID_KEYSTORE_BASE64`: the keystore file, base64-encoded
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`
- `ANDROID_KEY_PASSWORD`

Local builds use the same key when `ANDROID_KEYSTORE_FILE` and the other three
variables are set, and the debug key otherwise.
