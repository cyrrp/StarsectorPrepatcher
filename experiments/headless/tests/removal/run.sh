#!/usr/bin/env bash
set -euo pipefail
core="$1/starsector-core"
jdk="$1/jdk-28+13-linux/bin"
here=$(cd "$(dirname "$0")" && pwd)
lab="$here/../.."
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
cp="$core/starfarer_obf.jar:$core/starfarer.api.jar:$core/fs.common_obf.jar:$core/lwjgl_util.jar:$core/lwjgl.jar:$core/log4j-1.2.9.jar:$core/json.jar:$core/xstream-1.4.10.jar"
"$jdk/javac" -Xlint:all -Werror -proc:none -cp "$cp" -d "$tmp/classes" \
    "$lab"/../../source/headless/com/starsector/prepatcher/headless/core/IdentityRemoval.java \
    "$lab"/src/{RunPhase,Counts,GridSnapshot,stubs/timer/Sys}.java "$here"/*.java \
    "$lab"/tests/random/RepairFixture.java "$lab"/../../source/agent/com/starsector/prepatcher/agent/IllegalObfuscatedMemberNameRepair.java
printf 'Premain-Class: RemovalAgent\nCan-Retransform-Classes: true\n' > "$tmp/test.mf"
"$jdk/jar" --create --file "$tmp/test.jar" --manifest "$tmp/test.mf" -C "$tmp/classes" .
for on in true false; do
    "$jdk/java" -Dlog4j.defaultInitOverride=true -Dapply="$on" -Xverify:all -Xmx360m -XX:ActiveProcessorCount=2 -javaagent:"$tmp/test.jar" -cp "$tmp/test.jar:$cp" RemovalCheck
done
for test in Types FirstRow; do
    "$jdk/java" -Dlog4j.defaultInitOverride=true -Dapply=true -Xverify:all -Xmx220m -XX:ActiveProcessorCount=2 -javaagent:"$tmp/test.jar" -cp "$tmp/test.jar:$cp" "$test"
done
