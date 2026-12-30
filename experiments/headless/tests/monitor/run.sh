#!/usr/bin/env bash
set -euo pipefail
game=$(realpath "${1:?Pass the RC10 mod pack directory}")
jdk="$game/jdk-28+13-linux/bin"
api="$game/starsector-core/starfarer.api.jar"
tests=$(cd "$(dirname "$0")" && pwd)
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
cd "$tmp"
"$jdk/javac" -Xlint:all -Werror -proc:none -cp "$api" -d fixture "$tests/CallbackFixture.java"
"$jdk/javac" -Xlint:all -Werror -proc:none -d classes \
    "$tests"/../../../../source/headless/com/starsector/prepatcher/headless/core/{StartupDevice,PluginOrder,ScriptHierarchy}.java \
    "$tests"/../../src/{RunPhase,Monitor,ResourceOrder}.java "$tests/MonitorCheck.java"
"$jdk/java" -Xverify:all -XX:ActiveProcessorCount=2 -Xmx192m -cp "classes:$api:$game/mikohime/lwjgl_util.jar:$game/starsector-core/*" \
    MonitorCheck "$game/mods/ItCameFromBeyond/jars/ItCameFromBeyond.jar" "$api"
