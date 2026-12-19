// SPDX-FileCopyrightText:  2026-2026 The DOSBox Staging Team
// SPDX-License-Identifier: GPL-2.0-or-later

package io.github.sjpalicki.cdrive;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

// Builds the Material list rows shared by the settings screen and the
// in-game menu: an icon, a title and an optional summary
final class SettingRows {

    private SettingRows() {}

    static void addHeader(ViewGroup parent, int titleRes) {
        final TextView header = (TextView) LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_setting_header, parent, false);
        header.setText(titleRes);
        parent.addView(header);
    }

    static View addRow(ViewGroup parent, int iconRes, CharSequence title, CharSequence summary,
                       View.OnClickListener onClick) {
        final View row = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_setting, parent, false);
        ((ImageView) row.findViewById(R.id.setting_icon)).setImageResource(iconRes);
        ((TextView) row.findViewById(R.id.setting_title)).setText(title);
        setSummary(row, summary);
        row.setOnClickListener(onClick);
        parent.addView(row);
        return row;
    }

    static void setSummary(View row, CharSequence summary) {
        final TextView view = row.findViewById(R.id.setting_summary);
        view.setText(summary);
        view.setVisibility((summary == null || summary.length() == 0) ? View.GONE
                                                                       : View.VISIBLE);
    }
}
