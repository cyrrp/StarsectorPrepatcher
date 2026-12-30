#!/usr/bin/env bash
# Compare separate profiles and a campaign with two encounters in one process, without game startup.
set -euo pipefail
session=$(realpath "$(dirname "$0")/../../../../source/headless/com/starsector/prepatcher/headless")
here=$(cd "$(dirname "$0")" && pwd)
base=${HEADLESS_BASE:-"$here"/../..}
game=${1:?Pass the RC10 mod pack directory}
jdk="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
cp="$core/starfarer_obf.jar:$core/starfarer.api.jar:$core/fs.common_obf.jar:$core/lwjgl_util.jar:$core/lwjgl.jar:$core/json.jar:$core/log4j-1.2.9.jar:$core/xstream-1.4.10.jar"
cp+=":$game/mods/LazyLib/jars/LazyLib.jar:$game/mods/LazyLib/jars/internal/Kotlin-Runtime.jar"
cp+=":$game/mods/ApproLight/jars/ApproLightCore.jar"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
"$jdk/javac" -Xlint:all -Werror -proc:none -cp "$cp" -d "$tmp/classes" \
    "$here"/../../src/{CampaignRandom,SimulationRandom,SimulationRandomCalls}.java "$here"/*.java \
    "$session"/core/{SimulationHooks,DebrisEvents,InputQueries}.java \
    "$base"/src/CampaignRandomCalls.java "$session"/{core/ScriptHierarchy,core/ArcGeometry,core/*Random*,compat/ModCampaignRandom*,compat/ModRandom*,CombatEvent,SimulationRandomStream}.java \
    "$base"/tests/random/RepairFixture.java \
    "$base"/../../source/agent/com/starsector/prepatcher/agent/IllegalObfuscatedMemberNameRepair.java
printf 'Premain-Class: BridgeCheck\nCan-Retransform-Classes: true\n' > "$tmp/manifest"
"$jdk/jar" --create --file "$tmp/test.jar" --manifest "$tmp/manifest" -C "$tmp/classes" .
for profile in world combat both; do
    flags=()
    if [[ $profile != combat ]]; then flags+=(-DworldStreams=true); fi
    if [[ $profile == both ]]; then flags+=(-Dencounter=true); fi
    "$jdk/java" -Dlog4j.defaultInitOverride=true -DtraceRng=3 -Xverify:all -XX:ActiveProcessorCount=2 -Xmx256m \
        "${flags[@]}" -javaagent:"$tmp/test.jar" -cp "$tmp/test.jar:$cp" BridgeCheck "$tmp/$profile.tsv" > "$tmp/$profile.log"
done
diff -u "$tmp/world.tsv" "$tmp/both.tsv"
diff -u <(grep '^Sector ' "$tmp/world.log") <(grep '^Sector ' "$tmp/both.log")
diff -u <(grep -E '^Battle |^\[Streams\]' "$tmp/combat.log") <(grep -E '^Battle |^\[Streams\]' "$tmp/both.log")
grep -q '^\[Probe\] arc geometry' "$tmp/both.log"
grep '^\[Streams\]' "$tmp/both.log"
echo "Shared RNG routes OK"
