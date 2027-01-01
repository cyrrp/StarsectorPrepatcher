#!/usr/bin/env bash
# Cross-build a local x86-64 Windows client, its JVM host and the game-independent shaders.
set -euo pipefail
game=$(realpath "${1:?Pass the RC10 game directory}")
out=${2:?Pass a new Headless directory}
src=$(realpath "$(dirname "$0")/..")
jdk="${JAVA_HOME:-"$game/jdk-28+13-linux"}/bin"
vk="${VULKAN_INCLUDE:-/usr/include}"
glsl="${GLSLANG_VALIDATOR:-glslangValidator}"
cxx="${CXX:-x86_64-w64-mingw32-g++}"
mkdir -p "$(dirname "$out")"
mkdir "$out"
out=$(realpath "$out")
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT

for kind in core all client; do
    bash "$src/build.sh" "$game" "$out/$kind.jar" "$kind"
done
bash "$src/campaign/build.sh" "$game" "$out/CampaignAgent.jar"
compile() {
    local name=$1 cp=$2
    shift 2
    "$jdk/javac" --release 28 -encoding UTF-8 -proc:none -J-XX:TieredStopAtLevel=1 -Xlint:all -Werror \
        -sourcepath "$work" -cp "$cp" -d "$work/$name" "$@"
    "$jdk/jar" -J-XX:TieredStopAtLevel=1 --create --file "$out/$name.jar" --date=2026-01-01T00:00:00Z \
        -C "$work/$name" .
}
base="$game/starsector-core"
compile host "$out/all.jar:$base/starfarer.api.jar:$base/starfarer_obf.jar:$base/fs.common_obf.jar:$game/mikohime/lwjgl_util.jar" \
    "$src/windows/SessionPreferences.java" "$src/example/"{Play,HudSnapshot,CampaignPlay,CampaignFlight}.java
ui="$base/starfarer.api.jar:$base/starfarer_obf.jar:$base/fs.common_obf.jar:$base/json.jar"
ui="$ui:$game/mikohime/lwjgl.jar:$game/mikohime/lwjgl_util.jar"
compile display "$out/core.jar:$ui:$game/mods/MagicLib/jars/MagicLib.jar:$game/mods/LazyLib/jars/internal/Kotlin-Runtime.jar" \
    "$src/windows/SessionPreferences.java" "$src/com/starsector/prepatcher/headless/client/MissionProtocol.java" \
    "$src/legacy/"{LegacyLayer,FlightLayer,DisplayUI,PanelInput,NewGameTitle,CampaignPanel,MissionUI,MissionResult,OrderInput,Panel,CombatHud,RippleField}.java
mkdir "$work/WindowsHost"
cp "$src/quiet.properties" "$work/WindowsHost/"
compile WindowsHost "$base/json.jar" "$src/windows/WindowsHost.java"
sed 's/\r$//;s/$/\r/' "$src/windows/Play.cmd" >"$out/Play.cmd"

cd "$src/vulkan"
"$glsl" -V -DSAMPLED=1 -DFLIGHT=1 scene.frag -o "$out/flight.frag.spv"
for stage in vert frag; do
    "$glsl" -V -DSAMPLED=1 "scene.$stage" -o "$out/atlas.$stage.spv"
    "$glsl" -V "planet.$stage" -o "$out/planet.$stage.spv"
done
"$glsl" -V gl_layer.vert -o "$out/gl_layer.vert.spv"
"$glsl" -V -DPANEL=1 gl_layer.frag -o "$out/panel.frag.spv"
"$glsl" -V warp.frag -o "$out/warp.frag.spv"
# Use the headers shipped with Prepatcher's private mixer. No system OpenAL import library.
tar -xzf "$src/../../lib/windows/openal-soft-1.25.2.tar.gz" -C "$work" --strip-components=2 \
    openal-soft-1.25.2/include/AL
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
    -I"$work" -static -s -L"$work" scene.cpp "$work/manifest.o" -o "$out/scene-vk.exe" -lvulkan-1 -lz -lgdi32 -luser32 -lwinmm -lws2_32
