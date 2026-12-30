#!/usr/bin/env bash
set -euo pipefail
game=$(realpath "${1:?expected RC10 directory}")
lab=$(realpath "$(dirname "$0")/../..")
session="$lab/../../source/headless/com/starsector/prepatcher/headless"
jdk="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
out=$(mktemp -d)
trap 'rm -rf -- "$out"' EXIT
cd "$out"
# The raster calculation and its oracle must compile and run with the JDK alone.
"$jdk/javac" -Xlint:all -Werror -proc:none -d classes "$session/RasterStatistics.java" "$lab/tests/RasterCheck.java"
"$jdk/java" -Djava.awt.headless=true -Xverify:all -Xmx96m -cp classes RasterCheck
cp="classes:$core/fs.common_obf.jar:$core/log4j-1.2.9.jar"
# Compile against the installed VFS first. Only the test process supplies the in-memory C.
"$jdk/javac" -proc:none -cp "$cp" -d classes "$lab"/src/{DirectImages,ImagePrefetch,CpuTexturePixels}.java
"$jdk/javac" -proc:none -cp "$cp" -d classes "$lab"/tests/images/*.java
java=("$jdk/java" -Djava.awt.headless=true -Dlog4j.defaultInitOverride=true -Xverify:all -Xmx192m -cp "$cp")
"${java[@]}" PrepareImages
for workers in 0 1 2 3; do
    "${java[@]}" -DimageWorkers="$workers" -DpixelScan=verify ImageCheck "$core"/graphics/fx/{slipstream_map4,beamcoreb}.png | tee "$workers.log"
    grep '^\[Probe\] images ' "$workers.log" | sed -E 's/^.* reads=([0-9]+) .* flow=/\1 /' > "$workers.flow"
    diff -u 0.flow "$workers.flow"
    if (( workers )); then
        grep -Eq ' hits=[1-9][0-9]* ' "$workers.log"
        grep -Eq ' verified=2 reused=1$' "$workers.log"
    else
        grep -q ' hits=0 ready=0 submitted=0 peakBytes=0 ' "$workers.log"
    fi
done
