#!/usr/bin/env bash
set -euo pipefail
session=$(realpath "$(dirname "$0")/../../../../source/headless/com/starsector/prepatcher/headless")
game="$(realpath "${1:?Pass the RC10 mod pack directory}")"
core="$game/starsector-core"
jdk="${JAVA_HOME:?Set JAVA_HOME to JDK 28}"
cd "$(dirname "$0")"
classes="$(mktemp -d)"
trap 'rm -rf -- "$classes"' EXIT
cp="$classes:$core/starfarer.api.jar:$core/lwjgl_util.jar:$core/json.jar:$core/log4j-1.2.9.jar"
cp+=":$game/mods/LazyLib/jars/LazyLib.jar:$game/mods/VayraMerged/jars/VayraMerged.jar"
# Keep the plugin's debug flag off without bootstrapping unrelated mod dependencies.
echo 'package data.scripts; public class VayraMergedModPlugin { public static boolean VAYRA_DEBUG; }' > "$classes/VayraMergedModPlugin.java"
"$jdk/bin/javac" -proc:none -sourcepath "$classes" -cp "$cp" -d "$classes" \
    "$session"/{CombatEvent,compat/{DamageTrackers,DelayedDamage,Splinter*,Stake*,VeritasTick}}.java \
    "$classes/VayraMergedModPlugin.java" SplinterBytecodeTest.java SplinterTest.java
"$jdk/bin/java" -Djava.awt.headless=true -cp "$cp" com.starsector.prepatcher.headless.compat.SplinterBytecodeTest "$classes"
"$jdk/bin/java" -Djava.awt.headless=true -cp "$cp" SplinterTest
"$jdk/bin/java" -Djava.awt.headless=true -cp "$classes/forced:$cp" SplinterTest forceArcs
"$jdk/bin/java" -Djava.awt.headless=true -cp "$classes/reference:$cp" SplinterTest reference
