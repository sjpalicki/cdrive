// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom;

import android.content.Context;
import android.os.SystemClock;
import android.view.View;
import android.widget.ListAdapter;
import android.widget.ListView;

import androidx.appcompat.app.AppCompatDelegate;
import androidx.test.espresso.UiController;
import androidx.test.espresso.ViewAction;
import androidx.test.platform.app.InstrumentationRegistry;

import org.hamcrest.Matcher;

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
        "controller.cfg", "active_controller.cfg", "touch.cfg", "keyboard.cfg", "theme.cfg",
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

    // Selects a single-choice AlertDialog ListView item without relying on
    // synthetic touch timing (which slow CI emulators can misread as a long press).
    static void selectDialogItem(int labelRes) {
        selectDialogItem(context().getString(labelRes));
    }

    static void selectDialogItem(String label) {
        onView(isAssignableFrom(ListView.class)).inRoot(isDialog()).perform(new ViewAction() {
            @Override
            public Matcher<View> getConstraints() {
                return isAssignableFrom(ListView.class);
            }

            @Override
            public String getDescription() {
                return "select dialog item \"" + label + "\"";
            }

            @Override
            public void perform(UiController uiController, View view) {
                final ListView list = (ListView) view;
                final ListAdapter adapter = list.getAdapter();
                for (int i = 0; i < adapter.getCount(); ++i) {
                    if (label.equals(String.valueOf(adapter.getItem(i)))) {
                        final View child = list.getChildAt(i - list.getFirstVisiblePosition());
                        list.performItemClick(child, i, adapter.getItemId(i));
                        uiController.loopMainThreadUntilIdle();
                        return;
                    }
                }
                throw new AssertionError("Dialog item not found: " + label);
            }
        });
    }
}
