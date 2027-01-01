#!/usr/bin/env bash
set -euo pipefail

core="$(realpath "${1:?Pass the RC10 starsector-core directory}")"
cd "$(dirname "$0")"
jdk="${JAVA_HOME:?Set JAVA_HOME to JDK 28}"
classes="$(mktemp -d)"
trap 'rm -rf -- "$classes"' EXIT
cp="$core/lwjgl_util.jar:$core/starfarer_obf.jar:$core/starfarer.api.jar"
cp+=":$(bash ../library.sh "$(dirname "$core")" "$classes" "${2:-}" core)"
"$jdk/bin/javac" -proc:none -cp "$cp" -d "$classes" \
    ../../../../source/agent/com/starsector/prepatcher/agent/IllegalObfuscatedMemberNameRepair.java \
    ../random/RepairFixture.java DebrisEventsTest.java
for events in false true; do
    "$jdk/bin/java" -Xverify:all -Djava.awt.headless=true -cp "$classes:$cp" DebrisEventsTest "$events"
done
