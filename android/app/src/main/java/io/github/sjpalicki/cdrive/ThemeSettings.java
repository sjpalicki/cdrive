// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.ContextThemeWrapper;

import androidx.appcompat.app.AppCompatDelegate;

import com.google.android.material.color.DynamicColors;

// Manages the in-app Light / Dark / Follow system theme preference and shared
// Material dynamic-color context wrapping for overlays in DosboxActivity.
final class ThemeSettings {
    private static final String PREFS = "theme_settings";
    private static final String KEY_MODE = "night_mode";

    static final int MODE_SYSTEM = 0;
    static final int MODE_LIGHT = 1;
    static final int MODE_DARK = 2;

    private ThemeSettings() {}

    static int getMode(Context context) {
        final SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        final int mode = prefs.getInt(KEY_MODE, MODE_SYSTEM);
        return (mode == MODE_LIGHT || mode == MODE_DARK) ? mode : MODE_SYSTEM;
    }

    static void setMode(Context context, int mode) {
        final int valid = (mode == MODE_LIGHT || mode == MODE_DARK) ? mode : MODE_SYSTEM;
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_MODE, valid)
                .apply();
        applyMode(valid);
    }

    static void apply(Context context) {
        applyMode(getMode(context));
    }

    static int toNightMode(int mode) {
        if (mode == MODE_LIGHT) {
            return AppCompatDelegate.MODE_NIGHT_NO;
        }
        if (mode == MODE_DARK) {
            return AppCompatDelegate.MODE_NIGHT_YES;
        }
        return AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
    }

    static int labelRes(int mode) {
        if (mode == MODE_LIGHT) {
            return R.string.theme_light;
        }
        if (mode == MODE_DARK) {
            return R.string.theme_dark;
        }
        return R.string.theme_system;
    }

    // Wraps a non-Material context (like SDLActivity) with the app's Material 3
    // theme and Dynamic Colors so dialogs and overlays match the launcher.
    static Context wrapMaterialContext(Context context) {
        return DynamicColors.wrapContextIfAvailable(
                new ContextThemeWrapper(context, R.style.LauncherTheme));
    }

    private static void applyMode(int mode) {
        AppCompatDelegate.setDefaultNightMode(toNightMode(mode));
    }
}
