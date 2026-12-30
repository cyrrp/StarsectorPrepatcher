#!/usr/bin/env bash
set -euo pipefail
game=$(realpath "${1:?expected RC10 directory}")
lab=$(realpath "$(dirname "$0")/../..")
out=$(mktemp -d)
trap 'rm -rf -- "$out"' EXIT
session=$(realpath "$lab/../../source/headless/com/starsector/prepatcher/headless/core")
cd "$out"
jdk="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
cp="classes:$core/starfarer.api.jar:$core/starfarer_obf.jar:$core/fs.common_obf.jar:$core/log4j-1.2.9.jar:$core/json.jar:$core/lwjgl_util.jar:$core/lwjgl.jar"
"$jdk/javac" -proc:none -cp "$cp" -d classes "$session"/{Spreadsheet,TextScratch}.java "$lab"/tests/scratch/TextCheck.java
for control in true false; do
    for literal in true false; do
        "$jdk/java" -Djava.awt.headless=true -Dlog4j.defaultInitOverride=true -Xverify:all -XX:ActiveProcessorCount=2 \
            -Xmx224m -DcontrolScratch="$control" -DliteralCR="$literal" -cp "$cp" com.starsector.prepatcher.headless.core.TextCheck
    done
done
