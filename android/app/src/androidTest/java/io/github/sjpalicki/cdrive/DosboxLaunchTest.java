// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.Intent;
import android.os.Build;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.util.Arrays;

// End-to-end smoke test for the native :dosbox process: verifies that
// libmain.so loads, bundled resources and Nuked-SC55.clap are wired up,
// DOSBox starts, writes its default primary config, exits cleanly, and
// clears active_controller.cfg on shutdown.
@RunWith(AndroidJUnit4.class)
public class DosboxLaunchTest {

    private static final long RESOURCE_EXTRACT_TIMEOUT_MS = 15_000L;
    private static final long DOSBOX_EXIT_TIMEOUT_MS = 45_000L;

    @Before
    public void setUp() {
        AppState.reset();
    }

    // Android 11's first-generation x86_64 ARM translator (libndk_translation)
    // raises SIGILL on NDK r28's baseline ARM64 audio resampling instructions;
    // real ARM64 Android 10-11 hardware and API 31+ emulators run full "-c exit".
    private static boolean isAndroid11X86Translator() {
        return Build.VERSION.SDK_INT <= Build.VERSION_CODES.R
                && Arrays.asList(Build.SUPPORTED_ABIS).contains("x86_64");
    }

    @Test
    public void launchesDosboxCreatesConfigAndExitsCleanly() {
        final Context context = AppState.context();
        final File filesDir = context.getFilesDir();

        // Ensure bundled resources (shaders, fonts, layouts) finish extracting just as in normal use
        final File shadersDir = new File(filesDir, "data/dosbox-staging/shaders");
        try (ActivityScenario<LauncherActivity> launcher =
                     ActivityScenario.launch(LauncherActivity.class)) {
            assertTrue("Bundled resources were not extracted in time",
                       AppState.waitUntil(RESOURCE_EXTRACT_TIMEOUT_MS,
                               () -> context.getSharedPreferences("launcher", Context.MODE_PRIVATE)
                                               .getLong("resources_version", 0) != 0
                                       && shadersDir.isDirectory()));
        }

        final File primaryConfig = new File(filesDir, "config/dosbox/dosbox-staging.conf");
        final File pluginLink = new File(filesDir, "data/dosbox-staging/plugins/Nuked-SC55.clap");
        final File activeProfile = new File(filesDir, ControllerBindings.ACTIVE_FILE_NAME);
        primaryConfig.delete();
        pluginLink.delete();

        // Seed an active per-game controller profile so we can verify DosboxActivity clears it
        ControllerBindings.defaults().saveActive(context);
        assertTrue(activeProfile.isFile());

        final String[] args = isAndroid11X86Translator()
                ? new String[] {"--version"}
                : new String[] {"-c", "exit"};
        final Intent intent = new Intent(context, DosboxActivity.class)
                .putExtra(DosboxActivity.EXTRA_ARGUMENTS, args)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);

        final boolean completed = AppState.waitUntil(
                DOSBOX_EXIT_TIMEOUT_MS,
                () -> primaryConfig.isFile() && primaryConfig.length() > 0
                        && pluginLink.exists()
                        && !activeProfile.exists());

        assertTrue("Primary config should be created and non-empty",
                   primaryConfig.isFile() && primaryConfig.length() > 0);
        assertTrue("Nuked-SC55.clap plugin link should exist and resolve",
                   pluginLink.exists());
        assertFalse("active_controller.cfg should be cleared when DosboxActivity finishes",
                    activeProfile.exists());
        assertTrue("DosboxActivity should complete startup and exit within timeout", completed);
    }
}
