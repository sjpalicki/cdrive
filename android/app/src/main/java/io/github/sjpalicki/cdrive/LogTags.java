// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

// Shared logcat tag matching Android::LogTag in src/platform/android/android.cpp
// so `adb logcat -s CDrive SDL` captures all app logs
final class LogTags {
    static final String CDRIVE = "CDrive";

    private LogTags() {}
}
