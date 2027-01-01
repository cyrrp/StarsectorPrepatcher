#!/usr/bin/env bash
set -euo pipefail
session=$(realpath "$(dirname "$0")/../../../../source/headless/com/starsector/prepatcher/headless")
game=$(realpath "${1:?expected RC10 directory}")
lab=$(realpath "$(dirname "$0")/../..")
jdk="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
mods="$game/mods"
lwjgl="$core/lwjgl_util.jar:$core/lwjgl.jar"
cp="$core/starfarer.api.jar:$core/log4j-1.2.9.jar:$core/json.jar:$core/fs.common_obf.jar:$core/xstream-1.4.10.jar"
cp+=":$mods/LazyLib/jars/LazyLib.jar:$mods/LazyLib/jars/internal/Kotlin-Runtime.jar:$mods/LunaLib/jars/LunaLib.jar:$mods/MagicLib/jars/MagicLib.jar"
cp+=":$mods/(DARUDA) (WARNING) RedStripeKnight-0.8-ENG1.1/jars/Red Stripe.jar"
cp+=":$mods/SymbioticVoidCreatures-0.6.2a-alpha/jars/SymbioticVoidCreatures.jar:$mods/Sephira Conclave-2.0d/jars/SConclave.jar"
cp+=":$mods/Arma Armatura-3.3.7/jars/armaa.jar:$mods/Project MISTRAL-0.5/jars/Mistral.jar"
out=$(mktemp -d)
trap 'rm -rf -- "$out"' EXIT
cd "$out"
"$jdk/javac" --release 17 -proc:none -d stubs "$lab"/src/{RunPhase,Counts,HeldInput,stubs/input/*}.java
"$jdk/javac" -Xlint:all -Werror -proc:none -cp "$lwjgl:$cp" -d classes "$lab"/src/{RunPhase,Counts,HeldInput,StubSymbols}.java \
    "$session"/compat/InputClockHooks.java "$session"/core/{InputClock,InputQueries,CampaignDevice,ScriptHierarchy}.java \
    "$lab"/tests/input/InputCheck.java "$lab"/tests/clock/ClockCheck.java
"$jdk/java" -Xmx128m -cp classes PrepareInput "$core/lwjgl.jar"
printf '%s\n' 'Premain-Class: ClockProbe' 'Can-Retransform-Classes: true' > manifest
"$jdk/jar" --create --file clock.jar --manifest manifest -C classes .
run=("$jdk/java" -Xmx256m -XX:ActiveProcessorCount=2 -Djava.awt.headless=true -Dlog4j.defaultInitOverride=true
    -Xverify:all -javaagent:clock.jar)
"${run[@]}" -cp "classes:stubs:$lwjgl:$cp" ClockCheck
"${run[@]}" -DnoStubs=true -Xlog:class+init=info,library=debug:file=polling.log \
    -cp "classes:$game/mikohime/lwjgl_util.jar:$game/mikohime/lwjgl.jar:$cp" ClockCheck
grep -q "Initializing 'org/lwjgl/input/Keyboard'" polling.log
if grep -E "Initializing 'org/lwjgl/(Sys|input/Mouse|input/OpenGLPackageAccess|opengl/GlobalLock)'|Java_org_lwjgl_|JNI_OnLoad_lwjgl" polling.log; then
    exit 1
fi
