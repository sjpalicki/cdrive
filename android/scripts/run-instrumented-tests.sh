#!/usr/bin/env bash

# SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
# SPDX-License-Identifier: GPL-3.0-or-later

# Installs the app and its instrumented tests (src/androidTest) on the
# connected device or emulator, runs the tests and fails if any test fails.
#
# Usage: run-instrumented-tests.sh <app apk> <test apk>

set -euo pipefail

if [ $# -ne 2 ]; then
	echo "Usage: $0 <app apk> <test apk>" >&2
	exit 2
fi

readonly APP_APK="$1"
readonly TEST_APK="$2"
readonly RUNNER="androidx.test.runner.AndroidJUnitRunner"

# The test package is the app's ID with ".test" appended
readonly AAPT2="$(ls -d "${ANDROID_HOME:?Set ANDROID_HOME}"/build-tools/*/aapt2 | sort -V | tail -n 1)"
readonly TEST_PACKAGE="$("$AAPT2" dump packagename "$TEST_APK" | tr -d '\r')"

adb wait-for-device
adb install -r "$APP_APK"
adb install -r "$TEST_APK"

output="$(mktemp)"
trap 'rm -f "$output"' EXIT

# Clear earlier boot noise so failure logs come from this test run
adb logcat -c || true

# Prevent freshly booted emulator system/ANR dialogs from stealing Espresso focus
adb shell settings put global hide_error_dialogs 1 || true
adb shell input keyevent KEYCODE_WAKEUP || true
adb shell wm dismiss-keyguard || true
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1 || true

# "am instrument" exits with 0 even when tests fail or zero tests run, so
# verify that at least one test passed and no failures were reported
adb shell am instrument -w "$TEST_PACKAGE/$RUNNER" | tr -d '\r' | tee "$output"

if grep -qE '^OK \([1-9][0-9]* tests?\)' "$output" &&
	! grep -qE 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed' "$output"; then
	echo "All instrumented tests passed"
	exit 0
fi

echo "Instrumented tests failed; the device log follows"
adb logcat -d -s CDrive:V SDL:V AndroidRuntime:E | tail -n 300 || true
exit 1
