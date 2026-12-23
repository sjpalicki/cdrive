// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.Reader;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// The controller bindings, kept in "controller.cfg" in the app's private
// storage, where the emulator reads them (see src/platform/android/controller.cpp)
final class ControllerBindings {

    private static final String TAG = LogTags.DOSBOX;

    // The file and the names in it must match controller.cpp
    static final String FILE_NAME = "controller.cfg";
    private static final String COMMENT_PREFIX = "#";
    private static final String HEADER = "# CDrive controller bindings";

    // "bindings" or "joystick"
    private static final String MODE = "mode";
    private static final String MODE_BINDINGS = "bindings";
    private static final String MODE_JOYSTICK = "joystick";

    // From 1 to 100
    private static final String MOUSE_SPEED = "mouse_speed";
    static final int MIN_MOUSE_SPEED = 1;
    static final int MAX_MOUSE_SPEED = 100;
    static final int DEFAULT_MOUSE_SPEED = 25;

    // Actions
    static final String NONE = "none";
    static final String MOUSE_MOVE = "mouse";
    static final String ARROW_KEYS = "arrows";
    static final String WASD_KEYS = "wasd";
    // The d-pad only: each direction has its own binding
    static final String SEPARATE_BUTTONS = "buttons";
    // Triggers: held like a button, or repeating faster the further pressed
    static final String TRIGGER_HOLD = "hold";
    static final String TRIGGER_REPEAT = "repeat";
    static final String MOUSE_LEFT = "mouse:left";
    static final String MOUSE_RIGHT = "mouse:right";
    static final String MOUSE_MIDDLE = "mouse:middle";
    private static final String KEY_PREFIX = "key:";

    // Player 2's bindings, for the second controller, have this prefix
    static final String PLAYER2_PREFIX = "p2.";
    static final int PLAYER1 = 0;
    static final int PLAYER2 = 1;
    static final int NUM_PLAYERS = 2;

    static String key(int player, Input input) {
        return (player == PLAYER1) ? input.id : PLAYER2_PREFIX + input.id;
    }

    // The action that presses the key with the given ID
    static String keyAction(String keyId) {
        return KEY_PREFIX + keyId;
    }

    static boolean isKeyAction(String action) {
        return action != null && action.startsWith(KEY_PREFIX);
    }

    static final String[] STICK_ACTIONS = {NONE, MOUSE_MOVE, ARROW_KEYS, WASD_KEYS};
    static final String[] DPAD_ACTIONS = {NONE, MOUSE_MOVE, ARROW_KEYS, WASD_KEYS,
                                          SEPARATE_BUTTONS};
    static final String[] TRIGGER_MODES = {TRIGGER_HOLD, TRIGGER_REPEAT};
    static final String[] MOUSE_BUTTON_ACTIONS = {MOUSE_LEFT, MOUSE_RIGHT, MOUSE_MIDDLE};

    // A controller button, stick or setting of one. Buttons take a key or a
    // mouse button; the others one of their choices.
    static final class Input {
        final String id;
        final int labelRes;
        final String[] choices;

        Input(String id, int labelRes, String[] choices) {
            this.id = id;
            this.labelRes = labelRes;
            this.choices = choices;
        }

        boolean isButton() {
            return choices == null;
        }

        // The d-pad's directions are bound only when it acts as buttons
        boolean isDpadButton() {
            return id.startsWith(DPAD_BUTTON_PREFIX);
        }
    }

    static final String DPAD = "dpad";
    private static final String DPAD_BUTTON_PREFIX = "dpad_";

    static final Input[] INPUTS = {
        new Input("a", R.string.input_a, null),
        new Input("b", R.string.input_b, null),
        new Input("x", R.string.input_x, null),
        new Input("y", R.string.input_y, null),
        new Input(DPAD, R.string.input_dpad, DPAD_ACTIONS),
        new Input("dpad_up", R.string.input_dpad_up, null),
        new Input("dpad_down", R.string.input_dpad_down, null),
        new Input("dpad_left", R.string.input_dpad_left, null),
        new Input("dpad_right", R.string.input_dpad_right, null),
        new Input("left_stick", R.string.input_left_stick, STICK_ACTIONS),
        new Input("right_stick", R.string.input_right_stick, STICK_ACTIONS),
        new Input("lb", R.string.input_lb, null),
        new Input("rb", R.string.input_rb, null),
        new Input("lt", R.string.input_lt, null),
        new Input("lt_repeat", R.string.input_lt_repeat, TRIGGER_MODES),
        new Input("rt", R.string.input_rt, null),
        new Input("rt_repeat", R.string.input_rt_repeat, TRIGGER_MODES),
        new Input("l3", R.string.input_l3, null),
        new Input("r3", R.string.input_r3, null),
        new Input("back", R.string.input_back, null),
        new Input("start", R.string.input_start, null),
    };

    // A key that can be bound; the IDs match controller.cpp
    static final class Key {
        final String id;
        final String label;

        Key(String id, String label) {
            this.id = id;
            this.label = label;
        }
    }

    static final Key[] KEYS = buildKeys();

    private static final int NUM_FUNCTION_KEYS = 12;
    private static final int NUM_KEYPAD_DIGITS = 10;

    private static Key[] buildKeys() {
        final List<Key> keys = new ArrayList<>();
        final String[][] named = {
            {"enter", "Enter"}, {"esc", "Esc"}, {"space", "Space"}, {"tab", "Tab"},
            {"backspace", "Backspace"},
            {"up", "Up arrow"}, {"down", "Down arrow"}, {"left", "Left arrow"},
            {"right", "Right arrow"},
            {"lshift", "Left Shift"}, {"rshift", "Right Shift"},
            {"lctrl", "Left Ctrl"}, {"rctrl", "Right Ctrl"},
            {"lalt", "Left Alt"}, {"ralt", "Right Alt"},
            {"insert", "Insert"}, {"delete", "Delete"}, {"home", "Home"}, {"end", "End"},
            {"pageup", "Page Up"}, {"pagedown", "Page Down"},
        };
        addKeys(keys, named);
        for (int i = 1; i <= NUM_FUNCTION_KEYS; ++i) {
            keys.add(new Key("f" + i, "F" + i));
        }
        for (char c = 'a'; c <= 'z'; ++c) {
            keys.add(new Key(String.valueOf(c), String.valueOf(Character.toUpperCase(c))));
        }
        for (char c = '0'; c <= '9'; ++c) {
            keys.add(new Key(String.valueOf(c), String.valueOf(c)));
        }
        final String[][] more = {
            {"minus", "-"}, {"equals", "="}, {"lbracket", "["}, {"rbracket", "]"},
            {"semicolon", ";"}, {"quote", "'"}, {"comma", ","}, {"period", "."},
            {"slash", "/"}, {"backslash", "\\"}, {"grave", "`"},
            {"capslock", "Caps Lock"}, {"numlock", "Num Lock"}, {"scrolllock", "Scroll Lock"},
            {"pause", "Pause"},
        };
        addKeys(keys, more);
        for (int i = 0; i < NUM_KEYPAD_DIGITS; ++i) {
            keys.add(new Key("kp" + i, "Keypad " + i));
        }
        final String[][] keypad = {
            {"kpenter", "Keypad Enter"}, {"kpplus", "Keypad +"}, {"kpminus", "Keypad -"},
            {"kpmultiply", "Keypad *"}, {"kpdivide", "Keypad /"}, {"kpperiod", "Keypad ."},
        };
        addKeys(keys, keypad);
        return keys.toArray(new Key[0]);
    }

    // Adds keys given as {id, label}
    private static void addKeys(List<Key> keys, String[][] idsAndLabels) {
        for (String[] key : idsAndLabels) {
            keys.add(new Key(key[0], key[1]));
        }
    }

    // The label of the key with the given ID, or null if there is none
    static String keyLabel(String keyId) {
        for (Key key : KEYS) {
            if (key.id.equals(keyId)) {
                return key.label;
            }
        }
        return null;
    }

    // Setting or input ID to value, in the order they are saved
    private final Map<String, String> values = new LinkedHashMap<>();

    static ControllerBindings defaults() {
        final ControllerBindings bindings = new ControllerBindings();
        bindings.values.put(MODE, MODE_BINDINGS);
        bindings.values.put(MOUSE_SPEED, String.valueOf(DEFAULT_MOUSE_SPEED));
        for (Input input : INPUTS) {
            bindings.values.put(input.id, input.isButton() ? NONE : input.choices[0]);
        }
        bindings.values.put("dpad_up", keyAction("up"));
        bindings.values.put("dpad_down", keyAction("down"));
        bindings.values.put("dpad_left", keyAction("left"));
        bindings.values.put("dpad_right", keyAction("right"));
        bindings.values.put("a", keyAction("enter"));
        bindings.values.put("b", keyAction("esc"));
        bindings.values.put("x", keyAction("tab"));
        bindings.values.put("y", keyAction("space"));
        bindings.values.put("dpad", ARROW_KEYS);
        bindings.values.put("left_stick", MOUSE_MOVE);
        bindings.values.put("rb", MOUSE_LEFT);
        bindings.values.put("lb", MOUSE_RIGHT);
        bindings.copyPlayer1ToPlayer2();
        return bindings;
    }

    // The action bound to the player's input
    String get(int player, Input input) {
        return values.get(key(player, input));
    }

    // The action bound to the player's input with the given ID
    String get(int player, String inputId) {
        return values.get((player == PLAYER1) ? inputId : PLAYER2_PREFIX + inputId);
    }

    void set(int player, Input input, String action) {
        values.put(key(player, input), action);
    }

    static final String ACTIVE_FILE_NAME = "active_controller.cfg";

    static ControllerBindings load(Context context) {
        return loadFile(context, FILE_NAME);
    }

    static ControllerBindings loadActive(Context context) {
        final File active = new File(context.getFilesDir(), ACTIVE_FILE_NAME);
        return active.isFile() ? loadFile(context, ACTIVE_FILE_NAME) : load(context);
    }

    static ControllerBindings loadFile(Context context, String fileName) {
        final File file = new File(context.getFilesDir(), fileName);
        if (!file.isFile()) {
            return defaults();
        }
        try (Reader reader = new FileReader(file)) {
            final ControllerBindings parsed = read(reader);
            return (parsed != null) ? parsed : defaults();
        } catch (IOException e) {
            Log.e(TAG, "Cannot read controller bindings from " + fileName, e);
            return defaults();
        }
    }

    void save(Context context) {
        saveFile(context, FILE_NAME);
    }

    void saveActive(Context context) {
        saveFile(context, ACTIVE_FILE_NAME);
    }

    static void clearActive(Context context) {
        final File active = new File(context.getFilesDir(), ACTIVE_FILE_NAME);
        if (active.exists() && !active.delete()) {
            Log.w(TAG, "Cannot delete " + active);
        }
    }

    private void saveFile(Context context, String fileName) {
        final File file = new File(context.getFilesDir(), fileName);
        try {
            final byte[] bytes = writeToString().getBytes(StandardCharsets.UTF_8);
            IoUtils.copyToFileAtomically(() -> new ByteArrayInputStream(bytes), file);
        } catch (IOException e) {
            Log.e(TAG, "Cannot save controller bindings to " + fileName, e);
        }
    }

    String writeToString() throws IOException {
        final StringWriter writer = new StringWriter();
        write(writer);
        return writer.toString();
    }

    // Also reads bindings files the user saved; inputs a file leaves out keep
    // their defaults. Returns null if it has no bindings at all.
    static ControllerBindings read(Reader source) throws IOException {
        final ControllerBindings bindings = defaults();
        boolean isEmpty = true;
        boolean hasPlayer2 = false;
        final BufferedReader reader = new BufferedReader(source);
        String line;
        while ((line = reader.readLine()) != null) {
            line = line.trim();
            final int separator = line.indexOf('=');
            if (line.startsWith(COMMENT_PREFIX) || separator <= 0) {
                continue;
            }
            final String key = line.substring(0, separator).trim();
            if (bindings.values.containsKey(key)) {
                bindings.values.put(key, line.substring(separator + 1).trim());
                isEmpty = false;
                hasPlayer2 |= key.startsWith(PLAYER2_PREFIX);
            }
        }
        // Files saved before there were two players: both use the same
        // bindings
        if (!hasPlayer2) {
            bindings.copyPlayer1ToPlayer2();
        }
        return isEmpty ? null : bindings;
    }

    private void copyPlayer1ToPlayer2() {
        for (Input input : INPUTS) {
            set(PLAYER2, input, get(PLAYER1, input));
        }
    }

    void write(Writer writer) throws IOException {
        writer.write(HEADER + "\n");
        for (Map.Entry<String, String> entry : values.entrySet()) {
            writer.write(entry.getKey() + "=" + entry.getValue() + "\n");
        }
    }

    int mouseSpeed() {
        try {
            final int speed = Integer.parseInt(values.get(MOUSE_SPEED));
            return Math.max(MIN_MOUSE_SPEED, Math.min(MAX_MOUSE_SPEED, speed));
        } catch (NumberFormatException e) {
            return DEFAULT_MOUSE_SPEED;
        }
    }

    void setMouseSpeed(int speed) {
        values.put(MOUSE_SPEED, String.valueOf(speed));
    }

    boolean usesJoystick() {
        return MODE_JOYSTICK.equals(values.get(MODE));
    }

    void setUsesJoystick(boolean usesJoystick) {
        values.put(MODE, usesJoystick ? MODE_JOYSTICK : MODE_BINDINGS);
    }

    static String describe(Context context, String action) {
        if (action == null || action.equals(NONE)) {
            return context.getString(R.string.action_none);
        }
        switch (action) {
            case MOUSE_MOVE: return context.getString(R.string.action_mouse_move);
            case ARROW_KEYS: return context.getString(R.string.action_arrows);
            case WASD_KEYS: return context.getString(R.string.action_wasd);
            case SEPARATE_BUTTONS: return context.getString(R.string.action_separate_buttons);
            case TRIGGER_HOLD: return context.getString(R.string.action_trigger_hold);
            case TRIGGER_REPEAT: return context.getString(R.string.action_trigger_repeat);
            case MOUSE_LEFT: return context.getString(R.string.action_mouse_left);
            case MOUSE_RIGHT: return context.getString(R.string.action_mouse_right);
            case MOUSE_MIDDLE: return context.getString(R.string.action_mouse_middle);
            default: break;
        }
        if (isKeyAction(action)) {
            final String label = keyLabel(action.substring(KEY_PREFIX.length()));
            if (label != null) {
                return context.getString(R.string.action_key, label);
            }
        }
        return action;
    }
}
