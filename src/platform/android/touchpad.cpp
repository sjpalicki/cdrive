// SPDX-FileCopyrightText:  2026-2026 The DOSBox Staging Team
// SPDX-License-Identifier: GPL-2.0-or-later

#include "platform/android/touchpad.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <fstream>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include <SDL3/SDL.h>

#include "gui/common.h"
#include "gui/private/common.h"
#include "hardware/input/mouse.h"
#include "misc/logging.h"
#include "misc/std_filesystem.h"
#include "platform/android/android.h"
#include "utils/checks.h"
#include "utils/string_utils.h"

CHECK_NARROWING();

// Logs gestures and the mouse state to logcat, to diagnose touch input
#define DEBUG_TOUCHPAD 0

#if DEBUG_TOUCHPAD
// From hardware/input/private/mouse_interfaces.h
bool MOUSE_IsCaptured();
bool MOUSE_IsProbeForMappingAllowed();
#endif

namespace Android::Touchpad {

// A touch that ends sooner and moves less than this counts as a tap
constexpr Uint64 MaxTapDurationMs = 250;
constexpr float MaxTapTravel      = 0.02f; // fraction of the window size

// Three fingers that touch and lift within this time and travel toggle the
// on-screen keyboard
constexpr Uint64 MaxThreeFingerTapDurationMs = 2 * MaxTapDurationMs;
constexpr float MaxThreeFingerTapTravel      = 2.0f * MaxTapTravel;

// A touch that starts this soon after a tap drags with the left button held
constexpr Uint64 DragStartWindowMs = 300;

// How long a tap holds the button down, so games that poll the button state
// don't miss it
constexpr Uint32 ClickDurationMs = 60;

constexpr Uint32 InvalidEventType = static_cast<Uint32>(-1);

struct Finger {
	SDL_FingerID id = 0;
	Uint64 down_ms  = 0;
	float travel    = 0.0f;
	bool is_first   = false;
};

struct PendingClickRelease {
	SDL_TimerID timer = 0;
	uint32_t gen      = 0;
};

constexpr uintptr_t ReleaseButtonMask = 0xFF;
constexpr unsigned ReleaseGenShift    = 8;

static void* pack_release_userdata(const MouseButtonId button, const uint32_t gen)
{
	const auto packed = (static_cast<uintptr_t>(gen) << ReleaseGenShift) |
	                    (static_cast<uintptr_t>(button) & ReleaseButtonMask);
	return reinterpret_cast<void*>(packed);
}

static std::vector<Finger> fingers = {};

static size_t max_fingers        = 0;
static float max_gesture_travel  = 0.0f;
static bool gesture_canceled     = false;
static Uint64 gesture_start_ms   = 0;
static Uint64 last_tap_ms        = 0;
static bool is_dragging          = false;
static float cursor_x            = 0.0f;
static float cursor_y            = 0.0f;
static Uint32 release_event_type = 0;

// Indexed by MouseButtonId (Left = 0, Right = 1, Middle = 2)
constexpr size_t NumTrackedMouseButtons = 3;
static std::array<PendingClickRelease, NumTrackedMouseButtons> pending_releases = {};

// In tablet mode the cursor jumps to the finger instead of moving with it
static bool is_tablet_mode = false;

static size_t button_index(const MouseButtonId button)
{
	return static_cast<size_t>(button);
}

static bool has_valid_release_event()
{
	return release_event_type != 0 && release_event_type != InvalidEventType;
}

static void cancel_pending_release(const MouseButtonId button,
                                   const bool release_now = false)
{
	const auto idx = button_index(button);
	if (idx >= pending_releases.size()) {
		return;
	}
	auto& pending = pending_releases[idx];
	const auto was_pending = (pending.timer != 0);
	if (was_pending) {
		SDL_RemoveTimer(pending.timer);
		pending.timer = 0;
	}
	// Bump generation so any already-queued release event is ignored
	++pending.gen;
	if (release_now && was_pending) {
		MOUSE_EventButton(button, false);
	}
}

static void reset_touch_state()
{
	fingers.clear();
	max_fingers        = 0;
	max_gesture_travel = 0.0f;
	gesture_canceled   = false;
	gesture_start_ms   = 0;
	last_tap_ms        = 0;

	if (is_dragging) {
		is_dragging = false;
		MOUSE_EventButton(MouseButtonId::Left, false);
	}
	cancel_pending_release(MouseButtonId::Left, true);
	cancel_pending_release(MouseButtonId::Right, true);
	cancel_pending_release(MouseButtonId::Middle, true);
}

// Reads the settings file the launcher's settings screen saves; must match
// `TouchSettings.java`
void LoadSettings()
{
	constexpr auto SettingsFileName       = "touch.cfg";
	constexpr std::string_view TabletMode = "mode=tablet";

	is_tablet_mode = false;

	const auto internal_dir = GetInternalStoragePath();
	if (!internal_dir) {
		return;
	}
	std::ifstream file(*internal_dir / SettingsFileName);
	std::string line = {};
	while (std::getline(file, line)) {
		trim(line);
		if (line == TabletMode) {
			is_tablet_mode = true;
		}
	}
}

void Init()
{
	release_event_type = SDL_RegisterEvents(1);

	// A stylus works as an absolute mouse: SDL turns it into mouse events
	// (the tip is the left button, the side button the right one, and
	// hovering moves the cursor). Touch events from it would also drive the
	// touchpad.
	SDL_SetHint(SDL_HINT_PEN_TOUCH_EVENTS, "0");

	LoadSettings();
}

static Uint32 push_release_event(void* userdata, SDL_TimerID, Uint32)
{
	if (has_valid_release_event()) {
		const auto packed = reinterpret_cast<uintptr_t>(userdata);
		SDL_Event event   = {};
		event.type        = release_event_type;
		event.user.code   = static_cast<Sint32>(packed & ReleaseButtonMask);
		event.user.data1  = reinterpret_cast<void*>(packed >> ReleaseGenShift);
		SDL_PushEvent(&event);
	}
	return 0;
}

static void click(const MouseButtonId button)
{
#if DEBUG_TOUCHPAD
	LOG_MSG("TOUCHPAD: Click %d at %.0f,%.0f, captured: %d, window active: %d",
	        static_cast<int>(button),
	        cursor_x,
	        cursor_y,
	        MOUSE_IsCaptured(),
	        MOUSE_IsProbeForMappingAllowed());
#endif
	cancel_pending_release(button);
	MOUSE_EventButton(button, true);

	const auto idx = button_index(button);
	if (idx >= pending_releases.size() || !has_valid_release_event()) {
		MOUSE_EventButton(button, false);
		return;
	}
	auto& pending = pending_releases[idx];
	pending.timer = SDL_AddTimer(ClickDurationMs,
	                             push_release_event,
	                             pack_release_userdata(button, pending.gen));
	if (pending.timer == 0) {
		MOUSE_EventButton(button, false);
	}
}

// The part of the window the DOS screen is drawn to, in window coordinates
static DosBox::Rect get_draw_rect()
{
	const auto window       = GetWindow();
	const auto density      = window ? SDL_GetWindowPixelDensity(window) : 1.0f;
	const auto safe_density = (density > 0.0f) ? density : 1.0f;
	const auto draw_rect_px = GFX_CalcDrawRectInPixels(
	        GFX_GetCanvasSizeInPixels());

	return draw_rect_px.Copy().Scale(1.0f / safe_density);
}

void MoveCursor(const float dx_px, const float dy_px)
{
	if (!GetWindow()) {
		return;
	}
	// The DOS cursor can't leave the DOS screen, so the cursor mustn't
	// wander into the black bars around it either; it would seem stuck
	// until it comes back
	const auto draw_rect = get_draw_rect();
	if (draw_rect.w < 1.0f || draw_rect.h < 1.0f) {
		return;
	}
	cursor_x = std::clamp(cursor_x + dx_px, draw_rect.x1(), draw_rect.x2() - 1.0f);
	cursor_y = std::clamp(cursor_y + dy_px, draw_rect.y1(), draw_rect.y2() - 1.0f);

	MOUSE_EventMoved(dx_px, dy_px, cursor_x, cursor_y);
}

static void move_cursor(const SDL_TouchFingerEvent& event)
{
	const auto window_size = GetWindowSize();
	if (!window_size) {
		return;
	}
	MoveCursor(event.dx * window_size->width_px,
	           event.dy * window_size->height_px);
}

// Moves the cursor to a position given as a fraction of the window size.
// On an initial tablet-mode jump (`emit_relative == false`), avoid injecting a
// giant synthetic relative delta into games that read relative mouse motion.
static void move_cursor_to(const float x, const float y, const bool emit_relative)
{
	const auto window_size = GetWindowSize();
	if (!window_size) {
		return;
	}
	const auto draw_rect = get_draw_rect();
	if (draw_rect.w < 1.0f || draw_rect.h < 1.0f) {
		return;
	}
	const auto target_x = std::clamp(x * window_size->width_px,
	                                 draw_rect.x1(),
	                                 draw_rect.x2() - 1.0f);
	const auto target_y = std::clamp(y * window_size->height_px,
	                                 draw_rect.y1(),
	                                 draw_rect.y2() - 1.0f);
	const auto dx = emit_relative ? (target_x - cursor_x) : 0.0f;
	const auto dy = emit_relative ? (target_y - cursor_y) : 0.0f;

	cursor_x = target_x;
	cursor_y = target_y;
	MOUSE_EventMoved(dx, dy, cursor_x, cursor_y);
}

static std::vector<Finger>::iterator find_finger(const SDL_FingerID id)
{
	return std::find_if(fingers.begin(),
	                    fingers.end(),
	                    [&](const Finger& finger) { return finger.id == id; });
}

static void handle_finger_down(const SDL_TouchFingerEvent& event)
{
	const auto now_ms = SDL_GetTicks();

	const auto is_first = fingers.empty();
	if (is_first) {
		max_fingers        = 0;
		max_gesture_travel = 0.0f;
		gesture_canceled   = false;
		gesture_start_ms   = now_ms;

		if (is_tablet_mode) {
			move_cursor_to(event.x, event.y, false);
		}

		if (last_tap_ms != 0 && now_ms - last_tap_ms <= DragStartWindowMs) {
			is_dragging = true;
			// Prevent an in-flight tap-release timer from cutting the drag short
			cancel_pending_release(MouseButtonId::Left);
			MOUSE_EventButton(MouseButtonId::Left, true);
		}
		last_tap_ms = 0;
	}

	fingers.push_back({event.fingerID, now_ms, 0.0f, is_first});
	max_fingers = std::max(max_fingers, fingers.size());

#if DEBUG_TOUCHPAD
	LOG_MSG("TOUCHPAD: Finger down, %d down, cursor at %.0f,%.0f, captured: %d, window active: %d",
	        static_cast<int>(fingers.size()),
	        cursor_x,
	        cursor_y,
	        MOUSE_IsCaptured(),
	        MOUSE_IsProbeForMappingAllowed());
#endif
}

static void handle_finger_motion(const SDL_TouchFingerEvent& event)
{
	const auto finger = find_finger(event.fingerID);
	if (finger == fingers.end()) {
		return;
	}
	finger->travel += std::hypot(event.dx, event.dy);
	max_gesture_travel = std::max(max_gesture_travel, finger->travel);

	if (finger->is_first) {
		if (is_tablet_mode) {
			move_cursor_to(event.x, event.y, true);
		} else {
			move_cursor(event);
		}
	}
}

static void handle_finger_cancel(const SDL_TouchFingerEvent& event)
{
	const auto finger = find_finger(event.fingerID);
	if (finger != fingers.end()) {
		fingers.erase(finger);
	}
	gesture_canceled = true;
	last_tap_ms      = 0;

	if (fingers.empty() && is_dragging) {
		is_dragging = false;
		MOUSE_EventButton(MouseButtonId::Left, false);
	}
}

static void handle_finger_up(const SDL_TouchFingerEvent& event)
{
	const auto finger = find_finger(event.fingerID);
	if (finger == fingers.end()) {
		return;
	}
	const auto now_ms = SDL_GetTicks();
	const auto is_tap = !gesture_canceled &&
	                    (now_ms - finger->down_ms <= MaxTapDurationMs) &&
	                    (finger->travel <= MaxTapTravel);
	const auto is_first = finger->is_first;
#if DEBUG_TOUCHPAD
	LOG_MSG("TOUCHPAD: Finger up after %d ms, travel %.3f, first: %d, max fingers: %d",
	        static_cast<int>(now_ms - finger->down_ms),
	        finger->travel,
	        is_first,
	        static_cast<int>(max_fingers));
#endif
	fingers.erase(finger);

	if (!is_dragging && !is_first && max_fingers == 2 && is_tap) {
		click(MouseButtonId::Right);
	}

	if (!fingers.empty()) {
		return;
	}

	if (is_dragging) {
		is_dragging = false;
		MOUSE_EventButton(MouseButtonId::Left, false);

	} else if (max_fingers == 1 && is_tap) {
		click(MouseButtonId::Left);
		last_tap_ms = now_ms;

	} else if (!gesture_canceled && max_fingers == 3 &&
	           max_gesture_travel <= MaxThreeFingerTapTravel &&
	           now_ms - gesture_start_ms <= MaxThreeFingerTapDurationMs) {
		ToggleKeyboard();
	}
}

bool HandleEvent(const SDL_Event& event)
{
	if (has_valid_release_event() && event.type == release_event_type) {
		const auto button = static_cast<MouseButtonId>(event.user.code);
		const auto gen    = static_cast<uint32_t>(
		        reinterpret_cast<uintptr_t>(event.user.data1));
		const auto idx = button_index(button);
		if (idx < pending_releases.size() &&
		    pending_releases[idx].gen == gen) {
			pending_releases[idx].timer = 0;
			MOUSE_EventButton(button, false);
		}
		return true;
	}

	switch (event.type) {
	case SDL_EVENT_WINDOW_FOCUS_LOST:
		reset_touch_state();
		return false;

	case SDL_EVENT_FINGER_DOWN:
		handle_finger_down(event.tfinger);
		return true;
	case SDL_EVENT_FINGER_MOTION:
		handle_finger_motion(event.tfinger);
		return true;
	case SDL_EVENT_FINGER_UP:
		handle_finger_up(event.tfinger);
		return true;
	case SDL_EVENT_FINGER_CANCELED:
		handle_finger_cancel(event.tfinger);
		return true;

	case SDL_EVENT_MOUSE_MOTION:
		if (event.motion.which == SDL_TOUCH_MOUSEID) {
			return true;
		}
		// Continue from where the real mouse left the cursor
		cursor_x = event.motion.x;
		cursor_y = event.motion.y;
		return false;

	case SDL_EVENT_MOUSE_BUTTON_DOWN:
	case SDL_EVENT_MOUSE_BUTTON_UP:
		return event.button.which == SDL_TOUCH_MOUSEID;

	case SDL_EVENT_MOUSE_WHEEL:
		return event.wheel.which == SDL_TOUCH_MOUSEID;

	default: return false;
	}
}

} // namespace Android::Touchpad
