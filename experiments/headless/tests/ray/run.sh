#!/usr/bin/env bash
set -euo pipefail
G=$(realpath "${1:?expected RC10 directory}")
here=$(realpath "$(dirname "$0")")
ROOT=$(realpath "$here/../../../..")
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
cd "$tmp"
J="$G/jdk-28+13-linux/bin"
CORE="$G/starsector-core"
CP=".:$CORE/starfarer_obf.jar:$CORE/starfarer.api.jar:$CORE/fs.common_obf.jar:$CORE/lwjgl_util.jar:$CORE/lwjgl.jar:$CORE/log4j-1.2.9.jar:$CORE/json.jar:$CORE/xstream-1.4.10.jar"
"$J/javac" -J-Xmx512m -proc:none -Xlint:all -Werror -cp "$CP" -d . \
    "$here"/{RayAgent,CheckRay}.java \
    "$ROOT"/source/headless/com/starsector/prepatcher/headless/core/{CollisionQueries,ContourFilter,RayCells}.java \
    "$ROOT"/experiments/headless/src/{CollisionProbe,RunPhase,Counts,stubs/timer/Sys}.java \
    "$ROOT"/experiments/headless/tests/random/RepairFixture.java \
    "$ROOT"/source/agent/com/starsector/prepatcher/agent/IllegalObfuscatedMemberNameRepair.java
echo 'Premain-Class: com.starsector.prepatcher.headless.core.RayAgent' > ray.mf
"$J/jar" -J-Xmx256m --create --file ray.jar --manifest ray.mf com/starsector/prepatcher/headless/core/RayAgent.class
for mode in verify fast standalone; do
  flags=()
  if [[ "$mode" == verify ]]; then flags=(-DrayCellsVerify=true); fi
  if [[ "$mode" == standalone ]]; then
    # Neither the algorithm nor its installed call sites may need the probe class.
    mkdir probe-classes
    mv com/starsector/prepatcher/headless/core/CollisionProbe*.class probe-classes/
    flags=(-Dstandalone=true)
  fi
  for ai in false true; do
    "$J/java" -Xverify:all -Xmx360m -Dlog4j.defaultInitOverride=true -XX:ActiveProcessorCount=2 -javaagent:ray.jar \
        -cp "$CP" -DaiCells="$ai" "${flags[@]}" com.starsector.prepatcher.headless.core.CheckRay
  done
done
