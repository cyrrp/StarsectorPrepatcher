#!/usr/bin/env bash
# RC10 commodity hostility sums with a local faction manager. No sector startup.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
game=${1:?Pass the RC10 mod pack directory}
jdk="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
cp="$core/starfarer_obf.jar:$core/starfarer.api.jar:$core/fs.common_obf.jar:$core/lwjgl_util.jar:$core/lwjgl.jar:$core/json.jar:$core/log4j-1.2.9.jar:$core/xstream-1.4.10.jar:$core/commons-compiler.jar:$core/janino.jar"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
"$jdk/javac" -Xlint:all -Werror -proc:none -cp "$cp" -d "$tmp/classes" \
    "$here"/../../../../source/headless/com/starsector/prepatcher/headless/core/{HostilitySums,RelationKeys}.java \
    "$here"/../../src/HostilityProbe.java "$here"/HostilityCheck.java "$here"/../random/RepairFixture.java \
    "$here"/../../../../source/agent/com/starsector/prepatcher/agent/IllegalObfuscatedMemberNameRepair.java
echo 'Premain-Class: HostilityCheck$Agent' > "$tmp/manifest"
"$jdk/jar" --create --file "$tmp/test.jar" --manifest "$tmp/manifest" -C "$tmp/classes" .
for mode in off verify fast fast-keys standalone; do
    args=()
    setting=${mode%-keys}
    if [[ "$mode" == standalone ]]; then setting=fast; args=(standalone); fi
    keys=false
    if [[ "$mode" = *-keys ]]; then keys=true; fi
    "$jdk/java" -Djava.awt.headless=true -Dlog4j.defaultInitOverride=true -Xverify:all \
        -XX:ActiveProcessorCount=2 -Xmx256m -Dhostility="$setting" -DrelationKeys="$keys" \
        -javaagent:"$tmp/test.jar" -cp "$tmp/test.jar:$cp" HostilityCheck "${args[@]}" > "$tmp/$mode"
    grep '^Case ' "$tmp/$mode" > "$tmp/$mode.trace"
    if [[ "$mode" != off ]]; then
        diff -u "$tmp/off.trace" "$tmp/$mode.trace"
        if [[ "$mode" != standalone ]]; then grep '^\[Hostility\]' "$tmp/$mode"; fi
    fi
done
