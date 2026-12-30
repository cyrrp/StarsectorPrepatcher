#!/usr/bin/env bash
# Only the API, LazyLib, Kotlin and the real sensor mod. No game implementation or native GL.
set -euo pipefail
game=$(realpath "${1:?expected game directory}")
cd "$(dirname "$0")"
classes=$(mktemp -d)
trap 'rm -rf -- "$classes"' EXIT
j="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
lazy="$game/mods/LazyLib/jars"
cp="$classes:$core/starfarer.api.jar:$core/lwjgl_util.jar:$core/json.jar:$core/log4j-1.2.9.jar"
cp+=":$lazy/LazyLib.jar:$lazy/LazyLib-Kotlin.jar:$lazy/internal/Kotlin-Runtime.jar"
"$j/javac" -proc:none -d "$classes" -cp "$cp" ../campaign/CampaignGuards.java \
    ../../../../source/headless/com/starsector/prepatcher/headless/{core/StartupDevice,core/ScriptHierarchy,core/CampaignDevice,compat/CampaignModDevices}.java Sensors.java
"$j/java" -Djava.awt.headless=true -Xverify:all -cp "$cp" Sensors "$game/mods/MnemonicSensors-0.2.3/jars/MnemonicSensors.jar"
