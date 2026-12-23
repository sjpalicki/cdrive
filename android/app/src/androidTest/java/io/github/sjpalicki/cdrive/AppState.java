// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.Context;

import androidx.test.platform.app.InstrumentationRegistry;

import java.io.File;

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
    }
}
