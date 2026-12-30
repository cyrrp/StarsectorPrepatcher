#!/usr/bin/env bash
# Standalone contract tests. The full simulations and optional Vulkan build run separately.
set -euo pipefail
game=$(realpath "${1:?Pass the RC10 mod pack directory}")
export JAVA_HOME="$game/jdk-28+13-linux"
tests=$(cd "$(dirname "$0")" && pwd)
source_dir="$tests/../src"
scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT
cd "$scratch"
python3 -B "$tests/records.py"
bash "$tests/../../../source/headless/build.sh" "$game" "$scratch/session.jar"
bash "$tests/../../../source/headless/build.sh" "$game" "$scratch/core.jar" core
bash "$tests/../../../source/headless/build.sh" "$game" "$scratch/client.jar" client
# No game, rule adapters or device stubs on the recording consumer's class path.
mkdir archive
"$JAVA_HOME/bin/javac" -Xlint:all -Werror -proc:none -cp client.jar -d archive \
    "$tests"/{ArchiveCheck,SignalsCheck}.java
"$JAVA_HOME/bin/java" -Xverify:all -Xmx128m -XX:ActiveProcessorCount=2 -cp archive:client.jar ArchiveCheck
"$JAVA_HOME/bin/java" -Xverify:all -Xmx128m -XX:ActiveProcessorCount=2 -cp archive:client.jar SignalsCheck
mkdir classes
core="$game/starsector-core"
# The core startup adapter needs no runner or compatibility classes.
"$JAVA_HOME/bin/javac" -Xlint:all -Werror -proc:none -cp core.jar -d device \
    "$tests"/{StartupDeviceCheck,random/RepairFixture}.java \
    "$tests"/../../../source/agent/com/starsector/prepatcher/agent/IllegalObfuscatedMemberNameRepair.java
"$JAVA_HOME/bin/java" -Xverify:all -Xmx192m -XX:ActiveProcessorCount=2 \
    -cp "device:core.jar:$core/starfarer_obf.jar:$core/starfarer.api.jar:$core/fs.common_obf.jar" StartupDeviceCheck
cp="$scratch/classes:$scratch/session.jar:$core/starfarer.api.jar:$core/lwjgl_util.jar:$core/log4j-1.2.9.jar:$core/json.jar:$core/fs.common_obf.jar"
"$JAVA_HOME/bin/javac" -Xlint:all -Werror -proc:none -cp "$cp" -d classes \
    "$source_dir"/{SceneEvents,FirstHit,RunPhase,ArcGeometry,ContrailEvents,DebrisEvents,SplinterEvents,SplinterTick,MagicEvents,MagicWeave,SimulationRandom*,ScriptHierarchy}.java \
    "$tests"/{SeedCheck,ObserverCheck,CaptureCheck}.java
for test in com.starsector.prepatcher.headless.SeedCheck ObserverCheck com.starsector.prepatcher.headless.core.CaptureCheck; do
    "$JAVA_HOME/bin/java" -Xverify:all -Xmx256m -XX:ActiveProcessorCount=2 -cp "$cp" "$test"
done
for suite in autofit bridge campaign clock codex contours contrails debris demand device division dmods facing frame grid higgs hostility images input latest lookups magic monitor mounts movement orbit order presentation random \
             projectiles ray removal scoped scratch sensors series solace splinter spreadsheet stake stinger swarm templars texture trace veritas; do
    echo "Checking $suite"
    script="$tests/$suite/run.sh"
    [[ -f "$script" ]] || script="$tests/$suite/check.sh"
    arg="$game"
    [[ "$suite" == debris ]] && arg="$core"
    bash "$script" "$arg"
done
echo 'Headless standalone tests passed'
