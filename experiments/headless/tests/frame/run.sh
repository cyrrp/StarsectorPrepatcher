#!/usr/bin/env bash
set -euo pipefail
session=$(realpath "$(dirname "$0")/../../../../source/headless/com/starsector/prepatcher/headless")
game=$(realpath "${1:?expected game directory}")
cd "$(dirname "$0")"
classes=$(mktemp -d)
trap 'rm -rf -- "$classes"' EXIT
j="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
cp="$core/starfarer_obf.jar:$core/starfarer.api.jar:$core/fs.common_obf.jar"
# Compile against the game first. The fixtures model sector ownership, the clock and fleet loss
# so the real UI and campaign singletons are never initialized.
cp+=":$core/lwjgl_util.jar:$core/json.jar:$core/log4j-1.2.9.jar"
aotd=("$game"/mods/*/jars/AoTDToolboxTheory.jar)
[[ ${#aotd[@]} == 1 && -f ${aotd[0]} ]] || { echo "Expected one AoTDToolboxTheory.jar" >&2; exit 1; }
cp+=":${aotd[0]}"
"$j/javac" -proc:none -sourcepath "$session/../../../.." -d "$classes" -cp "$cp" "$session"/{SimulationRandomStream,core/Campaign*,core/ScriptHierarchy}.java "$session"/compat/CampaignBudget.java
"$j/javac" -proc:none -d "$classes" -cp "$classes:$cp" ./*.java
"$j/java" -Xverify:all -cp "$classes" com.starsector.prepatcher.headless.core.FrameCheck "$core/starfarer_obf.jar"
test_class=com.starsector.prepatcher.headless.compat.BudgetCheck
"$j/java" -Xverify:all -cp "$classes:$cp" "$test_class"
"$j/java" -Xverify:all -cp "$classes:$cp" -DtraceMarketTasks=true "$test_class"
"$j/java" -Xverify:all -cp "$classes:$cp" -DmarketTasks=4 "$test_class"
