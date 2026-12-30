#!/usr/bin/env bash
# Called only by run.py within its disposable mount namespace.
set -euo pipefail
cd /lab/set/starsector-core
run="$1"
shift
export HOME=/lab/set/home TMPDIR=/lab/set/tmp XDG_CACHE_HOME=/lab/set/home/cache
export ALSOFT_DRIVERS=null
lib=../nonexistent
unset DISPLAY XAUTHORITY WAYLAND_DISPLAY
cp="classes:StarsectorPrepatcherHeadless.jar:$(cat cp)"
host=Boot
agents=(-javaagent:backend.jar)
stubs=true
for flag in "$@"; do
    if [[ "$flag" == -DnoStubs=true ]]; then stubs=false; fi
done
if [[ "$run" == prepared ]]; then
    run=simulation
elif [[ "$run" == embedded || "$run" == embedded-campaign ]]; then
    stubs=false
    host=Embedded
    sources=(/lab/StateTrace.java)
    if [[ "$run" == embedded-campaign ]]; then
        host=EmbeddedCampaign
        sources+=(/lab/SectorWriter.java /lab/TestContact.java /lab/CampaignOrders.java)
        run=embedded
    fi
    agents=("-javaagent:StarsectorPrepatcherHeadless.jar${1:+=${1}}")
    if (( $# )); then shift; fi
    if [[ "$host" == EmbeddedCampaign ]]; then set -- -DworldStreams=true "$@"; fi
    library=core
    if [[ $(wc -l < ../order.txt) -gt 1 ]]; then library=all; fi
    if [[ "$host" == EmbeddedCampaign && "$library" == all ]]; then
        host=EmbeddedModCampaign
        sources+=(/lab/EmbeddedCampaign.java)
    elif [[ "$host" == Embedded && -f /lab/EmbeddedLive.java ]]; then
        host=EmbeddedLive
        sources+=(/lab/Embedded.java)
        if [[ "$library" == core ]]; then
            JAVA_HOME=/jdk bash /lab/headless/build.sh /lab/set client.jar client
            cp="$cp:client.jar"
        fi
    fi
    JAVA_HOME=/jdk bash /lab/headless/build.sh /lab/set StarsectorPrepatcherHeadless.jar "$library"
    /jdk/bin/javac -encoding UTF-8 -proc:none -sourcepath "" -cp "$cp" -d classes "/lab/$host.java" "${sources[@]}"
else
    JAVA_HOME=/jdk bash /lab/headless/build.sh /lab/set StarsectorPrepatcherHeadless.jar
    /jdk/bin/javac -encoding UTF-8 -proc:none -sourcepath "" -cp "$cp" -d classes /lab/src/*.java
    agent=Backend
    if "$stubs"; then
        agent=StubBackend
        /jdk/bin/javac --release 17 -encoding UTF-8 -proc:none -sourcepath "" -cp "$cp" -d nullgl /lab/src/stubs/*/*.java
    fi
    printf 'Premain-Class: %s\nCan-Retransform-Classes: true\n' "$agent" > premain.mf
    /jdk/bin/jar --create --file backend.jar --manifest premain.mf -C classes .
    if [[ "$run" == compile ]]; then
        rm -- premain.mf
        exit 0
    fi
fi

# Java compatibility options used in the installed RC10 launcher.
flags=(-XX:+UnlockDiagnosticVMOptions -XX:-BytecodeVerificationLocal -XX:-BytecodeVerificationRemote)
flags+=(-XX:ActiveProcessorCount=4 -XX:+ExitOnOutOfMemoryError)
if ! "$stubs"; then
    flags+=(-Xlog:class+init=info,library=debug:file=../original.log:uptime,level,tags:filecount=0)
fi
for op in java.base/{java.nio,sun.nio.ch,sun.nio,jdk.internal.ref,java.util,java.lang,java.lang.reflect,java.util.concurrent,java.util.concurrent.atomic,java.util.concurrent.locks,java.lang.ref,java.text} java.desktop/{java.awt.font,java.awt}; do
    flags+=("--add-opens=$op=ALL-UNNAMED")
done
flags+=(-Djava.awt.headless=true -Duser.home="$HOME" -Djava.util.prefs.userRoot="$HOME"
    -Djava.io.tmpdir=../tmp -Dcom.fs.starfarer.settings.paths.mods=../mods
    -Dcom.fs.starfarer.settings.paths.logs=../logs -Dcom.fs.starfarer.settings.paths.saves=../saves
    -Dcom.fs.starfarer.settings.paths.screenshots=../screenshots -Dcom.fs.starfarer.settings.linux=true
    -Xmx"$HEAP" -Xss4m -Dlog4j.configuration="file:$PWD/quiet.properties" -Djava.library.path="$lib"
    --enable-native-access=ALL-UNNAMED
    --enable-final-field-mutation=ALL-UNNAMED -Dtest.root=/lab/set)
if "$stubs"; then
    flags+=(-DnativeGL=false -Darena.glEnableState=true)
fi
flags+=("${agents[@]}"
    -javaagent:../mods/StarsectorPrepatcher/agent/StarsectorPrepatcherAgent.jar)
if [[ "$HEAP" != 3g ]]; then
    flags+=(-Djava.util.Arrays.useLegacyMergeSort=true -Djdk.xml.maxElementDepth=0)
fi
timeout -k 8s "$TIME_LIMIT" /jdk/bin/java "${flags[@]}" "$@" -cp "$cp" "$host" >"../$run.log" 2>&1
