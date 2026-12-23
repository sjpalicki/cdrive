// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.util.Log;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.color.DynamicColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.slider.Slider;
import com.google.android.material.snackbar.Snackbar;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// Lists the controller's buttons and sticks and lets the user bind each one
// to a key, a mouse button or (for sticks and the d-pad) mouse movement or
// direction keys. When started with EXTRA_PROFILE_URI, edits that game's active
// controller profile and syncs changes back to the profile file.
public class ControllerActivity extends AppCompatActivity {

    private static final String TAG = LogTags.CDRIVE;

    static final String EXTRA_PROFILE_URI = "profile_uri";
    static final String EXTRA_PROFILE_NAME = "profile_name";

    private static final int NO_SELECTION = -1;
    private static final float TRIGGER_DETECT_THRESHOLD = 0.5f;

    private BackgroundRunner background;
    private ControllerBindings bindings;
    private Uri profileUri;
    private LinearLayout list;
    private MaterialSwitch joystickSwitch;
    private Slider speedSlider;
    private TextView speedLabel;
    private MaterialButtonToggleGroup playerToggle;

    // Reusable row views keyed by input ID so refresh() updates in place without jumping focus
    private final Map<String, View> rowViews = new HashMap<>();
    private Boolean showingDpadButtons = null;

    // The player whose bindings are shown
    private int player = ControllerBindings.PLAYER1;

    // How rows look while the bindings are on or off in joystick mode
    private static final float ENABLED_ROW_ALPHA = 1.0f;
    private static final float DISABLED_ROW_ALPHA = 0.5f;

    // Saved and loaded bindings files; the file pickers open in the
    // Config folder of the CDrive folder
    private final ActivityResultLauncher<String> saveToFile = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("text/plain") {
                @Override
                public Intent createIntent(Context context, String input) {
                    return withConfigFolder(super.createIntent(context, input));
                }
            }, this::onSaveFileChosen);
    private final ActivityResultLauncher<String[]> loadFromFile = registerForActivityResult(
            new ActivityResultContracts.OpenDocument() {
                @Override
                public Intent createIntent(Context context, String[] input) {
                    return withConfigFolder(super.createIntent(context, input));
                }
            }, this::onLoadFileChosen);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeSettings.apply(this);
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_controller);
        ThemeSettings.enableEdgeToEdge(this, findViewById(R.id.app_bar),
                                       findViewById(R.id.scroll_view), null);

        background = new BackgroundRunner(findViewById(R.id.progress));

        final String profileUriStr = getIntent().getStringExtra(EXTRA_PROFILE_URI);
        if (profileUriStr != null && !profileUriStr.isEmpty()) {
            profileUri = Uri.parse(profileUriStr);
        }

        final MaterialToolbar toolbar = findViewById(R.id.toolbar);
        if (profileUri != null) {
            final String profileName = getIntent().getStringExtra(EXTRA_PROFILE_NAME);
            if (profileName != null && !profileName.isEmpty()) {
                toolbar.setSubtitle(getString(R.string.controller_profile_subtitle, profileName));
            }
        }
        toolbar.setNavigationOnClickListener(v -> finish());
        toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.action_detect_button) {
                showDetectButtonDialog();
                return true;
            }
            if (item.getItemId() == R.id.action_save) {
                saveToFile.launch(ControllerBindings.FILE_NAME);
                return true;
            }
            if (item.getItemId() == R.id.action_load) {
                loadFromFile.launch(new String[] {"*/*"});
                return true;
            }
            if (item.getItemId() == R.id.action_reset) {
                confirmReset();
                return true;
            }
            return false;
        });

        list = findViewById(R.id.binding_list);
        joystickSwitch = findViewById(R.id.joystick_switch);
        joystickSwitch.setOnCheckedChangeListener((button, checked) -> {
            if (checked == bindings.usesJoystick()) {
                return;
            }
            bindings.setUsesJoystick(checked);
            saveBindings();
            refresh();
            Snackbar.make(list, R.string.controller_joystick_note, Snackbar.LENGTH_LONG).show();
        });

        playerToggle = findViewById(R.id.player_toggle);
        playerToggle.check(R.id.player1_button);
        playerToggle.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (isChecked) {
                player = (checkedId == R.id.player2_button) ? ControllerBindings.PLAYER2
                                                            : ControllerBindings.PLAYER1;
                refresh();
            }
        });

        speedSlider = findViewById(R.id.speed_slider);
        speedLabel = findViewById(R.id.speed_label);
        speedSlider.setLabelFormatter(value -> Math.round(value) + "%");
        speedSlider.addOnChangeListener((slider, value, fromUser) ->
                speedLabel.setText(getString(R.string.controller_speed, Math.round(value))));
        speedSlider.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
            @Override
            public void onStartTrackingTouch(Slider slider) {}

            @Override
            public void onStopTrackingTouch(Slider slider) {
                saveSpeed();
            }
        });

        final LayoutInflater inflater = LayoutInflater.from(this);
        for (ControllerBindings.Input input : ControllerBindings.INPUTS) {
            final View row = inflater.inflate(R.layout.item_binding, list, false);
            ((TextView) row.findViewById(R.id.input_name)).setText(input.labelRes);
            row.setOnClickListener(v -> choose(input));
            rowViews.put(input.id, row);
        }

        bindings = (profileUri != null)
                ? ControllerBindings.loadActive(this)
                : ControllerBindings.load(this);
        refresh();
    }

    @Override
    protected void onPause() {
        super.onPause();
        // Also covers changes made with keys or a controller
        saveSpeed();
    }

    @Override
    protected void onDestroy() {
        if (background != null) {
            background.shutdown();
        }
        super.onDestroy();
    }

    private void saveBindings() {
        if (profileUri != null) {
            bindings.saveActive(this);
            writeBindingsToUriAsync(profileUri, false);
        } else {
            bindings.save(this);
        }
    }

    private void saveSpeed() {
        final int speed = Math.round(speedSlider.getValue());
        if (speed != bindings.mouseSpeed()) {
            bindings.setMouseSpeed(speed);
            saveBindings();
        }
    }

    private void confirmReset() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.controller_reset_title)
                .setMessage(R.string.controller_reset_message)
                .setPositiveButton(R.string.controller_reset, (d, w) -> {
                    bindings = ControllerBindings.defaults();
                    saveBindings();
                    refresh();
                    Snackbar.make(list, R.string.controller_reset_done, Snackbar.LENGTH_SHORT)
                            .show();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    // Lets handheld users press any physical gamepad button (including A/B/triggers/D-pad)
    // to jump straight to that button's binding dialog without fighting UI navigation.
    private void showDetectButtonDialog() {
        if (bindings.usesJoystick()) {
            showMessage(R.string.controller_joystick_note);
            return;
        }
        final AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.controller_detect_button)
                .setMessage(R.string.controller_detect_message)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dialog.setOnKeyListener((d, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN || event.getRepeatCount() != 0) {
                return false;
            }
            final String inputId = keyCodeToInputId(
                    keyCode,
                    ControllerBindings.SEPARATE_BUTTONS.equals(
                            bindings.get(player, ControllerBindings.DPAD)));
            if (inputId == null) {
                return false;
            }
            dialog.dismiss();
            selectAndBindInput(inputId);
            return true;
        });
        dialog.setOnShowListener(d -> {
            if (dialog.getWindow() == null) {
                return;
            }
            dialog.getWindow().getDecorView().setOnGenericMotionListener((v, event) -> {
                if (event.getAction() != MotionEvent.ACTION_MOVE) {
                    return false;
                }
                final float lt = Math.max(event.getAxisValue(MotionEvent.AXIS_LTRIGGER),
                                          event.getAxisValue(MotionEvent.AXIS_BRAKE));
                final float rt = Math.max(event.getAxisValue(MotionEvent.AXIS_RTRIGGER),
                                          event.getAxisValue(MotionEvent.AXIS_GAS));
                if (lt >= TRIGGER_DETECT_THRESHOLD) {
                    dialog.dismiss();
                    selectAndBindInput("lt");
                    return true;
                }
                if (rt >= TRIGGER_DETECT_THRESHOLD) {
                    dialog.dismiss();
                    selectAndBindInput("rt");
                    return true;
                }
                return false;
            });
        });
        dialog.show();
    }

    private void selectAndBindInput(String inputId) {
        for (ControllerBindings.Input input : ControllerBindings.INPUTS) {
            if (input.id.equals(inputId)) {
                final View row = rowViews.get(inputId);
                if (row != null && row.getParent() != null) {
                    row.requestFocus();
                }
                choose(input);
                return;
            }
        }
    }

    // Maps an Android gamepad KeyEvent code to a ControllerBindings input ID, or null.
    static String keyCodeToInputId(int keyCode, boolean separateDpadButtons) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_BUTTON_A: return "a";
            case KeyEvent.KEYCODE_BUTTON_B: return "b";
            case KeyEvent.KEYCODE_BUTTON_X: return "x";
            case KeyEvent.KEYCODE_BUTTON_Y: return "y";
            case KeyEvent.KEYCODE_BUTTON_L1: return "lb";
            case KeyEvent.KEYCODE_BUTTON_R1: return "rb";
            case KeyEvent.KEYCODE_BUTTON_L2: return "lt";
            case KeyEvent.KEYCODE_BUTTON_R2: return "rt";
            case KeyEvent.KEYCODE_BUTTON_THUMBL: return "l3";
            case KeyEvent.KEYCODE_BUTTON_THUMBR: return "r3";
            case KeyEvent.KEYCODE_BUTTON_SELECT: return "back";
            case KeyEvent.KEYCODE_BUTTON_START: return "start";
            case KeyEvent.KEYCODE_DPAD_UP:
                return separateDpadButtons ? "dpad_up" : ControllerBindings.DPAD;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return separateDpadButtons ? "dpad_down" : ControllerBindings.DPAD;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return separateDpadButtons ? "dpad_left" : ControllerBindings.DPAD;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return separateDpadButtons ? "dpad_right" : ControllerBindings.DPAD;
            default:
                return null;
        }
    }

    private Intent withConfigFolder(Intent intent) {
        final Uri configUri = DosboxFolder.getConfigUri(this);
        if (configUri != null) {
            intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, configUri);
        }
        return intent;
    }

    private void onSaveFileChosen(Uri uri) {
        if (uri == null) {
            return;
        }
        saveSpeed();
        writeBindingsToUriAsync(uri, true);
    }

    private void writeBindingsToUriAsync(Uri uri, boolean notifyOnSuccess) {
        final String text;
        try {
            text = bindings.writeToString();
        } catch (IOException e) {
            Log.e(TAG, "Cannot serialise bindings", e);
            showMessage(R.string.controller_save_failed);
            return;
        }
        background.run(() -> {
            try (OutputStream stream = getContentResolver().openOutputStream(uri, "wt")) {
                if (stream == null) {
                    return false;
                }
                try (Writer writer = new OutputStreamWriter(stream, StandardCharsets.UTF_8)) {
                    writer.write(text);
                }
                return true;
            } catch (IOException | RuntimeException e) {
                Log.e(TAG, "Cannot save the bindings to " + uri, e);
                return false;
            }
        }, success -> {
            if (!Boolean.TRUE.equals(success)) {
                showMessage(R.string.controller_save_failed);
            } else if (notifyOnSuccess) {
                showMessage(R.string.controller_saved);
            }
        });
    }

    private void onLoadFileChosen(Uri uri) {
        if (uri == null) {
            return;
        }
        background.run(() -> {
            try (InputStream stream = getContentResolver().openInputStream(uri)) {
                if (stream == null) {
                    return null;
                }
                try (Reader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                    return ControllerBindings.read(reader);
                }
            } catch (IOException | RuntimeException e) {
                Log.e(TAG, "Cannot load the bindings from " + uri, e);
                return null;
            }
        }, loaded -> {
            if (loaded == null) {
                showMessage(R.string.controller_load_failed);
                return;
            }
            bindings = loaded;
            saveBindings();
            refresh();
            showMessage(R.string.controller_loaded);
        });
    }

    private void showMessage(int messageId) {
        Snackbar.make(list, messageId, Snackbar.LENGTH_SHORT).show();
    }

    private void refresh() {
        joystickSwitch.setChecked(bindings.usesJoystick());
        final boolean enabled = !bindings.usesJoystick();

        speedSlider.setValue(bindings.mouseSpeed());
        speedLabel.setText(getString(R.string.controller_speed, bindings.mouseSpeed()));
        speedSlider.setEnabled(enabled);
        for (int i = 0; i < playerToggle.getChildCount(); ++i) {
            playerToggle.getChildAt(i).setEnabled(enabled);
        }

        final boolean hasDpadButtons = ControllerBindings.SEPARATE_BUTTONS.equals(
                bindings.get(player, ControllerBindings.DPAD));

        // Only attach/detach rows when the d-pad mode changes; otherwise update
        // existing views in place so handheld controller focus never jumps.
        if (showingDpadButtons == null || showingDpadButtons != hasDpadButtons) {
            final View focused = getCurrentFocus();
            list.removeAllViews();
            for (ControllerBindings.Input input : ControllerBindings.INPUTS) {
                if (input.isDpadButton() && !hasDpadButtons) {
                    continue;
                }
                list.addView(rowViews.get(input.id));
            }
            showingDpadButtons = hasDpadButtons;
            if (focused != null && focused.getParent() == list) {
                focused.requestFocus();
            }
        }

        for (ControllerBindings.Input input : ControllerBindings.INPUTS) {
            if (input.isDpadButton() && !hasDpadButtons) {
                continue;
            }
            final View row = rowViews.get(input.id);
            ((TextView) row.findViewById(R.id.input_binding))
                    .setText(ControllerBindings.describe(this, bindings.get(player, input)));
            row.setEnabled(enabled);
            row.setAlpha(enabled ? ENABLED_ROW_ALPHA : DISABLED_ROW_ALPHA);
        }
    }

    private void bind(ControllerBindings.Input input, String action) {
        bindings.set(player, input, action);
        saveBindings();
        refresh();
    }

    private void choose(ControllerBindings.Input input) {
        final String current = bindings.get(player, input);
        if (!input.isButton()) {
            chooseFrom(input, input.choices, current);
            return;
        }
        // Buttons: none, mouse buttons, or a key from a second list
        final List<String> actionList = new ArrayList<>();
        actionList.add(ControllerBindings.NONE);
        for (String mouseAction : ControllerBindings.MOUSE_BUTTON_ACTIONS) {
            actionList.add(mouseAction);
        }
        final int keyIndex = actionList.size();
        actionList.add(null);
        final String[] actions = actionList.toArray(new String[0]);

        final String[] labels = describeAll(actions);
        final boolean isKey = ControllerBindings.isKeyAction(current);
        labels[keyIndex] = isKey ? ControllerBindings.describe(this, current)
                                 : getString(R.string.action_choose_key);

        final int checked = isKey ? keyIndex : indexOf(actions, current);
        Dialogs.showSingleChoice(this, input.labelRes, labels, checked, which -> {
            if (which == keyIndex) {
                chooseKey(input, current);
            } else {
                bind(input, actions[which]);
            }
        });
    }

    private void chooseFrom(ControllerBindings.Input input, String[] actions, String current) {
        Dialogs.showSingleChoice(this, input.labelRes, describeAll(actions),
                                 indexOf(actions, current), which -> bind(input, actions[which]));
    }

    private void chooseKey(ControllerBindings.Input input, String current) {
        final ControllerBindings.Key[] keys = ControllerBindings.KEYS;
        final String[] labels = new String[keys.length];
        int checked = NO_SELECTION;
        for (int i = 0; i < keys.length; ++i) {
            labels[i] = keys[i].label;
            if (ControllerBindings.keyAction(keys[i].id).equals(current)) {
                checked = i;
            }
        }
        Dialogs.showSingleChoice(this, R.string.choose_key, labels, checked,
                                 which -> bind(input, ControllerBindings.keyAction(keys[which].id)));
    }

    // Labels for the actions; null actions are left for the caller to fill in
    private String[] describeAll(String[] actions) {
        final String[] labels = new String[actions.length];
        for (int i = 0; i < actions.length; ++i) {
            if (actions[i] != null) {
                labels[i] = ControllerBindings.describe(this, actions[i]);
            }
        }
        return labels;
    }

    private static int indexOf(String[] values, String value) {
        for (int i = 0; i < values.length; ++i) {
            if (value != null && value.equals(values[i])) {
                return i;
            }
        }
        return NO_SELECTION;
    }
}
