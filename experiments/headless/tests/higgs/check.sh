#!/usr/bin/env bash
set -euo pipefail
game=$(realpath "${1:?expected RC10 directory}")
lab=$(realpath "$(dirname "$0")/../..")
jdk="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
out=$(mktemp -d)
trap 'rm -rf -- "$out"' EXIT
cd "$out"
cp="classes:$core/starfarer.api.jar:$core/log4j-1.2.9.jar:$core/json.jar:$core/lwjgl_util.jar:$core/lwjgl.jar"
cp+=":$game/mods/LazyLib/jars/LazyLib.jar:$game/mods/MagicLib/jars/MagicLib.jar"
cp+=":$game/mods/zz GraphicsLib-1.12.4/jars/Graphics.jar:$game/mods/ApproLight/jars/ApproLightCore.jar"
session="$lab/../../source/headless/com/starsector/prepatcher/headless"
"$jdk/javac" -proc:none -cp "$cp" -d classes "$session"/compat/{ModCallbacks,MixedCallbacks,Solace,Higgs,PackCompat,Presentation,CockpitDrawing}.java \
    "$lab/src/CombatAdapters.java" "$lab/tests/higgs/HiggsCheck.java"
echo 'Premain-Class: HiggsAgent' > agent.mf
"$jdk/jar" cfm adapter.jar agent.mf -C classes .
java=("$jdk/java" -Djava.awt.headless=true -Dlog4j.defaultInitOverride=true -Xverify:all -Xmx256m -cp "$cp")
"${java[@]}" HiggsCheck 1 > reference.log
"${java[@]}" HiggsCheck 0 > missing.log
if cmp -s <(grep '^ARC' reference.log) <(grep '^ARC' missing.log); then exit 1; fi
for renders in 0 1 4; do
    "${java[@]}" -javaagent:adapter.jar HiggsCheck "$renders" adapted > actual.log
    test "$(grep -c 'Higgs anchor update installed' actual.log)" -eq 2
    diff -u <(grep -E '^(STEP|ARC|RNG)' reference.log) <(grep -E '^(STEP|ARC|RNG)' actual.log)
    echo "Higgs matched $(grep -c '^STEP' actual.log) snapshots and $(grep -c '^ARC' actual.log) arcs with $renders renders per tick"
done
