#!/usr/bin/env bash

# SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
# SPDX-License-Identifier: GPL-3.0-or-later

# Smoke test of a built APK, without a device: checks that it is signed,
# holds the native libraries and all of DOSBox's resources, that every native method
# the Java code declares has its JNI function in libmain.so, and that the
# native libraries only need libraries Android provides or the APK bundles.
#
# Usage: check-apk.sh <apk>
#
# Needs ANDROID_HOME (for apksigner) and ANDROID_NDK_HOME (for llvm-nm and
# llvm-readelf).

set -euo pipefail

if [ $# -ne 1 ]; then
	echo "Usage: $0 <apk>" >&2
	exit 2
fi

readonly APK="$1"
readonly SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
readonly JAVA_DIR="$SCRIPT_DIR/../app/src/main/java"
readonly ABI="arm64-v8a"
readonly MIN_SDK_VERSION=29
readonly MIN_LOAD_ALIGN_BYTES=$((16 * 1024))

# The native libraries an app can link to on Android 10 (API level 29)
readonly SYSTEM_LIBRARIES=(
	libaaudio.so libamidi.so libandroid.so libbinder_ndk.so
	libc.so libcamera2ndk.so libdl.so libEGL.so libGLESv1_CM.so
	libGLESv2.so libGLESv3.so libjnigraphics.so liblog.so libm.so
	libmediandk.so libnativewindow.so libneuralnetworks.so libOpenMAXAL.so
	libOpenSLES.so libstdc++.so libsync.so libvulkan.so libz.so
)

# Storage Access Framework keeps the app free of broad storage permissions
readonly ALLOWED_PERMISSIONS=(
	android.permission.INTERNET
	android.permission.VIBRATE
)
readonly FORBIDDEN_PERMISSIONS=(
	android.permission.MANAGE_EXTERNAL_STORAGE
	android.permission.READ_EXTERNAL_STORAGE
	android.permission.WRITE_EXTERNAL_STORAGE
	android.permission.READ_MEDIA_IMAGES
	android.permission.READ_MEDIA_VIDEO
	android.permission.READ_MEDIA_AUDIO
)

# Java methods invoked from native code via JNI (see android.cpp and saf_fs.cpp)
readonly REQUIRED_JAVA_METHODS=(
	"Lio/github/sjpalicki/cdrive/DosboxActivity; showMenu ()V"
	"Lio/github/sjpalicki/cdrive/DosboxActivity; toggleKeyboard ()V"
	"Lio/github/sjpalicki/cdrive/DosboxActivity; showKeyboard ()V"
	"Lio/github/sjpalicki/cdrive/SafBridge; open (Ljava/lang/String;I)I"
	"Lio/github/sjpalicki/cdrive/SafBridge; stat (Ljava/lang/String;)[J"
	"Lio/github/sjpalicki/cdrive/SafBridge; list (Ljava/lang/String;)[Ljava/lang/String;"
	"Lio/github/sjpalicki/cdrive/SafBridge; mkdir (Ljava/lang/String;)I"
	"Lio/github/sjpalicki/cdrive/SafBridge; rmdir (Ljava/lang/String;)I"
	"Lio/github/sjpalicki/cdrive/SafBridge; unlink (Ljava/lang/String;)I"
	"Lio/github/sjpalicki/cdrive/SafBridge; rename (Ljava/lang/String;Ljava/lang/String;)I"
)

readonly LLVM_BIN="$(ls -d "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME}"/toolchains/llvm/prebuilt/*/bin | head -n 1)"
readonly BUILD_TOOLS_DIR="$(ls -d "${ANDROID_HOME:?Set ANDROID_HOME}"/build-tools/* | sort -V | tail -n 1)"
readonly APKSIGNER="$BUILD_TOOLS_DIR/apksigner"
readonly AAPT2="$BUILD_TOOLS_DIR/aapt2"
readonly DEXDUMP="$BUILD_TOOLS_DIR/dexdump"

failures=0

pass() {
	echo "  ok: $1"
}

fail() {
	echo "  FAILED: $1"
	failures=$((failures + 1))
}

contains() {
	local needle="$1"
	shift
	local item
	for item in "$@"; do
		[ "$item" = "$needle" ] && return 0
	done
	return 1
}

# JNI mangling escapes '_' in package, class and method names as '_1'
jni_escape() {
	printf '%s' "${1//_/_1}"
}

# Extracts method names from Java `native` declarations while ignoring comments
extract_native_methods() {
	awk '
		{
			line = $0
			# Strip block comments
			while (in_block || index(line, "/*") > 0) {
				if (in_block) {
					end_pos = index(line, "*/")
					if (end_pos > 0) {
						line = substr(line, end_pos + 2)
						in_block = 0
					} else {
						line = ""
						break
					}
				} else {
					start_pos = index(line, "/*")
					rest = substr(line, start_pos + 2)
					end_pos = index(rest, "*/")
					if (end_pos > 0) {
						line = substr(line, 1, start_pos - 1) substr(rest, end_pos + 2)
					} else {
						line = substr(line, 1, start_pos - 1)
						in_block = 1
					}
				}
			}
			# Strip single-line comments
			sub(/\/\/.*/, "", line)
			print line
		}
	' "$1" | sed -nE 's/.*(^|[[:space:]])native[[:space:]][^(]*[[:space:]]([A-Za-z0-9_]+)[[:space:]]*\(.*/\2/p'
}

work_dir="$(mktemp -d)"
trap 'rm -rf "$work_dir"' EXIT

unzip -q "$APK" -d "$work_dir"
readonly LIB_DIR="$work_dir/lib/$ABI"

echo "Signature"
if "$APKSIGNER" verify --min-sdk-version "$MIN_SDK_VERSION" "$APK" > /dev/null 2>&1; then
	pass "the APK is signed (v2+ for API $MIN_SDK_VERSION+)"
else
	fail "the APK is not signed or its signature is invalid for API $MIN_SDK_VERSION+"
fi

echo "Permissions"
permissions="$("$AAPT2" dump permissions "$APK" | sed -nE "s/^uses-permission: name='([^']+)'.*/\1/p" | sort -u)"
while IFS= read -r perm; do
	[ -z "$perm" ] && continue
	if contains "$perm" "${FORBIDDEN_PERMISSIONS[@]}"; then
		fail "forbidden storage permission declared: $perm"
	elif contains "$perm" "${ALLOWED_PERMISSIONS[@]}" || [[ "$perm" == *.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION ]]; then
		pass "$perm"
	else
		fail "unexpected permission declared: $perm"
	fi
done <<< "$permissions"

echo "Contents"
for file in AndroidManifest.xml classes.dex \
	"lib/$ABI/libmain.so" "lib/$ABI/libNuked-SC55.so" \
	"assets/licenses/LICENSE" "assets/licenses/GPL-3.0.txt"; do
	if [ -f "$work_dir/$file" ]; then
		pass "$file"
	else
		fail "$file is missing"
	fi
done

# Every file in DOSBox's resources folder must be in the APK for
# LauncherActivity to extract; the packager skips some names by default
readonly RESOURCES_DIR="$SCRIPT_DIR/../../resources"
missing="$(cd "$RESOURCES_DIR" && find . -type f ! -name '.*' | while read -r file; do
	[ -f "$work_dir/assets/resources/$file" ] || echo "$file"
done)"
if [ -z "$missing" ]; then
	pass "all files in resources/"
else
	fail "resources missing from the APK: $(echo "$missing" | tr '\n' ' ')"
fi

echo "JNI functions (Java -> native)"
exported="$("$LLVM_BIN/llvm-nm" -D --defined-only --format=just-symbols "$LIB_DIR/libmain.so")"

# SDL registers its own native methods; the app's are found by name
for symbol in JNI_OnLoad; do
	if grep -qx "$symbol" <<< "$exported"; then
		pass "$symbol"
	else
		fail "$symbol is not exported by libmain.so"
	fi
done
while IFS= read -r source; do
	class="$(jni_escape "$(basename "$source" .java)")"
	package_path="$(jni_escape "$(dirname "${source#"$JAVA_DIR"/}")")"
	while IFS= read -r method; do
		[ -z "$method" ] && continue
		escaped_method="$(jni_escape "$method")"
		symbol="Java_${package_path//\//_}_${class}_${escaped_method}"
		if grep -qx "$symbol" <<< "$exported"; then
			pass "$symbol"
		else
			fail "$symbol is not exported by libmain.so"
		fi
	done < <(extract_native_methods "$source")
done < <(find "$JAVA_DIR/io/github/sjpalicki/cdrive" -name '*.java' | sort)

plugin_exports="$("$LLVM_BIN/llvm-nm" -D --defined-only --format=just-symbols "$LIB_DIR/libNuked-SC55.so")"
if grep -qx "clap_entry" <<< "$plugin_exports"; then
	pass "clap_entry in libNuked-SC55.so"
else
	fail "clap_entry is not exported by libNuked-SC55.so"
fi

echo "JNI callbacks (native -> Java)"
if [ -x "$DEXDUMP" ]; then
	dex_methods="$("$DEXDUMP" "$work_dir"/classes*.dex | awk -F"'" '
		/Class descriptor  :/ { cls = $2 }
		/name          :/     { name = $2 }
		/type          :/     {
			if (cls != "" && name != "") {
				print cls " " name " " $2
			}
			name = ""
		}
	')"
	for signature in "${REQUIRED_JAVA_METHODS[@]}"; do
		if grep -Fqx "$signature" <<< "$dex_methods"; then
			pass "$signature"
		else
			fail "$signature is missing from classes*.dex"
		fi
	done
else
	fail "dexdump not found in $BUILD_TOOLS_DIR"
fi

echo "16 KB page alignment"
for library in "$LIB_DIR"/*.so; do
	bad_align=false
	while IFS= read -r align_hex; do
		[ -z "$align_hex" ] && continue
		if [ "$((align_hex))" -lt "$MIN_LOAD_ALIGN_BYTES" ]; then
			fail "$(basename "$library") has PT_LOAD alignment $align_hex (< 0x4000)"
			bad_align=true
		fi
	done < <("$LLVM_BIN/llvm-readelf" -lW "$library" | awk '$1 == "LOAD" { print $NF }')
	if ! $bad_align; then
		pass "$(basename "$library") PT_LOAD segments are >= 16 KB aligned"
	fi
done

echo "Library dependencies"
bundled=()
for library in "$LIB_DIR"/*.so; do
	bundled+=("$(basename "$library")")
done
for library in "$LIB_DIR"/*.so; do
	while IFS= read -r needed; do
		if contains "$needed" "${SYSTEM_LIBRARIES[@]}" || contains "$needed" "${bundled[@]}"; then
			pass "$(basename "$library") needs $needed"
		else
			fail "$(basename "$library") needs $needed, which neither Android nor the APK provides"
		fi
	done < <("$LLVM_BIN/llvm-readelf" --dynamic-table "$library" |
		sed -nE 's/.*\(NEEDED\).*\[(.*)\].*/\1/p')
done

if [ "$failures" -ne 0 ]; then
	echo "$failures check(s) failed"
	exit 1
fi
echo "All checks passed"
