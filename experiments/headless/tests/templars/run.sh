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
jars=("$game"/mods/Maelstrom\ Templars*/jars/Templars.jar)
test "${#jars[@]}" = 1
cp="$core/starfarer.api.jar:$core/lwjgl_util.jar:$core/lwjgl.jar:$core/log4j-1.2.9.jar:$core/json.jar:${jars[0]}"
cp+=":$game/mods/LazyLib/jars/LazyLib.jar:$game/mods/zz GraphicsLib-1.12.4/jars/Graphics.jar"
"$jdk/javac" -proc:none -d classes -cp "$cp" "$session"/compat/TemplarCooldown.java "$tests"/CooldownCheck.java
"$jdk/java" -Djava.awt.headless=true -Dlog4j.defaultInitOverride=true -Xverify:all -Xmx256m -XX:ActiveProcessorCount=2 \
    -cp "classes:$cp" com.starsector.prepatcher.headless.compat.CooldownCheck
