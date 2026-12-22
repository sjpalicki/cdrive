// SPDX-FileCopyrightText:  2026-2026 The DOSBox Staging Team
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef DOSBOX_PLATFORM_ANDROID_CONTROLLER_H
#define DOSBOX_PLATFORM_ANDROID_CONTROLLER_H

#include <optional>
#include <string_view>

#include <SDL3/SDL_events.h>

#include "hardware/input/keyboard.h"

// Turns controller buttons and sticks into key presses and mouse input,
// using the bindings the launcher's controller screen saves to
// "controller.cfg" in the app's private storage (see `ControllerBindings.java`).
//
// The file has one "input=action" line per binding, for example "a=key:enter",
// "rb=mouse:left", "dpad=arrows" or "left_stick=mouse". The second controller
// connected is player 2, whose bindings have a "p2." prefix, for example
// "p2.a=key:lctrl". With "mode=joystick" the controllers are left to DOSBox's
// joystick emulation instead.
namespace Android::Controller {

void Init();

// Applies the active Bindings/Joystick mode to DOSBox's joystick config once
// config files and CLI overrides have been loaded (called from main.cpp)
void SyncJoystickConfig();

// Reads the bindings the launcher's controller screen saves, and applies
// any Bindings/Joystick mode change immediately
void LoadBindings();

// Releases all currently held emulated keys and mouse buttons
void ReleaseAll();

// Returns true if the event has been consumed
bool HandleEvent(const SDL_Event& event);

// The key with the given name, as used in the bindings ("enter", "f1", "a",
// "lshift", ...); also used by the on-screen keyboard
std::optional<KBD_KEYS> ToKey(std::string_view name);

} // namespace Android::Controller

#endif // DOSBOX_PLATFORM_ANDROID_CONTROLLER_H
