// SPDX-FileCopyrightText:  2026-2026 The DOSBox Staging Team
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.ContextThemeWrapper;
import android.view.InputDevice;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import androidx.appcompat.app.AlertDialog;

import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.color.DynamicColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.libsdl.app.SDLActivity;

// Runs the emulator. Started by LauncherActivity with the DOSBox command line
// arguments for the application to run.
public class DosboxActivity extends SDLActivity {

    public static final String EXTRA_ARGUMENTS = "arguments";

    // Content URIs of the folders DOSBox can reach as "/saf/<index>"
    public static final String EXTRA_SAF_ROOTS = "saf_roots";

    // Must match `Android::MenuAction` in src/platform/android/android.cpp
    private static final int MENU_SHOW_KEYBOARD = 0;
    private static final int MENU_OPEN_MAPPER = 1;
    private static final int MENU_TOGGLE_PAUSE = 2;
    private static final int MENU_QUIT = 3;
    private static final int MENU_RELOAD_SETTINGS = 4;

    // Handled here rather than in native code
    private static final int MENU_CONTROLLER = 100;
    private static final int MENU_QUIT_APP = 101;

    // Closes the launcher too once DOSBox has shut down
    private boolean quitApp = false;

    private AlertDialog menuDialog;
    private PcKeyboardView keyboard;

    // Menu actions for the emulator run once its window has focus again, so
    // they reach it after the dialog has closed
    private static final int NO_MENU_ACTION = -1;
    private int pendingMenuAction = NO_MENU_ACTION;
    private static final long MENU_ACTION_DELAY_MS = 300;

    private static final int MENU_TOP_PADDING_DP = 8;

    public static native void nativeMenuAction(int action);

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
                // Give the closing dialog time to release the input method
                final int action = pendingMenuAction;
                pendingMenuAction = NO_MENU_ACTION;
                getWindow().getDecorView().postDelayed(
                        () -> nativeMenuAction(action), MENU_ACTION_DELAY_MS);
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
            if (menuDialog != null && menuDialog.isShowing()) {
                return;
            }
            // Material styling to match the launcher
            final Context themed = DynamicColors.wrapContextIfAvailable(
                    new ContextThemeWrapper(this, R.style.LauncherTheme));
            final LinearLayout items = new LinearLayout(themed);
            items.setOrientation(LinearLayout.VERTICAL);
            items.setPadding(0, dp(MENU_TOP_PADDING_DP), 0, 0);

            final boolean isKeyboardShown = keyboard != null && keyboard.isOpen();
            addMenuRow(items, R.drawable.ic_keyboard,
                       isKeyboardShown ? R.string.menu_hide_keyboard : R.string.menu_keyboard,
                       MENU_SHOW_KEYBOARD);
            addMenuRow(items, R.drawable.ic_pause, R.string.menu_pause, MENU_TOGGLE_PAUSE);
            if (isControllerConnected()) {
                addMenuRow(items, R.drawable.ic_gamepad, R.string.menu_controller,
                           MENU_CONTROLLER);
            }
            addMenuRow(items, R.drawable.ic_tune, R.string.menu_mapper_advanced,
                       MENU_OPEN_MAPPER);
            addMenuRow(items, R.drawable.ic_home, R.string.menu_back_to_library, MENU_QUIT);
            addMenuRow(items, R.drawable.ic_power, R.string.menu_quit_app, MENU_QUIT_APP);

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

    private void addMenuRow(LinearLayout parent, int iconRes, int titleRes, int action) {
        SettingRows.addRow(parent, iconRes, getString(titleRes), null, v -> {
            menuDialog.dismiss();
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

    public void showKeyboard() {
        runOnUiThread(() -> {
            if (keyboard != null) {
                keyboard.show();
            }
        });
    }

    private void onMenuAction(int action) {
        if (action == MENU_SHOW_KEYBOARD) {
            toggleKeyboard();
            return;
        }
        if (action == MENU_CONTROLLER) {
            startActivity(new Intent(this, ControllerActivity.class));
            return;
        }
        if (action == MENU_QUIT_APP) {
            quitApp = true;
            action = MENU_QUIT;
        }
        pendingMenuAction = action;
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
    protected void onDestroy() {
        super.onDestroy();

        // The emulator's global state can't be reinitialised within the
        // same process, so end it once the emulator has shut down. DOSBox
        // runs in its own process, so the launcher stays open.
        if (isFinishing()) {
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
