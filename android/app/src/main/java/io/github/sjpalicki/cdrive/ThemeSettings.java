// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.ComponentActivity;
import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.color.DynamicColors;

// Manages the in-app Light / Dark / Follow system theme preference, Android 15
// edge-to-edge inset handling, and shared Material dynamic-color context wrapping.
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

    // Enables edge-to-edge on Android 15+ and pads the top bar, scrolling content,
    // and optional floating action button clear of system bars and display cutouts.
    static void enableEdgeToEdge(ComponentActivity activity, View appBar,
                                 View scrollContent, View fab) {
        EdgeToEdge.enable(activity);
        if (appBar != null) {
            final int origLeft = appBar.getPaddingLeft();
            final int origTop = appBar.getPaddingTop();
            final int origRight = appBar.getPaddingRight();
            final int origBottom = appBar.getPaddingBottom();
            ViewCompat.setOnApplyWindowInsetsListener(appBar, (v, windowInsets) -> {
                final Insets bars = windowInsets.getInsets(
                        WindowInsetsCompat.Type.systemBars()
                        | WindowInsetsCompat.Type.displayCutout());
                v.setPadding(origLeft + bars.left, origTop + bars.top,
                             origRight + bars.right, origBottom);
                return windowInsets;
            });
        }
        if (scrollContent != null) {
            final int origLeft = scrollContent.getPaddingLeft();
            final int origTop = scrollContent.getPaddingTop();
            final int origRight = scrollContent.getPaddingRight();
            final int origBottom = scrollContent.getPaddingBottom();
            ViewCompat.setOnApplyWindowInsetsListener(scrollContent, (v, windowInsets) -> {
                final Insets bars = windowInsets.getInsets(
                        WindowInsetsCompat.Type.systemBars()
                        | WindowInsetsCompat.Type.displayCutout());
                v.setPadding(origLeft + bars.left, origTop,
                             origRight + bars.right, origBottom + bars.bottom);
                return windowInsets;
            });
        }
        if (fab != null && fab.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
            final ViewGroup.MarginLayoutParams base =
                    (ViewGroup.MarginLayoutParams) fab.getLayoutParams();
            final int origBottom = base.bottomMargin;
            final int origRight = base.rightMargin;
            final int origLeft = base.leftMargin;
            ViewCompat.setOnApplyWindowInsetsListener(fab, (v, windowInsets) -> {
                final Insets bars = windowInsets.getInsets(
                        WindowInsetsCompat.Type.systemBars()
                        | WindowInsetsCompat.Type.displayCutout());
                final ViewGroup.MarginLayoutParams params =
                        (ViewGroup.MarginLayoutParams) v.getLayoutParams();
                params.bottomMargin = origBottom + bars.bottom;
                params.rightMargin = origRight + bars.right;
                params.leftMargin = origLeft + bars.left;
                v.setLayoutParams(params);
                return windowInsets;
            });
        }
    }

    private static void applyMode(int mode) {
        AppCompatDelegate.setDefaultNightMode(toNightMode(mode));
    }
}
