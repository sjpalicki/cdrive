// SPDX-FileCopyrightText:  2026-2026 DOSBox Staging for Android Contributors
// SPDX-License-Identifier: GPL-2.0-or-later

package io.github.sjpalicki.cdrive;

// Shared logcat tag matching Android::LogTag in src/platform/android/android.cpp
// so `adb logcat -s DOSBox SDL` captures all app logs
final class LogTags {
    static final String DOSBOX = "DOSBox";

    private LogTags() {}
}
