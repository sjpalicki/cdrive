# CDrive: DOS Emulator for Android

![GPL-3.0-or-later][gpl-badge]
[![Android build status][build-android-badge]][build-android-ci]

**CDrive** is a DOS emulator for Android, built on
[DOSBox Staging](https://github.com/dosbox-staging/dosbox-staging), a modern
continuation of DOSBox. It is not made or endorsed by the DOSBox Staging team.

CDrive is built for handheld gaming devices with a built-in controller,
such as the AYN Odin 2 Portal, and works on any 64-bit ARM device running
Android 10 or later.

## Features

- **Game library:** add each game or program with a name, its folder, an icon
  (the first `.ico` file in the folder by default) and any number of config
  files, which are loaded in the order they were added. The folder is mounted
  as drive C:.
- **Storage that works with Google Play's rules:** you pick one CDrive folder,
  and the app creates `Config/` (settings, MT-32 ROMs, SoundFonts, shaders)
  and `Applications/` (your games) inside it, plus `Captures/` for
  screenshots and recordings. Games can also live in other
  folders. No "All files access" permission is needed. Delete
  `Config/dosbox-staging.conf` to get a fresh one with the default settings
  the next time the emulator starts.
- **Controller bindings:** bind every button to a key or a mouse button, and
  the d-pad and sticks to mouse movement, the arrow keys or W A S D, with an
  adjustable stick mouse speed. The d-pad's directions can also be bound one
  by one, and a trigger can repeat its key faster the further it's pressed.
  A second controller gets its own player 2
  bindings, for two-player games that share the keyboard. Save the bindings
  to a file and load them again later. Or let games that support a joystick
  use the controllers as DOS joysticks 1 and 2.
- **Touchpad:** the touchscreen works like a laptop touchpad. Tap to
  left-click, hold one finger and tap another to right-click, tap then touch
  again to drag, and tap with three fingers for the on-screen keyboard. In
  tablet mode the cursor jumps to your finger instead, so a tap clicks where
  it lands.
- **Stylus:** a stylus points directly; the tip is the left mouse button,
  the side button the right one, and hovering moves the cursor.
- **On-screen PC keyboard:** a full keyboard laid out like the Windows
  on-screen keyboard, with function keys, Ctrl, Alt, the navigation keys and
  arrows, and an optional numeric keypad. Shift, Ctrl and Alt stay down until
  the next key. It floats over the game at the bottom or the top of the
  screen, with adjustable opacity.
- **Keyboard and mouse:** a real keyboard and mouse work as usual.
- **In-game menu:** press Back, or Select and Start together, to open the
  on-screen keyboard, pause, the controller settings (when a controller is
  connected), the key mapper, go back to the library, or quit the app.
- **Shaders:** the OpenGL renderer runs on OpenGL ES 3.2, so the CRT and
  scaler shaders work as on the desktop.
- **Roland SC-55:** the Nuked SC-55 plugin is built in; add your ROMs to
  `Config/soundcanvas-roms`.
- Material 3 design with light and dark themes.

## Download

Signed APKs are on the [Releases][releases] page. Every push to the `dev`
branch also builds an APK, which you can download from the
[Android builds][build-android-ci] workflow runs.

## Building

See [docs/build-android.md](docs/build-android.md) for how to build the APK
and how releases are made.

## Branches

- `main`: an unchanged mirror of upstream DOSBox Staging
- `dev`: where CDrive is developed
- `android`: the release branch of CDrive

New upstream releases are merged into CDrive as they come out.

## Limitations

- Only 64-bit ARM (`arm64-v8a`) is built.
- DOS file attributes (e.g. set with `ATTRIB`) on files in your folders are
  kept only until the emulator quits.
- External MIDI devices, windowed mode, physical CD drives, multiple mice and
  the debugger are not supported.

## License and credits

CDrive is free software under the
[GNU General Public License, version 3 or later](LICENSE). It is built on
DOSBox Staging, which is free software under version 2 or later of the same
license. All emulation is the work of the
[DOSBox Staging team and contributors](https://github.com/dosbox-staging/dosbox-staging/graphs/contributors).
For documentation on DOSBox Staging itself, see the
[project website](https://www.dosbox-staging.org/) and its
[Getting started guide](https://www.dosbox-staging.org/getting-started/).

If you enjoy DOSBox Staging, please consider
[donating to the project](https://www.dosbox-staging.org/get-involved/#make-a-donation).

[gpl-badge]: https://img.shields.io/badge/license-GPL--3.0--or--later-blue
[releases]: https://github.com/sjpalicki/dosbox-staging/releases
[build-android-badge]: https://img.shields.io/github/actions/workflow/status/sjpalicki/dosbox-staging/android.yml?branch=dev&label=Android%20%28arm64%29
[build-android-ci]: https://github.com/sjpalicki/dosbox-staging/actions/workflows/android.yml?query=branch%3Adev
