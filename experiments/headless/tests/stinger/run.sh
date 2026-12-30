#!/usr/bin/env bash
set -euo pipefail
session=$(realpath "$(dirname "$0")/../../../../source/headless/com/starsector/prepatcher/headless")
game=$(realpath "${1:?expected RC10 directory}")
lab=$(realpath "$(dirname "$0")/../..")
jdk="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
out=$(mktemp -d)
trap 'rm -rf -- "$out"' EXIT
cd "$out"
cp="classes:$core/starfarer.api.jar:$core/lwjgl_util.jar:$core/log4j-1.2.9.jar:$core/json.jar"
cp+=":$game/mods/LazyLib/jars/LazyLib.jar:$game/mods/Blackrock Drive Yards (SOMEWHAT RARE, MODIFIED TO HAVE BETTER STATS)/jars/BR.jar"
"$jdk/javac" -proc:none -cp "$cp" -d classes "$lab"/src/CombatAdapters.java "$session"/{CombatEvent,CombatEffects,CombatSeeds,MagicMotion}.java "$lab"/tests/stinger/StingerCheck.java
"$jdk/java" -Djava.awt.headless=true -Xverify:all -Xmx128m -cp "$cp" StingerCheck
