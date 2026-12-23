// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.InputDevice;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.libsdl.app.SDLActivity;

// Runs the emulator. Started by LauncherActivity with the DOSBox command line
// arguments for the application to run.
public class DosboxActivity extends SDLActivity {

    public static final String EXTRA_ARGUMENTS = "arguments";

    // Content URIs of the folders DOSBox can reach as "/saf/<index>"
    public static final String EXTRA_SAF_ROOTS = "saf_roots";

    // Optional active application metadata for per-game controller profile editing
    public static final String EXTRA_GAME_NAME = "game_name";
    public static final String EXTRA_CONTROLLER_PROFILE_URI = "controller_profile_uri";

    // Must match `Android::MenuAction` in src/platform/android/android.cpp
    static final int MENU_OPEN_MAPPER = 1;
    static final int MENU_TOGGLE_PAUSE = 2;
    static final int MENU_QUIT = 3;
    static final int MENU_RELOAD_SETTINGS = 4;
    static final int MENU_TAKE_SCREENSHOT = 5;

    // Handled here rather than in native code
    private static final int MENU_TOGGLE_KEYBOARD = 100;
    private static final int MENU_CONTROLLER = 101;
    private static final int MENU_TOUCH_MODE = 102;
    private static final int MENU_KEYBOARD_OPACITY = 103;
    private static final int MENU_QUIT_APP = 104;

    private static final int TOUCHPAD_MODE_INDEX = 0;
    private static final int TABLET_MODE_INDEX = 1;
    private static final int NO_SELECTION = -1;

    // Closes the launcher too once DOSBox has shut down
    private boolean quitApp = false;

    private AlertDialog menuDialog;
    private PcKeyboardView keyboard;

    // Menu actions for the emulator run once its window has focus again, so
    // they reach it after the dialog has closed
    private static final int NO_MENU_ACTION = -1;
    private int pendingMenuAction = NO_MENU_ACTION;

    private static final int MENU_TOP_PADDING_DP = 8;

    public static native void nativeMenuAction(int action);

    public static native boolean nativeIsPaused();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        SafBridge.init(getApplicationContext(),
                       getIntent().getStringArrayExtra(EXTRA_SAF_ROOTS));
        super.onCreate(savedInstanceState);
        hideSystemBars();
        if (mLayout != null) {
            keyboard = PcKeyboardView.attach(mLayout);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (keyboard != null) {
            keyboard.refreshOpacity();
        }
        // The controller and settings screens may have changed the settings
        if (!mBrokenLibraries) {
            nativeMenuAction(MENU_RELOAD_SETTINGS);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // Dialogs and swipes from the screen edge bring the bars back
        if (hasFocus) {
            hideSystemBars();
            if (pendingMenuAction != NO_MENU_ACTION) {
                final int action = pendingMenuAction;
                pendingMenuAction = NO_MENU_ACTION;
                getWindow().getDecorView().post(() -> {
                    if (!mBrokenLibraries) {
                        nativeMenuAction(action);
                    }
                });
            }
        }
    }

    // Immersive mode: the status and navigation bars stay hidden and only
    // appear for a moment after a swipe from the screen edge
    private void hideSystemBars() {
        final WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        controller.setSystemBarsBehavior(
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        controller.hide(WindowInsetsCompat.Type.systemBars());
    }

    @Override
    protected String[] getLibraries() {
        // SDL is linked statically into libmain.so
        return new String[] {"main"};
    }

    @Override
    protected String[] getArguments() {
        final String[] arguments = getIntent().getStringArrayExtra(EXTRA_ARGUMENTS);
        return (arguments != null) ? arguments : new String[0];
    }

    // Called from native code when the back button or the controller's
    // Select + Start combo is pressed
    public void showMenu() {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed() || (menuDialog != null && menuDialog.isShowing())) {
                return;
            }
            final Context themed = ThemeSettings.wrapMaterialContext(this);
            final LinearLayout items = new LinearLayout(themed);
            items.setOrientation(LinearLayout.VERTICAL);
            items.setPadding(0, dp(MENU_TOP_PADDING_DP), 0, 0);

            final boolean isKeyboardShown = keyboard != null && keyboard.isOpen();
            addMenuRow(items, R.drawable.ic_keyboard,
                       isKeyboardShown ? R.string.menu_hide_keyboard : R.string.menu_keyboard,
                       null, MENU_TOGGLE_KEYBOARD);

            final boolean isPaused = !mBrokenLibraries && nativeIsPaused();
            addMenuRow(items,
                       isPaused ? R.drawable.ic_play : R.drawable.ic_pause,
                       isPaused ? R.string.menu_resume : R.string.menu_pause,
                       null, MENU_TOGGLE_PAUSE);

            addMenuRow(items, R.drawable.ic_camera, R.string.menu_screenshot,
                       null, MENU_TAKE_SCREENSHOT);

            if (isControllerConnected()) {
                addMenuRow(items, R.drawable.ic_gamepad, R.string.menu_controller,
                           null, MENU_CONTROLLER);
            }

            addMenuRow(items, R.drawable.ic_touch, R.string.settings_touch,
                       getString(TouchSettings.isTabletMode(this)
                               ? R.string.touch_tablet
                               : R.string.touch_touchpad),
                       MENU_TOUCH_MODE);

            addMenuRow(items, R.drawable.ic_keyboard, R.string.settings_keyboard_opacity_title,
                       getString(R.string.settings_keyboard_opacity, PcKeyboardView.opacity(this)),
                       MENU_KEYBOARD_OPACITY);

            addMenuRow(items, R.drawable.ic_tune, R.string.menu_mapper_advanced,
                       null, MENU_OPEN_MAPPER);
            addMenuRow(items, R.drawable.ic_home, R.string.menu_back_to_library,
                       null, MENU_QUIT);
            addMenuRow(items, R.drawable.ic_power, R.string.menu_quit_app,
                       null, MENU_QUIT_APP);

            final ScrollView scroll = new ScrollView(themed);
            scroll.addView(items);
            menuDialog = new MaterialAlertDialogBuilder(themed)
                    .setTitle(R.string.app_name)
                    .setView(scroll)
                    .setNegativeButton(R.string.menu_close, null)
                    .create();
            menuDialog.show();
        });
    }

    private void addMenuRow(LinearLayout parent, int iconRes, int titleRes, CharSequence summary,
                            int action) {
        SettingRows.addRow(parent, iconRes, getString(titleRes), summary, v -> {
            if (menuDialog != null) {
                menuDialog.dismiss();
            }
            onMenuAction(action);
        });
    }

    // Called from native code too (the three-finger tap)
    public void toggleKeyboard() {
        runOnUiThread(() -> {
            if (keyboard != null) {
                keyboard.toggle();
            }
        });
    }

    private void onMenuAction(int action) {
        if (action == MENU_TOGGLE_KEYBOARD) {
            toggleKeyboard();
            return;
        }
        if (action == MENU_CONTROLLER) {
            final Intent intent = new Intent(this, ControllerActivity.class);
            final String profileUri = getIntent().getStringExtra(EXTRA_CONTROLLER_PROFILE_URI);
            if (profileUri != null && !profileUri.isEmpty()) {
                intent.putExtra(ControllerActivity.EXTRA_PROFILE_URI, profileUri);
                intent.putExtra(ControllerActivity.EXTRA_PROFILE_NAME,
                                getIntent().getStringExtra(EXTRA_GAME_NAME));
            }
            startActivity(intent);
            return;
        }
        if (action == MENU_TOUCH_MODE) {
            showTouchModeDialog();
            return;
        }
        if (action == MENU_KEYBOARD_OPACITY) {
            showKeyboardOpacityDialog();
            return;
        }
        if (action == MENU_TAKE_SCREENSHOT) {
            Toast.makeText(this, R.string.menu_screenshot_saved, Toast.LENGTH_SHORT).show();
            pendingMenuAction = MENU_TAKE_SCREENSHOT;
            return;
        }
        if (action == MENU_QUIT_APP) {
            quitApp = true;
            action = MENU_QUIT;
        }
        pendingMenuAction = action;
    }

    private void showTouchModeDialog() {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        final Context themed = ThemeSettings.wrapMaterialContext(this);
        final String[] labels = {
            getString(R.string.touch_touchpad_description),
            getString(R.string.touch_tablet_description),
        };
        final int checked = TouchSettings.isTabletMode(this) ? TABLET_MODE_INDEX
                                                             : TOUCHPAD_MODE_INDEX;
        Dialogs.showSingleChoice(themed, R.string.settings_touch, labels, checked, which -> {
            TouchSettings.setTabletMode(this, which == TABLET_MODE_INDEX);
            if (!mBrokenLibraries) {
                nativeMenuAction(MENU_RELOAD_SETTINGS);
            }
        });
    }

    private void showKeyboardOpacityDialog() {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        final Context themed = ThemeSettings.wrapMaterialContext(this);
        final int[] values = PcKeyboardView.OPACITY_CHOICES;
        final String[] labels = new String[values.length];
        int checked = NO_SELECTION;
        final int current = PcKeyboardView.opacity(this);
        for (int i = 0; i < values.length; ++i) {
            labels[i] = values[i] + "%";
            if (values[i] == current) {
                checked = i;
            }
        }
        Dialogs.showSingleChoice(themed, R.string.settings_keyboard_opacity_title, labels, checked,
                                 which -> {
            PcKeyboardView.setOpacity(this, values[which]);
            if (keyboard != null) {
                keyboard.refreshOpacity();
            }
        });
    }

    // The built-in controller of a handheld counts too
    private static boolean isControllerConnected() {
        for (int id : InputDevice.getDeviceIds()) {
            final InputDevice device = InputDevice.getDevice(id);
            if (device == null || device.isVirtual()) {
                continue;
            }
            final int sources = device.getSources();
            if ((sources & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                    || (sources & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) {
                return true;
            }
        }
        return false;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    public void finish() {
        ControllerBindings.clearActive(this);
        super.finish();
    }

    @Override
    protected void onDestroy() {
        if (menuDialog != null && menuDialog.isShowing()) {
            menuDialog.dismiss();
        }
        super.onDestroy();

        // The emulator's global state can't be reinitialised within the
        // same process, so end it once the emulator has shut down. DOSBox
        // runs in its own process, so the launcher stays open.
        if (isFinishing()) {
            ControllerBindings.clearActive(this);
            if (quitApp) {
                startActivity(new Intent(this, LauncherActivity.class)
                        .putExtra(LauncherActivity.EXTRA_QUIT, true)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                                  | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            }
            System.exit(0);
        }
    }
}
