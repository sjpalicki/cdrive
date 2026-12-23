// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.action.ViewActions.scrollTo;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.hamcrest.Matchers.not;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class SettingsActivityTest {

    @Before
    public void setUp() {
        AppState.reset();
    }

    @Test
    public void showsTheSettings() {
        try (ActivityScenario<SettingsActivity> scenario =
                     ActivityScenario.launch(SettingsActivity.class)) {
            onView(withId(R.id.settings_list)).check(matches(isDisplayed()));
            onView(withText(R.string.settings_controller)).check(matches(isDisplayed()));
            onView(withText(R.string.settings_touch)).check(matches(isDisplayed()));
            onView(withText(R.string.no_folder_chosen)).check(matches(isDisplayed()));
        }
    }

    @Test
    public void choosingTabletModeSavesIt() {
        try (ActivityScenario<SettingsActivity> scenario =
                     ActivityScenario.launch(SettingsActivity.class)) {
            onView(withText(R.string.settings_touch)).perform(scrollTo(), click());
            AppState.selectDialogItem(R.string.touch_tablet_description);
            onView(withText(R.string.touch_tablet)).inRoot(not(isDialog()))
                    .check(matches(isDisplayed()));
        }
        assertTrue(TouchSettings.isTabletMode(AppState.context()));
    }

    @Test
    public void choosingDarkThemeSavesIt() {
        try (ActivityScenario<SettingsActivity> scenario =
                     ActivityScenario.launch(SettingsActivity.class)) {
            onView(withText(R.string.settings_theme)).perform(scrollTo(), click());
            AppState.selectDialogItem(R.string.theme_dark);
        }
        assertEquals(ThemeSettings.MODE_DARK, ThemeSettings.getMode(AppState.context()));
    }

    @Test
    public void choosingKeyboardOpacitySavesIt() {
        try (ActivityScenario<SettingsActivity> scenario =
                     ActivityScenario.launch(SettingsActivity.class)) {
            onView(withText(R.string.settings_keyboard)).perform(scrollTo(), click());
            AppState.selectDialogItem("70%");
            onView(withText(AppState.context().getString(R.string.settings_keyboard_opacity, 70)))
                    .inRoot(not(isDialog()))
                    .check(matches(isDisplayed()));
        }
        assertEquals(70, PcKeyboardView.opacity(AppState.context()));
    }

    @Test
    public void aboutDialogShowsNoticeAndLicenseButton() {
        try (ActivityScenario<SettingsActivity> scenario =
                     ActivityScenario.launch(SettingsActivity.class)) {
            onView(withText(R.string.settings_about_title)).perform(scrollTo(), click());
            onView(withText(R.string.about_message)).check(matches(isDisplayed()));
            onView(withText(R.string.about_license)).check(matches(isDisplayed()));
            onView(withText(R.string.about_source)).check(matches(isDisplayed()));
        }
    }
}
