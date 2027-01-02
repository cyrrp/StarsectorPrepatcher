#!/usr/bin/env bash
# Linux, surfaceless EGL with desktop GL, and the shaders from build.sh OUT --window.
set -euo pipefail
out=$(realpath "${1:?Pass the Vulkan window build directory}")
here=$(dirname "$0")
vk="$here/../../../source/headless/vulkan"
source "$vk/glslang-link.sh" linux
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
python3 -B "$vk/panel_ops.py" > "$work/panel_ops.hpp"
"${CXX:-c++}" -std=c++20 -Wall -Wextra -Werror -Wno-missing-field-initializers \
    -DVK_USE_PLATFORM_XCB_KHR -I"${VULKAN_INCLUDE:-/usr/include}" -I"$vk" -I"$work" \
    "$here/panel.cpp" "${compiler[@]}" -pthread \
    -l:libvulkan.so.1 -l:libxcb.so.1 -l:libxkbcommon.so.0 -l:libxkbcommon-x11.so.0 -l:libxcb-xkb.so.1 \
    -l:libz.so.1 -l:libGL.so.1 -l:libEGL.so.1 -o "$work/panel"
"$work/panel" "$out"
