#!/usr/bin/env bash
# Cross-build a local x86-64 Windows client, its JVM host and the game-independent shaders.
set -euo pipefail
game=$(realpath "${1:?Pass the RC10 game directory}")
out=${2:?Pass a new Headless directory}
src=$(realpath "$(dirname "$0")/..")
bash "$src/package.sh" "$game" "$out" windows
vk="${VULKAN_INCLUDE:-/usr/include}"
glsl="${GLSLANG_VALIDATOR:-glslangValidator}"
cxx="${CXX:-x86_64-w64-mingw32-g++}"
out=$(realpath "$out")
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT

cd "$src/vulkan"
# The Linux jni_md.h must take its long long branch on Win64 (LLP64).
# Embed the process code page before HotSpot reads the VM options.
printf '1 24 "../windows/panel-gl.manifest"\n' | \
    "${WINDRES:-x86_64-w64-mingw32-windres}" --preprocessor=cat -l 0 -J rc -O coff -o "$work/panel.o"
jdk="${JAVA_HOME:-"$game/jdk-28+13-linux"}"
"$cxx" -std=c++20 -O2 -Wall -Wextra -Werror -static -s -municode -Wl,--stack,8388608 \
    -U_LP64 -I"$jdk/include" -I"$jdk/include/linux" "$src/windows/panel-gl.cpp" "$work/panel.o" -o "$out/panel-gl.exe"

"$glsl" -V -DSAMPLED=1 -DFLIGHT=1 scene.frag -o "$out/flight.frag.spv"
for stage in vert frag; do
    "$glsl" -V -DSAMPLED=1 "scene.$stage" -o "$out/atlas.$stage.spv"
    "$glsl" -V "planet.$stage" -o "$out/planet.$stage.spv"
done
"$glsl" -V gl_layer.vert -o "$out/gl_layer.vert.spv"
"$glsl" -V gl_layer.frag -o "$out/panel.frag.spv"
"$glsl" -V warp.frag -o "$out/warp.frag.spv"
# Use only the platform-independent Vulkan headers from the host. MinGW supplies Win32.
cp -r "$vk/vulkan" "$vk/vk_video" "$work/"
{
    printf 'LIBRARY vulkan-1.dll\nEXPORTS\n'
    grep -hoE 'VKAPI_CALL vk[[:alnum:]_]+' "$work"/vulkan/{vulkan_core,vulkan_win32}.h | cut -d' ' -f2 | sort -u
} >"$work/vulkan.def"
"${DLLTOOL:-x86_64-w64-mingw32-dlltool}" -d "$work/vulkan.def" -l "$work/libvulkan-1.a"
# CREATEPROCESS_MANIFEST_RESOURCE_ID (1), RT_MANIFEST (24).
printf '1 24 "../windows/scene-vk.manifest"\n' | \
    "${WINDRES:-x86_64-w64-mingw32-windres}" --preprocessor=cat -l 0 -J rc -O coff -o "$work/manifest.o"
"$cxx" -std=c++20 -O2 -Wall -Wextra -Werror -Wno-missing-field-initializers -DVK_USE_PLATFORM_WIN32_KHR \
    -I"$work" -static -s -L"$work" scene.cpp "$work/manifest.o" -o "$out/scene-vk.exe" -lvulkan-1 -lz -ldwmapi -lgdi32 -luser32 -lwinmm -lws2_32
