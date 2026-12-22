// SPDX-FileCopyrightText:  2026-2026 The DOSBox Staging Team
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef DOSBOX_PLATFORM_ANDROID_TOUCHPAD_H
#define DOSBOX_PLATFORM_ANDROID_TOUCHPAD_H

#include <SDL3/SDL_events.h>

// Turns the touchscreen into a laptop-style touchpad: one finger moves the
// mouse, a tap is a left click, tapping a second finger while the first is
// down is a right click, a tap followed by touching and moving drags with the
// left button held, and a three-finger tap toggles the on-screen keyboard.
//
// In tablet mode (see `TouchSettings.java`) the cursor jumps to the finger
// instead, so a tap clicks where it lands; the gestures stay the same.
//
// Mouse events SDL makes from touches are dropped; a real mouse and a stylus
// work as an absolute mouse.
namespace Android::Touchpad {

void Init();

// Reads the touchscreen settings the launcher's settings screen saves
void LoadSettings();

// Returns true if the event has been consumed
bool HandleEvent(const SDL_Event& event);

// Moves the emulated mouse by the given number of window pixels; also used
// by the controller bindings
void MoveCursor(float dx_px, float dy_px);

} // namespace Android::Touchpad

#endif // DOSBOX_PLATFORM_ANDROID_TOUCHPAD_H
