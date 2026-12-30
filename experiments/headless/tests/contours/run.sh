#!/usr/bin/env bash
# Run only RC10 geometry methods. Optional second argument is a Dragon–Tera spawn.tsv.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
game=${1:?Pass the RC10 game directory}
jdk="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
cp="$core/starfarer_obf.jar:$core/starfarer.api.jar:$core/fs.common_obf.jar:$core/lwjgl_util.jar"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
"$jdk/javac" -Xlint:all -Werror -proc:none -cp "$cp" -d "$tmp/classes" \
    "$here"/../../../../source/headless/com/starsector/prepatcher/headless/core/{CollisionQueries,ContourFilter,RayCells}.java \
    "$here"/../../src/CollisionProbe.java "$here"/ContourChecks.java
echo 'Premain-Class: com.starsector.prepatcher.headless.core.ContourAgent' > "$tmp/manifest"
"$jdk/jar" --create --file "$tmp/test.jar" --manifest "$tmp/manifest" -C "$tmp/classes" .
for mode in verify fast compare; do
    verify=false
    compare=false
    if [[ "$mode" == verify ]]; then verify=true; fi
    if [[ "$mode" == compare ]]; then compare=true; fi
    "$jdk/java" -Xverify:all -XX:ActiveProcessorCount=2 -Xmx256m -DcontourVerify="$verify" -DcontourCompare="$compare" \
        -javaagent:"$tmp/test.jar" -cp "$tmp/test.jar:$cp" com.starsector.prepatcher.headless.core.ContourChecks "${@:2}"
done
