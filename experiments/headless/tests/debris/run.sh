#!/usr/bin/env bash
set -euo pipefail

core="$(realpath "${1:?Pass the RC10 starsector-core directory}")"
cd "$(dirname "$0")"
jdk="${JAVA_HOME:?Set JAVA_HOME to JDK 28}"
classes="$(mktemp -d)"
trap 'rm -rf -- "$classes"' EXIT
cp="$core/lwjgl_util.jar:$core/starfarer_obf.jar"
"$jdk/bin/javac" -proc:none -cp "$cp" -d "$classes" ../../src/CombatEvent.java ../../src/DebrisEvents.java DebrisEventsTest.java
"$jdk/bin/java" -Djava.awt.headless=true -cp "$classes:$cp" DebrisEventsTest
