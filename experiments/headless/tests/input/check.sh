#!/usr/bin/env bash
set -euo pipefail
game=$(realpath "${1:?expected RC10 directory}")
lab=$(realpath "$(dirname "$0")/../..")
jdk="$game/jdk-28+13-linux/bin"
lwjgl="$game/starsector-core/lwjgl.jar"
out=$(mktemp -d)
trap 'rm -rf -- "$out"' EXIT
cd "$out"
"$jdk/javac" --release 17 -proc:none -d stubs "$lab"/src/{RunPhase,Counts,HeldInput,stubs/input/*}.java
"$jdk/javac" -proc:none -cp "$lwjgl" -d classes "$lab"/src/{RunPhase,Counts,HeldInput,StubSymbols}.java \
    "$lab"/../../source/headless/com/starsector/prepatcher/headless/core/{InputQueries,CampaignDevice,ScriptHierarchy}.java "$lab"/tests/input/InputCheck.java
"$jdk/java" -Xmx128m -cp classes PrepareInput "$lwjgl"
"$jdk/java" -Xmx128m -Xverify:all -cp classes:stubs InputCheck "$lwjgl" | tee check.log
for method in Keyboard.{isKeyDown,getKeyName,getKeyCount,getKeyIndex} Mouse.{getX,getY,isButtonDown}; do
    grep -Fq "[Call] boot $method " check.log
done
for mode in neutral scripted; do
    "$jdk/java" -Xmx128m -Xverify:all "-Xlog:class+init=info,library=debug:file=$mode.log" \
        -cp "$mode:classes:$game/mikohime/lwjgl.jar" InputCheck "$game/mikohime/lwjgl.jar" "$mode"
    grep -q "Initializing 'org/lwjgl/input/Keyboard'" "$mode.log"
    if grep -E "Initializing 'org/lwjgl/(Sys|input/Mouse|input/OpenGLPackageAccess|opengl/GlobalLock)'|Java_org_lwjgl_|JNI_OnLoad_lwjgl" "$mode.log"; then
        exit 1
    fi
done
