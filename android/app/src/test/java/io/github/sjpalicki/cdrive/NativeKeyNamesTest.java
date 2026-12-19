// SPDX-FileCopyrightText:  2026-2026 The DOSBox Staging Team
// SPDX-License-Identifier: GPL-2.0-or-later

package io.github.sjpalicki.cdrive;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// The key names the Java side sends must be ones the emulator knows; it looks
// them up in Android::Controller::ToKey() in controller.cpp, whose names this
// reads from the source
public class NativeKeyNamesTest {

    // Relative to the module's folder, where Gradle runs the unit tests
    private static final Path CONTROLLER_SOURCE =
            Paths.get("..", "..", "src", "platform", "android", "controller.cpp");

    private static final Set<String> nativeNames = new HashSet<>();

    @BeforeClass
    public static void readNativeNames() throws IOException {
        final String source = new String(Files.readAllBytes(CONTROLLER_SOURCE),
                                         StandardCharsets.UTF_8);
        final int start = source.indexOf("std::optional<KBD_KEYS> ToKey(");
        final int end = source.indexOf("\n}\n", start);
        assertTrue("ToKey() not found in " + CONTROLLER_SOURCE, start >= 0 && end > start);
        final String body = source.substring(start, end);

        // Named keys, and the keypad and function key names
        final Matcher literal = Pattern.compile("\"([a-z0-9]+)\"").matcher(body);
        while (literal.find()) {
            nativeNames.add(literal.group(1));
        }
        // Letters and digits are added one character at a time from strings
        for (char c = 'a'; c <= 'z'; ++c) {
            nativeNames.add(String.valueOf(c));
        }
        for (char c = '0'; c <= '9'; ++c) {
            nativeNames.add(String.valueOf(c));
        }
        assertTrue(nativeNames.contains("esc"));
        assertTrue(nativeNames.contains("kp0"));
        assertTrue(nativeNames.contains("f12"));
    }

    @Test
    public void bindableKeysAreKnownToTheEmulator() {
        for (ControllerBindings.Key key : ControllerBindings.KEYS) {
            assertTrue("controller.cpp doesn't know the key " + key.id,
                       nativeNames.contains(key.id));
        }
    }

    @Test
    public void onScreenKeyboardKeysAreKnownToTheEmulator() {
        final List<String> ids = PcKeyboardView.keyIds();
        assertFalse(ids.isEmpty());
        for (String id : ids) {
            assertTrue("controller.cpp doesn't know the key " + id, nativeNames.contains(id));
        }
    }

    @Test
    public void onScreenKeyboardKeysAreUniqueAndLocaleSafe() {
        final java.util.Locale previous = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR"));
            final List<String> ids = PcKeyboardView.keyIds();
            final Set<String> seen = new HashSet<>();
            for (String id : ids) {
                assertTrue("Duplicate keyboard key " + id, seen.add(id));
            }
            assertTrue(seen.contains("i"));
        } finally {
            java.util.Locale.setDefault(previous);
        }
    }
}
