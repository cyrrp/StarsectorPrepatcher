#!/usr/bin/env bash
set -euo pipefail
game=$(realpath "${1:?Pass the RC10 mod pack directory}")
lab=$(realpath "$(dirname "$0")/../..")
scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT
cd "$scratch"
jdk="$game/jdk-28+13-linux/bin"
lwjgl="$game/mikohime/lwjgl.jar"
session="$lab/../../source/headless/com/starsector/prepatcher/headless"
"$jdk/javac" -proc:none -cp "$lwjgl" -d classes "$session/core/CpuTextureStore.java" \
    "$lab"/src/{RunPhase,Counts,HeldInput,StubSymbols}.java "$lab"/tests/device/DeviceCheck.java
"$jdk/javac" --release 17 -proc:none -cp "classes:$lwjgl" -d stubs "$lab"/src/stubs/*/*.java
echo 'Premain-Class: DeviceCheck' > agent.mf
"$jdk/jar" --create --file device.jar --manifest agent.mf -C classes .
"$jdk/java" -javaagent:device.jar -Djava.library.path="$scratch" -Djava.awt.headless=true -Xverify:all -Xmx256m -XX:ActiveProcessorCount=2 \
    -cp "device.jar:$lwjgl" DeviceCheck "$lwjgl"
