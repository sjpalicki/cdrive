// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Verifies Java <-> C++ protocol parity against the native Android sources:
// key names, controller input IDs, in-game menu actions, and SafBridge constants.
public class NativeKeyNamesTest {

    // Relative to the module's folder, where Gradle runs the unit tests
    private static final Path ANDROID_NATIVE_DIR =
            Paths.get("..", "..", "src", "platform", "android");
    private static final Path CONTROLLER_SOURCE = ANDROID_NATIVE_DIR.resolve("controller.cpp");
    private static final Path ANDROID_SOURCE = ANDROID_NATIVE_DIR.resolve("android.cpp");
    private static final Path SAF_FS_SOURCE = ANDROID_NATIVE_DIR.resolve("saf_fs.cpp");

    private static String controllerSource;
    private static String androidSource;
    private static String safFsSource;
    private static final Set<String> nativeNames = new HashSet<>();

    @BeforeClass
    public static void readNativeSources() throws IOException {
        controllerSource = new String(Files.readAllBytes(CONTROLLER_SOURCE), StandardCharsets.UTF_8);
        androidSource = new String(Files.readAllBytes(ANDROID_SOURCE), StandardCharsets.UTF_8);
        safFsSource = new String(Files.readAllBytes(SAF_FS_SOURCE), StandardCharsets.UTF_8);

        final int start = controllerSource.indexOf("std::optional<KBD_KEYS> ToKey(");
        final int end = controllerSource.indexOf("\n}\n", start);
        assertTrue("ToKey() not found in " + CONTROLLER_SOURCE, start >= 0 && end > start);
        final String body = controllerSource.substring(start, end);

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

    private static Set<String> extractQuotedStringsFromArray(String source, String arrayName) {
        final int nameIndex = source.indexOf(arrayName);
        assertTrue(arrayName + " not found", nameIndex >= 0);
        final int openBrace = source.indexOf('{', nameIndex);
        final int closeBrace = source.indexOf('}', openBrace);
        assertTrue("Malformed array initializer for " + arrayName,
                   openBrace >= 0 && closeBrace > openBrace);
        final String block = source.substring(openBrace + 1, closeBrace);
        final Set<String> names = new HashSet<>();
        final Matcher matcher = Pattern.compile("\"([^\"]+)\"").matcher(block);
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }

    private static Map<String, Integer> extractEnumValues(String source, String enumHeader) {
        final int start = source.indexOf(enumHeader);
        assertTrue(enumHeader + " not found", start >= 0);
        final int openBrace = source.indexOf('{', start);
        final int closeBrace = source.indexOf("};", openBrace);
        assertTrue("Malformed enum " + enumHeader, openBrace >= 0 && closeBrace > openBrace);
        final String block = source.substring(openBrace + 1, closeBrace)
                .replaceAll("//[^\n]*", "");
        final Map<String, Integer> values = new HashMap<>();
        int nextValue = 0;
        for (String rawEntry : block.split(",")) {
            final String entry = rawEntry.trim();
            if (entry.isEmpty()) {
                continue;
            }
            final String[] parts = entry.split("=");
            final String name = parts[0].trim();
            if (parts.length == 2) {
                nextValue = Integer.parseInt(parts[1].trim());
            }
            values.put(name, nextValue);
            ++nextValue;
        }
        return values;
    }

    private static int extractConstexprJint(String source, String name) {
        final Pattern pattern = Pattern.compile(
                "constexpr\\s+jint\\s+" + Pattern.quote(name) + "\\s*=\\s*([^;]+);");
        final Matcher matcher = pattern.matcher(source);
        assertTrue("Missing constexpr jint " + name, matcher.find());
        final String expr = matcher.group(1).trim();
        final Matcher shift = Pattern.compile("^1\\s*<<\\s*(\\d+)$").matcher(expr);
        if (shift.matches()) {
            return 1 << Integer.parseInt(shift.group(1));
        }
        return Integer.parseInt(expr);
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

    @Test
    public void controllerInputIdsMatchNativeTables() {
        final Set<String> nativeIds = new HashSet<>();
        nativeIds.addAll(extractQuotedStringsFromArray(controllerSource, "ButtonNames"));
        nativeIds.addAll(extractQuotedStringsFromArray(controllerSource, "DirectionalNames"));
        nativeIds.addAll(extractQuotedStringsFromArray(controllerSource, "TriggerRepeatNames"));

        final Set<String> javaIds = new HashSet<>();
        for (ControllerBindings.Input input : ControllerBindings.INPUTS) {
            assertTrue("Duplicate Java controller input ID: " + input.id, javaIds.add(input.id));
        }
        assertEquals("Java ControllerBindings.INPUTS must match controller.cpp tables",
                     nativeIds, javaIds);
    }

    @Test
    public void menuActionConstantsMatchNativeEnum() {
        final Map<String, Integer> nativeActions =
                extractEnumValues(androidSource, "enum class MenuAction");
        final Map<String, Integer> expected = new HashMap<>();
        expected.put("OpenMapper", DosboxActivity.MENU_OPEN_MAPPER);
        expected.put("TogglePause", DosboxActivity.MENU_TOGGLE_PAUSE);
        expected.put("Quit", DosboxActivity.MENU_QUIT);
        expected.put("ReloadSettings", DosboxActivity.MENU_RELOAD_SETTINGS);
        expected.put("TakeScreenshot", DosboxActivity.MENU_TAKE_SCREENSHOT);
        assertEquals("DosboxActivity.MENU_* must match Android::MenuAction in android.cpp",
                     expected, nativeActions);
    }

    @Test
    public void safBridgeConstantsMatchNative() {
        assertEquals(SafBridge.OPEN_READ, extractConstexprJint(safFsSource, "OpenRead"));
        assertEquals(SafBridge.OPEN_WRITE, extractConstexprJint(safFsSource, "OpenWrite"));
        assertEquals(SafBridge.OPEN_READ_WRITE, extractConstexprJint(safFsSource, "OpenReadWrite"));
        assertEquals(SafBridge.OPEN_CREATE, extractConstexprJint(safFsSource, "OpenCreate"));
        assertEquals(SafBridge.OPEN_EXCLUSIVE, extractConstexprJint(safFsSource, "OpenExclusive"));
        assertEquals(SafBridge.OPEN_TRUNCATE, extractConstexprJint(safFsSource, "OpenTruncate"));
        assertEquals(SafBridge.OPEN_APPEND, extractConstexprJint(safFsSource, "OpenAppend"));

        assertEquals(SafBridge.STATUS_OK, extractConstexprJint(safFsSource, "StatusOk"));
        assertEquals(SafBridge.ERR_IO, extractConstexprJint(safFsSource, "ErrIo"));
        assertEquals(SafBridge.ERR_NO_ENTRY, extractConstexprJint(safFsSource, "ErrNoEntry"));
        assertEquals(SafBridge.ERR_EXISTS, extractConstexprJint(safFsSource, "ErrExists"));
        assertEquals(SafBridge.ERR_IS_DIR, extractConstexprJint(safFsSource, "ErrIsDir"));
        assertEquals(SafBridge.ERR_NOT_DIR, extractConstexprJint(safFsSource, "ErrNotDir"));
        assertEquals(SafBridge.ERR_NOT_EMPTY, extractConstexprJint(safFsSource, "ErrNotEmpty"));
        assertEquals(SafBridge.ERR_ACCESS, extractConstexprJint(safFsSource, "ErrAccess"));
        assertEquals(SafBridge.ERR_INVALID, extractConstexprJint(safFsSource, "ErrInvalid"));
        assertEquals(SafBridge.ERR_CROSS_DEVICE,
                     extractConstexprJint(safFsSource, "ErrCrossDevice"));

        final Map<String, Integer> statFields =
                extractEnumValues(safFsSource, "enum class StatField");
        assertEquals(Integer.valueOf(SafBridge.STAT_IS_DIRECTORY), statFields.get("IsDirectory"));
        assertEquals(Integer.valueOf(SafBridge.STAT_SIZE_BYTES), statFields.get("SizeBytes"));
        assertEquals(Integer.valueOf(SafBridge.STAT_LAST_MODIFIED_MS),
                     statFields.get("LastModifiedMs"));
        assertEquals(Integer.valueOf(3), statFields.get("NumFields"));
    }

    @Test
    public void gamepadKeyCodesMapToValidControllerInputs() {
        final Set<String> validIds = new HashSet<>();
        for (ControllerBindings.Input input : ControllerBindings.INPUTS) {
            validIds.add(input.id);
        }
        final int[] buttons = {
            android.view.KeyEvent.KEYCODE_BUTTON_A,
            android.view.KeyEvent.KEYCODE_BUTTON_B,
            android.view.KeyEvent.KEYCODE_BUTTON_X,
            android.view.KeyEvent.KEYCODE_BUTTON_Y,
            android.view.KeyEvent.KEYCODE_BUTTON_L1,
            android.view.KeyEvent.KEYCODE_BUTTON_R1,
            android.view.KeyEvent.KEYCODE_BUTTON_L2,
            android.view.KeyEvent.KEYCODE_BUTTON_R2,
            android.view.KeyEvent.KEYCODE_BUTTON_THUMBL,
            android.view.KeyEvent.KEYCODE_BUTTON_THUMBR,
            android.view.KeyEvent.KEYCODE_BUTTON_SELECT,
            android.view.KeyEvent.KEYCODE_BUTTON_START,
        };
        for (int keyCode : buttons) {
            final String id = ControllerActivity.keyCodeToInputId(keyCode, false);
            assertTrue("Unknown mapped input ID " + id, validIds.contains(id));
        }
        assertEquals(ControllerBindings.DPAD,
                     ControllerActivity.keyCodeToInputId(
                             android.view.KeyEvent.KEYCODE_DPAD_UP, false));
        assertEquals("dpad_up",
                     ControllerActivity.keyCodeToInputId(
                             android.view.KeyEvent.KEYCODE_DPAD_UP, true));
        assertEquals(null,
                     ControllerActivity.keyCodeToInputId(
                             android.view.KeyEvent.KEYCODE_BACK, false));
    }

    @Test
    public void themeSettingsMapModesToNightModes() {
        assertEquals(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
                     ThemeSettings.toNightMode(ThemeSettings.MODE_SYSTEM));
        assertEquals(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO,
                     ThemeSettings.toNightMode(ThemeSettings.MODE_LIGHT));
        assertEquals(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES,
                     ThemeSettings.toNightMode(ThemeSettings.MODE_DARK));
    }
}
