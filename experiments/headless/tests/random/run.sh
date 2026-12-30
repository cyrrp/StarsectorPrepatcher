#!/usr/bin/env bash
# Standalone RNG, bytecode and replay checks. No game startup.
set -euo pipefail
session=$(realpath "$(dirname "$0")/../../../../source/headless/com/starsector/prepatcher/headless")
here=$(cd "$(dirname "$0")" && pwd)
game=${1:?Pass the RC10 mod pack directory}
jdk="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
cp="$core/starfarer_obf.jar:$core/starfarer.api.jar:$core/fs.common_obf.jar:$core/lwjgl_util.jar:$core/lwjgl.jar:$core/json.jar:$core/log4j-1.2.9.jar:$core/xstream-1.4.10.jar"
mods="$game/mods"
tera=("$mods"/*/data/hulls/hmp_tera.ship)
cp+=":$mods/LazyLib/jars/LazyLib.jar:$mods/LazyLib/jars/internal/Kotlin-Runtime.jar"
cp+=":$mods/AI Tweaks-2.2.11/jars/aitweaks-core.jar:$mods/zz GraphicsLib-1.12.4/jars/Graphics.jar"
cp+=":$mods/ApproLightPlus/jars/ApproLightPlusCore.jar:$mods/MagicLib/jars/MagicLib.jar"
arc=("$mods"/*/jars/arc-mod.jar)
swp=("$mods"/*/jars/SWP.jar)
hydro=("$mods"/*/jars/Hydrofoil.jar)
jade=("$mods"/*/jars/Jadeite.jar)
farsight=("$mods"/*/jars/FarsightDrive.jar)
cp+=":${farsight[0]}"
cp+=":${arc[0]}:${swp[0]}:${hydro[0]}:${jade[0]}:$mods/FDS/jars/FDS.jar"
cp+=":$mods/Rigel_Security/jars/Rigel_Security.jar"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
"$jdk/javac" -Xlint:all -Werror -proc:none -cp "$cp" -d "$tmp/classes" \
    "$here"/../../src/SimulationRandom*.java "$session"/{core/ScriptHierarchy,core/ArcGeometry,core/*Random*,compat/ModRandom*,CombatEvent,SimulationRandomStream}.java "$here"/*.java \
    "$here"/../../../../source/agent/com/starsector/prepatcher/agent/IllegalObfuscatedMemberNameRepair.java
"$jdk/java" -Xverify:all -XX:ActiveProcessorCount=2 -Xmx96m -cp "$tmp/classes" CombatRandomCheck
echo 'Premain-Class: RandomChecks' > "$tmp/manifest"
"$jdk/jar" --create --file "$tmp/test.jar" --manifest "$tmp/manifest" -C "$tmp/classes" .
for run in 1 2; do
    "$jdk/java" -Dlog4j.defaultInitOverride=true -DtraceRng=0 -Xverify:all -XX:ActiveProcessorCount=2 -Xmx256m -javaagent:"$tmp/test.jar" \
        -cp "$tmp/test.jar:$cp" RandomChecks "${tera[0]}" "${hydro[0]}" | tee "$tmp/$run"
done
diff -u "$tmp/1" "$tmp/2"
"$jdk/java" -Dlog4j.defaultInitOverride=true -DdeferArcs=true -Xverify:all -XX:ActiveProcessorCount=2 -Xmx256m -javaagent:"$tmp/test.jar" \
    -cp "$tmp/test.jar:$cp" RandomChecks "${tera[0]}" "${hydro[0]}" > "$tmp/deferred"
grep -q '^\[Probe\] arc geometry deferred=true builds=4$' "$tmp/deferred"
if grep -q ' ARC_GEOMETRY=' "$tmp/deferred"; then exit 1; fi
"$jdk/java" -Dlog4j.defaultInitOverride=true -DtraceRng=3 -DtraceStreams=true -Xverify:all -XX:ActiveProcessorCount=2 -Xmx256m -javaagent:"$tmp/test.jar" \
    -cp "$tmp/test.jar:$cp" RandomChecks "${tera[0]}" "${hydro[0]}" > "$tmp/diagnostics"
grep -q '^\[Timer\] tick=0 .*caller=data/scripts/combat/RandomConsumer.timer.*@1/<init>$' "$tmp/diagnostics"
grep -q '^\[Timer\] tick=3 .*caller=data/scripts/combat/RandomConsumer.next.*@1/nextInterval$' "$tmp/diagnostics"
if grep -q '^\[Timer\] tick=4 ' "$tmp/diagnostics"; then exit 1; fi
grep -q '^\[Streams\] tick=3 .*TIMER=8/' "$tmp/diagnostics"
grep -q '^\[WeaponRng\] tick=3 doubles=1 caller=com/fs/starfarer/api/impl/combat/RiftBeamEffect.pickNoTargetDest$' "$tmp/diagnostics"
grep -q '^\[ModSeed\] tick=1 draw=3 caller=data/scripts/combat/RandomConsumer.gameSeed/genRandomSeed$' "$tmp/diagnostics"
test "$(grep -c '^\[ModSeed\] tick=1 draw=1 caller=data/scripts/combat/RandomConsumer.implicit/new$' "$tmp/diagnostics")" -eq 5
if grep -q '^\[ModSeed\] tick=0 ' "$tmp/diagnostics"; then exit 1; fi
grep -q '^\[VisualSeed\] tick=3 draw=3 caller=\[com.fs.starfarer.renderers.VisualConsumer.consume@' "$tmp/diagnostics"
if grep -q '^\[VisualSeed\] tick=4 ' "$tmp/diagnostics"; then exit 1; fi
grep -q '^\[SetupRng\] index=[0-9]* seed=42 end tick=0$' "$tmp/diagnostics"
grep -q '^\[SetupRng\] .* draws=2 stream=TIMER caller=' "$tmp/diagnostics"
grep -q '^\[SetupRng\] .* seed=5131 calls=2 draws=14 stream=MOD.shuffle caller=\[data.scripts.combat.RandomConsumer.shuffle@' "$tmp/diagnostics"
test "$(grep -c '^\[SetupRng\] .* seed=5131 ' "$tmp/diagnostics")" -eq 6
grep -q '^\[SetupRng\] .* seed=5131 end tick=0$' "$tmp/diagnostics"
python3 -B - "$here/.." "$tmp/diagnostics" <<'PY'
import sys
sys.path.insert(0, sys.argv[1])
from replay import stream_records
with open(sys.argv[2]) as log:
    shots = []
    for line in log:
        if line.startswith("[Streams]") and " FSD_SURROUND=" in line:
            fingerprint, streams = next(stream_records([line], 42))
            report = next(log)
            assert f"fingerprint={fingerprint:016x}" in report
            assert streams["FSD_SURROUND"][0] == 4 and streams["MOD"][0] == 8
            shots.append(fingerprint)
    assert len(shots) == 4 and shots[0] == shots[1] == shots[3] != shots[2]
PY
diff -u "$tmp/1" <(grep -vE '^\[(Timer|Streams|WeaponRng|ModSeed|VisualSeed|SetupRng)\]' "$tmp/diagnostics")
for seed in 42 79; do
    "$jdk/java" -Djava.awt.headless=true -Dlog4j.defaultInitOverride=true -DtraceRng="$((seed - 42))" \
        -Xverify:all -XX:ActiveProcessorCount=2 -Xmx256m -javaagent:"$tmp/test.jar" \
        -cp "$tmp/test.jar:$cp" StaticVisualCheck "$seed" > "$tmp/visual-$seed"
    grep '^Explosion samples ' "$tmp/visual-$seed" > "$tmp/table-$seed"
    grep '^Static particles ' "$tmp/visual-$seed"
done
diff -u "$tmp/table-42" "$tmp/table-79"
