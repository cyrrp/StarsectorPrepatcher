#!/usr/bin/env bash
# Real RC10 swarm and Voltaic Discharge effect, no game implementation or rendering.
set -euo pipefail
game="$(realpath "${1:?Pass the RC10 mod pack directory}")"
core="$game/starsector-core"
jdk="${JAVA_HOME:?Set JAVA_HOME to JDK 28}"
cd "$(dirname "$0")"
work="$(mktemp -d)"
trap 'rm -rf -- "$work"' EXIT
cp="$work:$core/starfarer.api.jar:$core/lwjgl_util.jar:$core/json.jar:$core/log4j-1.2.9.jar:$core/lwjgl.jar"
fr="$core/fr-linux.jar"
"$jdk/bin/javac" -proc:none -cp "$cp" -d "$work" ../../../../source/headless/com/starsector/prepatcher/headless/{SimulationRandomStream,core/ScriptHierarchy,core/ArcGeometry,CombatEvent,core/*Random*,compat/ModRandom*}.java \
    ../../src/SimulationRandom*.java SwarmAgent.java SwarmTest.java
echo "Premain-Class: SwarmAgent" > "$work/manifest"
"$jdk/bin/jar" cfm "$work/agent.jar" "$work/manifest" -C "$work" SwarmAgent.class
run() {
    "$jdk/bin/java" -Djava.awt.headless=true -javaagent:"$work/agent.jar" -cp "$cp" "$1"
}
run SwarmTest
if [[ -f "$fr" ]]; then
    cp+=":$fr"
    "$jdk/bin/javac" -proc:none -cp "$cp" -d "$work" FrCount.java
    run FrCount
else
    echo "No fr-linux.jar for the separate rendering comparison"
fi
