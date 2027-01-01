#!/usr/bin/env bash
# Common JVM settings for an isolated Linux RC10 process.
set -euo pipefail
cd /lab/set/starsector-core
export HOME=/lab/set/home TMPDIR=/lab/set/tmp XDG_CACHE_HOME=/lab/set/home/cache
export ALSOFT_DRIVERS=null
cp="classes:StarsectorPrepatcherHeadless.jar:$(cat cp)"

run_rc10() {
    # Java compatibility options used in the installed RC10 launcher.
    local flags=(-XX:+UnlockDiagnosticVMOptions -XX:-BytecodeVerificationLocal -XX:-BytecodeVerificationRemote)
    flags+=(-XX:ActiveProcessorCount=4 -XX:+ExitOnOutOfMemoryError)
    for op in java.base/{java.nio,sun.nio.ch,sun.nio,jdk.internal.ref,java.util,java.lang,java.lang.reflect,java.util.concurrent,java.util.concurrent.atomic,java.util.concurrent.locks,java.lang.ref,java.text} java.desktop/{java.awt.font,java.awt}; do
        flags+=("--add-opens=$op=ALL-UNNAMED")
    done
    flags+=(-Djava.awt.headless=true -Duser.home="$HOME" -Djava.util.prefs.userRoot="$HOME"
        -Djava.io.tmpdir=../tmp -Dcom.fs.starfarer.settings.paths.mods=../mods
        -Dcom.fs.starfarer.settings.paths.logs=../logs -Dcom.fs.starfarer.settings.paths.saves=../saves
        -Dcom.fs.starfarer.settings.paths.screenshots=../screenshots -Dcom.fs.starfarer.settings.linux=true
        -Xmx"$HEAP" -Xss4m -Dlog4j.configuration="file:$PWD/quiet.properties" -Djava.library.path="$lib"
        --enable-native-access=ALL-UNNAMED
        --enable-final-field-mutation=ALL-UNNAMED)
    flags+=("${agents[@]}"
        -javaagent:../mods/StarsectorPrepatcher/agent/StarsectorPrepatcherAgent.jar)
    if [[ "$HEAP" != 3g ]]; then flags+=(-Djava.util.Arrays.useLegacyMergeSort=true); fi
    if [[ "$HEAP" != 3g || ${host:-} == Play || ${host:-} == ReplayCampaign ]]; then
        flags+=(-Djdk.xml.maxElementDepth=0)
    fi
    local timer=()
    if [[ -n ${TIME_LIMIT:-} ]]; then timer=(timeout -k 8s "$TIME_LIMIT"); fi
    "${timer[@]}" /jdk/bin/java "${flags[@]}" "$@"
}

if [[ "${BASH_SOURCE[0]}" != "$0" ]]; then return; fi

lib=../nonexistent
unset DISPLAY XAUTHORITY WAYLAND_DISPLAY
host=$1
if [[ "$host" == Play ]]; then lib=../mikohime/linux; fi
agents=("-javaagent:StarsectorPrepatcherHeadless.jar${2:+=${2}}")
if [[ ! -f StarsectorPrepatcherHeadless.jar ]]; then
    JAVA_HOME=/jdk bash /lab/headless/build.sh /lab/set StarsectorPrepatcherHeadless.jar "$3"
fi
if [[ "$3" == core && "$4" == client ]]; then
    if [[ ! -f client.jar ]]; then
        JAVA_HOME=/jdk bash /lab/headless/build.sh /lab/set client.jar client
    fi
    cp="$cp:client.jar"
fi
shift 4
# The stage freezes one set of sources and dependencies for all of its owner JVMs.
if [[ "$host" != Play || ! -f classes/Play.class ]]; then
    /jdk/bin/javac -J-XX:TieredStopAtLevel=1 -encoding UTF-8 -proc:none -sourcepath "" -cp "$cp" -d classes /lab/host/*.java
fi
props=()
# Leave the display and autonomous profiles at their original heap sizes.
if [[ "$HEAP" != 3g && ( "$host" == Play || "$host" == ReplayCampaign || "$host" == ReplayPilot ) ]]; then
    HEAP=26g
    props+=(-XX:+UseShenandoahGC -XX:ShenandoahGCMode=generational
            -XX:+UseCompactObjectHeaders -XX:+UseStringDeduplication)
fi
if [[ "$host" == Play ]]; then props+=(-Dheadless.openal="$lib/libopenal64.so"); fi
while [[ "$1" != -- ]]; do props+=("$1"); shift; done
shift
run_rc10 "${props[@]}" -cp "$cp" "$host" "$@"
