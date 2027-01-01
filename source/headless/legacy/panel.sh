#!/usr/bin/env bash
# The display returns panel pixels and input events through the private mapping.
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
    /lab/headless/com/starsector/prepatcher/headless/client/MissionProtocol.java \
    /lab/headless/com/starsector/prepatcher/headless/core/{GameResources,PanelOp}.java \
    /lab/ui/{Panel,DisplayUI,PanelInput,CampaignPanel,LegacyLayer,FlightLayer,CombatHud,RippleField}.java
run_rc10 -Djava.awt.headless=false -cp "$cp" Panel /proc/self/fd/0 "$@"
