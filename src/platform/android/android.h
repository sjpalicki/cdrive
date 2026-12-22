// SPDX-FileCopyrightText:  2026-2026 The DOSBox Staging Team
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef DOSBOX_PLATFORM_ANDROID_H
#define DOSBOX_PLATFORM_ANDROID_H

#include <optional>

#include <SDL3/SDL_events.h>
#include <SDL3/SDL_video.h>

#include "misc/std_filesystem.h"

namespace Android {

// Sets up logging and the config and data directories. Must be called first
// thing in main(), before the config directory is initialised.
void Init();

// Handles Android-specific events (back button, in-app menu, on-screen
// keyboard keys, controller menu combo, touchpad gestures). Returns true if
// the event has been consumed.
bool HandleEvent(const SDL_Event& event);

// Shows or hides the app's own PC on-screen keyboard (PcKeyboardView.java)
void ToggleKeyboard();

void ShowKeyboard();

// The emulator's window
SDL_Window* GetWindow();

struct WindowSize {
	float width_px  = 0.0f;
	float height_px = 0.0f;
};

// The size of the emulator's window, if it has one
std::optional<WindowSize> GetWindowSize();

// The app's private storage, where the launcher saves the settings files the
// emulator reads (see `ControllerBindings.java` and `TouchSettings.java`)
std::optional<std_fs::path> GetInternalStoragePath();

} // namespace Android

#endif // DOSBOX_PLATFORM_ANDROID_H
