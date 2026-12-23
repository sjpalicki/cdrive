// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.Context;
import android.content.res.Configuration;
import android.util.Log;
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

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

// Manages the in-app Light / Dark / Follow system theme preference (persisted
// to theme.cfg so both the launcher process and the :dosbox process stay in
// sync), Android 15 edge-to-edge inset handling, and Material context wrapping.
final class ThemeSettings {
    private static final String TAG = LogTags.CDRIVE;

    private static final String PREFS = "theme_settings";
    private static final String KEY_MODE = "night_mode";

    static final String FILE_NAME = "theme.cfg";
    private static final String KEY_PREFIX = "mode=";
    private static final String VALUE_SYSTEM = "system";
    private static final String VALUE_LIGHT = "light";
    private static final String VALUE_DARK = "dark";

    static final int MODE_SYSTEM = 0;
    static final int MODE_LIGHT = 1;
    static final int MODE_DARK = 2;

    private ThemeSettings() {}

    static int getMode(Context context) {
        final File file = new File(context.getFilesDir(), FILE_NAME);
        final int fromFile = readMode(file);
        if (fromFile >= 0) {
            return fromFile;
        }
        final int mode = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_MODE, MODE_SYSTEM);
        return sanitizeMode(mode);
    }

    static void setMode(Context context, int mode) {
        final int valid = sanitizeMode(mode);
        writeMode(new File(context.getFilesDir(), FILE_NAME), valid);
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_MODE, valid)
                .apply();
        applyMode(valid);
    }

    static int readMode(File file) {
        if (!file.isFile()) {
            return -1;
        }
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = reader.readLine()) != null) {
                final String trimmed = line.trim();
                if (trimmed.startsWith(KEY_PREFIX)) {
                    final String value = trimmed.substring(KEY_PREFIX.length()).trim();
                    if (VALUE_LIGHT.equals(value)) {
                        return MODE_LIGHT;
                    }
                    if (VALUE_DARK.equals(value)) {
                        return MODE_DARK;
                    }
                    if (VALUE_SYSTEM.equals(value)) {
                        return MODE_SYSTEM;
                    }
                }
            }
        } catch (IOException e) {
            Log.w(TAG, "Cannot read " + FILE_NAME, e);
        }
        return -1;
    }

    static void writeMode(File file, int mode) {
        final int valid = sanitizeMode(mode);
        final String value = (valid == MODE_LIGHT) ? VALUE_LIGHT
                : (valid == MODE_DARK) ? VALUE_DARK : VALUE_SYSTEM;
        final byte[] data = (KEY_PREFIX + value + "\n").getBytes(StandardCharsets.UTF_8);
        try {
            IoUtils.copyToFileAtomically(() -> new ByteArrayInputStream(data), file);
        } catch (IOException e) {
            Log.e(TAG, "Cannot save " + FILE_NAME, e);
        }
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

    // Wraps a non-Material context (like SDLActivity in :dosbox) with the app's
    // Material 3 theme, explicit Light/Dark override, and Dynamic Colors so
    // in-game dialogs and overlays match the launcher.
    static Context wrapMaterialContext(Context context) {
        final int mode = getMode(context);
        Context base = context;
        if (mode == MODE_LIGHT || mode == MODE_DARK) {
            final Configuration config = new Configuration(
                    context.getResources().getConfiguration());
            final int nightFlag = (mode == MODE_DARK)
                    ? Configuration.UI_MODE_NIGHT_YES
                    : Configuration.UI_MODE_NIGHT_NO;
            config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | nightFlag;
            base = context.createConfigurationContext(config);
        }
        return DynamicColors.wrapContextIfAvailable(
                new ContextThemeWrapper(base, R.style.LauncherTheme));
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

    private static int sanitizeMode(int mode) {
        return (mode == MODE_LIGHT || mode == MODE_DARK) ? mode : MODE_SYSTEM;
    }

    private static void applyMode(int mode) {
        AppCompatDelegate.setDefaultNightMode(toNightMode(mode));
    }
}
