// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.Log;
import android.util.SparseArray;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.RelativeLayout;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.color.MaterialColors;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

// An on-screen PC keyboard laid out like the Windows "Traditional" on-screen
// keyboard: the main block, the navigation keys and an optional numeric
// keypad. It sends real key presses to DOS (see nativeKey() in
// src/platform/android/android.cpp), so keys can be held, and floats over the
// game.
//
// Shift, Ctrl, Alt and Win stay down until the next key when tapped, or work
// as usual when held while pressing another key.
public class PcKeyboardView extends View {

    // The settings screen (in the launcher's process) sets the opacity; the
    // keyboard (in the emulator's process) keeps its own state in another
    // file, so neither process overwrites the other's values
    static final String SETTINGS_PREFS = "keyboard_settings";
    static final String PREF_OPACITY = "opacity";
    static final int DEFAULT_OPACITY = 85;
    private static final float MAX_OPACITY_PERCENT = 100f;

    // The opacities, in percent, the settings screen offers
    static final int[] OPACITY_CHOICES = {100, 85, 70, 55, 40};

    private static final String STATE_PREFS = "keyboard_state";
    private static final String PREF_NUMPAD = "numpad";
    private static final String PREF_AT_TOP = "at_top";

    private static native void nativeKey(String name, boolean isPressed);

    private enum Kind { KEY, MODIFIER, NUMPAD_TOGGLE, MOVE, HIDE }

    private static final class Key {
        final String id;
        final String label;
        final String shiftLabel;
        final Kind kind;
        final boolean isNumpad;
        final RectF units; // position and size in key units
        final RectF bounds = new RectF(); // in pixels

        Key(String id, String label, String shiftLabel, Kind kind, boolean isNumpad,
            float x, float y, float width, float height) {
            this.id = id;
            this.label = label;
            this.shiftLabel = shiftLabel;
            this.kind = kind;
            this.isNumpad = isNumpad;
            this.units = new RectF(x, y, x + width, y + height);
        }
    }

    private static final int ROW_FUNCTION = 0;
    private static final int ROW_NUMBERS = 1;
    private static final int ROW_TOP_LETTERS = 2;
    private static final int ROW_HOME_LETTERS = 3;
    private static final int ROW_BOTTOM_LETTERS = 4;
    private static final int ROW_BOTTOM = 5;
    private static final int NUM_ROWS = 6;

    private static final int NUM_FUNCTION_GROUPS = 3;
    private static final int FUNCTION_KEYS_PER_GROUP = 4;
    private static final float FUNCTION_GROUP_GAP = 0.25f;

    private static final float MAIN_WIDTH = 15f;
    private static final float BLOCK_GAP = 0.25f;
    private static final float NAV_X = MAIN_WIDTH + BLOCK_GAP;
    private static final float NAV_WIDTH = 3f;
    private static final float NUMPAD_X = NAV_X + NAV_WIDTH + BLOCK_GAP;
    private static final float NUMPAD_WIDTH = 4f;
    private static final float WIDTH_WITHOUT_NUMPAD = NAV_X + NAV_WIDTH;
    private static final float WIDTH_WITH_NUMPAD = NUMPAD_X + NUMPAD_WIDTH;

    // At most this share of the screen height
    private static final float MAX_HEIGHT_FRACTION = 0.45f;

    // A key unit's height as a share of its width, when the keyboard is not
    // limited by MAX_HEIGHT_FRACTION
    private static final float KEY_ASPECT_RATIO = 0.85f;

    // Sizes as shares of a key unit's height (the padding: of the keyboard's
    // height)
    private static final float PADDING_FRACTION = 0.02f;
    private static final float KEY_INSET_FRACTION = 0.05f;
    private static final float MIN_KEY_INSET_PX = 2f;
    private static final float CORNER_RADIUS_FRACTION = 0.15f;
    private static final float TEXT_SIZE_FRACTION = 0.34f;
    private static final float SMALL_TEXT_SIZE_FRACTION = 0.26f;

    // How far below the centre the main label of a key with a shifted
    // symbol is drawn, as a share of the key's height
    private static final float SHIFTED_KEY_LABEL_OFFSET = 0.12f;

    // Colours for when the theme lacks a colour
    private static final int FALLBACK_PANEL_COLOUR = 0xff202020;
    private static final int FALLBACK_KEY_COLOUR = 0xff404040;
    private static final int FALLBACK_SPECIAL_KEY_COLOUR = 0xff303848;
    private static final int FALLBACK_PRESSED_COLOUR = 0xff8ab4f8;
    private static final int FALLBACK_TEXT_COLOUR = 0xffffffff;
    private static final int FALLBACK_SPECIAL_TEXT_COLOUR = 0xffffffff;
    private static final int FALLBACK_PRESSED_TEXT_COLOUR = 0xff000000;

    private final List<Key> keys = buildKeys();
    private final SharedPreferences prefs;

    // Keys held by each pointer
    private final SparseArray<Key> pointerKeys = new SparseArray<>();

    // Modifiers: down until the next key after a tap ("latched"), or while
    // held; a modifier held while another key is pressed isn't latched
    private final Map<String, Boolean> latched = new HashMap<>();
    private final Map<String, Boolean> usedWhileHeld = new HashMap<>();

    private boolean showNumpad;
    private boolean isAtTop;

    // Display-cutout safe-area insets so edge keys stay clear of notches/cutouts
    private int cutoutLeftPx;
    private int cutoutRightPx;
    private int cutoutTopPx;
    private int cutoutBottomPx;

    private final Paint keyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint smallTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int panelColour;
    private final int keyColour;
    private final int specialKeyColour;
    private final int pressedColour;
    private final int textColour;
    private final int specialTextColour;
    private final int pressedTextColour;
    private float cornerRadius;
    private float keyInset;

    public PcKeyboardView(Context context) {
        super(context);
        prefs = context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE);
        showNumpad = prefs.getBoolean(PREF_NUMPAD, false);
        isAtTop = prefs.getBoolean(PREF_AT_TOP, false);
        setAlpha(opacity(context) / MAX_OPACITY_PERCENT);

        // Colours of the launcher's Material theme
        final Context themed = ThemeSettings.wrapMaterialContext(context);
        panelColour = MaterialColors.getColor(
                themed, com.google.android.material.R.attr.colorSurfaceContainer,
                FALLBACK_PANEL_COLOUR);
        keyColour = MaterialColors.getColor(
                themed, com.google.android.material.R.attr.colorSurfaceContainerHighest,
                FALLBACK_KEY_COLOUR);
        specialKeyColour = MaterialColors.getColor(
                themed, com.google.android.material.R.attr.colorSecondaryContainer,
                FALLBACK_SPECIAL_KEY_COLOUR);
        pressedColour = MaterialColors.getColor(
                themed, androidx.appcompat.R.attr.colorPrimary, FALLBACK_PRESSED_COLOUR);
        textColour = MaterialColors.getColor(
                themed, com.google.android.material.R.attr.colorOnSurface, FALLBACK_TEXT_COLOUR);
        specialTextColour = MaterialColors.getColor(
                themed, com.google.android.material.R.attr.colorOnSecondaryContainer,
                FALLBACK_SPECIAL_TEXT_COLOUR);
        pressedTextColour = MaterialColors.getColor(
                themed, com.google.android.material.R.attr.colorOnPrimary,
                FALLBACK_PRESSED_TEXT_COLOUR);

        textPaint.setTextAlign(Paint.Align.CENTER);
        smallTextPaint.setTextAlign(Paint.Align.LEFT);
        setHapticFeedbackEnabled(true);

        ViewCompat.setOnApplyWindowInsetsListener(this, (view, windowInsets) -> {
            final Insets cutout = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout());
            if (cutout.left != cutoutLeftPx || cutout.right != cutoutRightPx
                    || cutout.top != cutoutTopPx || cutout.bottom != cutoutBottomPx) {
                cutoutLeftPx = cutout.left;
                cutoutRightPx = cutout.right;
                cutoutTopPx = cutout.top;
                cutoutBottomPx = cutout.bottom;
                if (getWidth() > 0 && getHeight() > 0) {
                    layoutKeys(getWidth(), getHeight());
                    invalidate();
                }
            }
            return windowInsets;
        });
    }

    private static final String TAG = LogTags.CDRIVE;
    private static final String SETTINGS_FILE = "keyboard.cfg";
    private static final int MIN_OPACITY_PERCENT = 10;
    private static final int MAX_OPACITY_INT = 100;

    void refreshOpacity() {
        setAlpha(opacity(getContext()) / MAX_OPACITY_PERCENT);
    }

    static int opacity(Context context) {
        final int fromFile = readOpacity(new File(context.getFilesDir(), SETTINGS_FILE));
        if (fromFile > 0) {
            return fromFile;
        }
        return context.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
                .getInt(PREF_OPACITY, DEFAULT_OPACITY);
    }

    static void setOpacity(Context context, int percent) {
        final int clamped = clampOpacity(percent);
        writeOpacity(new File(context.getFilesDir(), SETTINGS_FILE), clamped);
        context.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
                .edit().putInt(PREF_OPACITY, clamped).apply();
    }

    static int readOpacity(File file) {
        if (!file.isFile()) {
            return -1;
        }
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = reader.readLine()) != null) {
                final String trimmed = line.trim();
                if (trimmed.startsWith(PREF_OPACITY + "=")) {
                    final int value = Integer.parseInt(
                            trimmed.substring((PREF_OPACITY + "=").length()).trim());
                    return clampOpacity(value);
                }
            }
        } catch (IOException | NumberFormatException e) {
            Log.w(TAG, "Cannot read " + SETTINGS_FILE, e);
        }
        return -1;
    }

    static void writeOpacity(File file, int percent) {
        final int clamped = clampOpacity(percent);
        final byte[] data = (PREF_OPACITY + "=" + clamped + "\n")
                .getBytes(StandardCharsets.UTF_8);
        try {
            IoUtils.copyToFileAtomically(() -> new ByteArrayInputStream(data), file);
        } catch (IOException e) {
            Log.e(TAG, "Cannot save " + SETTINGS_FILE, e);
        }
    }

    private static int clampOpacity(int percent) {
        return Math.max(MIN_OPACITY_PERCENT, Math.min(MAX_OPACITY_INT, percent));
    }

    // Layout

    // Cursor-based helper that advances X automatically across a keyboard row
    private static final class RowBuilder {
        private final List<Key> keys;
        private final float y;
        private float x;

        RowBuilder(List<Key> keys, float row) {
            this.keys = keys;
            this.y = row;
            this.x = 0f;
        }

        RowBuilder gap(float width) {
            x += width;
            return this;
        }

        RowBuilder key(String id, String label, float width) {
            keys.add(new Key(id, label, null, Kind.KEY, false, x, y, width, 1f));
            x += width;
            return this;
        }

        RowBuilder shifted(String id, String label, String shiftLabel, float width) {
            keys.add(new Key(id, label, shiftLabel, Kind.KEY, false, x, y, width, 1f));
            x += width;
            return this;
        }

        RowBuilder modifier(String id, String label, float width) {
            keys.add(new Key(id, label, null, Kind.MODIFIER, false, x, y, width, 1f));
            x += width;
            return this;
        }

        RowBuilder special(String label, Kind kind, float width) {
            keys.add(new Key("", label, null, kind, false, x, y, width, 1f));
            x += width;
            return this;
        }

        RowBuilder letters(String chars) {
            for (int i = 0; i < chars.length(); ++i) {
                final String letter = chars.substring(i, i + 1);
                key(letter, letter.toUpperCase(Locale.ROOT), 1f);
            }
            return this;
        }
    }

    private static List<Key> buildKeys() {
        final List<Key> keys = new ArrayList<>();

        // Function row
        final RowBuilder fnRow = new RowBuilder(keys, ROW_FUNCTION).key("esc", "Esc", 1f);
        for (int group = 0; group < NUM_FUNCTION_GROUPS; ++group) {
            fnRow.gap(FUNCTION_GROUP_GAP);
            for (int i = 0; i < FUNCTION_KEYS_PER_GROUP; ++i) {
                final int number = group * FUNCTION_KEYS_PER_GROUP + i + 1;
                fnRow.key("f" + number, "F" + number, 1f);
            }
        }
        fnRow.gap(FUNCTION_GROUP_GAP).special("Hide", Kind.HIDE, 1f);

        // Number row
        final String[] numberIds = {"grave", "1", "2", "3", "4", "5", "6", "7", "8", "9", "0",
                                    "minus", "equals"};
        final String[] numberLabels = {"`", "1", "2", "3", "4", "5", "6", "7", "8", "9", "0",
                                       "-", "="};
        final String[] numberShifted = {"~", "!", "@", "#", "$", "%", "^", "&", "*", "(", ")",
                                        "_", "+"};
        final RowBuilder numRow = new RowBuilder(keys, ROW_NUMBERS);
        for (int i = 0; i < numberIds.length; ++i) {
            numRow.shifted(numberIds[i], numberLabels[i], numberShifted[i], 1f);
        }
        numRow.key("backspace", "Bksp", 2f);

        // Letter rows
        new RowBuilder(keys, ROW_TOP_LETTERS)
                .key("tab", "Tab", 1.5f)
                .letters("qwertyuiop")
                .shifted("lbracket", "[", "{", 1f)
                .shifted("rbracket", "]", "}", 1f)
                .shifted("backslash", "\\", "|", 1.5f);

        new RowBuilder(keys, ROW_HOME_LETTERS)
                .key("capslock", "Caps", 1.75f)
                .letters("asdfghjkl")
                .shifted("semicolon", ";", ":", 1f)
                .shifted("quote", "'", "\"", 1f)
                .key("enter", "Enter", 2.25f);

        new RowBuilder(keys, ROW_BOTTOM_LETTERS)
                .modifier("lshift", "Shift", 2.25f)
                .letters("zxcvbnm")
                .shifted("comma", ",", "<", 1f)
                .shifted("period", ".", ">", 1f)
                .shifted("slash", "/", "?", 1f)
                .modifier("rshift", "Shift", 2.75f);

        // Bottom row
        new RowBuilder(keys, ROW_BOTTOM)
                .modifier("lctrl", "Ctrl", 1.5f)
                .modifier("lwin", "Win", 1.5f)
                .modifier("lalt", "Alt", 1.5f)
                .key("space", "", 6f)
                .modifier("ralt", "Alt", 1.5f)
                .modifier("rwin", "Win", 1.5f)
                .modifier("rctrl", "Ctrl", 1.5f);

        // Navigation block
        add(keys, "printscreen", "PrtSc", NAV_X, ROW_FUNCTION, 1f);
        add(keys, "scrolllock", "ScrLk", NAV_X + 1f, ROW_FUNCTION, 1f);
        add(keys, "pause", "Pause", NAV_X + 2f, ROW_FUNCTION, 1f);
        add(keys, "insert", "Ins", NAV_X, ROW_NUMBERS, 1f);
        add(keys, "home", "Home", NAV_X + 1f, ROW_NUMBERS, 1f);
        add(keys, "pageup", "PgUp", NAV_X + 2f, ROW_NUMBERS, 1f);
        add(keys, "delete", "Del", NAV_X, ROW_TOP_LETTERS, 1f);
        add(keys, "end", "End", NAV_X + 1f, ROW_TOP_LETTERS, 1f);
        add(keys, "pagedown", "PgDn", NAV_X + 2f, ROW_TOP_LETTERS, 1f);
        keys.add(new Key("", "Num", null, Kind.NUMPAD_TOGGLE, false, NAV_X, ROW_HOME_LETTERS,
                         1f, 1f));
        keys.add(new Key("", "Move", null, Kind.MOVE, false, NAV_X + 1f, ROW_HOME_LETTERS,
                         1f, 1f));
        add(keys, "up", "↑", NAV_X + 1f, ROW_BOTTOM_LETTERS, 1f);
        add(keys, "left", "←", NAV_X, ROW_BOTTOM, 1f);
        add(keys, "down", "↓", NAV_X + 1f, ROW_BOTTOM, 1f);
        add(keys, "right", "→", NAV_X + 2f, ROW_BOTTOM, 1f);

        // Numeric keypad
        addNumpad(keys, "numlock", "NumLk", 0f, ROW_NUMBERS, 1f, 1f);
        addNumpad(keys, "kpdivide", "/", 1f, ROW_NUMBERS, 1f, 1f);
        addNumpad(keys, "kpmultiply", "*", 2f, ROW_NUMBERS, 1f, 1f);
        addNumpad(keys, "kpminus", "-", 3f, ROW_NUMBERS, 1f, 1f);
        addNumpad(keys, "kp7", "7", 0f, ROW_TOP_LETTERS, 1f, 1f);
        addNumpad(keys, "kp8", "8", 1f, ROW_TOP_LETTERS, 1f, 1f);
        addNumpad(keys, "kp9", "9", 2f, ROW_TOP_LETTERS, 1f, 1f);
        addNumpad(keys, "kpplus", "+", 3f, ROW_TOP_LETTERS, 1f, 2f);
        addNumpad(keys, "kp4", "4", 0f, ROW_HOME_LETTERS, 1f, 1f);
        addNumpad(keys, "kp5", "5", 1f, ROW_HOME_LETTERS, 1f, 1f);
        addNumpad(keys, "kp6", "6", 2f, ROW_HOME_LETTERS, 1f, 1f);
        addNumpad(keys, "kp1", "1", 0f, ROW_BOTTOM_LETTERS, 1f, 1f);
        addNumpad(keys, "kp2", "2", 1f, ROW_BOTTOM_LETTERS, 1f, 1f);
        addNumpad(keys, "kp3", "3", 2f, ROW_BOTTOM_LETTERS, 1f, 1f);
        addNumpad(keys, "kpenter", "Enter", 3f, ROW_BOTTOM_LETTERS, 1f, 2f);
        addNumpad(keys, "kp0", "0", 0f, ROW_BOTTOM, 2f, 1f);
        addNumpad(keys, "kpperiod", ".", 2f, ROW_BOTTOM, 1f, 1f);
        return keys;
    }

    // The IDs of the keys that send key presses, as in the controller bindings
    static List<String> keyIds() {
        final List<String> ids = new ArrayList<>();
        for (Key key : buildKeys()) {
            if (key.kind == Kind.KEY || key.kind == Kind.MODIFIER) {
                ids.add(key.id);
            }
        }
        return ids;
    }

    private static void add(List<Key> keys, String id, String label, float x, float y,
                            float width) {
        keys.add(new Key(id, label, null, Kind.KEY, false, x, y, width, 1f));
    }

    private static void addNumpad(List<Key> keys, String id, String label, float x, float y,
                                  float width, float height) {
        keys.add(new Key(id, label, null, Kind.KEY, true, NUMPAD_X + x, y, width, height));
    }

    private float widthInUnits() {
        return showNumpad ? WIDTH_WITH_NUMPAD : WIDTH_WITHOUT_NUMPAD;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        final int width = MeasureSpec.getSize(widthMeasureSpec);
        final int screenHeight = getResources().getDisplayMetrics().heightPixels;
        final float usableWidth = Math.max(1f, width - cutoutLeftPx - cutoutRightPx);
        final float unit = usableWidth / widthInUnits();
        final int height = Math.round(Math.min(unit * KEY_ASPECT_RATIO * NUM_ROWS,
                                               screenHeight * MAX_HEIGHT_FRACTION));
        setMeasuredDimension(width, height);
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        layoutKeys(width, height);
    }

    private void layoutKeys(int width, int height) {
        final float padding = height * PADDING_FRACTION;
        final float startX = cutoutLeftPx + padding;
        final float startY = (isAtTop ? cutoutTopPx : 0) + padding;
        final float usableWidth = Math.max(1f, width - cutoutLeftPx - cutoutRightPx - 2 * padding);
        final float verticalInset = isAtTop ? cutoutTopPx : cutoutBottomPx;
        final float usableHeight = Math.max(1f, height - verticalInset - 2 * padding);
        final float unitWidth = usableWidth / widthInUnits();
        final float unitHeight = usableHeight / NUM_ROWS;
        for (Key key : keys) {
            key.bounds.set(startX + key.units.left * unitWidth,
                           startY + key.units.top * unitHeight,
                           startX + key.units.right * unitWidth,
                           startY + key.units.bottom * unitHeight);
        }
        keyInset = Math.max(MIN_KEY_INSET_PX, unitHeight * KEY_INSET_FRACTION);
        cornerRadius = unitHeight * CORNER_RADIUS_FRACTION;
        textPaint.setTextSize(unitHeight * TEXT_SIZE_FRACTION);
        smallTextPaint.setTextSize(unitHeight * SMALL_TEXT_SIZE_FRACTION);
    }

    // Drawing

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawColor(panelColour);
        for (Key key : keys) {
            if (key.isNumpad && !showNumpad) {
                continue;
            }
            final boolean isDown = isDown(key);
            final boolean isSpecial = key.kind != Kind.KEY || key.label.length() > 1;
            keyPaint.setColor(isDown ? pressedColour : isSpecial ? specialKeyColour : keyColour);
            final float left = key.bounds.left + keyInset;
            final float top = key.bounds.top + keyInset;
            final float right = key.bounds.right - keyInset;
            final float bottom = key.bounds.bottom - keyInset;
            canvas.drawRoundRect(left, top, right, bottom, cornerRadius, cornerRadius, keyPaint);

            final int colour = isDown ? pressedTextColour
                                      : isSpecial ? specialTextColour : textColour;
            textPaint.setColor(colour);
            final float centreY = (top + bottom) / 2
                    - (textPaint.descent() + textPaint.ascent()) / 2;
            if (key.shiftLabel != null) {
                // The shifted symbol in the top-left corner, like on a real key
                smallTextPaint.setColor(colour);
                canvas.drawText(key.shiftLabel, left + keyInset * 2,
                                top + keyInset - smallTextPaint.ascent(), smallTextPaint);
                canvas.drawText(key.label, (left + right) / 2,
                                centreY + (bottom - top) * SHIFTED_KEY_LABEL_OFFSET, textPaint);
            } else {
                canvas.drawText(label(key), (left + right) / 2, centreY, textPaint);
            }
        }
    }

    private String label(Key key) {
        if (key.kind == Kind.MOVE) {
            return isAtTop ? "Down" : "Up";
        }
        return key.label;
    }

    private boolean isHeldByPointer(Key key) {
        for (int i = 0; i < pointerKeys.size(); ++i) {
            if (pointerKeys.valueAt(i) == key) {
                return true;
            }
        }
        return false;
    }

    private boolean isDown(Key key) {
        if (key.kind == Kind.NUMPAD_TOGGLE) {
            return showNumpad;
        }
        if (Boolean.TRUE.equals(latched.get(key.id))) {
            return true;
        }
        return isHeldByPointer(key);
    }

    // Touch

    private Key keyAt(float x, float y) {
        for (Key key : keys) {
            if ((!key.isNumpad || showNumpad) && key.bounds.contains(x, y)) {
                return key;
            }
        }
        return null;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        final int action = event.getActionMasked();
        final int index = event.getActionIndex();
        final int pointerId = event.getPointerId(index);
        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                final Key key = keyAt(event.getX(index), event.getY(index));
                if (key != null) {
                    final boolean alreadyHeld = isHeldByPointer(key);
                    pointerKeys.put(pointerId, key);
                    if (!alreadyHeld) {
                        onKeyDown(key);
                    }
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                }
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                // Cancel a pressed key if the finger slides off its bounds
                for (int i = 0; i < event.getPointerCount(); ++i) {
                    final int id = event.getPointerId(i);
                    final Key held = pointerKeys.get(id);
                    if (held != null && !held.bounds.contains(event.getX(i), event.getY(i))) {
                        pointerKeys.remove(id);
                        if (!isHeldByPointer(held)) {
                            onKeyCanceled(held);
                        }
                    }
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                final Key key = pointerKeys.get(pointerId);
                pointerKeys.remove(pointerId);
                if (key != null && !isHeldByPointer(key)) {
                    onKeyUp(key);
                }
                if (action == MotionEvent.ACTION_UP) {
                    performClick();
                }
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                releaseAll();
                break;
            default:
                break;
        }
        invalidate();
        // Touches on the keyboard never reach the game
        return true;
    }

    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }

    private void onKeyDown(Key key) {
        switch (key.kind) {
            case KEY:
                nativeKey(key.id, true);
                for (String modifier : usedWhileHeld.keySet()) {
                    usedWhileHeld.put(modifier, true);
                }
                break;
            case MODIFIER:
                if (Boolean.TRUE.equals(latched.remove(key.id))) {
                    // A second tap releases a latched modifier
                    nativeKey(key.id, false);
                } else {
                    nativeKey(key.id, true);
                    usedWhileHeld.put(key.id, false);
                }
                break;
            default:
                break;
        }
    }

    private void onKeyCanceled(Key key) {
        switch (key.kind) {
            case KEY:
                nativeKey(key.id, false);
                break;
            case MODIFIER:
                if (usedWhileHeld.remove(key.id) != null) {
                    nativeKey(key.id, false);
                }
                break;
            default:
                break;
        }
    }

    private void onKeyUp(Key key) {
        switch (key.kind) {
            case KEY:
                nativeKey(key.id, false);
                releaseLatched();
                break;
            case MODIFIER: {
                // Null when this press released a latched modifier
                final Boolean wasUsed = usedWhileHeld.remove(key.id);
                if (wasUsed == null) {
                    break;
                }
                if (wasUsed) {
                    nativeKey(key.id, false);
                } else {
                    latched.put(key.id, true);
                }
                break;
            }
            case NUMPAD_TOGGLE:
                showNumpad = !showNumpad;
                prefs.edit().putBoolean(PREF_NUMPAD, showNumpad).apply();
                requestLayout();
                break;
            case MOVE:
                isAtTop = !isAtTop;
                prefs.edit().putBoolean(PREF_AT_TOP, isAtTop).apply();
                applyPosition();
                if (getWidth() > 0 && getHeight() > 0) {
                    layoutKeys(getWidth(), getHeight());
                }
                break;
            case HIDE:
                hide();
                break;
        }
    }

    private void releaseLatched() {
        for (String modifier : latched.keySet()) {
            nativeKey(modifier, false);
        }
        latched.clear();
    }

    // Releases every key, so none stays stuck in DOS
    void releaseAll() {
        for (int i = 0; i < pointerKeys.size(); ++i) {
            final Key key = pointerKeys.valueAt(i);
            if (key.kind == Kind.KEY || key.kind == Kind.MODIFIER) {
                nativeKey(key.id, false);
            }
        }
        pointerKeys.clear();
        usedWhileHeld.clear();
        releaseLatched();
        invalidate();
    }

    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (!hasWindowFocus) {
            releaseAll();
        }
    }

    // Showing and hiding

    // Adds the keyboard over the emulator's view
    static PcKeyboardView attach(ViewGroup layout) {
        final PcKeyboardView view = new PcKeyboardView(layout.getContext());
        view.setVisibility(GONE);
        layout.addView(view, new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        view.applyPosition();
        ViewCompat.requestApplyInsets(view);
        return view;
    }

    private void applyPosition() {
        final RelativeLayout.LayoutParams params =
                (RelativeLayout.LayoutParams) getLayoutParams();
        params.removeRule(RelativeLayout.ALIGN_PARENT_TOP);
        params.removeRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        params.addRule(isAtTop ? RelativeLayout.ALIGN_PARENT_TOP
                               : RelativeLayout.ALIGN_PARENT_BOTTOM);
        setLayoutParams(params);
    }

    void show() {
        setVisibility(VISIBLE);
        bringToFront();
        ViewCompat.requestApplyInsets(this);
    }

    void hide() {
        releaseAll();
        setVisibility(GONE);
    }

    boolean isOpen() {
        return getVisibility() == VISIBLE;
    }

    void toggle() {
        if (getVisibility() == VISIBLE) {
            hide();
        } else {
            show();
        }
    }
}
