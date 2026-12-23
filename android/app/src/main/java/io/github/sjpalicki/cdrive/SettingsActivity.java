// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.LinearLayout;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.color.DynamicColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;


// The app's settings. Actions that start DOSBox or close the app are handed
// back to LauncherActivity as the result.
public class SettingsActivity extends AppCompatActivity {

    private static final String TAG = LogTags.CDRIVE;

    static final String EXTRA_ACTION = "action";
    static final String ACTION_RUN_PROMPT = "run_prompt";
    static final String ACTION_RUN_MAPPER = "run_mapper";
    static final String ACTION_QUIT = "quit";

    private static final String SOURCE_URL = "https://github.com/sjpalicki/cdrive";

    // The touch modes in the order of the choices
    private static final int TOUCHPAD_MODE_INDEX = 0;
    private static final int TABLET_MODE_INDEX = 1;
    private static final int NO_SELECTION = -1;

    private BackgroundRunner background;

    private LinearLayout list;
    private View folderRow;
    private View controllerRow;
    private View touchRow;
    private View keyboardRow;
    private View themeRow;
    private ActivityResultLauncher<Uri> pickRootFolder;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeSettings.apply(this);
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        final MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        list = findViewById(R.id.settings_list);
        ThemeSettings.enableEdgeToEdge(this, findViewById(R.id.app_bar),
                                       findViewById(R.id.scroll_view), null);
        background = new BackgroundRunner(findViewById(R.id.progress));
        pickRootFolder = registerForActivityResult(
                new ActivityResultContracts.OpenDocumentTree(), this::onRootFolderPicked);

        buildRows();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Summaries can change on the controller screen
        refresh();
    }

    @Override
    protected void onDestroy() {
        background.shutdown();
        super.onDestroy();
    }

    private void buildRows() {
        SettingRows.addHeader(list, R.string.settings_storage);
        folderRow = SettingRows.addRow(list, R.drawable.ic_folder,
                                       getString(R.string.settings_folder_title), null,
                                       v -> pickRootFolder.launch(DosboxFolder.get(this)));

        SettingRows.addHeader(list, R.string.settings_input);
        controllerRow = SettingRows.addRow(list, R.drawable.ic_gamepad,
                                           getString(R.string.settings_controller), null,
                                           v -> startActivity(
                                                   new Intent(this, ControllerActivity.class)));
        touchRow = SettingRows.addRow(list, R.drawable.ic_touch,
                                      getString(R.string.settings_touch), null,
                                      v -> chooseTouchMode());
        keyboardRow = SettingRows.addRow(list, R.drawable.ic_keyboard,
                                         getString(R.string.settings_keyboard), null,
                                         v -> chooseKeyboardOpacity());
        SettingRows.addRow(list, R.drawable.ic_tune, getString(R.string.menu_mapper_advanced),
                           getString(R.string.settings_mapper_summary),
                           v -> finishWith(ACTION_RUN_MAPPER));

        SettingRows.addHeader(list, R.string.settings_appearance);
        themeRow = SettingRows.addRow(list, R.drawable.ic_palette,
                                      getString(R.string.settings_theme), null,
                                      v -> chooseTheme());

        SettingRows.addHeader(list, R.string.settings_dosbox);
        SettingRows.addRow(list, R.drawable.ic_terminal,
                           getString(R.string.settings_dosbox_prompt), null,
                           v -> finishWith(ACTION_RUN_PROMPT));
        SettingRows.addRow(list, R.drawable.ic_info, getString(R.string.settings_about_title),
                           getString(R.string.settings_version, versionName()),
                           v -> showAbout());
        SettingRows.addRow(list, R.drawable.ic_power, getString(R.string.menu_quit_app), null,
                           v -> finishWith(ACTION_QUIT));
    }

    private void refresh() {
        final Uri root = DosboxFolder.get(this);
        SettingRows.setSummary(folderRow, (root != null)
                ? StorageNames.describeTree(this, root)
                : getString(R.string.no_folder_chosen));

        final boolean usesJoystick = ControllerBindings.load(this).usesJoystick();
        SettingRows.setSummary(controllerRow, getString(usesJoystick
                ? R.string.settings_controller_joystick
                : R.string.settings_controller_bindings));

        SettingRows.setSummary(touchRow, getString(TouchSettings.isTabletMode(this)
                ? R.string.touch_tablet
                : R.string.touch_touchpad));

        SettingRows.setSummary(keyboardRow, getString(
                R.string.settings_keyboard_opacity, PcKeyboardView.opacity(this)));

        SettingRows.setSummary(themeRow, getString(ThemeSettings.labelRes(
                ThemeSettings.getMode(this))));
    }

    private void finishWith(String action) {
        setResult(RESULT_OK, new Intent().putExtra(EXTRA_ACTION, action));
        finish();
    }

    private void chooseTouchMode() {
        final String[] labels = {
            getString(R.string.touch_touchpad_description),
            getString(R.string.touch_tablet_description),
        };
        final int checked = TouchSettings.isTabletMode(this) ? TABLET_MODE_INDEX
                                                             : TOUCHPAD_MODE_INDEX;
        Dialogs.showSingleChoice(this, R.string.settings_touch, labels, checked, which -> {
            TouchSettings.setTabletMode(this, which == TABLET_MODE_INDEX);
            refresh();
        });
    }

    private void chooseKeyboardOpacity() {
        final int[] values = PcKeyboardView.OPACITY_CHOICES;
        final String[] labels = new String[values.length];
        int checked = NO_SELECTION;
        for (int i = 0; i < values.length; ++i) {
            labels[i] = values[i] + "%";
            if (values[i] == PcKeyboardView.opacity(this)) {
                checked = i;
            }
        }
        Dialogs.showSingleChoice(this, R.string.settings_keyboard_opacity_title, labels, checked,
                                 which -> {
            PcKeyboardView.setOpacity(this, values[which]);
            refresh();
        });
    }

    private void chooseTheme() {
        final int[] modes = {
            ThemeSettings.MODE_SYSTEM,
            ThemeSettings.MODE_LIGHT,
            ThemeSettings.MODE_DARK,
        };
        final String[] labels = {
            getString(R.string.theme_system),
            getString(R.string.theme_light),
            getString(R.string.theme_dark),
        };
        final int current = ThemeSettings.getMode(this);
        int checked = 0;
        for (int i = 0; i < modes.length; ++i) {
            if (modes[i] == current) {
                checked = i;
                break;
            }
        }
        Dialogs.showSingleChoice(this, R.string.settings_theme, labels, checked, which -> {
            ThemeSettings.setMode(this, modes[which]);
            refresh();
        });
    }

    private void onRootFolderPicked(Uri treeUri) {
        if (treeUri == null) {
            return;
        }
        if (!StorageNames.isSupported(treeUri)) {
            showMessage(R.string.unsupported_folder);
            return;
        }
        background.run(() -> DosboxFolder.setUp(this, treeUri), success -> {
            if (!Boolean.TRUE.equals(success)) {
                showMessage(R.string.root_setup_failed);
            }
            refresh();
        });
    }

    private void showMessage(int messageId) {
        Snackbar.make(findViewById(R.id.root_layout), messageId, Snackbar.LENGTH_LONG).show();
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            Log.e(TAG, "Cannot read the version", e);
            return "";
        }
    }

    private static final String LICENSE_NOTICE_ASSET = "licenses/LICENSE";
    private static final String GPL3_LICENSE_ASSET = "licenses/GPL-3.0.txt";

    private void showAbout() {
        new MaterialAlertDialogBuilder(this)
                .setIcon(R.drawable.ic_app_logo)
                .setTitle(R.string.app_name)
                .setMessage(R.string.about_message)
                .setNeutralButton(R.string.about_source, (d, w) -> startActivity(
                        new Intent(Intent.ACTION_VIEW, Uri.parse(SOURCE_URL))))
                .setNegativeButton(R.string.about_license, (d, w) -> showLicense())
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private void showLicense() {
        background.run(this::readBundledLicenses, text -> {
            if (isFinishing() || isDestroyed() || text == null) {
                return;
            }
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.about_license_title)
                    .setMessage(text)
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
        });
    }

    private String readBundledLicenses() {
        final StringBuilder out = new StringBuilder();
        for (String asset : new String[] {LICENSE_NOTICE_ASSET, GPL3_LICENSE_ASSET}) {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(getAssets().open(asset), StandardCharsets.UTF_8))) {
                if (out.length() > 0) {
                    out.append("\n\n");
                }
                String line;
                while ((line = reader.readLine()) != null) {
                    out.append(line).append('\n');
                }
            } catch (IOException e) {
                Log.w(TAG, "Cannot read bundled license " + asset, e);
            }
        }
        return out.length() > 0 ? out.toString() : null;
    }
}
