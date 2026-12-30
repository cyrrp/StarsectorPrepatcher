#!/usr/bin/env bash
set -euo pipefail
game=$(realpath "${1:?expected RC10 directory}")
lab=$(realpath "$(dirname "$0")/../..")
jdk="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
out=$(mktemp -d)
trap 'rm -rf -- "$out"' EXIT
cd "$out"
cp="classes:$core/starfarer.api.jar:$core/starfarer_obf.jar:$core/fs.common_obf.jar:$core/log4j-1.2.9.jar:$core/json.jar"
cp+=":$core/lwjgl_util.jar:$core/lwjgl.jar:$core/xstream-1.4.10.jar:$game/mods/LazyLib/jars/LazyLib.jar"
cp+=":$game/mods/MagicLib/jars/MagicLib.jar:$game/mods/Project Solace-0.4.2a/jars/projectsolace.jar"
session="$lab/../../source/headless/com/starsector/prepatcher/headless"
"$jdk/javac" -proc:none -cp "$cp" -d classes "$session/core/CpuTextureStore.java" \
    "$session"/compat/{ModCallbacks,MixedCallbacks,Solace,Higgs,PackCompat,Presentation,CockpitDrawing}.java \
    "$lab"/src/{CombatAdapters,RunPhase,Counts,stubs/opengl/GL11}.java "$lab"/tests/solace/SolaceCheck.java
echo 'Premain-Class: SolaceCheck' > agent.mf
"$jdk/jar" cfm adapter.jar agent.mf -C classes .
java=("$jdk/java" -Djava.awt.headless=true -Dlog4j.defaultInitOverride=true -Xverify:all -Xmx256m -cp "$cp")
"${java[@]}" SolaceCheck reference > reference.log
grep -q '^\[Call\] boot GL11.glDrawArrays ' reference.log
for renders in 0 1 4; do
    "${java[@]}" -javaagent:adapter.jar SolaceCheck "$renders" > actual.log
    test "$(grep -c 'Solace advance installed' actual.log)" -eq 2
    diff -u <(grep '^STEP' reference.log) <(grep '^STEP' actual.log)
    if grep '^\[Call\]' actual.log; then exit 1; fi
    echo "Solace matched $(grep -c '^STEP' actual.log) snapshots with $renders renders per tick"
done
