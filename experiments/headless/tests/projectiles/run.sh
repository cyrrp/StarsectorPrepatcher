#!/usr/bin/env bash
# Real RC10 readers and mod advances. Empty engine and shot constructors avoid rendering and game startup.
set -euo pipefail
game=${1:?Pass the RC10 mod pack directory}
here=$(cd "$(dirname "$0")" && pwd)
lab="$here/../.."
core="$game/starsector-core"
jdk="$game/jdk-28+13-linux/bin"
mods="$game/mods"
cp="$core/starfarer_obf.jar:$core/starfarer.api.jar:$core/fs.common_obf.jar:$core/lwjgl_util.jar:$core/lwjgl.jar:$core/log4j-1.2.9.jar:$core/json.jar:$core/xstream-1.4.10.jar"
fm=("$mods"/*/jars/Gensoukyou_Daze.jar)
cp+=":${fm[0]}:$mods/Gudalanmu/jars/Gudalanmu.jar:$mods/StarsectorICE-EN-master/jars/ICE.jar"
cp+=":$mods/YRXP/jars/yrxp.jar:$mods/StarsectorPolaris-master/jars/Polaris_Prime.jar"
cp+=":$mods/LazyLib/jars/LazyLib.jar:$mods/Particle Engine/jars/ParticleEngine.jar"
cp+=":$mods/zz GraphicsLib-1.12.4/jars/Graphics.jar:$mods/MagicLib/jars/MagicLib.jar"
cp+=":$mods/VayraMerged/jars/VayraMerged.jar:$mods/Sephira Conclave-2.0d/jars/SConclave.jar"
tania=$(python3 -B "$here/../mod_jar.py" "$game" navarchy_of_tania tania.jar)
cp+=":$mods/Rumours of Neoteric Designs - 0.5.1.1/jars/neoteric.jar:$tania"
cp+=":$mods/JP_RC/jars/JunkPirates.jar"
tsc=("$mods"/*/jars/Starsector-TSC.jar)
cp+=":${tsc[0]}"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
"$jdk/javac" -Xlint:all -Werror -proc:none -cp "$cp" -d "$tmp/classes" \
    "$lab"/../../source/headless/com/starsector/prepatcher/headless/{SimulationRandomStream,core/IdentityRemoval,core/LazyRay,core/ScriptHierarchy,core/ArcGeometry,CombatEvent,core/*Random*,compat/ModRandom*}.java \
    "$lab"/../../source/headless/com/starsector/prepatcher/headless/compat/ProjectileScan*.java \
    "$lab"/src/{RunPhase,Counts,ProjectileProbe,SimulationRandom*,stubs/timer/Sys}.java \
    "$lab"/tests/random/RepairFixture.java "$lab"/../../source/agent/com/starsector/prepatcher/agent/IllegalObfuscatedMemberNameRepair.java \
    "$here"/*.java
echo "Premain-Class: ProjectileFixture" > "$tmp/m"
"$jdk/jar" --create --file "$tmp/test.jar" --manifest "$tmp/m" -C "$tmp/classes" .
for mode in false true standalone; do
    flags=(-Dapply="$mode")
    if [[ "$mode" == standalone ]]; then
        mv "$tmp"/classes/com/starsector/prepatcher/headless/compat/ProjectileProbe.class "$tmp/"
        "$jdk/jar" --create --file "$tmp/test.jar" --manifest "$tmp/m" -C "$tmp/classes" .
        flags=(-Dapply=true -Dstandalone=true)
    fi
    "$jdk/java" -Dlog4j.defaultInitOverride=true "${flags[@]}" -Xverify:all -Xmx240m -XX:ActiveProcessorCount=2 \
        -javaagent:"$tmp/test.jar" -cp "$tmp/test.jar:$cp" ProjectileCheck
done
