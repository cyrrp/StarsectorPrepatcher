#!/usr/bin/env bash
set -euo pipefail
session=$(realpath "$(dirname "$0")/../../../../source/headless/com/starsector/prepatcher/headless")
game=$(realpath "${1:?Pass the RC10 mod pack directory}")
tests=$(cd "$(dirname "$0")" && pwd)
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
cd "$tmp"
jdk="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
cp="$core/starfarer.api.jar:$core/lwjgl_util.jar:$core/lwjgl.jar:$core/log4j-1.2.9.jar:$core/json.jar"
cp+=":$core/fs.common_obf.jar:$core/starfarer_obf.jar:$game/mods/MagicLib/jars/MagicLib.jar"
cp+=":$game/mods/LazyLib/jars/LazyLib.jar:$game/mods/LazyLib/jars/internal/Kotlin-Runtime.jar"
cp+=":$game/mods/ApproLight/jars/ApproLightCore.jar:$game/mods/ApproLightPlus/jars/ApproLightPlusCore.jar"
cp+=":$game/mods/Ashlib-2.3.1/jars/ashlib.jar"
"$jdk/javac" -Xlint:all -Werror -proc:none -d classes -cp "$cp" "$tests"/../../src/{MagicEvents,MagicWeave,TickBoundary}.java \
    "$session"/{CombatEvent,client/ScenePayload,core/CombatRegistry,core/ShipRegistration,compat/MagicHud,compat/MagicMotion}.java \
    "$tests"/Magic*.java
printf 'Premain-Class: MagicProbe\n' > manifest
"$jdk/jar" cfm probe.jar manifest -C classes .
for mode in original off on; do
    "$jdk/java" -Djava.awt.headless=true -DnoHudChecks=true -Xverify:all -javaagent:probe.jar="$mode" \
        -cp "classes:$cp" MagicCheck "$mode" | tee "$mode.log"
    grep '^state ' "$mode.log" > "$mode.state"
done
diff -u original.state off.state
diff -u original.state on.state
for mode in original off on; do
    "$jdk/java" -Djava.awt.headless=true -Xverify:all -javaagent:probe.jar="$mode" \
        -cp "classes:$cp" MagicMotionCheck "$mode" > "$mode.motion"
    grep '^Magic motion' "$mode.motion"
    grep '^motion ' "$mode.motion" > "$mode.positions"
done
diff -u original.positions off.positions
diff -u original.positions on.positions
