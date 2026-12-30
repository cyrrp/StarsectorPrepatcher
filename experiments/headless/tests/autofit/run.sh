#!/usr/bin/env bash
# Compare the real RC10 selection order and cleanup with a synthetic registry.
set -euo pipefail
game=$(realpath "${1:?Pass the RC10 mod pack directory}")
tests=$(cd "$(dirname "$0")" && pwd)
temp=$(mktemp -d)
trap 'rm -rf -- "$temp"' EXIT
cd "$temp"
jdk="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
legends=$(python3 -B "$tests/../mod_jar.py" "$game" sun_starship_legends StarshipLegends.jar)
cp="$core/starfarer_obf.jar:$core/starfarer.api.jar:$core/*:$legends"
"$jdk/javac" -proc:none -d classes -cp "$cp" "$tests"/../../../../source/headless/com/starsector/prepatcher/headless/compat/AutofitIndex.java "$tests"/*.java \
    "$tests"/../random/RepairFixture.java \
    "$tests"/../../../../source/agent/com/starsector/prepatcher/agent/IllegalObfuscatedMemberNameRepair.java
echo 'Premain-Class: com.starsector.prepatcher.headless.compat.AutofitAgent' > manifest
"$jdk/jar" cfm index.jar manifest -C classes .
for mode in original indexed; do
    opts=()
    if [[ "$mode" == indexed ]]; then opts=(-Dindexed=true); fi
    "$jdk/java" -Xmx256m -XX:ActiveProcessorCount=2 -Dlog4j.defaultInitOverride=true -Xverify:all \
        -javaagent:index.jar -cp "classes:$cp" "${opts[@]}" com.starsector.prepatcher.headless.compat.Edges | tee "$mode"
    grep '^hulls=' "$mode" > "$mode.digest"
done
cmp original.digest indexed.digest
