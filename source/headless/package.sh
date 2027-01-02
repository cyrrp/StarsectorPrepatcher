#!/usr/bin/env bash
# Build the two RC10 runtimes and the desktop launcher without copying assets from the game.
set -euo pipefail
game=$(realpath "${1:?Pass the RC10 game directory}")
out=${2:?Pass a new Headless directory}
target=${3:-linux}
src=$(realpath "$(dirname "$0")")
project=$(realpath "$src/../..")
jdk="${JAVA_HOME:-"$game/jdk-28+13-linux"}/bin"
[[ "$target" == linux || "$target" == windows ]] || { echo "Expected linux or windows" >&2; exit 2; }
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
prefs=()
launcher=("$src/launcher/GameLauncher.java")
if [[ "$target" == windows ]]; then
    prefs=("$src/windows/SessionPreferences.java")
else
    launcher+=("$src/launcher/GameSetup.java")
fi
base="$game/starsector-core"
compile host "$out/all.jar:$base/starfarer.api.jar:$base/starfarer_obf.jar:$base/fs.common_obf.jar:$game/mikohime/lwjgl_util.jar" \
    "${prefs[@]}" "$src/example/"{Play,BattlePackets,CampaignPlay,CampaignFlight,CreationJournal}.java
ui="$base/starfarer.api.jar:$base/starfarer_obf.jar:$base/fs.common_obf.jar:$base/json.jar"
ui="$ui:$game/mikohime/lwjgl.jar:$game/mikohime/lwjgl_util.jar"
compile display "$out/core.jar:$ui" \
    "${prefs[@]}" "$src/com/starsector/prepatcher/headless/client/MissionProtocol.java" \
    "$src/display/"{DisplayUI,PanelInput,SharedPanel,PanelRenderer,Panel,RippleField}.java

bash "$src/display/build.sh" "$game" "$out" "$target"
compile launcher "$ui" "${prefs[@]}" "${launcher[@]}"

# Keep the agent, native libraries and their licenses together. The game still owns its mod list.
runtime="$out/StarsectorPrepatcher"
mkdir -p "$runtime/lib/bc7"
cp -R "$project"/{agent,jars,mod_info.json,LICENSE} "$runtime/"
cat "$project/prepatcher.properties" "$src/campaign/prepatcher.properties" > "$runtime/prepatcher.properties"
cp "$project"/lib/{ASM-LICENSE.txt,zstd-jni-*.jar} "$runtime/lib/"
cp "$project/lib/bc7/BC7-LICENSES.txt" "$runtime/lib/bc7/"
if [[ "$target" == windows ]]; then
    cp "$project/lib/bc7/bc7.dll" "$runtime/lib/bc7/"
    cp -R "$project/lib/windows" "$runtime/lib/"
    mkdir "$work/WindowsHost"
    cp "$src/quiet.properties" "$work/WindowsHost/"
    compile WindowsHost "$base/json.jar" "$src/windows/WindowsHost.java" "$src/launcher/GameSetup.java"
    sed 's/\r$//;s/$/\r/' "$src/windows/Play.cmd" >"$out/Play.cmd"
else
    cp "$project/lib/bc7/libbc7.so" "$runtime/lib/bc7/"
    cp "$src"/{Play,play.py,launch.py,jvm.sh,quiet.properties} "$out/"
    mkdir "$out/display" "$out/example"
    cp "$src/example/Advance.java" "$out/example/"
    cp "$src/display"/{host.py,panel.sh} "$out/display/"
    bash "$src/vulkan/build.sh" "$out" --window
fi
