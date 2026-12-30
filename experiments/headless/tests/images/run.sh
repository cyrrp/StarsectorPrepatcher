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
# The decoder and raster calculation must compile and run with the JDK alone.
"$jdk/javac" -Xlint:all -Werror -proc:none -d classes "$session"/{core/RasterStatistics,core/ImageDecodeQueue}.java \
    "$lab"/tests/{RasterCheck,images/DecodeCheck}.java
"$jdk/java" -Djava.awt.headless=true -Xverify:all -Xmx96m -cp classes RasterCheck
"$jdk/java" -Djava.awt.headless=true -Xverify:all -Xmx96m -cp classes DecodeCheck
cp="classes:$core/fs.common_obf.jar:$core/log4j-1.2.9.jar"
# OrderCheck keeps the installed C. ImageCheck alone supplies an in-memory VFS.
"$jdk/javac" -proc:none -cp "$cp" -d classes "$session"/core/{DirectImages,TextureCatalog,CpuTextureLoader,CpuTextureStore}.java \
    "$lab"/src/{DirectImages,ImagePrefetch,LoadTiming,CpuTexturePixels}.java "$lab"/tests/images/OrderCheck.java
"$jdk/javac" -proc:none -cp "$cp" -d fixture "$lab"/tests/images/{C,ImageCheck}.java
java=("$jdk/java" -Djava.awt.headless=true -Dlog4j.defaultInitOverride=true -Xverify:all -Xmx192m)
"${java[@]}" -cp "fixture:$cp" PrepareImages
for workers in 0 1 2 3; do
    "${java[@]}" -cp "$cp" -DimageWorkers="$workers" OrderCheck
    "${java[@]}" -cp "fixture:$cp" -DimageWorkers="$workers" -DpixelScan=verify ImageCheck "$core"/graphics/fx/{slipstream_map4,beamcoreb}.png | tee "$workers.log"
    grep '^\[Probe\] images ' "$workers.log" | sed -E 's/^.* reads=([0-9]+) .* flow=/\1 /' > "$workers.flow"
    diff -u 0.flow "$workers.flow"
    if (( workers )); then
        grep -Eq ' hits=[1-9][0-9]* ' "$workers.log"
        grep -Eq ' verified=2 reused=1$' "$workers.log"
    else
        grep -q ' hits=0 ready=0 submitted=0 peakBytes=0 ' "$workers.log"
    fi
done
