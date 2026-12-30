#!/usr/bin/env bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
core="$1/starsector-core"
jdk="$1/jdk-28+13-linux/bin"
cp="$core/starfarer_obf.jar:$core/starfarer.api.jar:$core/fs.common_obf.jar:$core/lwjgl_util.jar:$core/lwjgl.jar"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
"$jdk/javac" -Xlint:all -Werror -proc:none -cp "$cp" -d "$tmp/classes" \
    "$here"/../../src/{RunPhase,Counts,GridSnapshot,stubs/timer/Sys}.java "$here"/GridCheck.java \
    "$here"/../random/RepairFixture.java \
    "$here"/../../../../source/agent/com/starsector/prepatcher/agent/IllegalObfuscatedMemberNameRepair.java
echo 'Premain-Class: GridCheck' > "$tmp/test.mf"
"$jdk/jar" --create --file "$tmp/test.jar" --manifest "$tmp/test.mf" -C "$tmp/classes" .
"$jdk/java" -Xverify:all -Xmx128m -XX:ActiveProcessorCount=2 -javaagent:"$tmp/test.jar" -cp "$tmp/test.jar:$cp" GridCheck
