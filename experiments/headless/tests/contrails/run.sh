#!/usr/bin/env bash
# RC10 resource + isolated engine-trail methods. No game startup, texture lookup or GL.
set -euo pipefail
session=$(realpath "$(dirname "$0")/../../../../source/headless/com/starsector/prepatcher/headless")
game=$(realpath "${1:?Pass the RC10 mod pack directory}")
tests=$(cd "$(dirname "$0")" && pwd)
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
cd "$tmp"
jdk="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
cp="$core/starfarer_obf.jar:$core/starfarer.api.jar:$core/fs.common_obf.jar:$core/lwjgl_util.jar:$core/lwjgl.jar:$core/json.jar:$core/log4j-1.2.9.jar:$core/xstream-1.4.10.jar"
main=com.starsector.prepatcher.headless.core.ContrailCheck
"$jdk/javac" -Xlint:all -Werror -proc:none -d classes -cp "$cp" "$session"/{core/ContrailEvents,core/ScriptHierarchy,CombatEvent}.java \
  "$tests"/../random/RepairFixture.java "$tests"/../../../../source/agent/com/starsector/prepatcher/agent/IllegalObfuscatedMemberNameRepair.java
"$jdk/javac" -Xlint:all -Werror -proc:none -d cli -cp "classes:$cp" "$tests"/../../src/ContrailProbe.java
"$jdk/javac" -Xlint:all -Werror -proc:none -d classes -cp "classes:cli:$cp" "$tests"/ContrailCheck.java
echo "Premain-Class: $main" > manifest
"$jdk/jar" --create --file probe.jar --manifest manifest -C classes .
jvm=("$jdk/java" -Djava.awt.headless=true -Dlog4j.defaultInitOverride=true -Xverify:all -XX:ActiveProcessorCount=2 -Xmx224m)
# No CLI classes or properties on the library path.
"${jvm[@]}" -javaagent:probe.jar -cp "probe.jar:$cp" "$main"
"${jvm[@]}" -Dcontrails=defer -javaagent:probe.jar=cli -cp "cli:probe.jar:$cp" "$main"
