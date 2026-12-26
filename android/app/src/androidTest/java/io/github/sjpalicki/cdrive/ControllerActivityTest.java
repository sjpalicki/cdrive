// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.action.ViewActions.scrollTo;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.hasChildCount;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.hamcrest.Matchers.not;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Intent;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.google.android.material.appbar.MaterialToolbar;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class ControllerActivityTest {

    @Before
    public void setUp() {
        AppState.reset();
    }

    // The d-pad's four directions are listed only when it acts as buttons
    private static final int NUM_LISTED_INPUTS = countDefaultListedInputs();

    private static int countDefaultListedInputs() {
        int count = 0;
        for (ControllerBindings.Input input : ControllerBindings.INPUTS) {
            if (!input.isDpadButton()) {
                ++count;
            }
        }
        return count;
    }

    @Test
    public void listsEveryInputForBothPlayers() {
        try (ActivityScenario<ControllerActivity> scenario =
                     ActivityScenario.launch(ControllerActivity.class)) {
            onView(withId(R.id.binding_list))
                    .check(matches(hasChildCount(NUM_LISTED_INPUTS)));
            onView(withId(R.id.player2_button)).perform(scrollTo(), click());
            onView(withId(R.id.binding_list))
                    .check(matches(hasChildCount(NUM_LISTED_INPUTS)));
        }
    }

    @Test
    public void joystickModeIsSaved() {
        assertFalse(ControllerBindings.load(AppState.context()).usesJoystick());
        try (ActivityScenario<ControllerActivity> scenario =
                     ActivityScenario.launch(ControllerActivity.class)) {
            onView(withId(R.id.joystick_switch)).perform(scrollTo(), click());
        }
        assertTrue(ControllerBindings.load(AppState.context()).usesJoystick());
    }

    @Test
    public void bindingsSurviveSavingAndLoading() {
        final ControllerBindings bindings = ControllerBindings.defaults();
        bindings.set(ControllerBindings.PLAYER2, ControllerBindings.INPUTS[0],
                     ControllerBindings.keyAction("f10"));
        bindings.setMouseSpeed(60);
        bindings.save(AppState.context());

        final ControllerBindings loaded = ControllerBindings.load(AppState.context());
        assertEquals("key:f10",
                     loaded.get(ControllerBindings.PLAYER2, ControllerBindings.INPUTS[0]));
        assertEquals(60, loaded.mouseSpeed());
    }

    @Test
    public void dpadSeparateButtonsShowsAllDirectionRows() {
        try (ActivityScenario<ControllerActivity> scenario =
                     ActivityScenario.launch(ControllerActivity.class)) {
            onView(withText(R.string.input_dpad)).perform(scrollTo(), click());
            AppState.selectDialogItem(R.string.action_separate_buttons);
            onView(withId(R.id.binding_list))
                    .inRoot(not(isDialog()))
                    .check(matches(hasChildCount(ControllerBindings.INPUTS.length)));
        }
        assertEquals(ControllerBindings.SEPARATE_BUTTONS,
                     ControllerBindings.load(AppState.context())
                             .get(ControllerBindings.PLAYER1, ControllerBindings.DPAD));
    }

    @Test
    public void resetConfirmationRestoresDefaults() {
        final ControllerBindings modified = ControllerBindings.defaults();
        modified.set(ControllerBindings.PLAYER1, ControllerBindings.INPUTS[0],
                     ControllerBindings.keyAction("f10"));
        modified.setMouseSpeed(60);
        modified.save(AppState.context());

        try (ActivityScenario<ControllerActivity> scenario =
                     ActivityScenario.launch(ControllerActivity.class)) {
            scenario.onActivity(activity -> {
                final MaterialToolbar toolbar = activity.findViewById(R.id.toolbar);
                toolbar.showOverflowMenu();
            });
            onView(withText(R.string.controller_reset)).perform(click());
            onView(withText(R.string.controller_reset_title)).check(matches(isDisplayed()));
            onView(withId(android.R.id.button1)).perform(click());
        }

        final ControllerBindings restored = ControllerBindings.load(AppState.context());
        assertEquals(ControllerBindings.DEFAULT_MOUSE_SPEED, restored.mouseSpeed());
        assertEquals(ControllerBindings.defaults().get(
                             ControllerBindings.PLAYER1, ControllerBindings.INPUTS[0]),
                     restored.get(ControllerBindings.PLAYER1, ControllerBindings.INPUTS[0]));
    }

    @Test
    public void profileIntentShowsProfileSubtitle() {
        final Intent intent = new Intent(AppState.context(), ControllerActivity.class)
                .putExtra(ControllerActivity.EXTRA_PROFILE_URI,
                          "content://com.android.externalstorage.documents/document/primary%3ACDrive%2FConfig%2Fdoom.cfg")
                .putExtra(ControllerActivity.EXTRA_PROFILE_NAME, "DOOM");
        try (ActivityScenario<ControllerActivity> scenario = ActivityScenario.launch(intent)) {
            final String expectedSubtitle = AppState.context()
                    .getString(R.string.controller_profile_subtitle, "DOOM");
            onView(withText(expectedSubtitle)).check(matches(isDisplayed()));
        }
    }
}
