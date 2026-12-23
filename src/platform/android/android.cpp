// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

#include "platform/android/android.h"

#include <array>
#include <atomic>
#include <cstdio>
#include <cstdlib>
#include <optional>
#include <string>
#include <string_view>
#include <thread>
#include <unordered_map>

#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <unistd.h>

#include <SDL3/SDL.h>

#include "capture/capture.h"
#include "dosbox.h"
#include "gui/common.h"
#include "gui/mapper.h"
#include "hardware/input/keyboard.h"
#include "misc/std_filesystem.h"
#include "platform/android/controller.h"
#include "platform/android/saf_fs.h"
#include "platform/android/touchpad.h"

#include "utils/checks.h"

CHECK_NARROWING();

namespace Android {

constexpr auto LogTag             = "DOSBox";
constexpr size_t LogBufferBytes   = 512;
constexpr size_t MaxLogLineBytes  = 4096;
constexpr Uint32 InvalidEventType = static_cast<Uint32>(-1);

// Must match the constants in DosboxActivity.java
enum class MenuAction {
	OpenMapper     = 1,
	TogglePause    = 2,
	Quit           = 3,

	// The emulator is back in front; the settings screens may have changed
	// the bindings and the touchscreen settings meanwhile
	ReloadSettings = 4,

	TakeScreenshot = 5,
};

static std::atomic<Uint32> menu_event_type = 0;

// Keys from the on-screen keyboard: the code is the key, data1 is non-null
// when pressed
static std::atomic<Uint32> key_event_type = 0;

struct MenuComboState {
	bool back  = false;
	bool start = false;
};

static std::unordered_map<SDL_JoystickID, MenuComboState> menu_combo_states = {};

static bool is_valid_user_event(const Uint32 event_type)
{
	return event_type != 0 && event_type != InvalidEventType;
}

static void* pack_pressed_flag(const bool is_pressed)
{
	static int pressed_sentinel = 0;
	return is_pressed ? static_cast<void*>(&pressed_sentinel) : nullptr;
}

// Android discards stdout and stderr, so forward them to logcat
static void redirect_output_to_logcat()
{
	std::array<int, 2> pipe_fds = {};
	if (pipe(pipe_fds.data()) != 0) {
		return;
	}
	setvbuf(stdout, nullptr, _IOLBF, 0);
	setvbuf(stderr, nullptr, _IONBF, 0);
	dup2(pipe_fds[1], STDOUT_FILENO);
	dup2(pipe_fds[1], STDERR_FILENO);
	close(pipe_fds[1]);

	const auto read_fd = pipe_fds[0];

	std::thread([read_fd] {
		std::string line                         = {};
		std::array<char, LogBufferBytes> buffer  = {};

		auto flush_line = [&] {
			__android_log_write(ANDROID_LOG_INFO, LogTag, line.c_str());
			line.clear();
		};

		ssize_t num_read = 0;
		while ((num_read = read(read_fd, buffer.data(), buffer.size())) > 0) {
			for (const auto c :
			     std::string_view(buffer.data(),
			                      static_cast<size_t>(num_read))) {
				if (c == '\n') {
					flush_line();
				} else {
					line += c;
					if (line.size() >= MaxLogLineBytes) {
						flush_line();
					}
				}
			}
		}
		if (!line.empty()) {
			flush_line();
		}
		close(read_fd);
	}).detach();
}

std::optional<std_fs::path> GetInternalStoragePath()
{
	const auto path = SDL_GetAndroidInternalStoragePath();
	if (!path) {
		return {};
	}
	return std_fs::path(path);
}

// Relative to the app's private storage; DOSBox appends "dosbox" to the
// config directory and "dosbox-staging" to the data directory (see
// `ConfigSync.java` and `LauncherActivity.java`)
constexpr auto ConfigDirName = "config";
constexpr auto DataDirName   = "data";

// Keeps the config in app-private storage and lets the resource lookup find
// the resources the launcher extracted there (see `LauncherActivity.java`).
static void set_up_directories()
{
	const auto base_dir = GetInternalStoragePath();
	if (!base_dir) {
		__android_log_write(ANDROID_LOG_ERROR, LogTag, SDL_GetError());
		return;
	}

	constexpr auto Overwrite = 1;
	setenv("HOME", base_dir->c_str(), Overwrite);
	setenv("XDG_CONFIG_HOME", (*base_dir / ConfigDirName).c_str(), Overwrite);
	setenv("XDG_DATA_HOME", (*base_dir / DataDirName).c_str(), Overwrite);

	// Apps start in "/". DOSBox shortens paths to relative ones where
	// that is shorter, which from "/" turns the "/saf/..." paths of picked
	// folders into "saf/...", and those are no longer recognised. From the
	// app's own folder, the absolute path is always the shortest.
	if (chdir(base_dir->c_str()) != 0) {
		__android_log_print(ANDROID_LOG_WARN,
		                    LogTag,
		                    "Cannot change to the directory '%s'",
		                    base_dir->c_str());
	}
}

// The bundled Nuked SC-55 plugin is installed next to this library as
// "libNuked-SC55.so"; the plugin lookup wants "Nuked-SC55.clap" in a plugins
// folder, so link it into the one in DOSBox's data folder
static void link_bundled_plugins()
{
	constexpr auto BundledPluginFileName = "libNuked-SC55.so";
	constexpr auto PluginFileName        = "Nuked-SC55.clap";

	Dl_info info = {};
	if (dladdr(reinterpret_cast<void*>(&link_bundled_plugins), &info) == 0 ||
	    !info.dli_fname) {
		return;
	}
	const auto library_dir = std_fs::path(info.dli_fname).parent_path();
	const auto plugin      = library_dir / BundledPluginFileName;

	const auto base_dir = GetInternalStoragePath();
	if (!base_dir) {
		return;
	}
	const auto plugins_dir = *base_dir / DataDirName / "dosbox-staging" / "plugins";
	const auto link = plugins_dir / PluginFileName;

	std::error_code ec = {};
	std_fs::remove(link, ec);
	if (!std_fs::exists(plugin, ec)) {
		return;
	}
	std_fs::create_directories(plugins_dir, ec);
	std_fs::create_symlink(plugin, link, ec);
	if (ec) {
		__android_log_print(ANDROID_LOG_WARN,
		                    LogTag,
		                    "Cannot link the Nuked SC-55 plugin: %s",
		                    ec.message().c_str());
	}
}

void Init()
{
	redirect_output_to_logcat();
	set_up_directories();
	link_bundled_plugins();
	Saf::Init();

	// The back button opens the in-app menu instead of closing the app
	SDL_SetHint(SDL_HINT_ANDROID_TRAP_BACK_BUTTON, "1");

	// Open game controllers as gamepads too, so the menu button combo
	// can be detected by button name
	SDL_InitSubSystem(SDL_INIT_GAMEPAD);

	menu_event_type.store(SDL_RegisterEvents(1));
	key_event_type.store(SDL_RegisterEvents(1));

	Touchpad::Init();
	Controller::Init();
}

// Calls a method without arguments of DosboxActivity
static void call_activity(const char* method_name)
{
	auto env      = static_cast<JNIEnv*>(SDL_GetAndroidJNIEnv());
	auto activity = static_cast<jobject>(SDL_GetAndroidActivity());
	if (!env || !activity) {
		return;
	}
	auto activity_class = env->GetObjectClass(activity);
	if (activity_class) {
		auto method_id = env->GetMethodID(activity_class, method_name, "()V");
		if (env->ExceptionCheck()) {
			env->ExceptionDescribe();
			env->ExceptionClear();
		} else if (method_id) {
			env->CallVoidMethod(activity, method_id);
			if (env->ExceptionCheck()) {
				env->ExceptionDescribe();
				env->ExceptionClear();
			}
		}
		env->DeleteLocalRef(activity_class);
	}
	env->DeleteLocalRef(activity);
}

static void show_menu()
{
	call_activity("showMenu");
}

// The emulator has a single window; it can be without keyboard focus right
// after a dialog closes
SDL_Window* GetWindow()
{
	if (auto window = SDL_GetKeyboardFocus(); window) {
		return window;
	}
	int num_windows = 0;
	auto windows    = SDL_GetWindows(&num_windows);
	auto window     = (windows && num_windows > 0) ? windows[0] : nullptr;
	SDL_free(windows);
	return window;
}

std::optional<WindowSize> GetWindowSize()
{
	const auto window = GetWindow();
	int width_px      = 0;
	int height_px     = 0;
	if (!window || !SDL_GetWindowSize(window, &width_px, &height_px)) {
		return {};
	}
	return WindowSize{static_cast<float>(width_px),
	                  static_cast<float>(height_px)};
}

void ToggleKeyboard()
{
	call_activity("toggleKeyboard");
}

static void handle_menu_action(const MenuAction action)
{
	switch (action) {
	case MenuAction::OpenMapper: MAPPER_Run(false); break;

	case MenuAction::TogglePause:
		if (DOSBOX_IsPaused() || DOSBOX_IsPauseRequested()) {
			DOSBOX_RequestUserResume();
		} else {
			DOSBOX_RequestUserPause();
		}
		break;

	case MenuAction::Quit: GFX_RequestExit(true); break;

	case MenuAction::ReloadSettings:
		Controller::LoadBindings();
		Touchpad::LoadSettings();
		break;

	case MenuAction::TakeScreenshot: CAPTURE_TakeScreenshot(); break;
	}
}

static void handle_gamepad_device(const SDL_GamepadDeviceEvent& event)
{
	if (event.type == SDL_EVENT_GAMEPAD_ADDED) {
		SDL_OpenGamepad(event.which);
	} else {
		menu_combo_states.erase(event.which);
		if (auto gamepad = SDL_GetGamepadFromID(event.which); gamepad) {
			SDL_CloseGamepad(gamepad);
		}
	}
}

// Pressing Back (Select) and Start together on the same controller opens the
// in-app menu. Returns true when the combo triggered and consumed this event.
static bool handle_menu_combo(const SDL_GamepadButtonEvent& event)
{
	const auto is_down = event.down;
	auto& state        = menu_combo_states[event.which];

	if (event.button == SDL_GAMEPAD_BUTTON_BACK) {
		state.back = is_down;
	} else if (event.button == SDL_GAMEPAD_BUTTON_START) {
		state.start = is_down;
	} else {
		return false;
	}
	if (is_down && state.back && state.start) {
		Controller::ReleaseAll();
		state = {};
		show_menu();
		return true;
	}
	return false;
}

// Input that waits in the event queue makes the mouse cursor stall and then
// jump, so a late event is worth knowing about
static void warn_if_late(const SDL_Event& event)
{
	constexpr Uint64 LateEventMs     = 250;
	constexpr Uint64 MinWarnPeriodMs = 1000;

	const auto now_ms   = SDL_GetTicks();
	const auto event_ms = SDL_NS_TO_MS(event.common.timestamp);
	if (now_ms < event_ms + LateEventMs) {
		return;
	}
	static Uint64 last_warned_ms = 0;
	if (now_ms - last_warned_ms >= MinWarnPeriodMs) {
		last_warned_ms = now_ms;
		LOG_WARNING("ANDROID: Input event %#x was handled %d ms late",
		            static_cast<unsigned int>(event.type),
		            static_cast<int>(now_ms - event_ms));
	}
}

bool HandleEvent(const SDL_Event& event)
{
	warn_if_late(event);

	const auto menu_type = menu_event_type.load();
	if (is_valid_user_event(menu_type) && event.type == menu_type) {
		handle_menu_action(static_cast<MenuAction>(event.user.code));
		return true;
	}
	const auto key_type = key_event_type.load();
	if (is_valid_user_event(key_type) && event.type == key_type) {
		KEYBOARD_AddKey(static_cast<KBD_KEYS>(event.user.code),
		                event.user.data1 != nullptr);
		return true;
	}

	if (event.type == SDL_EVENT_WINDOW_FOCUS_LOST) {
		menu_combo_states.clear();
	}

	// Check the Select+Start menu combo before controller bindings run so
	// the completing button does not leak its bound key into the game
	if ((event.type == SDL_EVENT_GAMEPAD_BUTTON_DOWN ||
	     event.type == SDL_EVENT_GAMEPAD_BUTTON_UP) &&
	    handle_menu_combo(event.gbutton)) {
		return true;
	}

	if (Touchpad::HandleEvent(event) || Controller::HandleEvent(event)) {
		return true;
	}

	switch (event.type) {
	case SDL_EVENT_KEY_DOWN:
	case SDL_EVENT_KEY_UP:
		if (event.key.scancode == SDL_SCANCODE_AC_BACK) {
			if (event.type == SDL_EVENT_KEY_DOWN && !event.key.repeat) {
				show_menu();
			}
			return true;
		}
		return false;

	case SDL_EVENT_GAMEPAD_ADDED:
	case SDL_EVENT_GAMEPAD_REMOVED:
		handle_gamepad_device(event.gdevice);
		// Let the mapper see device changes too
		return false;

	case SDL_EVENT_GAMEPAD_BUTTON_DOWN:
	case SDL_EVENT_GAMEPAD_BUTTON_UP: return true;

	default: return false;
	}
}

} // namespace Android

// Called from the in-app menu in DosboxActivity.java (on the UI thread)
extern "C" JNIEXPORT void JNICALL
Java_io_github_sjpalicki_cdrive_DosboxActivity_nativeMenuAction(JNIEnv*, jclass,
                                                                jint action)
{
	// The activity can resume before the emulator has started
	const auto event_type = Android::menu_event_type.load();
	if (!Android::is_valid_user_event(event_type)) {
		return;
	}
	SDL_Event event = {};
	event.type      = event_type;
	event.user.code = action;
	SDL_PushEvent(&event);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_sjpalicki_cdrive_DosboxActivity_nativeIsPaused(JNIEnv*, jclass)
{
	return (DOSBOX_IsPaused() || DOSBOX_IsPauseRequested()) ? JNI_TRUE
	                                                        : JNI_FALSE;
}

// Called from the on-screen keyboard in PcKeyboardView.java (on the UI
// thread) with a key name as in the controller bindings
extern "C" JNIEXPORT void JNICALL Java_io_github_sjpalicki_cdrive_PcKeyboardView_nativeKey(
        JNIEnv* env, jclass, jstring name, jboolean is_pressed)
{
	const auto event_type = Android::key_event_type.load();
	if (!Android::is_valid_user_event(event_type) || !name) {
		return;
	}
	const auto chars = env->GetStringUTFChars(name, nullptr);
	if (!chars) {
		return;
	}
	const auto key = Android::Controller::ToKey(chars);
	env->ReleaseStringUTFChars(name, chars);
	if (!key) {
		return;
	}
	SDL_Event event  = {};
	event.type       = event_type;
	event.user.code  = static_cast<Sint32>(*key);
	event.user.data1 = Android::pack_pressed_flag(is_pressed);
	SDL_PushEvent(&event);
}
