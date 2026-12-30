#!/usr/bin/env bash
set -euo pipefail
game=$(realpath "${1:?Pass the RC10 mod pack directory}")
jdk="$game/jdk-28+13-linux/bin"
tests=$(cd "$(dirname "$0")" && pwd)
scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT
cd "$scratch"
cp="classes:$game/starsector-core/starfarer.api.jar"
"$jdk/javac" -Xlint:all -Werror -proc:none -cp "$game/starsector-core/starfarer.api.jar" -d classes \
    "$tests"/../../../../source/headless/com/starsector/prepatcher/headless/core/FacingGuard.java \
    "$tests"/../../src/FacingTrace.java "$tests/FacingCheck.java"
timeout 20 "$jdk/java" -Xverify:all -XX:ActiveProcessorCount=2 -Xmx128m -cp "$cp" FacingCheck "$game/starsector-core/starfarer_obf.jar"
