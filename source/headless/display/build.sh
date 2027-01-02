#!/usr/bin/env bash
# Build the display's scalar GL11 decoder from the same wire schema as the owner.
set -euo pipefail
src=$(realpath "$(dirname "$0")")
jdk=${JAVA_HOME:-"$1/jdk-28+13-linux"}
out=$(realpath "${2:?Pass a display directory}")
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT

"$jdk/bin/javac" -J-XX:TieredStopAtLevel=1 -encoding UTF-8 -proc:none -d "$work" \
    "$src/../com/starsector/prepatcher/headless/core/PanelOp.java" "$src/PanelCases.java"
"$jdk/bin/java" -XX:TieredStopAtLevel=1 -cp "$work" com.starsector.prepatcher.headless.core.PanelCases > "$work/panel-cases.inc"

flags=(-std=c++20 -O2 -Wall -Wextra -Werror -shared -I"$work" -I"$jdk/include" -I"$jdk/include/linux")
case "${3:-linux}" in
    linux) "${CXX:-c++}" "${flags[@]}" -fPIC -I"${VULKAN_INCLUDE:-/usr/include}" \
        "$src/panel.cpp" -o "$out/libpanel-gl.so" -l:libGL.so.1 ;;
    windows) "${CXX:-x86_64-w64-mingw32-g++}" "${flags[@]}" -U_LP64 -static -s \
        "$src/panel.cpp" -o "$out/panel-gl.dll" -lopengl32 ;;
    *) echo "Expected linux or windows" >&2; exit 2 ;;
esac
