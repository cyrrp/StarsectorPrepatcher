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
"$jdk/javac" -Xlint:all -Werror -proc:none -d classes -cp "$cp" "$tests"/../../src/ContrailEvents.java "$session"/{core/ScriptHierarchy,CombatEvent}.java \
  "$tests"/../random/RepairFixture.java "$tests"/../../../../source/agent/com/starsector/prepatcher/agent/IllegalObfuscatedMemberNameRepair.java \
  "$tests"/ContrailCheck.java
echo 'Premain-Class: ContrailCheck' > manifest
"$jdk/jar" --create --file probe.jar --manifest manifest -C classes .
"$jdk/java" -Djava.awt.headless=true -Dlog4j.defaultInitOverride=true -Dcontrails=defer -Xverify:all \
  -XX:ActiveProcessorCount=2 -Xmx224m -javaagent:probe.jar -cp "probe.jar:$cp" ContrailCheck
