#!/usr/bin/env bash
set -euo pipefail
session=$(realpath "$(dirname "$0")/../../../../source/headless/com/starsector/prepatcher/headless")
game=$(realpath "${1:?Pass the RC10 mod pack directory}")
tests=$(cd "$(dirname "$0")" && pwd)
temp=$(mktemp -d)
trap 'rm -rf -- "$temp"' EXIT
cd "$temp"
jdk="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
cp="$core/starfarer.api.jar:$core/lwjgl_util.jar:$core/lwjgl.jar:$core/log4j-1.2.9.jar:$core/json.jar"
mod="$game/mods/DivisionAI/jars/DivisionAI.jar"
pkg=com.starsector.prepatcher.headless.compat
"$jdk/javac" -Xlint:all -Werror -proc:none -d classes -cp "$cp:$mod" "$session"/compat/DivisionWaves.java "$tests"/{DivisionCheck,NoDivision}.java
java=("$jdk/java" -Djava.awt.headless=true -Xverify:all)
"${java[@]}" -cp "classes:$cp" "$pkg.NoDivision"
java+=(-cp "classes:$cp:$mod")
"${java[@]}" "$pkg.DivisionCheck" reference > reference
"${java[@]}" "$pkg.DivisionCheck" > normal
diff -u reference normal
"${java[@]}" -DdivisionProbe=true "$pkg.DivisionCheck" | tee probe
grep -v '^\[Probe\]' probe > measured
diff -u reference measured

bash "$tests/audio.sh" "$game"
