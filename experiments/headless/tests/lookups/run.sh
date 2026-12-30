#!/usr/bin/env bash
# RC10 lookup methods only. No launcher, campaign generation or game startup.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
core="$1/starsector-core"
jdk="$1/jdk-28+13-linux/bin"
cp="$core/starfarer_obf.jar:$core/starfarer.api.jar:$core/fs.common_obf.jar:$core/lwjgl_util.jar:$core/lwjgl.jar:$core/json.jar:$core/log4j-1.2.9.jar:$core/xstream-1.4.10.jar"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
"$jdk/javac" -Xlint:all -Werror -proc:none -cp "$cp" -d "$tmp/classes" \
    "$here"/../../../../source/headless/com/starsector/prepatcher/headless/core/{EnabledModIndex,RelationKeys,SpecSource}.java \
    "$here"/../../../../source/agent/com/starsector/prepatcher/agent/IllegalObfuscatedMemberNameRepair.java \
    "$here"/../random/RepairFixture.java "$here"/Lookup*.java
echo 'Premain-Class: LookupAgent' > "$tmp/test.mf"
"$jdk/jar" --create --file "$tmp/test.jar" --manifest "$tmp/test.mf" -C "$tmp/classes" .
"$jdk/java" -Dlog4j.defaultInitOverride=true -XX:ActiveProcessorCount=2 -Xmx128m -Xverify:all \
    -javaagent:"$tmp/test.jar" -cp "$tmp/test.jar:$cp" LookupCheck
