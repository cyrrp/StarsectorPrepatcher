#!/usr/bin/env bash
# Execute the caller's source-union bytecode on the installed AoTD additional modifiers.
set -euo pipefail
game=$(realpath "${1:?expected game directory}")
cd "$(dirname "$0")"
classes=$(mktemp -d)
trap 'rm -rf -- "$classes"' EXIT
j="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
cp="$core/starfarer.api.jar:$core/starfarer_obf.jar:$core/fs.common_obf.jar:$core/lwjgl_util.jar:$core/log4j-1.2.9.jar:$core/json.jar"
aotd=("$game"/mods/*/jars/AoTDToolboxTheory.jar)
[[ ${#aotd[@]} == 1 && -f ${aotd[0]} ]] || { echo "Expected one AoTDToolboxTheory.jar" >&2; exit 1; }
cp+=":${aotd[0]}"
cp+=":$game/mods/Ashlib-2.3.1/jars/ashlib.jar"
"$j/javac" -Xlint:all -Werror -proc:none -d "$classes" -cp "$cp" ../../src/DemandSources.java \
    ../../../../source/headless/com/starsector/prepatcher/headless/core/ScriptHierarchy.java DemandCheck.java
"$j/java" -Xverify:all -XX:ActiveProcessorCount=2 -Xmx128m -cp "$classes:$cp" DemandCheck
