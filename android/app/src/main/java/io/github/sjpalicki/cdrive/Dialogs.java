// SPDX-FileCopyrightText:  2026-2026 The DOSBox Staging Team
// SPDX-License-Identifier: GPL-2.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.Context;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.function.IntConsumer;

// Material dialogs shared by the settings screens
final class Dialogs {

    private Dialogs() {}

    // Lets the user pick one of the labels; the dialog closes on a pick, which
    // is passed to onChosen as the label's index. No label is checked if
    // checkedIndex is -1.
    static void showSingleChoice(Context context, int titleRes, String[] labels,
                                 int checkedIndex, IntConsumer onChosen) {
        new MaterialAlertDialogBuilder(context)
                .setTitle(titleRes)
                .setSingleChoiceItems(labels, checkedIndex, (dialog, which) -> {
                    dialog.dismiss();
                    onChosen.accept(which);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
}
