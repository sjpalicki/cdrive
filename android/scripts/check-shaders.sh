#!/usr/bin/env bash

# SPDX-FileCopyrightText:  2026-2026 DOSBox Staging for Android Contributors
# SPDX-License-Identifier: GPL-2.0-or-later

# Validates that every bundled GLSL shader in resources/shaders/ compiles cleanly
# as both a vertex and fragment shader under GLSL ES 3.20, using the exact
# preamble that src/gui/render/shader.cpp prepends on Android.
#
# Usage: check-shaders.sh [shaders_dir]
#
# Needs glslangValidator (from the glslang-tools package).

set -euo pipefail

readonly SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
readonly SHADERS_DIR="${1:-$SCRIPT_DIR/../../resources/shaders}"

if ! command -v glslangValidator > /dev/null 2>&1; then
	echo "glslangValidator is not installed (install glslang-tools)" >&2
	exit 2
fi

if [ ! -d "$SHADERS_DIR" ]; then
	echo "Shaders directory not found: $SHADERS_DIR" >&2
	exit 2
fi

readonly ES_PREAMBLE='#version 320 es
precision highp float;
precision highp int;
precision highp sampler2D;'

work_dir="$(mktemp -d)"
trap 'rm -rf "$work_dir"' EXIT

failures=0
checked=0

# Mirrors Shader::BuildShader() in src/gui/render/shader.cpp: drop everything up
# to and including the first "#version ..." line, then prepend the GLSL ES 3.20
# preamble and the stage define.
strip_version_preamble() {
	awk '
		!found && /#version / { found = 1; next }
		found { print }
	' "$1"
}

validate_stage() {
	local shader_file="$1"
	local relative_path="$2"
	local stage="$3"
	local define="$4"
	local out_file="$work_dir/shader.$stage"

	{
		printf '%s\n' "$ES_PREAMBLE"
		printf '#define %s 1\n' "$define"
		if grep -q '#version ' "$shader_file"; then
			strip_version_preamble "$shader_file"
		else
			cat "$shader_file"
		fi
	} > "$out_file"

	local output
	if ! output="$(glslangValidator -S "$stage" "$out_file" 2>&1)"; then
		echo "  FAILED: $relative_path ($stage)"
		printf '%s\n' "$output" | sed 's/^/    /'
		failures=$((failures + 1))
		return 1
	fi
	return 0
}

echo "GLSL ES 3.20 shaders"
while IFS= read -r shader; do
	relative="${shader#"$SHADERS_DIR"/}"
	checked=$((checked + 1))
	vert_ok=true
	frag_ok=true
	validate_stage "$shader" "$relative" vert VERTEX || vert_ok=false
	validate_stage "$shader" "$relative" frag FRAGMENT || frag_ok=false
	if $vert_ok && $frag_ok; then
		echo "  ok: $relative"
	fi
done < <(find "$SHADERS_DIR" -type f -name '*.glsl' | sort)

if [ "$checked" -eq 0 ]; then
	echo "  FAILED: no .glsl files found in $SHADERS_DIR"
	exit 1
fi

if [ "$failures" -ne 0 ]; then
	echo "$failures shader stage(s) failed GLSL ES 3.20 validation"
	exit 1
fi

echo "All $checked shaders passed GLSL ES 3.20 validation"
