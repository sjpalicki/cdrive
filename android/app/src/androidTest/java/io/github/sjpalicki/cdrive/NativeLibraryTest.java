// SPDX-FileCopyrightText:  2026-2026 The DOSBox Staging Team
// SPDX-License-Identifier: GPL-2.0-or-later

package io.github.sjpalicki.cdrive;

import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;

// Loading the native libraries resolves all their dependencies and runs
// SDL's JNI_OnLoad, which catches broken builds before a game is started
@RunWith(AndroidJUnit4.class)
public class NativeLibraryTest {

    @Test
    public void emulatorLibraryLoads() {
        System.loadLibrary("main");
    }

    @Test
    public void soundCanvasPluginIsInstalled() {
        // DOSBox loads the plugin by path (see link_bundled_plugins() in
        // android.cpp), which needs the native libraries extracted
        final String libraryDir = AppState.context().getApplicationInfo().nativeLibraryDir;
        assertTrue(new File(libraryDir, "libNuked-SC55.so").isFile());
        System.load(new File(libraryDir, "libNuked-SC55.so").getPath());
    }
}
