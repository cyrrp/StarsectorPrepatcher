#!/usr/bin/env bash
set -euo pipefail
game="$(realpath "${1:?Pass the RC10 mod pack directory}")"
core="$game/starsector-core"
mods="$game/mods"
jdk="${JAVA_HOME:?Set JAVA_HOME to JDK 28}"
cd "$(dirname "$0")"
classes="$(mktemp -d)"
trap 'rm -rf -- "$classes"' EXIT
cp="$classes:$core/starfarer.api.jar:$core/lwjgl_util.jar:$core/json.jar:$core/log4j-1.2.9.jar"
cp+=":$mods/LazyLib/jars/LazyLib.jar:$mods/Combat Chatter-1.15.2/jars/CombatChatter.jar"
cp+=":$mods/QoL Pack-1.5.2/jars/QoLPack.jar:$mods/ShipDirectionMarker/jars/ShipDirectionMarker.jar"
cp+=":$mods/(TESTING EXXEC) RogueSynth/jars/RogueSynth.jar"
cp+=":$mods/Knights of Ludd/jars/KnightsOfSelkie.jar:$mods/System Marker-0.1.10/jars/System_Marker.jar:$mods/Combat Radar/jars/lw_Radar.jar"
"$jdk/bin/javac" -proc:none -cp "$cp" -d "$classes" \
    ../../../../source/headless/com/starsector/prepatcher/headless/compat/{ModCallbacks,MixedCallbacks,Solace,Higgs,PackCompat,Presentation,CockpitDrawing}.java \
    ../../src/CombatAdapters.java PresentationTest.java ChatterTest.java RepairTest.java
"$jdk/bin/java" -Djava.awt.headless=true -cp "$cp" PresentationTest "$classes"
"$jdk/bin/java" -Djava.awt.headless=true -cp "$cp" ChatterTest
"$jdk/bin/java" -Xverify:all -Djava.awt.headless=true -cp "$cp" RepairTest
