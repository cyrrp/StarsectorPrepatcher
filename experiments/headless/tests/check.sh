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
mkdir archive
"$JAVA_HOME/bin/javac" -Xlint:all -Werror -proc:none -cp archive -d archive \
    "$source_dir"/{CombatEvent,ScenePayload,CombatSeeds,CombatView,CombatFrame,FrameArchive,SceneWriter}.java "$tests/ArchiveCheck.java"
"$JAVA_HOME/bin/java" -Xverify:all -Xmx128m -XX:ActiveProcessorCount=2 -cp archive ArchiveCheck
mkdir classes
core="$game/starsector-core"
cp="$scratch/classes:$core/starfarer.api.jar:$core/lwjgl_util.jar:$core/log4j-1.2.9.jar:$core/json.jar:$core/fs.common_obf.jar"
"$JAVA_HOME/bin/javac" -Xlint:all -Werror -proc:none -cp "$cp" -d classes \
    "$source_dir"/{CombatEvent,ScenePayload,CombatSeeds,CombatEffects,CombatView,CombatCapture,CombatFrame,SceneEvents,FrameArchive,SceneWriter,ArcGeometry,ContrailEvents,DebrisEvents,SplinterEvents,SplinterTick,MagicEvents,MagicMotion,MagicWeave,SimulationRandom*,ScriptHierarchy}.java \
    "$tests"/{SeedCheck,ObserverCheck,CaptureCheck}.java
for test in com.starsector.prepatcher.headless.SeedCheck ObserverCheck com.starsector.prepatcher.headless.CaptureCheck; do
    "$JAVA_HOME/bin/java" -Xverify:all -Xmx256m -XX:ActiveProcessorCount=2 -cp "$cp" "$test"
done
for suite in autofit bridge campaign clock codex contours contrails debris demand device division dmods facing frame grid higgs hostility images input latest lookups magic monitor mounts movement orbit order presentation random \
             projectiles removal scoped scratch sensors series solace splinter spreadsheet stake stinger swarm templars texture veritas; do
    echo "Checking $suite"
    script="$tests/$suite/run.sh"
    [[ -f "$script" ]] || script="$tests/$suite/check.sh"
    arg="$game"
    [[ "$suite" == debris ]] && arg="$core"
    bash "$script" "$arg"
done
echo 'Headless standalone tests passed'
