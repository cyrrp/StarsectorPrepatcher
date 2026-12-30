#!/usr/bin/env bash
# Linux, Vulkan 1.3 loader and headers, a C++20 compiler and glslangValidator.
set -euo pipefail
out="${1:?Pass an external build directory}"
mkdir -p "$out"
out=$(realpath "$out")
cd "$(dirname "$0")"
for stage in vert frag; do
    "${GLSLANG_VALIDATOR:-glslangValidator}" -V "scene.$stage" -o "$out/scene.$stage.spv"
    "${GLSLANG_VALIDATOR:-glslangValidator}" -V -DSAMPLED=1 "scene.$stage" -o "$out/atlas.$stage.spv"
done
"${CXX:-c++}" -std=c++20 -O2 -Wall -Wextra -Werror -Wno-missing-field-initializers \
    -I"${VULKAN_INCLUDE:-/usr/include}" scene.cpp -l:libvulkan.so.1 -o "$out/scene-vk"
