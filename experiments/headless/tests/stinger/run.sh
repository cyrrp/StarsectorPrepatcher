#!/usr/bin/env bash
set -euo pipefail
session=$(realpath "$(dirname "$0")/../../../../source/headless/com/starsector/prepatcher/headless")
game=$(realpath "${1:?expected RC10 directory}")
lab=$(realpath "$(dirname "$0")/../..")
jdk="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
out=$(mktemp -d)
trap 'rm -rf -- "$out"' EXIT
cd "$out"
mkdir classes
cp="classes:$core/starfarer.api.jar:$core/fs.common_obf.jar:$core/lwjgl_util.jar:$core/log4j-1.2.9.jar:$core/json.jar"
cp+=":$game/mods/LazyLib/jars/LazyLib.jar:$game/mods/Blackrock Drive Yards (SOMEWHAT RARE, MODIFIED TO HAVE BETTER STATS)/jars/BR.jar"
cp+=":$game/mods/ApproLight/jars/ApproLightCore.jar"
"$jdk/javac" -Xlint:all -Werror -proc:none -cp "$cp" -d classes "$session"/compat/{ModCallbacks,MixedCallbacks,Solace,Higgs,PackCompat,Presentation,CockpitDrawing}.java \
    "$lab"/src/{CombatAdapters,StateTrace,SimulationRandom*}.java \
    "$session"/{core/ScriptHierarchy,core/ArcGeometry,core/*Random*,compat/ModRandom*,core/CombatRegistry,CombatEvent,CombatSeeds,SimulationRandomStream,compat/{CombatEffects,MagicEvents,SplinterEvents,MagicMotion,TemplarCooldown,DivisionWaves,DelayedDamage}}.java "$lab"/tests/stinger/StingerCheck.java
"$jdk/java" -Djava.awt.headless=true -DtraceStreams=true -Xverify:all -Xmx128m -cp "$cp" StingerCheck | tee log
python3 -B - "$lab/tests" <<'PYTEST'
import sys
sys.path.insert(0, sys.argv[1])
from replay import stream_records
with open("log") as log:
    lines = log.readlines()
rows = list(stream_records(lines, 42))
assert len(rows) == 4 and rows[0][1] == {}
for count, (_, streams) in enumerate(rows[1:], 1):
    assert streams["STINGER"][0] == count
first, second = [line for line in lines if line.startswith("[Probe] RNG ")]
assert f"fingerprint={rows[-1][0]:016x}" in first and " STINGER=3" in first
assert f"fingerprint={rows[0][0]:016x}" in second and " STINGER=" not in second
PYTEST
