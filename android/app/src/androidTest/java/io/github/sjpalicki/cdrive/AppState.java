// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.Context;
import android.os.SystemClock;

import androidx.appcompat.app.AppCompatDelegate;
import androidx.test.platform.app.InstrumentationRegistry;

import java.io.File;
import java.util.function.BooleanSupplier;

// Puts the app back in the state of a fresh install, so the tests don't
// depend on each other
final class AppState {
    private static final String[] PREFS = {
        "dosbox_folder", "library", "launcher", "config_sync",
        "keyboard_settings", "keyboard_state", "theme_settings",
    };
    private static final String[] FILES = {
        "controller.cfg", "active_controller.cfg", "touch.cfg", "keyboard.cfg",
    };
    private static final long POLL_INTERVAL_MS = 100L;

    private AppState() {}

    static Context context() {
        return InstrumentationRegistry.getInstrumentation().getTargetContext();
    }

    static void reset() {
        final Context context = context();
        for (String name : PREFS) {
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit();
        }
        for (String name : FILES) {
            new File(context.getFilesDir(), name).delete();
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync(
                () -> AppCompatDelegate.setDefaultNightMode(
                        AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM));
    }

    // Polls until the condition holds or timeoutMs elapses.
    static boolean waitUntil(long timeoutMs, BooleanSupplier condition) {
        final long deadline = SystemClock.uptimeMillis() + timeoutMs;
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            SystemClock.sleep(POLL_INTERVAL_MS);
        }
        return condition.getAsBoolean();
    }
}
