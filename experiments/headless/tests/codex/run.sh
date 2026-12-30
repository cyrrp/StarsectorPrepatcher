#!/usr/bin/env bash
# Execute the RC10 link method on native spec objects. Only the settings catalogs and plugin factory are fixtures.
set -euo pipefail
game=${1:?Pass the RC10 mod pack directory}
here=$(cd "$(dirname "$0")" && pwd)
j="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
library="$here/../../../../source/headless/com"
cp="$core/starfarer_obf.jar:$core/starfarer.api.jar:$core/fs.common_obf.jar:$core/lwjgl_util.jar:$core/lwjgl.jar:$core/log4j-1.2.9.jar:$core/json.jar:$core/xstream-1.4.10.jar:$core/commons-compiler.jar:$core/janino.jar:$here/../../../../agent/StarsectorPrepatcherAgent.jar"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
"$j/javac" -Xlint:all -Werror -proc:none -cp "$cp" -d "$tmp/classes" "$here"/../../src/CodexProbe.java \
    "$library"/starsector/prepatcher/headless/core/CodexLinks.java \
    "$library"/fs/starfarer/api/campaign/impl/items/CodexBlueprints.java \
    "$here"/*.java "$here"/../random/RepairFixture.java
echo 'Premain-Class: CodexAgent' > "$tmp/test.mf"
"$j/jar" --create --file "$tmp/test.jar" --manifest "$tmp/test.mf" -C "$tmp/classes" .
cp+=":$game/mods/Vulpoid/jars/dist/Vulpoids.jar"
for pp in false true; do
    for mode in off engine index core; do
        log="$tmp/$pp-$mode"
        "$j/java" -Dlog4j.defaultInitOverride=true -Dfilter="$pp" -DcodexLinks="$mode" -Xverify:all \
            -Xmx192m -XX:ActiveProcessorCount=2 -javaagent:"$tmp/test.jar" -cp "$tmp/test.jar:$cp" CodexCheck > "$log"
        grep -v '^\[Codex\]' "$log" > "$log.out"
        cmp "$log.out" "$tmp/false-off.out"
        if [[ "$mode" == core ]]; then
            cmp "$log" "$tmp/false-off.out"
        elif [[ "$mode" != off ]]; then
            test "$(grep -c "^\[Codex\] mode=$mode cpuMs=.* packages=73 queries=219 " "$log")" -eq 5
        fi
    done
    grep '^\[Codex\]' "$tmp/$pp-index"
done
echo 'PASS Codex ordering, repeated linking, foreign callbacks and blueprint filter composition'
