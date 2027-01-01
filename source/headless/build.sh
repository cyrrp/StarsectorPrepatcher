#!/usr/bin/env bash
# Build the experimental library or just one side of the session boundary.
set -euo pipefail
game=$(realpath "${1:?Pass the RC10 game directory}")
output=${2:?Pass a new JAR path}
src=$(realpath "$(dirname "$0")")
jdk="${JAVA_HOME:-"$game/jdk-28+13-linux"}/bin"
core="$game/starsector-core"
cp="$core/starfarer.api.jar:$core/starfarer_obf.jar:$core/fs.common_obf.jar:$core/json.jar:$game/mikohime/lwjgl_util.jar:$game/mikohime/lwjgl.jar"
base="$src/com/starsector/prepatcher/headless"
case "${3:-all}" in
    all) sources=("$base"/{,core/,compat/,client/}*.java) ;;
    core) sources=("$base"/{CampaignScene,CombatView,CombatEvent,CombatSeeds,SimulationRandomStream}.java "$base"/core/*.java) ;;
    client)
        # Compiled using only the JDK, including the shared records and event seed derivation.
        sources=("$base"/{CampaignScene,CombatView,CombatEvent,CombatFrame,CombatSeeds,SimulationRandomStream}.java "$base"/client/*.java)
        cp="" ;;
    *) echo "Use all, core or client" >&2; exit 2 ;;
esac
if [[ ${3:-all} != client ]]; then
    # The helper accesses the original plugin's protected package fields.
    sources+=("$src/com/fs/starfarer/api/campaign/impl/items/CodexBlueprints.java")
fi
mkdir -p "$(dirname "$output")"
tmp=$(mktemp -d "$(dirname "$output")/.headless.XXXXXXXX")
trap 'rm -rf -- "$tmp"' EXIT

# The short-lived build tools finish before higher compilation tiers pay off.
"$jdk/javac" -J-XX:TieredStopAtLevel=1 --release 28 -encoding UTF-8 -proc:none -Xlint:all -Werror -sourcepath "$tmp" -cp "${cp:-$tmp}" \
    -d "$tmp/classes" "${sources[@]}"
manifest=()
if [[ "${3:-all}" != client ]]; then
    agent=compat.ModAgent
    if [[ "${3:-all}" == core ]]; then agent=core.HeadlessAgent; fi
    printf 'Premain-Class: com.starsector.prepatcher.headless.%s\nCan-Retransform-Classes: true\n' "$agent" > "$tmp/agent.mf"
    manifest=(--manifest "$tmp/agent.mf")
fi
"$jdk/jar" -J-XX:TieredStopAtLevel=1 --create --file "$tmp/session.jar" --date=2026-01-01T00:00:00Z "${manifest[@]}" -C "$tmp/classes" .
# Publish only a complete artifact. An existing output belongs to the caller.
ln -T "$tmp/session.jar" "$output"
