<p align="center">
  <img src="docs/assets/cdrive-icon.svg" alt="CDrive logo" width="96" height="96">
</p>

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

- **Application library:** add each DOS game or program with a name, its
  folder (mounted as drive C:), an icon (the first `.ico` file in the folder
  by default, or a 3.5" floppy badge if none is chosen), an optional
  per-application controller profile, and any number of config files loaded in
  the order you arrange them. Navigate and launch directly with a controller
  (`Y` to add, `X` to edit, `Start` for Settings).
- **Storage that works with Google Play's rules:** you pick one CDrive folder,
  and the app creates `Config/` (settings, MT-32 and Sound Canvas ROMs,
  SoundFonts, plugins, shaders), `Applications/` (your games and programs),
  and `Captures/` (screenshots and recordings) inside it. Applications can
  also live in other folders. No "All files access" permission is needed.
  Delete `Config/dosbox-staging.conf` to get a fresh one with the default
  settings the next time the emulator starts.
- **Controller bindings & per-application profiles:** bind every button to a
  key or mouse button (or use "Press a button" detection), and bind the d-pad
  and sticks to mouse movement, arrow keys, or W A S D with an adjustable
  stick mouse speed. The d-pad's directions can also be bound one by one, and
  each trigger can repeat its key faster the further it's pressed. A second
  controller gets its own player 2 bindings for two-player games that share
  the keyboard. Save and load profiles in `Config/`, assign a custom profile
  per application, or switch live between Bindings and DOS Joystick 1 & 2.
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
- **In-game menu:** press Back, or Select and Start together, to toggle the
  on-screen keyboard, pause or resume live, take a screenshot into `Captures/`,
  switch touchpad/tablet mode, adjust keyboard opacity, open controller
  settings (when a controller is connected), open the key mapper, return to
  the library, or quit the app.
- **Shaders:** the OpenGL renderer runs on OpenGL ES 3.2, so the CRT and
  scaler shaders work as on the desktop.
- **Roland SC-55:** the Nuked SC-55 plugin is built in; add your ROMs to
  `Config/soundcanvas-roms`.
- **Material 3 design:** edge-to-edge layout, Material You Dynamic Colors on
  Android 12+ (with a DOS cobalt & amber fallback palette), and Follow system,
  Light, and Dark themes.

## Download

Signed APKs are on the [Releases][releases] page. Every push to the `dev`
branch also builds an APK, which you can download from the
[Android builds][build-android-ci] workflow runs.

## Building

See [docs/build-android.md](docs/build-android.md) for how to build the APK
and how releases are made.

## Branches

- `main`: the release branch of CDrive
- `dev`: where CDrive is developed
- `upstream`: an unchanged mirror of upstream DOSBox Staging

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
[releases]: https://github.com/sjpalicki/cdrive/releases
[build-android-badge]: https://img.shields.io/github/actions/workflow/status/sjpalicki/cdrive/android.yml?branch=dev&label=Android%20%28arm64%29
[build-android-ci]: https://github.com/sjpalicki/cdrive/actions/workflows/android.yml?query=branch%3Adev
