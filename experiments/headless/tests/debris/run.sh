#!/usr/bin/env bash
set -euo pipefail
session=$(realpath "$(dirname "$0")/../../../../source/headless/com/starsector/prepatcher/headless")

core="$(realpath "${1:?Pass the RC10 starsector-core directory}")"
cd "$(dirname "$0")"
jdk="${JAVA_HOME:?Set JAVA_HOME to JDK 28}"
classes="$(mktemp -d)"
trap 'rm -rf -- "$classes"' EXIT
cp="$core/lwjgl_util.jar:$core/starfarer_obf.jar:$core/starfarer.api.jar"
"$jdk/bin/javac" -proc:none -cp "$cp" -d "$classes" \
    "$session"/{CombatEvent,SimulationRandomStream,core/{DebrisEvents,ArcGeometry,ScriptHierarchy,*Random*}}.java \
    ../../../../source/agent/com/starsector/prepatcher/agent/IllegalObfuscatedMemberNameRepair.java \
    ../random/RepairFixture.java DebrisEventsTest.java
for events in false true; do
    "$jdk/bin/java" -Xverify:all -Djava.awt.headless=true -cp "$classes:$cp" DebrisEventsTest "$events"
done
