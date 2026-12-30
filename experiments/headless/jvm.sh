#!/usr/bin/env bash
# Only the diagnostic runner and the rendered reference compile a second agent.
source /lab/headless/jvm.sh
run="$1"
shift
agents=(-javaagent:backend.jar)
if [[ "$run" == native || "$run" == native-fr ]]; then
    [[ -n "$DISPLAY" && -n "$XAUTHORITY" ]]
    export LP_NUM_THREADS=2
    lib=../mikohime/linux
    host=NativeTest
    agent=NativeAgent
    if [[ "$run" == native-fr ]]; then agents+=(-javaagent:fr-linux.jar); fi
    run=simulation
else
    lib=../nonexistent
    unset DISPLAY XAUTHORITY WAYLAND_DISPLAY
    host=Boot
    agent=StubBackend
    for flag in "$@"; do
        if [[ "$flag" == -DnoStubs=true ]]; then agent=Backend; fi
    done
fi
if [[ "$run" == prepared ]]; then
    run=simulation
else
    JAVA_HOME=/jdk bash /lab/headless/build.sh /lab/set StarsectorPrepatcherHeadless.jar
    /jdk/bin/javac -J-XX:TieredStopAtLevel=1 -encoding UTF-8 -proc:none -sourcepath "" -cp "$cp" -d classes /lab/src/*.java
    if [[ "$agent" == StubBackend ]]; then
        /jdk/bin/javac -J-XX:TieredStopAtLevel=1 --release 17 -encoding UTF-8 -proc:none -sourcepath "" -cp "$cp" -d nullgl /lab/src/stubs/*/*.java
    fi
    printf 'Premain-Class: %s\nCan-Retransform-Classes: true\n' "$agent" > premain.mf
    /jdk/bin/jar -J-XX:TieredStopAtLevel=1 --create --file backend.jar --manifest premain.mf -C classes .
    if [[ "$run" == compile ]]; then
        rm -- premain.mf
        exit 0
    fi
fi

flags=(-Dtest.root=/lab/set)
case "$agent" in
    Backend) flags+=(-Xlog:class+init=info,library=debug:file=../original.log:uptime,level,tags:filecount=0) ;;
    StubBackend) flags+=(-DnativeGL=false -Darena.glEnableState=true) ;;
    NativeAgent) flags+=(-DnativeGL=true -Darena.glEnableState=true) ;;
esac
run_rc10 "${flags[@]}" "$@" -cp "$cp" "$host" >"../$run.log" 2>&1
