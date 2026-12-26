// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.Context;

import androidx.appcompat.app.AlertDialog;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.function.IntConsumer;

// Material dialogs shared by the settings and in-game menu screens
final class Dialogs {

    private static final int TOUCHPAD_MODE_INDEX = 0;
    private static final int TABLET_MODE_INDEX = 1;
    private static final int NO_SELECTION = -1;

    private Dialogs() {}

    // Lets the user pick one of the labels; the dialog closes on a pick, which
    // is passed to onChosen as the label's index. No label is checked if
    // checkedIndex is -1.
    static AlertDialog showSingleChoice(Context context, int titleRes, String[] labels,
                                        int checkedIndex, IntConsumer onChosen) {
        return new MaterialAlertDialogBuilder(context)
                .setTitle(titleRes)
                .setSingleChoiceItems(labels, checkedIndex, (dialog, which) -> {
                    dialog.dismiss();
                    onChosen.accept(which);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    static AlertDialog showTouchMode(Context dialogContext, Context storageContext,
                                     Runnable onChanged) {
        final String[] labels = {
            dialogContext.getString(R.string.touch_touchpad_description),
            dialogContext.getString(R.string.touch_tablet_description),
        };
        final int checked = TouchSettings.isTabletMode(storageContext)
                ? TABLET_MODE_INDEX
                : TOUCHPAD_MODE_INDEX;
        return showSingleChoice(dialogContext, R.string.settings_touch, labels, checked, which -> {
            TouchSettings.setTabletMode(storageContext, which == TABLET_MODE_INDEX);
            if (onChanged != null) {
                onChanged.run();
            }
        });
    }

    static AlertDialog showKeyboardOpacity(Context dialogContext, Context storageContext,
                                           Runnable onChanged) {
        final int[] values = PcKeyboardView.OPACITY_CHOICES;
        final String[] labels = new String[values.length];
        final int current = PcKeyboardView.opacity(storageContext);
        int checked = NO_SELECTION;
        for (int i = 0; i < values.length; ++i) {
            labels[i] = values[i] + "%";
            if (values[i] == current) {
                checked = i;
            }
        }
        return showSingleChoice(dialogContext, R.string.settings_keyboard_opacity_title, labels,
                                checked, which -> {
            PcKeyboardView.setOpacity(storageContext, values[which]);
            if (onChanged != null) {
                onChanged.run();
            }
        });
    }
}
