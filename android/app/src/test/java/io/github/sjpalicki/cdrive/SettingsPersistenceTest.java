// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import static org.junit.Assert.assertEquals;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

// Verifies cross-process config file persistence for theme.cfg and keyboard.cfg
public class SettingsPersistenceTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void themeModeRoundTripsThroughFile() {
        final File file = new File(tempFolder.getRoot(), ThemeSettings.FILE_NAME);
        assertEquals(-1, ThemeSettings.readMode(file));

        ThemeSettings.writeMode(file, ThemeSettings.MODE_DARK);
        assertEquals(ThemeSettings.MODE_DARK, ThemeSettings.readMode(file));

        ThemeSettings.writeMode(file, ThemeSettings.MODE_LIGHT);
        assertEquals(ThemeSettings.MODE_LIGHT, ThemeSettings.readMode(file));

        ThemeSettings.writeMode(file, ThemeSettings.MODE_SYSTEM);
        assertEquals(ThemeSettings.MODE_SYSTEM, ThemeSettings.readMode(file));
    }

    @Test
    public void invalidThemeModeFallsBackToSystem() throws IOException {
        final File file = new File(tempFolder.getRoot(), ThemeSettings.FILE_NAME);
        ThemeSettings.writeMode(file, 99);
        assertEquals(ThemeSettings.MODE_SYSTEM, ThemeSettings.readMode(file));

        Files.write(file.toPath(), "mode=unknown\n".getBytes(StandardCharsets.UTF_8));
        assertEquals(-1, ThemeSettings.readMode(file));
    }

    @Test
    public void keyboardOpacityRoundTripsAndClamps() throws IOException {
        final File file = new File(tempFolder.getRoot(), "keyboard.cfg");
        assertEquals(-1, PcKeyboardView.readOpacity(file));

        PcKeyboardView.writeOpacity(file, 70);
        assertEquals(70, PcKeyboardView.readOpacity(file));

        PcKeyboardView.writeOpacity(file, 5);
        assertEquals(10, PcKeyboardView.readOpacity(file));

        PcKeyboardView.writeOpacity(file, 250);
        assertEquals(100, PcKeyboardView.readOpacity(file));

        Files.write(file.toPath(), "opacity=notanumber\n".getBytes(StandardCharsets.UTF_8));
        assertEquals(-1, PcKeyboardView.readOpacity(file));
    }
}
