// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.action.ViewActions.closeSoftKeyboard;
import static androidx.test.espresso.action.ViewActions.replaceText;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.hamcrest.Matchers.not;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.List;

@RunWith(AndroidJUnit4.class)
public class LauncherActivityTest {

    private static final String TEST_ROOT_URI =
            "content://com.android.externalstorage.documents/tree/primary%3ACDrive";
    private static final String TEST_GAME_URI =
            "content://com.android.externalstorage.documents/tree/primary%3ACDrive%2FApplications%2FDOOM";

    @Before
    public void setUp() {
        AppState.reset();
    }

    private static void seedFolderAndGame() {
        final Context context = AppState.context();
        context.getSharedPreferences("dosbox_folder", Context.MODE_PRIVATE)
                .edit()
                .putString("tree_uri", TEST_ROOT_URI)
                .commit();
        final GameEntry game = new GameEntry();
        game.name = "DOOM";
        game.folderUri = TEST_GAME_URI;
        new GameLibrary(context).put(game);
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

    @Test
    public void showsLibraryWhenFolderIsConfigured() {
        seedFolderAndGame();
        try (ActivityScenario<LauncherActivity> scenario =
                     ActivityScenario.launch(LauncherActivity.class)) {
            onView(withId(R.id.setup_view)).check(matches(not(isDisplayed())));
            onView(withId(R.id.add_button)).check(matches(isDisplayed()));
            onView(withId(R.id.game_list)).check(matches(isDisplayed()));
            onView(withText("DOOM")).check(matches(isDisplayed()));
        }
    }

    @Test
    public void newDialogRequiresNameAndFolder() {
        seedFolderAndGame();
        try (ActivityScenario<LauncherActivity> scenario =
                     ActivityScenario.launch(LauncherActivity.class)) {
            onView(withId(R.id.add_button)).perform(click());
            onView(withText(R.string.save)).inRoot(isDialog()).perform(click());
            // Dialog remains open with the missing-name error displayed
            onView(withId(R.id.name_input)).inRoot(isDialog()).check(matches(isDisplayed()));
            onView(withText(R.string.missing_name)).inRoot(isDialog()).check(matches(isDisplayed()));
        }
    }

    @Test
    public void editDialogUpdatesGameName() {
        seedFolderAndGame();
        try (ActivityScenario<LauncherActivity> scenario =
                     ActivityScenario.launch(LauncherActivity.class)) {
            onView(withId(R.id.edit_button)).perform(click());
            onView(withId(R.id.name_input)).inRoot(isDialog())
                    .perform(replaceText("DOOM II"), closeSoftKeyboard());
            onView(withText(R.string.save)).inRoot(isDialog()).perform(click());
            onView(withText("DOOM II")).inRoot(not(isDialog())).check(matches(isDisplayed()));
        }
        final List<GameEntry> games = new GameLibrary(AppState.context()).getGames();
        assertEquals(1, games.size());
        assertEquals("DOOM II", games.get(0).name);
    }

    @Test
    public void deleteConfirmationRemovesGame() {
        seedFolderAndGame();
        try (ActivityScenario<LauncherActivity> scenario =
                     ActivityScenario.launch(LauncherActivity.class)) {
            onView(withId(R.id.edit_button)).perform(click());
            onView(withText(R.string.delete)).inRoot(isDialog()).perform(click());
            onView(withText(R.string.delete_game_title)).inRoot(isDialog())
                    .check(matches(isDisplayed()));
            onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click());
            onView(withId(R.id.empty_view)).inRoot(not(isDialog())).check(matches(isDisplayed()));
        }
        assertTrue(new GameLibrary(AppState.context()).getGames().isEmpty());
    }
}
