// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.HashSet;
import java.util.Set;

public class ControllerBindingsTest {

    private static ControllerBindings.Input input(String id) {
        for (ControllerBindings.Input input : ControllerBindings.INPUTS) {
            if (input.id.equals(id)) {
                return input;
            }
        }
        throw new AssertionError("No input " + id);
    }

    private static ControllerBindings read(String text) throws IOException {
        return ControllerBindings.read(new StringReader(text));
    }

    private static String write(ControllerBindings bindings) throws IOException {
        final StringWriter writer = new StringWriter();
        bindings.write(writer);
        return writer.toString();
    }

    @Test
    public void defaultsMatchTheNativeDefaults() {
        // See set_defaults() in controller.cpp
        final ControllerBindings bindings = ControllerBindings.defaults();
        for (int player = 0; player < ControllerBindings.NUM_PLAYERS; ++player) {
            assertEquals("key:enter", bindings.get(player, input("a")));
            assertEquals("key:esc", bindings.get(player, input("b")));
            assertEquals("key:tab", bindings.get(player, input("x")));
            assertEquals("key:space", bindings.get(player, input("y")));
            assertEquals("mouse:left", bindings.get(player, input("rb")));
            assertEquals("mouse:right", bindings.get(player, input("lb")));
            assertEquals("arrows", bindings.get(player, input("dpad")));
            assertEquals("mouse", bindings.get(player, input("left_stick")));
            assertEquals(ControllerBindings.NONE, bindings.get(player, input("start")));
        }
        assertFalse(bindings.usesJoystick());
        assertEquals(ControllerBindings.DEFAULT_MOUSE_SPEED, bindings.mouseSpeed());
    }

    @Test
    public void writtenBindingsReadBackTheSame() throws IOException {
        final ControllerBindings bindings = ControllerBindings.defaults();
        bindings.set(ControllerBindings.PLAYER2, input("a"), ControllerBindings.keyAction("lctrl"));
        bindings.set(ControllerBindings.PLAYER1, input("right_stick"),
                     ControllerBindings.WASD_KEYS);
        bindings.setUsesJoystick(true);
        bindings.setMouseSpeed(70);

        final ControllerBindings copy = read(write(bindings));
        assertNotNull(copy);
        assertEquals(write(bindings), write(copy));
        assertEquals("key:lctrl", copy.get(ControllerBindings.PLAYER2, input("a")));
        assertEquals("key:enter", copy.get(ControllerBindings.PLAYER1, input("a")));
        assertEquals("wasd", copy.get(ControllerBindings.PLAYER1, input("right_stick")));
        assertTrue(copy.usesJoystick());
        assertEquals(70, copy.mouseSpeed());
    }

    @Test
    public void fileFormatUsesTheNamesTheEmulatorReads() throws IOException {
        final ControllerBindings bindings = ControllerBindings.defaults();
        bindings.setUsesJoystick(true);
        final String text = write(bindings);
        assertTrue(text.startsWith("#"));
        assertTrue(text.contains("\nmode=joystick\n"));
        assertTrue(text.contains("\nmouse_speed=25\n"));
        assertTrue(text.contains("\na=key:enter\n"));
        assertTrue(text.contains("\np2.a=key:enter\n"));
    }

    @Test
    public void readIgnoresCommentsUnknownNamesAndBlankLines() throws IOException {
        final ControllerBindings bindings = read(
                "# A comment\n\n  b = key:f1  \nnot_an_input=key:a\n=key:a\nno separator\n");
        assertNotNull(bindings);
        assertEquals("key:f1", bindings.get(ControllerBindings.PLAYER1, input("b")));
        assertEquals("key:enter", bindings.get(ControllerBindings.PLAYER1, input("a")));
    }

    @Test
    public void readHandlesCrlfLineEndings() throws IOException {
        final ControllerBindings bindings = read(
                "# Windows edited\r\nmode=joystick\r\nmouse_speed=40\r\na=key:f2\r\np2.b=mouse:right\r\n");
        assertNotNull(bindings);
        assertTrue(bindings.usesJoystick());
        assertEquals(40, bindings.mouseSpeed());
        assertEquals("key:f2", bindings.get(ControllerBindings.PLAYER1, input("a")));
        assertEquals("mouse:right", bindings.get(ControllerBindings.PLAYER2, input("b")));
    }

    @Test
    public void readReturnsNullWithoutBindings() throws IOException {
        assertNull(read(""));
        assertNull(read("# Only a comment\nsomething=else\n"));
    }

    @Test
    public void filesWithoutPlayer2GiveBothPlayersTheSameBindings() throws IOException {
        final ControllerBindings bindings = read("a=key:f5\n");
        assertNotNull(bindings);
        assertEquals("key:f5", bindings.get(ControllerBindings.PLAYER1, input("a")));
        assertEquals("key:f5", bindings.get(ControllerBindings.PLAYER2, input("a")));
    }

    @Test
    public void filesWithPlayer2KeepTheirOwnBindings() throws IOException {
        final ControllerBindings bindings = read("a=key:f5\np2.a=key:f6\n");
        assertNotNull(bindings);
        assertEquals("key:f5", bindings.get(ControllerBindings.PLAYER1, input("a")));
        assertEquals("key:f6", bindings.get(ControllerBindings.PLAYER2, input("a")));
        // Inputs the file leaves out keep their defaults
        assertEquals("key:esc", bindings.get(ControllerBindings.PLAYER2, input("b")));
    }

    @Test
    public void mouseSpeedIsClampedAndFallsBackToTheDefault() throws IOException {
        assertEquals(ControllerBindings.MAX_MOUSE_SPEED, read("mouse_speed=500\n").mouseSpeed());
        assertEquals(ControllerBindings.MIN_MOUSE_SPEED, read("mouse_speed=-3\n").mouseSpeed());
        assertEquals(ControllerBindings.DEFAULT_MOUSE_SPEED,
                     read("mouse_speed=fast\n").mouseSpeed());
    }

    @Test
    public void keyActions() {
        assertEquals("key:f1", ControllerBindings.keyAction("f1"));
        assertTrue(ControllerBindings.isKeyAction("key:f1"));
        assertFalse(ControllerBindings.isKeyAction("mouse:left"));
        assertFalse(ControllerBindings.isKeyAction(null));
    }

    @Test
    public void keysHaveUniqueIdsAndLabels() {
        final Set<String> ids = new HashSet<>();
        for (ControllerBindings.Key key : ControllerBindings.KEYS) {
            assertTrue("Duplicate key " + key.id, ids.add(key.id));
            assertFalse(key.label.isEmpty());
            assertEquals(key.label, ControllerBindings.keyLabel(key.id));
        }
        assertNull(ControllerBindings.keyLabel("no_such_key"));
    }

    @Test
    public void dpadDirectionsDefaultToTheArrowKeys() {
        final ControllerBindings bindings = ControllerBindings.defaults();
        assertEquals(ControllerBindings.keyAction("up"),
                     bindings.get(ControllerBindings.PLAYER1, input("dpad_up")));
        assertEquals(ControllerBindings.keyAction("left"),
                     bindings.get(ControllerBindings.PLAYER2, input("dpad_left")));
        assertTrue(input("dpad_up").isDpadButton());
        assertFalse(input("dpad").isDpadButton());
    }

    @Test
    public void triggersHoldByDefaultAndKeepRepeatWhenSaved() throws IOException {
        final ControllerBindings bindings = ControllerBindings.defaults();
        assertEquals(ControllerBindings.TRIGGER_HOLD,
                     bindings.get(ControllerBindings.PLAYER1, input("lt_repeat")));

        bindings.set(ControllerBindings.PLAYER1, input("rt_repeat"),
                     ControllerBindings.TRIGGER_REPEAT);
        final StringWriter writer = new StringWriter();
        bindings.write(writer);
        final ControllerBindings loaded =
                ControllerBindings.read(new StringReader(writer.toString()));
        assertEquals(ControllerBindings.TRIGGER_REPEAT,
                     loaded.get(ControllerBindings.PLAYER1, input("rt_repeat")));
    }

    @Test
    public void inputsHaveUniqueIds() {
        final Set<String> ids = new HashSet<>();
        for (ControllerBindings.Input input : ControllerBindings.INPUTS) {
            assertTrue("Duplicate input " + input.id, ids.add(input.id));
        }
    }

    @Test
    public void gamepadKeyCodeDetectionMapsButtonsAndDpadModes() {
        assertEquals("a", ControllerActivity.keyCodeToInputId(
                android.view.KeyEvent.KEYCODE_BUTTON_A, false));
        assertEquals("lb", ControllerActivity.keyCodeToInputId(
                android.view.KeyEvent.KEYCODE_BUTTON_L1, false));
        assertEquals("rt", ControllerActivity.keyCodeToInputId(
                android.view.KeyEvent.KEYCODE_BUTTON_R2, false));
        assertEquals("back", ControllerActivity.keyCodeToInputId(
                android.view.KeyEvent.KEYCODE_BUTTON_SELECT, false));
        assertEquals("start", ControllerActivity.keyCodeToInputId(
                android.view.KeyEvent.KEYCODE_BUTTON_START, false));
        assertEquals(ControllerBindings.DPAD, ControllerActivity.keyCodeToInputId(
                android.view.KeyEvent.KEYCODE_DPAD_UP, false));
        assertEquals("dpad_up", ControllerActivity.keyCodeToInputId(
                android.view.KeyEvent.KEYCODE_DPAD_UP, true));
        assertEquals("dpad_right", ControllerActivity.keyCodeToInputId(
                android.view.KeyEvent.KEYCODE_DPAD_RIGHT, true));
        assertNull(ControllerActivity.keyCodeToInputId(
                android.view.KeyEvent.KEYCODE_VOLUME_UP, false));
    }

    @Test
    public void themeSettingsMapToNightModes() {
        assertEquals(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
                     ThemeSettings.toNightMode(ThemeSettings.MODE_SYSTEM));
        assertEquals(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO,
                     ThemeSettings.toNightMode(ThemeSettings.MODE_LIGHT));
        assertEquals(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES,
                     ThemeSettings.toNightMode(ThemeSettings.MODE_DARK));
    }

    @Test
    public void activeProfileFileNameMatchesNativeController() throws IOException {
        final String source = new String(
                java.nio.file.Files.readAllBytes(
                        java.nio.file.Paths.get("..", "..", "src", "platform", "android",
                                                "controller.cpp")),
                java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(source.contains("\"" + ControllerBindings.ACTIVE_FILE_NAME + "\""));
    }
}
