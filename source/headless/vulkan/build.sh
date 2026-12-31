#!/usr/bin/env bash
# Linux, Vulkan 1.3 loader and headers, a C++20 compiler and glslangValidator.
set -euo pipefail
out="${1:?Pass an external build directory}"
shift
extra=()
legacy=false
for option in "$@"; do
    case "$option" in
        --window) extra=(-DVK_USE_PLATFORM_XCB_KHR -l:libxcb.so.1 -l:libz.so.1 -l:libxkbcommon.so.0 -l:libxkbcommon-x11.so.0 -l:libxcb-xkb.so.1) ;;
        --legacy) legacy=true ;;
        *) echo "Usage: $0 OUT [--window] [--legacy]" >&2; exit 2 ;;
    esac
done
mkdir -p "$out"
out=$(realpath "$out")
cd "$(dirname "$0")"
if (( ${#extra[@]} )); then
    "${GLSLANG_VALIDATOR:-glslangValidator}" -V gl_layer.vert -o "$out/gl_layer.vert.spv"
    "${GLSLANG_VALIDATOR:-glslangValidator}" -V -DPANEL=1 gl_layer.frag -o "$out/panel.frag.spv"
    "${GLSLANG_VALIDATOR:-glslangValidator}" -V warp.frag -o "$out/warp.frag.spv"
    "${GLSLANG_VALIDATOR:-glslangValidator}" -V -DSAMPLED=1 -DFLIGHT=1 scene.frag -o "$out/flight.frag.spv"
fi
for stage in vert frag; do
    "${GLSLANG_VALIDATOR:-glslangValidator}" -V "scene.$stage" -o "$out/scene.$stage.spv"
    "${GLSLANG_VALIDATOR:-glslangValidator}" -V -DSAMPLED=1 "scene.$stage" -o "$out/atlas.$stage.spv"
    if (( ${#extra[@]} )); then
        "${GLSLANG_VALIDATOR:-glslangValidator}" -V "planet.$stage" -o "$out/planet.$stage.spv"
    fi
    if $legacy && [[ "$stage" == frag ]]; then
        "${GLSLANG_VALIDATOR:-glslangValidator}" -V "gl_layer.$stage" -o "$out/gl_layer.$stage.spv"
    fi
done
"${CXX:-c++}" -std=c++20 -O2 -Wall -Wextra -Werror -Wno-missing-field-initializers \
    -I"${VULKAN_INCLUDE:-/usr/include}" scene.cpp "${extra[@]}" -l:libvulkan.so.1 -o "$out/scene-vk"
if $legacy; then
    jdk="${JAVA_HOME:?Set JAVA_HOME to build the legacy display host}"
    "$jdk/bin/javac" -proc:none -h "$out" -d "$out" ../legacy/LegacyLayer.java
    "${CXX:-c++}" -std=c++20 -O2 -Wall -Wextra -Werror -fPIC -shared \
        -I. -I"$out" -I"$jdk/include" -I"$jdk/include/linux" -I"${GL_INCLUDE:-${VULKAN_INCLUDE:-/usr/include}}" \
        ../legacy/legacy.cpp -l:libEGL.so.1 -l:libGL.so.1 -o "$out/liblegacy_layer.so"
fi
