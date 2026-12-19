// SPDX-FileCopyrightText:  2026-2026 The DOSBox Staging Team
// SPDX-License-Identifier: GPL-2.0-or-later

package io.github.sjpalicki.cdrive;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static org.hamcrest.Matchers.not;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class LauncherActivityTest {

    @Before
    public void setUp() {
        AppState.reset();
    }

    @Test
    public void firstStartAsksForTheDosboxFolder() {
        try (ActivityScenario<LauncherActivity> scenario =
                     ActivityScenario.launch(LauncherActivity.class)) {
            onView(withId(R.id.setup_view)).check(matches(isDisplayed()));
            onView(withId(R.id.choose_root_button)).check(matches(isDisplayed()));
            onView(withId(R.id.add_button)).check(matches(not(isDisplayed())));
            onView(withId(R.id.game_list)).check(matches(not(isDisplayed())));
        }
    }

    @Test
    public void survivesRecreation() {
        try (ActivityScenario<LauncherActivity> scenario =
                     ActivityScenario.launch(LauncherActivity.class)) {
            scenario.recreate();
            onView(withId(R.id.setup_view)).check(matches(isDisplayed()));
        }
    }
}
