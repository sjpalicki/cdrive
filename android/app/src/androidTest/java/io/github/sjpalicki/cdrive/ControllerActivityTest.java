// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.action.ViewActions.scrollTo;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.hasChildCount;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;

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
}
