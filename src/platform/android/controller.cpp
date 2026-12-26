// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

#include "platform/android/controller.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdlib>
#include <fstream>
#include <optional>
#include <string>
#include <string_view>
#include <unordered_map>
#include <utility>

#include <SDL3/SDL.h>

#include "config/setup.h"
#include "gui/mapper.h"
#include "hardware/input/joystick.h"
#include "hardware/input/keyboard.h"
#include "hardware/input/mouse.h"
#include "misc/std_filesystem.h"
#include "platform/android/android.h"
#include "platform/android/touchpad.h"
#include "utils/checks.h"
#include "utils/string_utils.h"

CHECK_NARROWING();

namespace Android::Controller {

enum class ActionType {
	None,
	Key,
	MouseButton,
	MouseMove,
	ArrowKeys,
	WasdKeys,

	// The d-pad only: each direction is a button with its own binding
	Buttons
};

struct Action {
	ActionType type      = ActionType::None;
	KBD_KEYS key         = KBD_NONE;
	MouseButtonId button = MouseButtonId::Left;
};

// The bindings file and its settings; must match `ControllerBindings.java`
constexpr auto BindingsFileName              = "controller.cfg";
constexpr std::string_view ModeSetting       = "mode";
constexpr std::string_view JoystickMode      = "joystick";
constexpr std::string_view MouseSpeedSetting = "mouse_speed";
constexpr std::string_view KeyActionPrefix   = "key:";
constexpr std::string_view MouseLeftAction   = "mouse:left";
constexpr std::string_view MouseRightAction  = "mouse:right";
constexpr std::string_view MouseMiddleAction = "mouse:middle";
constexpr std::string_view MouseMoveAction   = "mouse";
constexpr std::string_view ArrowKeysAction   = "arrows";
constexpr std::string_view WasdKeysAction    = "wasd";
constexpr std::string_view ButtonsAction     = "buttons";
constexpr std::string_view RepeatValue       = "repeat";

// DOSBox joysticktype values used for immediate Bindings <-> Joystick switching
constexpr auto JoystickTypeProperty     = "joysticktype";
constexpr auto JoystickDisabledValue    = "disabled";
constexpr auto JoystickAutoValue        = "auto";
constexpr std::string_view HiddenValue  = "hidden";

// Buttons that can be bound one by one
enum class Button : size_t {
	A,
	B,
	X,
	Y,
	LeftShoulder,
	RightShoulder,
	LeftTrigger,
	RightTrigger,
	Back,
	Start,
	LeftStickClick,
	RightStickClick,

	// The d-pad's directions, in the order of `Direction`; used when the
	// d-pad is bound as separate buttons
	DpadLeft,
	DpadRight,
	DpadUp,
	DpadDown,

	NumButtons
};

// Inputs with a direction: the d-pad and the two sticks
enum class Directional : size_t {
	Dpad,
	LeftStick,
	RightStick,
	NumDirectionals
};

// The directions of a directional input, each of which can press a key
enum class Direction : size_t { Left, Right, Up, Down, NumDirections };

constexpr auto NumButtons = std::to_underlying(Button::NumButtons);
constexpr auto NumDirectionals = std::to_underlying(Directional::NumDirectionals);
constexpr auto NumDirections = std::to_underlying(Direction::NumDirections);

constexpr std::array<std::string_view, NumButtons> ButtonNames = {"a",
                                                                  "b",
                                                                  "x",
                                                                  "y",
                                                                  "lb",
                                                                  "rb",
                                                                  "lt",
                                                                  "rt",
                                                                  "back",
                                                                  "start",
                                                                  "l3",
                                                                  "r3",
                                                                  "dpad_left",
                                                                  "dpad_right",
                                                                  "dpad_up",
                                                                  "dpad_down"};

// The triggers can repeat their key or button, faster the further they are
// pressed
constexpr size_t NumTriggers = 2;

constexpr std::array<Button, NumTriggers> TriggerButtons = {Button::LeftTrigger,
                                                            Button::RightTrigger};

constexpr std::array<std::string_view, NumTriggers> TriggerRepeatNames = {"lt_repeat",
                                                                          "rt_repeat"};

struct TriggerState {
	bool is_repeating = false;

	// From 0 to 1
	float position = 0.0f;

	// When a repeating trigger presses or releases next
	Uint64 next_toggle_ms = 0;
};

constexpr std::array<std::string_view, NumDirectionals> DirectionalNames =
        {"dpad", "left_stick", "right_stick"};

struct DirectionalState {
	Action action = {};

	// Position from -1 to 1 on each axis
	float x = 0.0f;
	float y = 0.0f;

	// Directions pressed as keys
	std::array<bool, NumDirections> keys_down = {};
};

static bool use_joystick                     = false;
static bool is_joystick_config_synced        = false;
static std::string configured_joystick_type  = JoystickAutoValue;

// Each player has their own bindings and controller; player 2's bindings
// have a "p2." prefix in the file
struct Player {
	std::array<Action, NumButtons> button_actions = {};
	std::array<bool, NumButtons> buttons_down     = {};

	std::array<DirectionalState, NumDirectionals> directionals = {};

	// The d-pad's buttons
	std::array<bool, NumDirections> dpad_down = {};

	std::array<TriggerState, NumTriggers> triggers = {};

	// Stick positions for each gamepad axis, kept to combine X and Y
	std::array<float, SDL_GAMEPAD_AXIS_COUNT> axis_positions = {};

	// The controller this player uses; 0 if none
	SDL_JoystickID gamepad_id = 0;
};

constexpr size_t NumPlayers              = 2;
constexpr std::string_view Player2Prefix = "p2.";

static std::array<Player, NumPlayers> players = {};

// Moving the mouse with a stick and repeating a trigger need a steady stream
// of updates, which a timer provides while either is going on
constexpr Uint32 TickMs           = 16;
constexpr Uint64 MinTickDeltaMs   = 1;
constexpr Uint64 MaxTickDeltaMs   = 100;
constexpr Uint32 InvalidEventType = static_cast<Uint32>(-1);
static Uint32 tick_event_type     = 0;
static SDL_TimerID tick_timer     = 0;
static Uint64 last_mouse_tick_ms  = 0;

// A repeating trigger starts at this position, and repeats from the slowest
// to the fastest rate as it is pressed further
constexpr float RepeatThreshold = 0.15f;
constexpr float SlowestRepeatMs = 500.0f;
constexpr float FastestRepeatMs = 66.0f;

// Stick positions closer to the centre than this are ignored
constexpr float StickDeadZone = 0.15f;

// Stick and trigger positions that press and release keys and buttons
constexpr float PressThreshold   = 0.5f;
constexpr float ReleaseThreshold = 0.35f;

// Positions between the two thresholds keep a key or button as it was, so it
// doesn't flutter when the stick or trigger rests near one threshold
static bool is_past_threshold(const float position, const bool was_pressed)
{
	return position >= (was_pressed ? ReleaseThreshold : PressThreshold);
}

// The stick mouse speed setting goes from 1 to 100 (25 by default); every
// 20 steps double the speed. At 50, the mouse crosses a quarter of the window
// width per second at full tilt.
constexpr int MinMouseSpeed     = 1;
constexpr int MaxMouseSpeed     = 100;
constexpr int DefaultMouseSpeed = 25;
static int mouse_speed          = DefaultMouseSpeed;

static float mouse_speed_per_second()
{
	constexpr int ReferenceSpeed                     = 50;
	constexpr float WindowWidthsPerSecondAtReference = 0.25f;
	constexpr float StepsPerDoubling                 = 20.0f;
	return WindowWidthsPerSecondAtReference *
	       std::exp2(static_cast<float>(mouse_speed - ReferenceSpeed) /
	                 StepsPerDoubling);
}

// Verify contiguous KBD_KEYS ranges relied upon by ToKey()
static_assert(KBD_0 - KBD_1 == 9);
static_assert(KBD_m - KBD_q == 25);
static_assert(KBD_f12 - KBD_f1 == 11);
static_assert(KBD_kp0 - KBD_kp1 == 9);

std::optional<KBD_KEYS> ToKey(const std::string_view name)
{
	static const auto keys = [] {
		std::unordered_map<std::string_view, KBD_KEYS> map = {
		        {        "esc",          KBD_esc},
		        {        "tab",          KBD_tab},
		        {  "backspace",    KBD_backspace},
		        {      "enter",        KBD_enter},
		        {      "space",        KBD_space},
		        {       "lalt",      KBD_leftalt},
		        {       "ralt",     KBD_rightalt},
		        {      "lctrl",     KBD_leftctrl},
		        {      "rctrl",    KBD_rightctrl},
		        {     "lshift",    KBD_leftshift},
		        {     "rshift",   KBD_rightshift},
		        {   "capslock",     KBD_capslock},
		        { "scrolllock",   KBD_scrolllock},
		        {    "numlock",      KBD_numlock},
		        {      "grave",        KBD_grave},
		        {      "minus",        KBD_minus},
		        {     "equals",       KBD_equals},
		        {  "backslash",    KBD_backslash},
		        {   "lbracket",  KBD_leftbracket},
		        {   "rbracket", KBD_rightbracket},
		        {  "semicolon",    KBD_semicolon},
		        {      "quote",        KBD_quote},
		        {     "period",       KBD_period},
		        {      "comma",        KBD_comma},
		        {      "slash",        KBD_slash},
		        {     "insert",       KBD_insert},
		        {     "delete",       KBD_delete},
		        {       "home",         KBD_home},
		        {        "end",          KBD_end},
		        {     "pageup",       KBD_pageup},
		        {   "pagedown",     KBD_pagedown},
		        {       "left",         KBD_left},
		        {      "right",        KBD_right},
		        {         "up",           KBD_up},
		        {       "down",         KBD_down},
		        {    "kpenter",      KBD_kpenter},
		        {     "kpplus",       KBD_kpplus},
		        {    "kpminus",      KBD_kpminus},
		        { "kpmultiply",   KBD_kpmultiply},
		        {   "kpdivide",     KBD_kpdivide},
		        {   "kpperiod",     KBD_kpperiod},
		        {      "pause",        KBD_pause},
		        {"printscreen",  KBD_printscreen},
		        {       "lwin",      KBD_leftgui},
		        {       "rwin",     KBD_rightgui},
		};
		static constexpr std::string_view Letters = "abcdefghijklmnopqrstuvwxyz";
		static constexpr std::string_view LetterKeys = "qwertyuiopasdfghjklzxcvbnm";
		for (size_t i = 0; i < Letters.size(); ++i) {
			const auto index = LetterKeys.find(Letters[i]);
			map[Letters.substr(i, 1)] = static_cast<KBD_KEYS>(KBD_q +
			                                                  index);
		}
		static constexpr std::string_view Digits = "1234567890";
		static constexpr std::array<std::string_view, 10> KeypadNames = {
		        "kp1", "kp2", "kp3", "kp4", "kp5", "kp6", "kp7", "kp8", "kp9", "kp0"};
		static constexpr std::array<std::string_view, 12> FunctionNames = {
		        "f1", "f2", "f3", "f4", "f5", "f6", "f7", "f8", "f9", "f10", "f11", "f12"};
		for (size_t i = 0; i < Digits.size(); ++i) {
			map[Digits.substr(i, 1)] = static_cast<KBD_KEYS>(KBD_1 + i);
			map[KeypadNames[i]] = static_cast<KBD_KEYS>(KBD_kp1 + i);
		}
		for (size_t i = 0; i < FunctionNames.size(); ++i) {
			map[FunctionNames[i]] = static_cast<KBD_KEYS>(KBD_f1 + i);
		}
		return map;
	}();

	const auto it = keys.find(name);
	return (it != keys.end()) ? std::optional(it->second) : std::nullopt;
}

static Action parse_action(const std::string_view value)
{
	if (value.starts_with(KeyActionPrefix)) {
		if (const auto key = ToKey(value.substr(KeyActionPrefix.size()));
		    key) {
			return {ActionType::Key, *key};
		}
	} else if (value == MouseLeftAction) {
		return {ActionType::MouseButton, KBD_NONE, MouseButtonId::Left};
	} else if (value == MouseRightAction) {
		return {ActionType::MouseButton, KBD_NONE, MouseButtonId::Right};
	} else if (value == MouseMiddleAction) {
		return {ActionType::MouseButton, KBD_NONE, MouseButtonId::Middle};
	} else if (value == MouseMoveAction) {
		return {ActionType::MouseMove};
	} else if (value == ArrowKeysAction) {
		return {ActionType::ArrowKeys};
	} else if (value == WasdKeysAction) {
		return {ActionType::WasdKeys};
	} else if (value == ButtonsAction) {
		return {ActionType::Buttons};
	}
	return {};
}

static void set_defaults(Player& player)
{
	auto bind = [&](const Button button, const Action action) {
		player.button_actions[std::to_underlying(button)] = action;
	};
	bind(Button::A, {ActionType::Key, KBD_enter});
	bind(Button::B, {ActionType::Key, KBD_esc});
	bind(Button::X, {ActionType::Key, KBD_tab});
	bind(Button::Y, {ActionType::Key, KBD_space});
	bind(Button::RightShoulder,
	     {ActionType::MouseButton, KBD_NONE, MouseButtonId::Left});
	bind(Button::LeftShoulder,
	     {ActionType::MouseButton, KBD_NONE, MouseButtonId::Right});
	bind(Button::DpadLeft, {ActionType::Key, KBD_left});
	bind(Button::DpadRight, {ActionType::Key, KBD_right});
	bind(Button::DpadUp, {ActionType::Key, KBD_up});
	bind(Button::DpadDown, {ActionType::Key, KBD_down});

	player.directionals[std::to_underlying(Directional::Dpad)].action = {
	        ActionType::ArrowKeys};
	player.directionals[std::to_underlying(Directional::LeftStick)].action = {
	        ActionType::MouseMove};
}

static void apply_joystick_mode(const bool enabled, const bool rebind_mapper)
{
	auto* section = get_joystick_section();
	if (!section) {
		return;
	}
	auto* property = section->GetProperty(JoystickTypeProperty);
	if (!property) {
		return;
	}

	if (!is_joystick_config_synced) {
		const auto initial = section->GetString(JoystickTypeProperty);
		if (!initial.empty() && !has_false(initial) &&
		    initial != HiddenValue) {
			configured_joystick_type = initial;
		} else {
			configured_joystick_type = JoystickAutoValue;
		}
		is_joystick_config_synced = true;
	}

	if (!enabled && rebind_mapper) {
		for (uint8_t stick = 0; stick < NumPlayers; ++stick) {
			JOYSTICK_Enable(stick, false);
			JOYSTICK_Move_X(stick, 0);
			JOYSTICK_Move_Y(stick, 0);
			JOYSTICK_Button(stick, 0, false);
			JOYSTICK_Button(stick, 1, false);
		}
	}

	property->SetValue(enabled ? configured_joystick_type
	                           : JoystickDisabledValue);
	if (rebind_mapper) {
		section->ExecuteUpdate(*property);
		MAPPER_BindKeys(get_sdl_section());
	}
}

void SyncJoystickConfig()
{
	apply_joystick_mode(use_joystick, false);
}

void ReleaseAll();

void LoadBindings()
{
	const auto previous_use_joystick = use_joystick;
	ReleaseAll();

	for (auto& player : players) {
		player.button_actions = {};
		for (auto& directional : player.directionals) {
			directional.action = {};
		}
		for (auto& trigger : player.triggers) {
			trigger.is_repeating = false;
		}
	}
	use_joystick = false;
	mouse_speed  = DefaultMouseSpeed;

	const auto internal_dir = GetInternalStoragePath();
	std_fs::path bindings_path = {};
	if (internal_dir) {
		constexpr auto ActiveBindingsFileName = "active_controller.cfg";
		const auto active_path = *internal_dir / ActiveBindingsFileName;
		std::error_code ec     = {};
		bindings_path = std_fs::is_regular_file(active_path, ec)
		                        ? active_path
		                        : (*internal_dir / BindingsFileName);
	}
	std::ifstream file(bindings_path);
	if (!file) {
		for (auto& player : players) {
			set_defaults(player);
		}
		if (is_joystick_config_synced &&
		    use_joystick != previous_use_joystick) {
			apply_joystick_mode(use_joystick, true);
		}
		return;
	}

	auto has_player2_bindings = false;

	std::string line = {};
	while (std::getline(file, line)) {
		trim(line);
		if (line.empty() || line.front() == '#') {
			continue;
		}
		const auto separator = line.find('=');
		if (separator == std::string::npos) {
			continue;
		}
		std::string input_str = line.substr(0, separator);
		std::string value_str = line.substr(separator + 1);
		trim(input_str);
		trim(value_str);

		std::string_view input = input_str;
		const std::string_view value = value_str;

		const auto is_player2 = input.starts_with(Player2Prefix);
		auto& player          = is_player2 ? players[1] : players[0];
		if (is_player2) {
			input.remove_prefix(Player2Prefix.size());
			has_player2_bindings = true;
		}

		if (input == ModeSetting) {
			use_joystick = (value == JoystickMode);
			continue;
		}
		if (input == MouseSpeedSetting) {
			mouse_speed = std::clamp(
			        parse_int(value_str).value_or(DefaultMouseSpeed),
			        MinMouseSpeed,
			        MaxMouseSpeed);
			continue;
		}
		bool matched = false;
		for (size_t i = 0; i < NumButtons; ++i) {
			if (input == ButtonNames[i]) {
				player.button_actions[i] = parse_action(value);
				matched                  = true;
				break;
			}
		}
		if (matched) {
			continue;
		}
		for (size_t i = 0; i < NumDirectionals; ++i) {
			if (input == DirectionalNames[i]) {
				player.directionals[i].action = parse_action(value);
				matched                       = true;
				break;
			}
		}
		if (matched) {
			continue;
		}
		for (size_t i = 0; i < NumTriggers; ++i) {
			if (input == TriggerRepeatNames[i]) {
				player.triggers[i].is_repeating = (value ==
				                                   RepeatValue);
				break;
			}
		}
	}

	// Files saved before there were two players: both use the same bindings
	if (!has_player2_bindings) {
		players[1].button_actions = players[0].button_actions;
		for (size_t i = 0; i < NumDirectionals; ++i) {
			players[1].directionals[i].action =
			        players[0].directionals[i].action;
		}
		for (size_t i = 0; i < NumTriggers; ++i) {
			players[1].triggers[i].is_repeating =
			        players[0].triggers[i].is_repeating;
		}
	}

	// Immediately toggle DOSBox's emulated joystick when switched in-game
	if (is_joystick_config_synced && use_joystick != previous_use_joystick) {
		apply_joystick_mode(use_joystick, true);
	}
}

static void apply_action(const Action& action, const bool is_pressed)
{
	switch (action.type) {
	case ActionType::Key: KEYBOARD_AddKey(action.key, is_pressed); break;
	case ActionType::MouseButton:
		MOUSE_EventButton(action.button, is_pressed);
		break;
	default: break;
	}
}

static void set_button(Player& player, const Button button, const bool is_pressed)
{
	const auto index = std::to_underlying(button);
	if (player.buttons_down[index] == is_pressed) {
		return;
	}
	player.buttons_down[index] = is_pressed;
	apply_action(player.button_actions[index], is_pressed);
}

static bool has_valid_tick_event()
{
	return tick_event_type != 0 && tick_event_type != InvalidEventType;
}

static Uint32 push_tick(void*, SDL_TimerID, const Uint32 interval_ms)
{
	if (has_valid_tick_event()) {
		SDL_Event event = {};
		event.type      = tick_event_type;
		SDL_PushEvent(&event);
	}
	return interval_ms;
}

static bool is_repeating(const TriggerState& trigger)
{
	return trigger.is_repeating && trigger.position >= RepeatThreshold;
}

static void update_tick_timer()
{
	auto is_moving = false;
	for (const auto& player : players) {
		for (const auto& trigger : player.triggers) {
			if (is_repeating(trigger)) {
				is_moving = true;
			}
		}
		for (const auto& directional : player.directionals) {
			if (directional.action.type == ActionType::MouseMove &&
			    (directional.x != 0.0f || directional.y != 0.0f)) {
				is_moving = true;
			}
		}
	}
	// The timer starts and stops here only, on the main thread; a timer
	// that stopped itself could race with a stick that moves again
	if (is_moving && tick_timer == 0 && has_valid_tick_event()) {
		last_mouse_tick_ms = SDL_GetTicks();
		tick_timer         = SDL_AddTimer(TickMs, push_tick, nullptr);

	} else if (!is_moving && tick_timer != 0) {
		SDL_RemoveTimer(tick_timer);
		tick_timer         = 0;
		last_mouse_tick_ms = 0;
	}
}

// Presses and releases the trigger's key or button over and over while the
// trigger is held, faster the further it is pressed
static void repeat_triggers()
{
	const auto now_ms = SDL_GetTicks();

	for (auto& player : players) {
		for (size_t i = 0; i < NumTriggers; ++i) {
			auto& trigger = player.triggers[i];
			if (!is_repeating(trigger) || now_ms < trigger.next_toggle_ms) {
				continue;
			}
			const auto button = TriggerButtons[i];
			set_button(player,
			           button,
			           !player.buttons_down[std::to_underlying(button)]);

			const auto clamped_pos = std::clamp(trigger.position,
			                                    RepeatThreshold,
			                                    1.0f);
			const auto pressure = (clamped_pos - RepeatThreshold) /
			                      (1.0f - RepeatThreshold);
			const auto period_ms = std::lerp(SlowestRepeatMs,
			                                 FastestRepeatMs,
			                                 pressure);
			// Down for half of the period, up for the other half
			trigger.next_toggle_ms = now_ms + static_cast<Uint64>(
			                                          period_ms / 2.0f);
		}
	}
}

static void update_trigger(Player& player, const size_t index, const float position)
{
	auto& trigger    = player.triggers[index];
	trigger.position = std::clamp(position, 0.0f, 1.0f);

	const auto button   = TriggerButtons[index];
	const auto was_down = player.buttons_down[std::to_underlying(button)];

	if (!trigger.is_repeating) {
		set_button(player, button, is_past_threshold(trigger.position, was_down));

	} else if (!is_repeating(trigger)) {
		set_button(player, button, false);
		trigger.next_toggle_ms = 0;
	} else if (trigger.next_toggle_ms == 0) {
		// Fire the initial press immediately instead of waiting a tick
		repeat_triggers();
	}
	update_tick_timer();
}

static void move_mouse()
{
	const auto now_ms = SDL_GetTicks();
	const auto elapsed_ms = (last_mouse_tick_ms != 0 && now_ms > last_mouse_tick_ms)
	                              ? std::clamp(now_ms - last_mouse_tick_ms,
	                                           MinTickDeltaMs,
	                                           MaxTickDeltaMs)
	                              : static_cast<Uint64>(TickMs);
	last_mouse_tick_ms = now_ms;

	const auto window_size = GetWindowSize();
	if (!window_size) {
		return;
	}
	constexpr float MsPerSecond = 1000.0f;
	const auto speed_px = mouse_speed_per_second() * window_size->width_px *
	                      static_cast<float>(elapsed_ms) / MsPerSecond;

	// Cubing the position gives fine control for small stick movements
	auto curve = [](const float position) {
		return position * position * position;
	};
	for (const auto& player : players) {
		for (const auto& directional : player.directionals) {
			if (directional.action.type == ActionType::MouseMove &&
			    (directional.x != 0.0f || directional.y != 0.0f)) {
				Touchpad::MoveCursor(curve(directional.x) * speed_px,
				                     curve(directional.y) * speed_px);
			}
		}
	}
}

// Presses and releases the keys of a direction as the d-pad or stick moves
static void update_direction_keys(DirectionalState& directional)
{
	const auto type = directional.action.type;
	if (type != ActionType::ArrowKeys && type != ActionType::WasdKeys) {
		return;
	}
	// In the order of `Direction`
	constexpr std::array<KBD_KEYS, NumDirections> ArrowKeys = {KBD_left,
	                                                           KBD_right,
	                                                           KBD_up,
	                                                           KBD_down};
	constexpr std::array<KBD_KEYS, NumDirections> WasdKeys  = {KBD_a,
	                                                           KBD_d,
	                                                           KBD_w,
	                                                           KBD_s};
	const auto& keys = (type == ActionType::ArrowKeys) ? ArrowKeys : WasdKeys;

	const std::array<float, NumDirections> amounts = {-directional.x,
	                                                  directional.x,
	                                                  -directional.y,
	                                                  directional.y};

	for (size_t i = 0; i < keys.size(); ++i) {
		const auto is_down = is_past_threshold(amounts[i],
		                                       directional.keys_down[i]);
		if (is_down != directional.keys_down[i]) {
			directional.keys_down[i] = is_down;
			KEYBOARD_AddKey(keys[i], is_down);
		}
	}
}

static void update_directional(Player& player, const Directional which,
                               const float x, const float y)
{
	auto& directional = player.directionals[std::to_underlying(which)];
	directional.x     = x;
	directional.y     = y;
	update_direction_keys(directional);
	update_tick_timer();
}

static void release(Player& player)
{
	for (size_t i = 0; i < NumButtons; ++i) {
		set_button(player, static_cast<Button>(i), false);
	}
	player.dpad_down      = {};
	player.axis_positions = {};
	for (size_t i = 0; i < NumTriggers; ++i) {
		update_trigger(player, i, 0.0f);
	}
	for (size_t i = 0; i < NumDirectionals; ++i) {
		update_directional(player, static_cast<Directional>(i), 0.0f, 0.0f);
	}
}

void ReleaseAll()
{
	for (auto& player : players) {
		release(player);
	}
}

// Controllers become players in the order they are connected; the built-in
// controller of a handheld is found first. Extra controllers beyond two are
// ignored so they don't corrupt player 2's active button or axis state.
static Player* find_or_assign_player(const SDL_JoystickID gamepad_id)
{
	for (auto& player : players) {
		if (player.gamepad_id == gamepad_id) {
			return &player;
		}
	}
	for (auto& player : players) {
		if (player.gamepad_id == 0) {
			player.gamepad_id = gamepad_id;
			return &player;
		}
	}
	return nullptr;
}

static void remove_gamepad(const SDL_JoystickID gamepad_id)
{
	for (auto& player : players) {
		if (player.gamepad_id == gamepad_id) {
			release(player);
			player.gamepad_id = 0;
		}
	}
}

static std::optional<Direction> to_dpad_direction(const Uint8 sdl_button)
{
	switch (sdl_button) {
	case SDL_GAMEPAD_BUTTON_DPAD_LEFT: return Direction::Left;
	case SDL_GAMEPAD_BUTTON_DPAD_RIGHT: return Direction::Right;
	case SDL_GAMEPAD_BUTTON_DPAD_UP: return Direction::Up;
	case SDL_GAMEPAD_BUTTON_DPAD_DOWN: return Direction::Down;
	default: return {};
	}
}

static void handle_dpad(Player& player, const Direction direction, const bool is_pressed)
{
	const auto& action =
	        player.directionals[std::to_underlying(Directional::Dpad)].action;
	if (action.type == ActionType::Buttons) {
		const auto button = std::to_underlying(Button::DpadLeft) +
		                    std::to_underlying(direction);
		set_button(player, static_cast<Button>(button), is_pressed);
		return;
	}
	auto& dpad_down                          = player.dpad_down;
	dpad_down[std::to_underlying(direction)] = is_pressed;

	auto axis = [&](const Direction negative, const Direction positive) {
		return (dpad_down[std::to_underlying(positive)] ? 1.0f : 0.0f) -
		       (dpad_down[std::to_underlying(negative)] ? 1.0f : 0.0f);
	};
	update_directional(player,
	                   Directional::Dpad,
	                   axis(Direction::Left, Direction::Right),
	                   axis(Direction::Up, Direction::Down));
}

static std::optional<Button> to_button(const Uint8 sdl_button)
{
	switch (sdl_button) {
	case SDL_GAMEPAD_BUTTON_SOUTH: return Button::A;
	case SDL_GAMEPAD_BUTTON_EAST: return Button::B;
	case SDL_GAMEPAD_BUTTON_WEST: return Button::X;
	case SDL_GAMEPAD_BUTTON_NORTH: return Button::Y;
	case SDL_GAMEPAD_BUTTON_LEFT_SHOULDER: return Button::LeftShoulder;
	case SDL_GAMEPAD_BUTTON_RIGHT_SHOULDER: return Button::RightShoulder;
	case SDL_GAMEPAD_BUTTON_BACK: return Button::Back;
	case SDL_GAMEPAD_BUTTON_START: return Button::Start;
	case SDL_GAMEPAD_BUTTON_LEFT_STICK: return Button::LeftStickClick;
	case SDL_GAMEPAD_BUTTON_RIGHT_STICK: return Button::RightStickClick;
	default: return {};
	}
}

// Radial dead zone: avoids axis-snapping near horizontal/vertical axes while
// rescaling movement smoothly from 0 at the dead zone edge to 1 at full tilt
static std::pair<float, float> apply_radial_dead_zone(const float x, const float y)
{
	const auto magnitude = std::hypot(x, y);
	if (magnitude < StickDeadZone) {
		return {0.0f, 0.0f};
	}
	const auto rescaled = std::min((magnitude - StickDeadZone) /
	                                       (1.0f - StickDeadZone),
	                               1.0f);
	const auto scale = rescaled / magnitude;
	return {x * scale, y * scale};
}

static void handle_axis(const SDL_GamepadAxisEvent& event)
{
	auto* player = find_or_assign_player(event.which);
	if (!player) {
		return;
	}
	auto& axis_positions = player->axis_positions;

	const auto position = std::clamp(
	        static_cast<float>(event.value) /
	                static_cast<float>(SDL_JOYSTICK_AXIS_MAX),
	        -1.0f,
	        1.0f);

	if (event.axis == SDL_GAMEPAD_AXIS_LEFT_TRIGGER ||
	    event.axis == SDL_GAMEPAD_AXIS_RIGHT_TRIGGER) {
		update_trigger(*player,
		               (event.axis == SDL_GAMEPAD_AXIS_LEFT_TRIGGER) ? 0 : 1,
		               position);
		return;
	}
	if (event.axis >= axis_positions.size()) {
		return;
	}
	axis_positions[event.axis] = position;

	if (event.axis == SDL_GAMEPAD_AXIS_LEFTX ||
	    event.axis == SDL_GAMEPAD_AXIS_LEFTY) {
		const auto [dx, dy] = apply_radial_dead_zone(
		        axis_positions[SDL_GAMEPAD_AXIS_LEFTX],
		        axis_positions[SDL_GAMEPAD_AXIS_LEFTY]);
		update_directional(*player, Directional::LeftStick, dx, dy);
	} else if (event.axis == SDL_GAMEPAD_AXIS_RIGHTX ||
	           event.axis == SDL_GAMEPAD_AXIS_RIGHTY) {
		const auto [dx, dy] = apply_radial_dead_zone(
		        axis_positions[SDL_GAMEPAD_AXIS_RIGHTX],
		        axis_positions[SDL_GAMEPAD_AXIS_RIGHTY]);
		update_directional(*player, Directional::RightStick, dx, dy);
	}
}

void Init()
{
	tick_event_type = SDL_RegisterEvents(1);
	LoadBindings();
}

bool HandleEvent(const SDL_Event& event)
{
	if (has_valid_tick_event() && event.type == tick_event_type) {
		move_mouse();
		repeat_triggers();
		return true;
	}

	switch (event.type) {
	case SDL_EVENT_WINDOW_FOCUS_LOST: ReleaseAll(); return false;

	case SDL_EVENT_GAMEPAD_ADDED:
		find_or_assign_player(event.gdevice.which);
		return false;

	case SDL_EVENT_GAMEPAD_REMOVED:
		remove_gamepad(event.gdevice.which);
		return false;

	case SDL_EVENT_GAMEPAD_BUTTON_DOWN:
	case SDL_EVENT_GAMEPAD_BUTTON_UP: {
		if (use_joystick) {
			return false;
		}
		const auto is_pressed = event.gbutton.down;
		if (auto* player = find_or_assign_player(event.gbutton.which);
		    player) {
			if (const auto button = to_button(event.gbutton.button);
			    button) {
				set_button(*player, *button, is_pressed);
			} else if (const auto direction = to_dpad_direction(
			                   event.gbutton.button);
			           direction) {
				handle_dpad(*player, *direction, is_pressed);
			}
		}
		return false;
	}
	case SDL_EVENT_GAMEPAD_AXIS_MOTION:
		if (!use_joystick) {
			handle_axis(event.gaxis);
		}
		return true;

	default: return false;
	}
}

} // namespace Android::Controller
