#!/usr/bin/env bash
set -euo pipefail
game=$(realpath "${1:?expected RC10 directory}")
lab=$(realpath "$(dirname "$0")/../..")
out=$(mktemp -d)
trap 'rm -rf -- "$out"' EXIT
cd "$out"
jdk="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
cp=".:$core/starfarer.api.jar:$core/log4j-1.2.9.jar:$game/mikohime/lwjgl.jar:$game/mikohime/lwjgl_util.jar"
"$jdk/javac" -Xlint:all -Werror -proc:none "$lab/../../source/headless/com/starsector/prepatcher/headless/compat"/{ModCallbacks,MixedCallbacks,Solace,Higgs,PackCompat,Presentation,CockpitDrawing}.java \
    "$lab/src/CombatAdapters.java" "$lab/tests/division/AudioCheck.java" -d .
"$jdk/java" -Xmx128m -Xverify:all -Djava.awt.headless=true -Dlog4j.defaultInitOverride=true \
    -Dstarsector.prepatcher.javaCompatibilityProfile=JAVA27_STANDARD -Djava.library.path="$out" \
    -Xlog:class+init=info:file=init.log -cp "$cp" AudioCheck "$game/mods/DivisionAI/jars/DivisionAI.jar"
if grep -E "Initializing 'org/lwjgl/(Sys|openal/)" init.log; then exit 1; fi
