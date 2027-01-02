#!/usr/bin/env bash
# Linux, Vulkan 1.3 loader and headers, a C++20 compiler and glslangValidator.
set -euo pipefail
out="${1:?Pass an external build directory}"
shift
extra=()
for option in "$@"; do
    case "$option" in
        --window) extra=(-DVK_USE_PLATFORM_XCB_KHR -l:libxcb.so.1 -l:libz.so.1 -l:libxkbcommon.so.0 -l:libxkbcommon-x11.so.0 -l:libxcb-xkb.so.1) ;;
        *) echo "Usage: $0 OUT [--window]" >&2; exit 2 ;;
    esac
done
mkdir -p "$out"
out=$(realpath "$out")
cd "$(dirname "$0")"
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
python3 panel_ops.py > "$work/panel_ops.hpp"
if (( ${#extra[@]} )); then
    source ./glslang-link.sh linux
    cp "$glslang/GLSLANG-LICENSE.txt" "$out/"
    extra+=("${compiler[@]}" -pthread)
    "${GLSLANG_VALIDATOR:-glslangValidator}" -V -DSAMPLED=1 -DFLIGHT=1 scene.frag -o "$out/flight.frag.spv"
fi
for stage in vert frag; do
    "${GLSLANG_VALIDATOR:-glslangValidator}" -V "scene.$stage" -o "$out/scene.$stage.spv"
    "${GLSLANG_VALIDATOR:-glslangValidator}" -V -DSAMPLED=1 "scene.$stage" -o "$out/atlas.$stage.spv"
    if (( ${#extra[@]} )); then
        for shader in planet panel warp ripple; do
            "${GLSLANG_VALIDATOR:-glslangValidator}" -V "$shader.$stage" -o "$out/$shader.$stage.spv"
        done
    fi
done
"${CXX:-c++}" -std=c++20 -O2 -Wall -Wextra -Werror -Wno-missing-field-initializers \
    -I"$work" -I"${VULKAN_INCLUDE:-/usr/include}" scene.cpp "${extra[@]}" -l:libvulkan.so.1 -o "$out/scene-vk"
