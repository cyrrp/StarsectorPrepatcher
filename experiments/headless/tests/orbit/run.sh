#!/usr/bin/env bash
# Exercise GalaxyRegiment.jar and the RC10 API on a mock sector, without the game implementation.
set -euo pipefail
game="$(realpath "${1:?Pass the RC10 mod pack directory}")"
core="$game/starsector-core"
jdk="${JAVA_HOME:?Set JAVA_HOME to JDK 28}"
cd "$(dirname "$0")"
classes="$(mktemp -d)"
trap 'rm -rf -- "$classes"' EXIT
cp="$classes:$core/starfarer.api.jar:$core/lwjgl_util.jar:$core/json.jar:$core/log4j-1.2.9.jar"
cp+=":$game/mods/LazyLib/jars/LazyLib.jar:$game/mods/Galactic_Constellate EN/jars/GalaxyRegiment.jar"
"$jdk/bin/javac" -proc:none -cp "$cp" -d "$classes" ../../src/OrbitPlacement.java OrbitTest.java
for scenario in empty blocked partial available; do
    timeout 15s "$jdk/bin/java" -Djava.awt.headless=true -cp "$cp" OrbitTest "$scenario"
done
