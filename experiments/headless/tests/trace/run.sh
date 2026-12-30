#!/usr/bin/env bash
set -euo pipefail
game=$(realpath "${1:?Pass the RC10 mod pack directory}")
tests=$(cd "$(dirname "$0")" && pwd)
session="$tests/../../../../source/headless/com/starsector/prepatcher/headless"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
cd "$tmp"
jdk="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
cp="$core/starfarer.api.jar:$core/lwjgl_util.jar:$core/lwjgl.jar:$core/log4j-1.2.9.jar:$core/json.jar:$core/fs.common_obf.jar"
"$jdk/javac" -Xlint:all -Werror -proc:none -cp "$cp" -d classes \
    "$session"/{core/ScriptHierarchy,core/ArcGeometry,CombatEvent,core/*Random*,compat/ModRandom*,core/CombatRegistry,CombatSeeds,SimulationRandomStream}.java \
    "$tests"/../../src/{StateTrace,SimulationRandom*}.java "$tests/TraceCheck.java"
"$jdk/java" -Xverify:all -Xmx128m -cp "classes:$cp" TraceCheck
