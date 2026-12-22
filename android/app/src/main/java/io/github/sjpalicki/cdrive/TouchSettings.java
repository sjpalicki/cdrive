// SPDX-FileCopyrightText:  2026-2026 The DOSBox Staging Team
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;

// How the touchscreen controls the mouse, kept in "touch.cfg" in the app's
// private storage, where the emulator reads it (see
// src/platform/android/touchpad.cpp)
final class TouchSettings {

    private static final String TAG = LogTags.DOSBOX;

    // Must match touchpad.cpp
    private static final String FILE_NAME = "touch.cfg";
    private static final String TABLET_MODE = "mode=tablet";
    private static final String TOUCHPAD_MODE = "mode=touchpad";

    private TouchSettings() {}

    static boolean isTabletMode(Context context) {
        final File file = new File(context.getFilesDir(), FILE_NAME);
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.equals(TABLET_MODE)) {
                    return true;
                }
            }
        } catch (IOException e) {
            // No file yet: touchpad mode
        }
        return false;
    }

    static void setTabletMode(Context context, boolean isTablet) {
        final File file = new File(context.getFilesDir(), FILE_NAME);
        try (FileWriter writer = new FileWriter(file)) {
            writer.write((isTablet ? TABLET_MODE : TOUCHPAD_MODE) + "\n");
        } catch (IOException e) {
            Log.e(TAG, "Cannot save the touch settings", e);
        }
    }
}
