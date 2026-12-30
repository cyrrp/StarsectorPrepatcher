#!/usr/bin/env bash
# Only the diagnostic runner and the rendered reference compile a second agent.
source /lab/headless/jvm.sh
run="$1"
shift
lib=../nonexistent
unset DISPLAY XAUTHORITY WAYLAND_DISPLAY
host=Boot
agents=(-javaagent:backend.jar)
stubs=true
for flag in "$@"; do
    if [[ "$flag" == -DnoStubs=true ]]; then stubs=false; fi
done
if [[ "$run" == prepared ]]; then
    run=simulation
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

flags=(-Dtest.root=/lab/set)
if "$stubs"; then
    flags+=(-DnativeGL=false -Darena.glEnableState=true)
else
    flags+=(-Xlog:class+init=info,library=debug:file=../original.log:uptime,level,tags:filecount=0)
fi
run_rc10 "${flags[@]}" "$@" -cp "$cp" "$host" >"../$run.log" 2>&1
