#!/usr/bin/env bash
# Linux, Vulkan 1.3 loader and headers, a C++20 compiler and glslangValidator.
set -euo pipefail
out="${1:?Pass an external build directory}"
if (( $# > 2 )) || [[ $# == 2 && $2 != --window ]]; then
    echo "Usage: $0 OUT [--window]" >&2
    exit 2
fi
extra=()
if [[ ${2:-} == --window ]]; then
    extra=(-DVK_USE_PLATFORM_XCB_KHR -l:libxcb.so.1)
fi
mkdir -p "$out"
out=$(realpath "$out")
cd "$(dirname "$0")"
if [[ ${2:-} == --window ]]; then
    "${GLSLANG_VALIDATOR:-glslangValidator}" -V -DSAMPLED=1 -DFLIGHT=1 scene.frag -o "$out/flight.frag.spv"
fi
for stage in vert frag; do
    "${GLSLANG_VALIDATOR:-glslangValidator}" -V "scene.$stage" -o "$out/scene.$stage.spv"
    "${GLSLANG_VALIDATOR:-glslangValidator}" -V -DSAMPLED=1 "scene.$stage" -o "$out/atlas.$stage.spv"
done
"${CXX:-c++}" -std=c++20 -O2 -Wall -Wextra -Werror -Wno-missing-field-initializers \
    -I"${VULKAN_INCLUDE:-/usr/include}" scene.cpp "${extra[@]}" -l:libvulkan.so.1 -o "$out/scene-vk"
