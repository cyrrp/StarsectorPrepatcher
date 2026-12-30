#!/usr/bin/env bash
# Uses RC10 mission definitions without loading the scenario or starting the game.
set -euo pipefail
session=$(realpath "$(dirname "$0")/../../../../source/headless/com/starsector/prepatcher/headless")
here=$(cd "$(dirname "$0")" && pwd)
game=$(realpath "${1:?Pass the RC10 mod pack directory}")
jdk="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
cp="$core/starfarer_obf.jar:$core/starfarer.api.jar:$core/fs.common_obf.jar:$core/lwjgl_util.jar:$core/lwjgl.jar"
cp+=":$core/json.jar:$core/log4j-1.2.9.jar:$core/xstream-1.4.10.jar:$core/janino.jar:$core/commons-compiler.jar"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
cd "$tmp"
"$jdk/javac" -Xlint:all -Werror -proc:none -cp "$cp" -d core \
    "$session"/{CombatEvent,core/CombatOrder,core/CombatRegistry}.java "$here"/CoreOrderCheck.java
"$jdk/java" -Xverify:all -XX:ActiveProcessorCount=2 -Xmx256m -cp "core:$cp" CoreOrderCheck
"$jdk/javac" -Xlint:all -Werror -proc:none -cp "$cp" -d classes \
    "$here"/../../src/{OrderProbe,SimulationRandom*,TickBoundary}.java \
    "$session"/{core/*,compat/ModRandom*,compat/MagicHud,CombatEvent,CombatView,CombatSeeds,SimulationRandomStream}.java \
    "$here"/*.java "$here"/../random/RepairFixture.java \
    "$here"/../../../../source/agent/com/starsector/prepatcher/agent/IllegalObfuscatedMemberNameRepair.java
echo "Premain-Class: FleetChecks" > manifest
"$jdk/jar" --create --file test.jar --manifest manifest -C classes .
"$jdk/java" -Xverify:all -javaagent:test.jar -Dlog4j.defaultInitOverride=true -XX:ActiveProcessorCount=2 -Xmx256m -DtraceStreams=true -cp "classes:$cp" FleetChecks
"$jdk/java" -Xverify:all -javaagent:test.jar -Dlog4j.defaultInitOverride=true -XX:ActiveProcessorCount=2 -Xmx256m -cp "classes:$cp" StandaloneCheck
for hud in false true; do
    "$jdk/java" -Xverify:all -javaagent:test.jar=registration -Dlog4j.defaultInitOverride=true -DnoHudChecks="$hud" \
        -XX:ActiveProcessorCount=2 -Xmx256m -cp "classes:$cp" RegistrationCheck
done
