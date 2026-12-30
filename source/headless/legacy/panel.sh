#!/usr/bin/env bash
# The UI alone owns an OpenGL context on a private X display. Only pixels leave this process.
source /lab/headless/jvm.sh
lib=../mikohime/linux
export LP_NUM_THREADS=2 LD_LIBRARY_PATH=/jdk/lib
agents=()
cp="$cp:/MagicLib.jar:/Kotlin.jar"
if [[ -f /graphicslib/jars/Graphics.jar ]]; then
    cp="$cp:/graphicslib/jars/Graphics.jar"
    agents+=("-Dheadless.graphics=/graphicslib")
fi
/jdk/bin/javac -J-XX:TieredStopAtLevel=1 -encoding UTF-8 -proc:none -sourcepath '' -cp "$cp" -d classes \
    /lab/headless/com/starsector/prepatcher/headless/core/GameResources.java \
    /lab/ui/{Panel,DisplayUI,LegacyLayer,FlightLayer,CombatHud,RippleField}.java
run_rc10 -Djava.awt.headless=false -cp "$cp" Panel ../panel.bin "$@"
