// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.color.DynamicColors;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.slider.Slider;
import com.google.android.material.snackbar.Snackbar;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;

// Lists the controller's buttons and sticks and lets the user bind each one
// to a key, a mouse button or (for sticks and the d-pad) mouse movement or
// direction keys
public class ControllerActivity extends AppCompatActivity {

    private static final String TAG = LogTags.DOSBOX;

    private BackgroundRunner background;
    private ControllerBindings bindings;
    private LinearLayout list;
    private MaterialSwitch joystickSwitch;
    private Slider speedSlider;
    private TextView speedLabel;
    private MaterialButtonToggleGroup playerToggle;

    // The player whose bindings are shown
    private int player = ControllerBindings.PLAYER1;

    // How rows look while the bindings are off in joystick mode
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
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_controller);

        background = new BackgroundRunner(findViewById(R.id.progress));

        final MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());
        toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.action_save) {
                saveToFile.launch(ControllerBindings.FILE_NAME);
                return true;
            }
            if (item.getItemId() == R.id.action_load) {
                loadFromFile.launch(new String[] {"*/*"});
                return true;
            }
            if (item.getItemId() == R.id.action_reset) {
                bindings = ControllerBindings.defaults();
                bindings.save(this);
                refresh();
                Snackbar.make(list, R.string.controller_reset_done, Snackbar.LENGTH_SHORT).show();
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
            bindings.save(this);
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

        bindings = ControllerBindings.load(this);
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

    private void saveSpeed() {
        final int speed = Math.round(speedSlider.getValue());
        if (speed != bindings.mouseSpeed()) {
            bindings.setMouseSpeed(speed);
            bindings.save(this);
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
        final StringWriter snapshot = new StringWriter();
        try {
            bindings.write(snapshot);
        } catch (IOException e) {
            Log.e(TAG, "Cannot serialise bindings", e);
            showMessage(R.string.controller_save_failed);
            return;
        }
        final String text = snapshot.toString();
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
        }, success -> showMessage(Boolean.TRUE.equals(success)
                ? R.string.controller_saved
                : R.string.controller_save_failed));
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
            bindings.save(this);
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

        list.removeAllViews();
        final LayoutInflater inflater = LayoutInflater.from(this);
        final boolean hasDpadButtons = ControllerBindings.SEPARATE_BUTTONS.equals(
                bindings.get(player, ControllerBindings.DPAD));
        for (ControllerBindings.Input input : ControllerBindings.INPUTS) {
            if (input.isDpadButton() && !hasDpadButtons) {
                continue;
            }
            final View row = inflater.inflate(R.layout.item_binding, list, false);
            ((TextView) row.findViewById(R.id.input_name)).setText(input.labelRes);
            ((TextView) row.findViewById(R.id.input_binding))
                    .setText(ControllerBindings.describe(this, bindings.get(player, input)));
            row.setEnabled(enabled);
            row.setAlpha(enabled ? 1.0f : DISABLED_ROW_ALPHA);
            row.setOnClickListener(v -> choose(input));
            list.addView(row);
        }
    }

    private void bind(ControllerBindings.Input input, String action) {
        bindings.set(player, input, action);
        bindings.save(this);
        refresh();
    }

    private void choose(ControllerBindings.Input input) {
        final String current = bindings.get(player, input);
        if (!input.isButton()) {
            chooseFrom(input, input.choices, current);
            return;
        }
        // Buttons: none, a mouse button, or a key from a second list
        final String[] actions = new String[ControllerBindings.MOUSE_BUTTON_ACTIONS.length + 2];
        actions[0] = ControllerBindings.NONE;
        System.arraycopy(ControllerBindings.MOUSE_BUTTON_ACTIONS, 0, actions, 1,
                         ControllerBindings.MOUSE_BUTTON_ACTIONS.length);
        final int keyIndex = actions.length - 1;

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
        int checked = -1;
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
        return -1;
    }
}
