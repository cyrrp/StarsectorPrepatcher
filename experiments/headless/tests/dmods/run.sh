#!/usr/bin/env bash
# RC10 registry and isolated original/transformed Kotlin callbacks. No sector startup.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
game=${1:?Pass the RC10 mod pack directory}
jdk="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
cp="$core/starfarer_obf.jar:$core/starfarer.api.jar:$core/fs.common_obf.jar:$core/lwjgl_util.jar:$core/lwjgl.jar:$core/json.jar:$core/log4j-1.2.9.jar:$core/xstream-1.4.10.jar:$core/commons-compiler.jar:$core/janino.jar"
csp=("$game"/mods/*/jars/"Caymon's Ship Pack.jar")
cp+=":${csp[0]}:$game/mods/LazyLib/jars/internal/Kotlin-Runtime.jar"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
"$jdk/javac" -Xlint:all -Werror -proc:none -cp "$cp" -d "$tmp/classes" \
    "$here"/../../src/DmodIndex.java "$here"/DmodCheck.java "$here"/../random/RepairFixture.java \
    "$here"/../../../../source/agent/com/starsector/prepatcher/agent/IllegalObfuscatedMemberNameRepair.java
echo 'Premain-Class: DmodCheck$Agent' > "$tmp/manifest"
"$jdk/jar" --create --file "$tmp/test.jar" --manifest "$tmp/manifest" -C "$tmp/classes" .
for trace in false true; do
    "$jdk/java" -Djava.awt.headless=true -Dlog4j.defaultInitOverride=true -Xverify:all \
        -DtraceCallers="$trace" -XX:ActiveProcessorCount=2 -Xmx256m \
        -javaagent:"$tmp/test.jar" -cp "$tmp/test.jar:$cp" DmodCheck
done
