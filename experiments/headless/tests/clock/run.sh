#!/usr/bin/env bash
set -euo pipefail
session=$(realpath "$(dirname "$0")/../../../../source/headless/com/starsector/prepatcher/headless")
game=$(realpath "${1:?expected RC10 directory}")
lab=$(realpath "$(dirname "$0")/../..")
jdk="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
mods="$game/mods"
cp="$core/starfarer.api.jar:$core/lwjgl_util.jar:$core/lwjgl.jar:$core/log4j-1.2.9.jar:$core/json.jar:$core/fs.common_obf.jar:$core/xstream-1.4.10.jar"
cp+=":$mods/LazyLib/jars/LazyLib.jar:$mods/LazyLib/jars/internal/Kotlin-Runtime.jar:$mods/LunaLib/jars/LunaLib.jar:$mods/MagicLib/jars/MagicLib.jar"
cp+=":$mods/(DARUDA) (WARNING) RedStripeKnight-0.8-ENG1.1/jars/Red Stripe.jar"
cp+=":$mods/SymbioticVoidCreatures-0.6.2a-alpha/jars/SymbioticVoidCreatures.jar:$mods/Sephira Conclave-2.0d/jars/SConclave.jar"
cp+=":$mods/Arma Armatura-3.3.7/jars/armaa.jar:$mods/Project MISTRAL-0.5/jars/Mistral.jar"
out=$(mktemp -d)
trap 'rm -rf -- "$out"' EXIT
cd "$out"
"$jdk/javac" --release 17 -proc:none -d stubs "$lab"/src/{Counts,HeldInput,stubs/input/*}.java
"$jdk/javac" -Xlint:all -Werror -proc:none -cp "$cp" -d classes "$lab"/src/{Counts,HeldInput,StubSymbols,ScriptHierarchy,InputClockHooks,InputPolling}.java "$session"/InputClock.java \
    "$lab"/tests/input/InputCheck.java "$lab"/tests/clock/ClockCheck.java
"$jdk/java" -Xmx128m -cp classes PrepareInput "$core/lwjgl.jar"
echo 'Premain-Class: ClockProbe' > manifest
"$jdk/jar" --create --file clock.jar --manifest manifest -C classes .
"$jdk/java" -Xmx256m -XX:ActiveProcessorCount=2 -Djava.awt.headless=true -Dlog4j.defaultInitOverride=true -Xverify:all \
    -javaagent:clock.jar -cp "classes:stubs:$cp" ClockCheck
